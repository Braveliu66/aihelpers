package cn.youpu.campus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

// 保留旧表的 ID、来源和日期索引，复盘、奶蛙和计划仍在原表写入。
// 附加字段按同一账号加密。文件夹和删除标记不冒充任务，避免混入统计。
internal fun createTaskData(db: SQLiteDatabase) {
    db.execSQL("ALTER TABLE task ADD COLUMN inactive INTEGER NOT NULL DEFAULT 0")
    db.execSQL("CREATE TABLE task_extra(id TEXT PRIMARY KEY,body BLOB,folder INTEGER NOT NULL,removed INTEGER)")
    db.execSQL("CREATE TABLE task_history(id TEXT,day TEXT,finished INTEGER,deadline INTEGER)")
    db.execSQL("CREATE INDEX task_history_owner ON task_history(id)")
    db.execSQL("CREATE INDEX task_history_time ON task_history(finished)")
    db.execSQL("""CREATE VIEW task_work AS
        SELECT id,day,finished,deadline FROM task WHERE removed IS NULL AND inactive=0
        UNION ALL SELECT h.id,h.day,h.finished,h.deadline FROM task_history h
        JOIN task t ON h.id=t.id WHERE t.removed IS NULL""")
    db.execSQL("CREATE TABLE task_file(id TEXT,hash TEXT,PRIMARY KEY(id,hash))")
    db.execSQL("CREATE INDEX task_file_hash ON task_file(hash)")
    db.execSQL("CREATE TABLE task_chunk(name TEXT,part INTEGER,data BLOB NOT NULL,PRIMARY KEY(name,part))")
}

internal fun String.taskEpoch(): Long? = if (isBlank()) null else
    (if (length == 10) LocalDate.parse(this).atTime(23,59) else LocalDateTime.parse(this))
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

private fun Long.iso() = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDateTime().toString()

// 目标页支持多关联，待办详情显示最近关联的一项。Web 的 goal 是名称，本机目标是
// 独立的私有 ID，二者不互相猜测或替换，云端原值只随同步文档往返。
internal fun JournalStore.taskDocs(localGoals: Boolean = true): List<JSONObject> = buildList {
    val db = readableDatabase
    db.rawQuery("""SELECT t.id,t.title,t.day,t.finished,t.deadline,t.removed,e.body,
        (SELECT goal FROM goal_task WHERE task=t.id ORDER BY rowid DESC LIMIT 1)
        FROM task t LEFT JOIN task_extra e ON e.id=t.id ORDER BY t.rowid""",null).use { c ->
        while (c.moveToNext()) {
            val id = c.getString(0)
            val doc = if (c.isNull(6)) JSONObject()
                else JSONObject(openBytes("extra:$id",c.getBlob(6)).decodeToString())
            doc.put("id",id).put("title",openBytes(id,c.getBlob(1)).decodeToString()).put("date",c.getString(2))
                .put("done",!c.isNull(3))
            if (c.getLong(3) > 0) doc.put("finished",c.getLong(3))
            if (c.isNull(4)) doc.remove("deadline")
            else if (doc.optString("deadline").taskEpoch() != c.getLong(4)) doc.put("deadline",c.getLong(4).iso())
            if (!c.isNull(5)) doc.put("removed",c.getLong(5))
            if (localGoals) {
                if (c.isNull(7)) doc.remove("goal") else doc.put("goal",c.getString(7))
            }
            add(doc)
        }
    }
    db.rawQuery("SELECT id,body FROM task_extra WHERE folder=1 AND body IS NOT NULL",null).use { c ->
        while (c.moveToNext()) add(JSONObject(openBytes("extra:${c.getString(0)}",c.getBlob(1)).decodeToString()))
    }
}

internal fun JournalStore.syncDocs(): List<JSONObject> = buildList {
    addAll(taskDocs(localGoals=false))
    readableDatabase.rawQuery("SELECT id FROM task_extra WHERE body IS NULL",null).use { c ->
        while (c.moveToNext()) add(JSONObject().put("id",c.getString(0)).put("purged",true))
    }
}

internal fun JournalStore.nextTasks(): List<LocalTask> = nextTaskDocs(taskDocs()).map {
    LocalTask(it.getString("id"),it.getString("title"),LocalDate.parse(it.getString("date")),
        deadline=it.optString("deadline").taskEpoch())
}

private fun JournalStore.updateFiles(id: String, doc: JSONObject?, cleanup: MutableSet<String>) {
    val db = writableDatabase
    val previous = db.rawQuery("SELECT hash FROM task_file WHERE id=?",arrayOf(id)).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }
    db.delete("task_file","id=?",arrayOf(id))
    doc?.optJSONArray("attachments")?.let { files ->
        for (i in 0 until files.length()) db.execSQL("INSERT OR IGNORE INTO task_file VALUES(?,?)",
            arrayOf(id,files.getJSONObject(i).getString("hash")))
    }
    cleanup.addAll(previous)
}

private fun JournalStore.removeTask(id: String, cleanup: MutableSet<String>) {
    val db = writableDatabase
    clearStudySlots(id)
    removeStudyProgress(id)
    forgetStudyDraftTask(id)
    clearPlanning(STUDY_BINDING + id + "/")
    db.delete("task","id=?",arrayOf(id))
    db.delete("task_history","id=?",arrayOf(id))
    db.delete("goal_task","task=?",arrayOf(id))
    db.execSQL("INSERT OR REPLACE INTO task_extra(id,folder,body) VALUES(?,0,NULL)",arrayOf(id))
    updateFiles(id,null,cleanup)
}

internal fun JournalStore.purgeTasks(cutoff: Long) {
    val expired = writableDatabase.rawQuery("""SELECT id FROM task WHERE removed<=?
        UNION SELECT id FROM task_extra WHERE folder=1 AND removed<=?""",
        arrayOf(cutoff.toString(),cutoff.toString())).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }
    val cleanup = mutableSetOf<String>()
    expired.forEach { removeTask(it,cleanup) }
    cleanup.forEach { discardAttachment(it) }
}

private fun JournalStore.writeDoc(doc: JSONObject, previous: JSONObject?, cleanup: MutableSet<String>, fromSync: Boolean) {
    val db = writableDatabase
    val id = doc.getString("id")
    require(id.isNotBlank())
    if (doc.optBoolean("purged")) {
        removeTask(id,cleanup)
        return
    }
    val tombstone = db.rawQuery("SELECT 1 FROM task_extra WHERE id=? AND body IS NULL",arrayOf(id)).use { it.moveToFirst() }
    if (tombstone) throw JournalConflict()
    val title = doc.getString("title")
    require(title.isNotBlank())
    val folder = doc.optString("kind") == "folder"
    require(previous == null || (previous.optString("kind") == "folder") == folder)
    if (!folder && previous != null && previous.studyAnchor() != doc.studyAnchor()) clearStudySlots(id)
    val removed = doc.optLong("removed").takeIf { it > 0 }
    val extra = JSONObject(doc.toString())
    if (!folder) {
        val day = LocalDate.parse(doc.getString("date")).toString()
        val finished = doc.optLong("finished").takeIf { doc.optBoolean("done") }
        val deadline = doc.optString("deadline").taskEpoch()
        val history = doc.optJSONArray("history")
        val last = history?.optJSONObject(history.length() - 1)
        val inactive = when {
            last != null && last.optBoolean("skip") && last.optLong("at") == finished -> 3
            doc.optBoolean("abandoned") -> 2
            doc.optBoolean("paused") -> 1
            else -> 0
        }
        val encryptedTitle = sealBytes(id,title.toByteArray())
        // 不用 REPLACE 覆盖旧任务的 origin 和 rowid。
        if (previous == null) db.execSQL("INSERT INTO task(id,day,title) VALUES(?,?,?)",arrayOf(id,day,encryptedTitle))
        db.execSQL("UPDATE task SET title=?,day=?,finished=?,deadline=?,removed=?,inactive=? WHERE id=?",
            arrayOf(encryptedTitle,day,finished,deadline,removed,inactive,id))
        listOf("id","title","date","done","finished","removed").forEach(extra::remove)
        db.delete("task_history","id=?",arrayOf(id))
        if (history != null) {
            for (i in 0 until history.length()) {
                val event = history.getJSONObject(i)
                val at = event.getLong("at")
                if (event.optBoolean("skip") || at == finished) continue
                db.execSQL("INSERT INTO task_history VALUES(?,?,?,?)",
                    arrayOf<Any?>(id,event.getString("date"),at,event.optString("deadline").taskEpoch()))
            }
        }
        if (!fromSync) {
            val priorGoal = previous?.optString("goal").orEmpty()
            val goal = doc.optString("goal")
            if (priorGoal != goal) {
                if (priorGoal.isNotEmpty()) db.delete("goal_task","goal=? AND task=?",arrayOf(priorGoal,id))
                if (goal.isNotEmpty()) db.execSQL("INSERT OR REPLACE INTO goal_task SELECT id,? FROM goal WHERE id=?",arrayOf(id,goal))
            }
            extra.remove("goal")
            if (previous != null) db.rawQuery("SELECT body FROM task_extra WHERE id=?",arrayOf(id)).use { c ->
                if (c.moveToFirst()) {
                    val stored = JSONObject(openBytes("extra:$id",c.getBlob(0)).decodeToString())
                    if (stored.has("goal")) extra.put("goal",stored.get("goal"))
                }
            }
        }
    }
    val body = sealBytes("extra:$id",extra.toString().toByteArray())
    db.execSQL("INSERT OR REPLACE INTO task_extra VALUES(?,?,?,?)",arrayOf(id,body,if (folder) 1 else 0,removed))
    updateFiles(id,doc,cleanup)
}

internal fun JournalStore.saveDocs(docs: List<JSONObject>, fromSync: Boolean = false) = atomic {
    val before = taskDocs().associateBy { it.getString("id") }
    val after = before.toMutableMap()
    for (doc in docs) {
        val id = doc.getString("id")
        if (doc.optBoolean("purged")) after.remove(id) else after[id] = doc
    }
    if (taskCycle(after.values.toList())) throw JournalConflict()
    val cleanup = mutableSetOf<String>()
    for (doc in docs) writeDoc(doc,before[doc.getString("id")],cleanup,fromSync)
    // 合并冲突时先移除旧 ID，再写入副本。整批写完才能清理无引用原件。
    cleanup.forEach { discardAttachment(it) }
}

// 分块避免单行超过 Android CursorWindow。未同步原件留在账号库内，不进入浏览缓存。
private const val BLOCK = 512 * 1024
private fun JournalStore.storeChunks(name: String, data: ByteArray) {
    val db = writableDatabase
    db.delete("task_chunk","name=?",arrayOf(name))
    for (i in 0 until maxOf(1,(data.size + BLOCK - 1) / BLOCK)) {
        val bytes = data.copyOfRange(i * BLOCK,minOf(data.size,(i + 1) * BLOCK))
        db.execSQL("INSERT INTO task_chunk VALUES(?,?,?)",arrayOf(name,i,sealBytes("$name:$i",bytes)))
    }
}

private fun JournalStore.chunks(name: String): ByteArray? = readableDatabase.rawQuery(
    "SELECT part,data FROM task_chunk WHERE name=? ORDER BY part",arrayOf(name)).use { c ->
    if (!c.moveToFirst()) return@use null
    val data = ByteArrayOutputStream()
    var i = 0
    do {
        check(c.getInt(0) == i)
        data.write(openBytes("$name:$i",c.getBlob(1)))
        i++
    } while (c.moveToNext())
    data.toByteArray()
}

private fun hashOf(bytes: ByteArray) =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun JournalStore.saveAttachment(hash: String, bytes: ByteArray) = atomic {
    require(hashOf(bytes) == hash)
    storeChunks("file:$hash",bytes)
}

internal fun JournalStore.loadAttachment(hash: String): ByteArray? =
    chunks("file:$hash")?.also { check(hashOf(it) == hash) }

internal fun JournalStore.discardAttachment(hash: String) {
    writableDatabase.delete("task_chunk","name=? AND NOT EXISTS(SELECT 1 FROM task_file WHERE hash=?)",
        arrayOf("file:$hash",hash))
}

internal fun JournalStore.taskSyncState() = chunks("task-sync")?.let { JSONObject(it.decodeToString()) } ?: JSONObject()
internal fun JournalStore.saveTaskSyncState(state: JSONObject) = atomic { storeChunks("task-sync",state.toString().toByteArray()) }
internal fun JournalStore.applyTaskSync(docs: List<JSONObject>, state: JSONObject) = atomic {
    if (docs.isNotEmpty()) saveDocs(docs,fromSync=true)
    saveTaskSyncState(state)
}

// 仅供用户明确选择云端版本时撤回尚未同步的本机永久删除。
internal fun JournalStore.restoreTaskConflict(doc: JSONObject, state: JSONObject) = atomic {
    writableDatabase.delete("task_extra","id=? AND body IS NULL",arrayOf(doc.getString("id")))
    applyTaskSync(listOf(doc),state)
}
