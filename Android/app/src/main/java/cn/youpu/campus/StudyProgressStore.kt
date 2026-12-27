package cn.youpu.campus

import org.json.JSONObject

private const val PROGRESS = "progress/"
private const val ALLOCATION = "focus-allocation/"

private fun JSONObject.canRecordProgress() = !isFolder && !inBin && !optBoolean("purged")

// 重复事项完成或跳过后仍使用同一任务 ID。下一期不能继承上期的累计数量。
private fun JSONObject.occurrence(): Long {
    val history = optJSONArray("history") ?: return 0
    return history.optJSONObject(history.length()-1)?.optLong("at") ?: 0
}

internal fun JournalStore.studyProgress(docs: List<JSONObject>): Map<String,StudyProgress> {
    val visible = docs.filter { it.canRecordProgress() }
    val rows = if (visible.size > 1) planningRecords(PROGRESS) else null
    return buildMap {
        for (doc in visible) {
            val key = PROGRESS + doc.itemId
            val row = (if (rows == null) planning(key) else rows[key]) ?: continue
            if (doc.occurrence() != row.optLong("occurrence")) continue
            put(doc.itemId,StudyProgress(row.optInt("done").takeIf { row.has("done") },
                row.optInt("total").takeIf { row.has("total") },row.optString("note")))
        }
    }
}

private fun JournalStore.clearRecord(name: String) {
    writableDatabase.delete("planning","name=?",arrayOf(name))
}

internal fun JournalStore.removeStudyProgress(id: String) {
    clearRecord(PROGRESS + id)
    for ((key,row) in planningRecords(ALLOCATION)) {
        if (row.remove(id) == null) continue
        if (row.length() == 0) clearRecord(key) else putPlanning(key,row)
    }
}

internal fun JournalStore.clearFocusAllocation(id: Long) {
    if (id == 0L) clearPlanning(ALLOCATION) else clearRecord(ALLOCATION + id)
}

internal fun JournalStore.focusMinutes(id: Long): Map<String,Int> {
    val row = planning(ALLOCATION + id) ?: return emptyMap()
    return row.keys().asSequence().associateWith { row.getInt(it) }
}

internal data class ProgressSnapshot(val tasks: Map<String,JSONObject>, val current: Map<String,StudyProgress>,
    val focus: FocusRecord?, val minutes: Map<String,Int>) {
    // 回收站中的待办仍占用原来的分钟数，修改其他分配时不要隐式释放。
    val reserved = minutes.filterKeys { it !in tasks }
}

internal fun JournalStore.progressSnapshot(task: String?, focus: FocusRecord?): ProgressSnapshot {
    val docs = taskDocs().filter { it.canRecordProgress() && (task == null || task == it.itemId) }
    return ProgressSnapshot(docs.associateBy { it.itemId },studyProgress(docs),focus,
        if (focus == null) emptyMap() else focusMinutes(focus.id))
}

// 只替换确认过的累计值。分配与待办进度一起提交，不写 taskDocs、计时或完成历史。
internal fun JournalStore.saveStudyProgress(before: ProgressSnapshot, values: Map<String,StudyProgress>,
    minutes: Map<String,Int>, allowed: () -> Boolean) = atomic {
    if (!allowed()) throw JournalConflict()
    val docs = taskDocs().filter { it.itemId in values }
    val current = studyProgress(docs)
    if (docs.size != values.size) throw JournalConflict()
    for (doc in docs) {
        val id = doc.itemId
        if (!taskSame(doc,before.tasks[id]) || current[id] != before.current[id]) throw JournalConflict()
        val value = values.getValue(id)
        if (value == (current[id] ?: StudyProgress())) continue
        if (value == StudyProgress()) clearRecord(PROGRESS + id)
        else putPlanning(PROGRESS + id,JSONObject().put("done",value.done).put("total",value.total)
            .put("note",value.note).put("occurrence",doc.occurrence()))
    }
    before.focus?.let { record ->
        require(record.id > 0 && values.keys.containsAll(minutes.keys - before.reserved.keys) &&
            before.reserved.all { (id,value) -> minutes[id] == value } && record.unassignedMs(minutes) != null)
        if (focusMinutes(record.id) != before.minutes) throw JournalConflict()
        if (minutes.isEmpty()) clearFocusAllocation(record.id)
        else putPlanning(ALLOCATION + record.id,JSONObject(minutes))
    }
    if (!allowed()) throw JournalConflict()
}
