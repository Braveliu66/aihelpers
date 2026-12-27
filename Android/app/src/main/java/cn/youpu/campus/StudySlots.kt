package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDateTime

internal fun JSONObject.studyPeriods(extras: Map<String,List<StudyWindow>>) =
    listOfNotNull(studyPeriod()) + extras[getString("id")].orEmpty()

internal fun List<StudyWindow>.encodeSlots() = JSONArray(map {
    JSONObject().put("start",it.start.toString()).put("end",it.end.toString())
})

internal fun JSONArray?.decodeSlots() = if (this == null) emptyList() else List(length()) { index ->
    val slot = getJSONObject(index)
    StudyWindow(LocalDateTime.parse(slot.getString("start")),LocalDateTime.parse(slot.getString("end")))
}

// 只绑定排程相关字段。同步备注或标签不会清空本机分段，改动主时段或前置约束则须重新核对。
internal fun JSONObject.studyAnchor() = listOf("date","start","end","time","minutes","available","deadline",
    "parents","repeat").map { optString(it) }

internal fun JSONObject.studyRecord(slots: List<StudyWindow>) = JSONObject()
    .put("anchor",JSONArray(studyAnchor())).put("slots",slots.encodeSlots())

internal fun JSONObject.readStudySlots(record: JSONObject): List<StudyWindow> {
    if (!taskActive(this) || optBoolean("paused") || optString("repeat").isNotBlank() ||
        !taskSame(record.optJSONArray("anchor"),JSONArray(studyAnchor()))) return emptyList()
    return record.getJSONArray("slots").decodeSlots()
}

private const val SLOT_PREFIX = "study-slots:"

internal fun JournalStore.studyExtras(docs: List<JSONObject>): Map<String,List<StudyWindow>> {
    val records = planningRecords(SLOT_PREFIX)
    if (records.isEmpty()) return emptyMap()
    return buildMap {
        for (doc in docs) {
            val id = doc.getString("id")
            val record = records[SLOT_PREFIX + id] ?: continue
            val slots = doc.readStudySlots(record)
            if (slots.isNotEmpty()) put(id,slots)
        }
    }
}

internal fun JournalStore.clearStudySlots(id: String) {
    writableDatabase.delete("planning","name=?",arrayOf(SLOT_PREFIX + id))
}

internal fun JournalStore.saveStudySlots(doc: JSONObject, slots: List<StudyWindow>) {
    val id = doc.getString("id")
    if (slots.isEmpty()) clearStudySlots(id)
    else putPlanning(SLOT_PREFIX + id,doc.studyRecord(slots))
}

// 日历按时段展开，点击详情始终回到同一条待办，投影不参与待办统计或同步。
internal data class StudyCalendarEntry(val doc: JSONObject, val slots: List<StudyWindow>, val index: Int) {
    val slot = slots.getOrNull(index)
    val day = slot?.start?.toLocalDate()?.toString() ?: doc.optString("start").ifBlank { doc.optString("date") }.take(10)
    val time = slot?.start?.toLocalTime()?.toString() ?:
        doc.optString("start").substringAfter('T',"").ifBlank { doc.optString("time") }

    fun move(delta: Duration): PlanItem {
        fun StudyWindow.shift() = StudyWindow(start.plus(delta),end.plus(delta))
        val first = requireNotNull(doc.studyPeriod())
        val primary = if (index < 0) first.shift() else first
        val extras = slots.mapIndexed { i,extra -> if (i == index) extra.shift() else extra }
        return PlanItem(doc.getString("title"),primary.start.toLocalDate(),doc.planTask(),
            start=primary.start.toLocalTime(),end=primary.end.toLocalTime(),source=doc.toString(),extraSlots=extras)
    }
}

internal fun studyCalendar(rows: List<JSONObject>, extras: Map<String,List<StudyWindow>>) = rows.flatMap { doc ->
    val slots = extras[doc.getString("id")].orEmpty()
    (-1 until slots.size).map { StudyCalendarEntry(doc,slots,it) }
}
