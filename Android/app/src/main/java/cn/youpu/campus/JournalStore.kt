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
    context, if (owner == GUEST) null else "journal-$owner.db", null, 1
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

    private fun seal(id: String, value: String): ByteArray {
        if (owner == GUEST) return value.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        cipher.updateAAD(id.toByteArray())
        return cipher.iv + cipher.doFinal(value.toByteArray())
    }

    private fun open(id: String, bytes: ByteArray): String {
        if (owner == GUEST) return bytes.decodeToString()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(id.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE entry(id TEXT PRIMARY KEY,day TEXT NOT NULL,body BLOB NOT NULL,rev INTEGER NOT NULL,removed INTEGER)")
        db.execSQL("CREATE UNIQUE INDEX entry_day ON entry(day) WHERE removed IS NULL")
        db.execSQL("CREATE INDEX entry_bin ON entry(removed) WHERE removed IS NOT NULL")
        db.execSQL("CREATE TABLE task(id TEXT PRIMARY KEY,day TEXT NOT NULL,title BLOB NOT NULL,finished INTEGER,origin TEXT UNIQUE,removed INTEGER)")
        db.execSQL("CREATE INDEX task_day ON task(day,id) WHERE removed IS NULL")
        db.execSQL("CREATE INDEX task_finish ON task(finished,day) WHERE removed IS NULL")
        db.execSQL("CREATE INDEX task_bin ON task(removed) WHERE removed IS NOT NULL")
        db.execSQL("CREATE TABLE permission(id INTEGER PRIMARY KEY,focus INTEGER,tasks INTEGER)")
        db.execSQL("INSERT INTO permission VALUES(1,0,0)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    private val sql get() = writableDatabase

    fun purge() {
        val cutoff = System.currentTimeMillis() - 30 * 86400000L
        for (table in listOf("entry","task")) sql.delete(table, "removed<=?", arrayOf(cutoff.toString()))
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
        sql.rawQuery("SELECT id,title,day,finished FROM task WHERE $where",args).use { c ->
            buildList {
                while (c.moveToNext()) add(LocalTask(c.getString(0),open(c.getString(0),c.getBlob(1)),
                    LocalDate.parse(c.getString(2)), if (c.isNull(3)) null else c.getLong(3)))
            }
        }

    fun today(day: LocalDate, limit: Int = -1) = tasks(
        "removed IS NULL AND (day=? OR (day<? AND finished IS NULL)) ORDER BY finished IS NOT NULL,day,rowid LIMIT ?",
        day.toString(),day.toString(),limit.toString())

    fun finishedTasks() = tasks("removed IS NULL AND finished IS NOT NULL ORDER BY finished DESC")

    fun upcoming(day: LocalDate) = tasks("removed IS NULL AND day>? ORDER BY day,rowid",day.toString())
    fun removedTasks() = tasks("removed IS NOT NULL ORDER BY removed DESC")
    // 关联状态不读取待办正文，即使之后改名也不把新标题带回复盘。
    fun linked(day: LocalDate) = sql.rawQuery(
        "SELECT removed IS NULL FROM task WHERE origin=?",arrayOf(day.toString())).use {
        if (it.moveToFirst()) it.getInt(0) != 0 else null
    }

    private fun midnight(day: LocalDate) = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli().toString()
    private val byFinish = "removed IS NULL AND finished>=? AND finished<?"
    fun completed(day: LocalDate) = tasks("$byFinish ORDER BY finished",midnight(day),midnight(day.plusDays(1)))
    fun count(day: LocalDate) = sql.rawQuery("SELECT COUNT(*) FROM task WHERE $byFinish",
        arrayOf(midnight(day),midnight(day.plusDays(1)))).use { it.moveToFirst(); it.getInt(0) }

    fun add(title: String, date: LocalDate, origin: LocalDate? = null) {
        require(title.isNotBlank())
        if (origin != null) require(tomorrowFor(origin,LocalDate.now()) == date)
        val id = UUID.randomUUID().toString()
        sql.execSQL("INSERT INTO task(id,day,title,origin) VALUES(?,?,?,?)",
            arrayOf(id,date.toString(),seal(id,title.trim()),origin?.toString()))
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

    fun undoAssistant(task: LocalTask) {
        val current = tasks("id=? AND removed IS NULL AND origin LIKE 'assistant:%'", task.id).singleOrNull()
        if (current != task) throw JournalConflict()
        trashTask(task, true)
    }

    fun rename(task: LocalTask, title: String) {
        require(title.isNotBlank())
        sql.execSQL("UPDATE task SET title=? WHERE id=? AND removed IS NULL",arrayOf(seal(task.id,title.trim()),task.id))
    }

    fun checkTask(task: LocalTask, done: Boolean) {
        val finished = task.mark(done,System.currentTimeMillis()).finished
        sql.execSQL("UPDATE task SET finished=? WHERE id=? AND removed IS NULL",arrayOf<Any?>(finished,task.id))
    }

    fun trashTask(task: LocalTask, removed: Boolean) {
        if (!removed) purge()
        sql.compileStatement("UPDATE task SET removed=? WHERE id=?").use {
            if (removed) it.bindLong(1,System.currentTimeMillis()) else it.bindNull(1)
            it.bindString(2,task.id)
            check(it.executeUpdateDelete() == 1)
        }
    }
}
