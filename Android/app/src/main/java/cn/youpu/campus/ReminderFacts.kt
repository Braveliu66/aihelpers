package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter

// MM/dd 无年份。以包含今天的校方周表为锚点，逐周逐日复核，不按开学日期倒推。
internal fun courseDates(weeks: List<Week>, today: LocalDate): List<JSONObject>? {
    val format = DateTimeFormatter.ofPattern("MM/dd")
    val current = weeks.singleOrNull { it.onDate(today) != null } ?: return null
    val monday = today.minusDays(today.dayOfWeek.value - 1L)
    val result = mutableListOf<JSONObject>()
    for (week in weeks) {
        val start = monday.plusWeeks((week.number - current.number).toLong())
        if (week.dates != List(7) { start.plusDays(it.toLong()).format(format) }) return null
        for (lesson in week.lessons) {
            result += JSONObject().put("date",start.plusDays(lesson.day - 1L).toString())
                .put("slot",lesson.slot).put("name",lesson.name).put("room",lesson.room)
        }
    }
    return result
}

internal data class ExamReminder(val key: String,val title: String,val at: Long?,val end: Long?,
                                 val room: String,val seat: String,val cancelled: Boolean) {
    fun data() = JSONObject().put("key",key).put("title",title).put("at",at).put("end",end)
        .put("room",room).put("seat",seat).put("cancelled",cancelled)
    fun label() = if (cancelled) "$title 已取消" else listOfNotNull(title,
        at?.let { Instant.ofEpochMilli(it).atZone(beijing).format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) }
            ?: "时间待定", room.ifBlank { null },seat.takeIf { it.isNotBlank() }?.let { "座位 $it" }).joinToString(" · ")
}

internal fun examReminder(row: JSONObject): ExamReminder {
    val data = row.getJSONObject("data")
    val exam = ExamEntry(data)
    val cancelled = data.optBoolean("cancelled") || exam.raw?.contains("取消") == true
    val confirmed = !cancelled && exam.group(LocalDateTime.MIN) == "待考试"
    return ExamReminder(readOwner("exam",row.getString("scope")+":"+row.getString("key")),data.getString("课程名称"),
        if (confirmed) exam.start?.atZone(beijing)?.toInstant()?.toEpochMilli() else null,
        if (confirmed) exam.end?.atZone(beijing)?.toInstant()?.toEpochMilli() else null,
        data.valueOfField("考试地点").orEmpty(),data.valueOfField("座位号").orEmpty(),cancelled)
}

internal fun firstExams(rows: List<JSONObject>, scores: List<JSONObject>, now: Long): String? {
    val sorted = rows.filter { it.optLong("at") > now }.sortedBy { it.getLong("at") }
    val nearest = sorted.firstOrNull() ?: return null
    val exams = sorted.mapNotNull { exam ->
        val grade = scores.singleOrNull { it.optString("course") == exam.optString("course") } ?: return@mapNotNull null
        if (!grade.optBoolean("exam")) return@mapNotNull null
        exam to grade.optString("credits").toDoubleOrNull()
    }
    val show = listOfNotNull(nearest,exams.firstOrNull()?.first,
        exams.filter { it.second != null }.maxByOrNull { it.second!! }?.first).distinctBy { it.getString("key") }
    val extra = sorted.size - show.size
    return show.joinToString("\n") {
        it.getString("title") + " · " + Instant.ofEpochMilli(it.getLong("at")).atZone(beijing)
            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    } + if (extra > 0) "\n另有 $extra 场，查看完整安排" else ""
}

private fun courseKey(scope: String, course: JSONObject): String? {
    val code = course.valueOfField("课程代码") ?: return null
    val name = course.valueOfField("课程名称") ?: return null
    return readOwner("subject","$scope:$code:$name")
}

internal fun gradeUpdates(section: String, rows: List<JSONObject>, data: JSONObject): AppMessage? {
    val old = data.optJSONObject(section)
    val saved = JSONObject()
    val metadata = JSONArray()
    for (row in rows) {
        val record = row.getJSONObject("data")
        val scope = row.getString("scope")
        if (section == "scores") {
            val course = record.getJSONObject("course")
            val key = courseKey(scope,course)
            if (key != null && course.valueOfField("是否考试课") != null) {
                metadata.put(JSONObject().put("course",key).put("exam",course.optString("是否考试课") == "是")
                    .put("credits",course.valueOfField("学分")))
            }
            if (listOf("成绩","最终成绩","总成绩").all { course.valueOfField(it) == null }) continue
        } else if (scope == "courses") continue
        saved.put(readOwner(section,scope + ":" + row.getString("key")),row.getInt("revision"))
    }
    if (rows.isEmpty() && old != null) return null
    if (section == "scores") data.put("metadata",metadata)
    data.put(section,saved)
    if (old == null) return null
    val changed = saved.keys().asSequence().filter { old.optInt(it) != saved.getInt(it) }.toList()
    if (changed.isEmpty()) return null
    val added = changed.count { !old.has(it) }
    val label = if (section == "scores") "成绩更新" else "学分绩与排名更新"
    return AppMessage("grade:"+readOwner(section,saved.toString()),"grade",label,
        "新增 $added 条，更新 ${changed.size - added} 条。请在教务页查看。","查成绩")
}

internal fun examUpdates(rows: List<JSONObject>, data: JSONObject, now: Long, complete: Boolean): List<AppMessage> {
    val old = data.rows("exams").associateBy { it.getString("key") }
    val saved = mutableListOf<JSONObject>()
    val messages = mutableListOf<AppMessage>()
    val scopes = rows.map { it.getString("scope") }.toSet()
    for (row in rows) {
        val item = examReminder(row)
        val scope = row.getString("scope")
        val before = old[item.key]
        val snapshot = item.data().put("scope",scope).put("course",courseKey(scope,row.getJSONObject("data")))
        saved += snapshot
        if (old.isEmpty() || (item.end ?: Long.MAX_VALUE) <= now) continue
        val title = when {
            before != null && listOf("at","end","title","room","seat","cancelled")
                .all { before.opt(it) == snapshot.opt(it) } -> continue
            item.cancelled -> "考试取消"
            before == null || before.isNull("at") && item.at != null -> "考试安排公布"
            before.optLong("at") != snapshot.optLong("at") || before.optLong("end") != snapshot.optLong("end") -> "考试时间变更"
            else -> "考试安排变更"
        }
        messages += AppMessage("exam:${item.key}:${row.getInt("revision")}","exam",title,item.label() + (if (title=="考试时间变更") "。请核对复习计划与待办时间。" else ""),"考试安排",important=true)
    }
    val keys = saved.map { it.getString("key") }.toSet()
    for ((key,row) in old) {
        if (key in keys) continue
        if (!complete || row.getString("scope") !in scopes) saved += row
        else if (row.optLong("at") > now) messages += AppMessage("exam-gone:$key:${row.getLong("at")}","exam",
            "考试已从安排中移除",row.getString("title")+" · 请核对最新安排","考试安排",important=true)
    }
    if (old.isEmpty() && saved.isNotEmpty()) {
        val body = firstExams(saved,data.rows("metadata"),now)
        if (body != null) {
            data.put("summary",body)
            messages += AppMessage("exam-initial","exam","近期考试安排",body,"考试安排",important=true)
        } else if (saved.any { it.isNull("at") && !it.optBoolean("cancelled") }) {
            messages += AppMessage("exam-pending","exam","考试时间待定","请留意考试安排更新","考试安排")
        }
    }
    data.put("exams",JSONArray(saved))
    return messages
}
