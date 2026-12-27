package cn.youpu.campus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class SavedEntry(val id: String, val rev: Long, val entry: Entry)
internal data class RemovedEntry(val id: String, val date: LocalDate)
internal data class Permissions(val focus: Boolean = false, val tasks: Boolean = false)
internal class JournalConflict : Exception()

private fun Entry.encode() = JSONObject().apply {
    put("mood", mood).put("feelings", JSONArray(feelings.toList()))
    put("win", win).put("obstacle", obstacle).put("next", next)
    put("ms", focus?.ms).put("count", focus?.count).put("done", done)
    put("titles", JSONObject(titles))
}.toString()

private fun decodeEntry(text: String): Entry = with(JSONObject(text)) {
    val list = getJSONArray("feelings")
    val titles = getJSONObject("titles")
    Entry(if (has("mood")) getInt("mood") else null,
        List(list.length()) { list.getString(it) }.toSet(),
        getString("win"), getString("obstacle"), getString("next"),
        if (has("ms")) DayTotal(getLong("ms"), getInt("count")) else null,
        if (has("done")) getInt("done") else null,
        titles.keys().asSequence().associateWith { titles.getString(it) })
}

// 每个身份独立文件和密钥。访客及预览只用内存库。
internal class JournalStore(context: Context, val owner: String) : SQLiteOpenHelper(
    context, if (owner == GUEST) null else "journal-$owner.db", null, 4
) {
    private val key by lazy {
        val alias = "youpu.journal.$owner.v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private fun seal(id: String, value: String) = sealBytes(id,value.toByteArray())

    internal fun sealBytes(id: String, value: ByteArray): ByteArray {
        if (owner == GUEST) return value
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        cipher.updateAAD(id.toByteArray())
        return cipher.iv + cipher.doFinal(value)
    }

    private fun open(id: String, bytes: ByteArray) = openBytes(id,bytes).decodeToString()

    internal fun openBytes(id: String, bytes: ByteArray): ByteArray {
        if (owner == GUEST) return bytes
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(id.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE entry(id TEXT PRIMARY KEY,day TEXT NOT NULL,body BLOB NOT NULL,rev INTEGER NOT NULL,removed INTEGER)")
        db.execSQL("CREATE UNIQUE INDEX entry_day ON entry(day) WHERE removed IS NULL")
        db.execSQL("CREATE INDEX entry_bin ON entry(removed) WHERE removed IS NOT NULL")
        db.execSQL("CREATE TABLE task(id TEXT PRIMARY KEY,day TEXT NOT NULL,title BLOB NOT NULL,finished INTEGER,origin TEXT UNIQUE,removed INTEGER,deadline INTEGER)")
        db.execSQL("CREATE INDEX task_day ON task(day,id) WHERE removed IS NULL")
        db.execSQL("CREATE INDEX task_finish ON task(finished,day) WHERE removed IS NULL")
        db.execSQL("CREATE INDEX task_bin ON task(removed) WHERE removed IS NOT NULL")
        db.execSQL("CREATE TABLE permission(id INTEGER PRIMARY KEY,focus INTEGER,tasks INTEGER)")
        db.execSQL("INSERT INTO permission VALUES(1,0,0)")
        createPlans(db)
        createTaskData(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createPlans(db)
        if (oldVersion < 3) db.execSQL("ALTER TABLE task ADD COLUMN deadline INTEGER")
        if (oldVersion < 4) createTaskData(db)
    }

    private fun createPlans(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE goal(id TEXT PRIMARY KEY,body BLOB NOT NULL)")
        db.execSQL("CREATE TABLE goal_task(goal TEXT,task TEXT,PRIMARY KEY(goal,task))")
        db.execSQL("CREATE INDEX task_goals ON goal_task(task)")
        db.execSQL("CREATE TABLE plan(id TEXT PRIMARY KEY,applied INTEGER,body BLOB)")
    }
    private val sql get() = writableDatabase

    fun purge() = atomic {
        val cutoff = System.currentTimeMillis() - 30 * 86400000L
        sql.delete("entry", "removed<=?", arrayOf(cutoff.toString()))
        purgeTasks(cutoff)
        sql.delete("goal_task","task NOT IN (SELECT id FROM task)",null)
        sql.delete("plan","applied<=?",arrayOf(cutoff.toString()))
        Unit
    }

    fun permissions() = sql.rawQuery("SELECT focus,tasks FROM permission", null).use {
        check(it.moveToFirst())
        Permissions(it.getInt(0) != 0, it.getInt(1) != 0)
    }

    fun allow(p: Permissions) = sql.execSQL("UPDATE permission SET focus=?,tasks=?", arrayOf(p.focus,p.tasks))

    fun entry(date: LocalDate): SavedEntry? = sql.rawQuery(
        "SELECT id,rev,body FROM entry WHERE day=? AND removed IS NULL", arrayOf(date.toString())).use {
        if (!it.moveToFirst()) null else SavedEntry(it.getString(0),it.getLong(1),
            decodeEntry(open(it.getString(0),it.getBlob(2))))
    }

    fun exportReviews() = sql.rawQuery(
        "SELECT day,id,rev FROM entry WHERE removed IS NULL ORDER BY day DESC",null).use { c ->
        buildList {
            while (c.moveToNext()) add(ExportItem.Review(LocalDate.parse(c.getString(0)),c.getString(1),c.getLong(2)))
        }
    }

    fun exportTasks() = tasks("removed IS NULL ORDER BY day DESC,rowid")

    fun months(month: YearMonth) = sql.rawQuery(
        "SELECT day FROM entry WHERE removed IS NULL AND day BETWEEN ? AND ?",
        arrayOf(month.atDay(1).toString(),month.atEndOfMonth().toString())).use {
        buildSet { while (it.moveToNext()) add(LocalDate.parse(it.getString(0))) }
    }

    fun save(date: LocalDate, old: SavedEntry?, content: Entry): SavedEntry {
        require(content.hasContent() && date <= LocalDate.now())
        val id = old?.id ?: UUID.randomUUID().toString()
        val blob = seal(id, content.encode())
        if (old == null) {
            sql.execSQL("INSERT INTO entry VALUES(?,?,?,1,NULL)", arrayOf(id,date.toString(),blob))
        } else {
            sql.compileStatement("UPDATE entry SET body=?,rev=rev+1 WHERE id=? AND rev=? AND removed IS NULL").use {
                it.bindBlob(1,blob)
                it.bindString(2,id)
                it.bindLong(3,old.rev)
                if (it.executeUpdateDelete() != 1) throw JournalConflict()
            }
        }
        return SavedEntry(id,(old?.rev ?: 0)+1,content)
    }

    fun removedEntries() = sql.rawQuery("SELECT id,day FROM entry WHERE removed IS NOT NULL ORDER BY removed DESC",null).use {
        buildList { while (it.moveToNext()) add(RemovedEntry(it.getString(0), LocalDate.parse(it.getString(1)))) }
    }

    fun trashEntry(saved: SavedEntry) {
        sql.compileStatement("UPDATE entry SET removed=?,rev=rev+1 WHERE id=? AND rev=? AND removed IS NULL").use {
            it.bindLong(1,System.currentTimeMillis())
            it.bindString(2,saved.id)
            it.bindLong(3,saved.rev)
            if (it.executeUpdateDelete() != 1) throw JournalConflict()
        }
    }

    fun restore(item: RemovedEntry) {
        purge()
        if (entry(item.date) != null) throw JournalConflict()
        sql.compileStatement("UPDATE entry SET removed=NULL,rev=rev+1 WHERE id=? AND removed IS NOT NULL").use {
            it.bindString(1,item.id)
            if (it.executeUpdateDelete() != 1) throw JournalConflict()
        }
    }

    private fun tasks(where: String, vararg args: String) =
        sql.rawQuery("SELECT id,title,day,finished,deadline FROM task WHERE $where",args).use { c ->
            buildList {
                while (c.moveToNext()) add(LocalTask(c.getString(0),open(c.getString(0),c.getBlob(1)),
                    LocalDate.parse(c.getString(2)), if (c.isNull(3)) null else c.getLong(3),
                    if (c.isNull(4)) null else c.getLong(4)))
            }
        }

    fun today(day: LocalDate, limit: Int = -1) = tasks(
        "removed IS NULL AND inactive=0 AND (day=? OR (day<? AND finished IS NULL)) ORDER BY finished IS NOT NULL,day,rowid LIMIT ?",
        day.toString(),day.toString(),limit.toString())

    fun pendingOn(days: List<LocalDate>) = tasks(
        "removed IS NULL AND inactive=0 AND finished IS NULL AND day IN (${days.joinToString { "?" }}) ORDER BY day,rowid",
        *days.map(LocalDate::toString).toTypedArray())

    fun deadlines() = tasks("removed IS NULL AND inactive=0 AND finished IS NULL AND deadline IS NOT NULL")

    fun finishedTasks() = tasks("removed IS NULL AND finished IS NOT NULL ORDER BY finished DESC")

    fun upcoming(day: LocalDate) = tasks("removed IS NULL AND inactive=0 AND day>? ORDER BY day,rowid",day.toString())
    // 关联状态不读取待办正文，即使之后改名也不把新标题带回复盘。
    fun linked(day: LocalDate) = sql.rawQuery(
        "SELECT removed IS NULL FROM task WHERE origin=?",arrayOf(day.toString())).use {
        if (it.moveToFirst()) it.getInt(0) != 0 else null
    }

    private fun midnight(day: LocalDate) = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli().toString()
    private val byFinish = "w.finished>=? AND w.finished<?"
    fun completed(day: LocalDate) = sql.rawQuery(
        """SELECT w.id,t.title,w.day,w.finished,w.deadline,t.finished FROM task_work w
           JOIN task t ON w.id=t.id WHERE $byFinish ORDER BY w.finished""",
        arrayOf(midnight(day),midnight(day.plusDays(1)))).use { c ->
        buildList {
            while (c.moveToNext()) {
                val id = c.getString(0)
                val at = c.getLong(3)
                add(LocalTask(if (at == c.getLong(5)) id else "$id:$at",open(id,c.getBlob(1)),
                    LocalDate.parse(c.getString(2)),at,if (c.isNull(4)) null else c.getLong(4)))
            }
        }
    }
    fun count(day: LocalDate) = sql.rawQuery("SELECT COUNT(*) FROM task_work w WHERE $byFinish",
        arrayOf(midnight(day),midnight(day.plusDays(1)))).use { it.moveToFirst(); it.getInt(0) }

    fun add(title: String, date: LocalDate, origin: LocalDate? = null, deadline: Long? = null) {
        require(title.isNotBlank())
        if (origin != null) require(tomorrowFor(origin,LocalDate.now()) == date)
        val id = UUID.randomUUID().toString()
        sql.execSQL("INSERT INTO task(id,day,title,origin,deadline) VALUES(?,?,?,?,?)",
            arrayOf(id,date.toString(),seal(id,title.trim()),origin?.toString(),deadline))
    }

    fun importInvitation(invitation: String, title: String, day: LocalDate): Boolean =
        addFrom(invitationOrigin(invitation), title, day) != null

    fun addAssistant(operation: UUID, task: AddTask) = addFrom("assistant:$operation", task.title, task.day)

    private fun addFrom(source: String, title: String, day: LocalDate): LocalTask? {
        val id = UUID.randomUUID().toString()
        return sql.compileStatement("INSERT OR IGNORE INTO task(id,day,title,origin) VALUES(?,?,?,?)").use {
            it.bindString(1,id)
            it.bindString(2,day.toString())
            it.bindBlob(3,seal(id,title))
            it.bindString(4,source)
            if (it.executeInsert() == -1L) null else LocalTask(id,title,day)
        }
    }

    // 两种创建入口仅写入 task 和目标关联。其后通过详情、附件或同步保存的扩展内容
    // 不在原始回执中，不能凭标题和日期相同就连同新内容一起移入回收站。
    private fun hasTaskEdits(id: String) = sql.rawQuery(
        "SELECT 1 FROM task_extra WHERE id=?",arrayOf(id)).use { it.moveToFirst() }

    fun undoAssistant(task: LocalTask) = atomic {
        val current = tasks("id=? AND removed IS NULL AND origin LIKE 'assistant:%'", task.id).singleOrNull()
        if (current != task || hasTaskEdits(task.id) || links(task.id).isNotEmpty()) throw JournalConflict()
        trashTask(task, true)
    }

    fun checkTask(task: LocalTask, done: Boolean) = atomic {
        val all = taskDocs()
        val doc = all.firstOrNull { it.getString("id") == task.id } ?: throw JournalConflict()
        if (doc.optBoolean("done") == done) return@atomic
        if (task != currentTask(task.id) || done && taskWait(doc,all).isNotEmpty()) throw JournalConflict()
        saveDocs(listOf(if (done) taskFinish(doc) else taskUndo(doc)))
    }

    fun trashTask(task: LocalTask, removed: Boolean) {
        if (!removed) purge()
        sql.compileStatement("UPDATE task SET removed=? WHERE id=?").use {
            if (removed) it.bindLong(1,System.currentTimeMillis()) else it.bindNull(1)
            it.bindString(2,task.id)
            check(it.executeUpdateDelete() == 1)
        }
    }

    internal fun <T> atomic(block: () -> T): T {
        val db = sql
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally { db.endTransaction() }
    }

    fun agentGoals() = sql.rawQuery("SELECT id,body FROM goal ORDER BY rowid",null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val id = c.getString(0)
                add(decodeGoal(id,open("goal:$id",c.getBlob(1))))
            }
        }.sortedBy { it.priority }
    }

    fun saveGoal(previous: AgentGoal?, goal: AgentGoal) = atomic {
        require(goal.valid())
        val goals = agentGoals()
        if (goals.find { it.id == goal.id } != previous ||
            (previous != null && previous.parentId != goal.parentId) ||
            (goal.parentId != null && goals.none { it.id == goal.parentId && !it.stage })) throw JournalConflict()
        sql.execSQL("INSERT OR REPLACE INTO goal VALUES(?,?)",arrayOf(goal.id,seal("goal:${goal.id}",goal.encode())))
    }

    fun goalTasks(goalId: String) = tasks(
        "removed IS NULL AND inactive=0 AND id IN (SELECT task FROM goal_task WHERE goal=?) ORDER BY day,rowid",goalId)

    fun linkTask(goal: AgentGoal, item: LocalTask, linked: Boolean) = atomic {
        if (goal !in agentGoals() || currentTask(item.id) != item) throw JournalConflict()
        if (linked) sql.execSQL("INSERT OR IGNORE INTO goal_task VALUES(?,?)",arrayOf(goal.id,item.id))
        else sql.delete("goal_task","goal=? AND task=?",arrayOf(goal.id,item.id))
    }

    private fun currentTask(id: String) = tasks("removed IS NULL AND id=?",id).singleOrNull()
    private fun links(id: String) = sql.rawQuery("SELECT goal FROM goal_task WHERE task=?",arrayOf(id)).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }

    private fun updateTask(task: LocalTask) = sql.execSQL("UPDATE task SET title=?,day=? WHERE id=?",
        arrayOf(seal(task.id,task.title),task.date.toString(),task.id))

    // 整批只用一次事务，来源在事务前后都要有效。撤销后保留操作号，旧请求不能重新提交。
    fun applyPlan(operation: String, items: List<PlanItem>, valid: () -> Boolean) = atomic {
        val handled = sql.rawQuery("SELECT 1 FROM plan WHERE id=?",arrayOf(operation)).use { it.moveToFirst() }
        if (handled) return@atomic false
        if (!valid() || !validPlan(items,LocalDate.now(beijing))) throw JournalConflict()
        val goals = agentGoals().map { it.id }.toSet()
        val changes = items.mapIndexed { index, item ->
            if (!goals.containsAll(item.goals)) throw JournalConflict()
            val old = item.existing
            val title = item.title.trim()
            val task = if (old == null) {
                addFrom("plan:$operation:$index",title,item.day) ?: throw JournalConflict()
            } else {
                if (currentTask(old.id) != old) throw JournalConflict()
                old.copy(title=title,date=item.day).also(::updateTask)
            }
            val before = links(task.id)
            for (goal in item.goals - before)
                sql.execSQL("INSERT INTO goal_task VALUES(?,?)",arrayOf(goal,task.id))
            PlanChange(old,task,before,before + item.goals)
        }
        sql.execSQL("INSERT INTO plan VALUES(?,?,?)",
            arrayOf(operation,System.currentTimeMillis(),seal("plan:$operation",encodeChanges(changes))))
        if (!valid()) throw JournalConflict()
        true
    }

    fun planReceipts() = sql.rawQuery("SELECT id,applied,body FROM plan WHERE body IS NOT NULL ORDER BY applied DESC",null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val id = c.getString(0)
                add(PlanReceipt(id,c.getLong(1),decodeChanges(open("plan:$id",c.getBlob(2)))))
            }
        }
    }

    fun undoPlan(receipt: PlanReceipt) = atomic {
        if (receipt !in planReceipts()) throw JournalConflict()
        for (change in receipt.changes) {
            val id = change.after.id
            if (!change.matches(currentTask(id),links(id)) || (change.before == null && hasTaskEdits(id)))
                throw JournalConflict()
            if (change.before == null) trashTask(change.after,true) else updateTask(change.before)
            for (goal in change.links - change.oldLinks)
                sql.delete("goal_task","goal=? AND task=?",arrayOf(goal,id))
        }
        sql.execSQL("UPDATE plan SET body=NULL WHERE id=?",arrayOf(receipt.id))
    }
}
