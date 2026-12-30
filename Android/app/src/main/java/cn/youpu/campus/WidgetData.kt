package cn.youpu.campus

import android.app.Application
import android.content.Context
import org.json.JSONObject
import java.time.*

internal data class WidgetLesson(
    val day: LocalDate, val slot: Int, val title: String, val room: String,
    val start: LocalDateTime?, val end: LocalDateTime?, val ended: Boolean
) {
    val time get() = if (start != null && end != null) "${start.toLocalTime()} – ${end.toLocalTime()}"
        else "第 ${slot * 2 - 1}–${slot * 2} 节"
    fun countdownMillis(now: Long) = start?.let { (it.atZone(beijing).toInstant().toEpochMilli() - now).coerceAtLeast(0L) } ?: 0L
}

internal fun widgetLessons(rows: List<JSONObject>, times: Map<Int, Pair<LocalTime, LocalTime>?>, now: LocalDateTime) =
    rows.mapNotNull { row ->
        val day = LocalDate.parse(row.getString("date"))
        if (day < now.toLocalDate()) return@mapNotNull null
        val slot = row.getInt("slot")
        val hours = times[slot]
        val start = hours?.first?.let(day::atTime)
        val end = hours?.second?.let(day::atTime)
        WidgetLesson(day,slot,row.getString("name"),row.optString("room"),start,end,end != null && end <= now)
    }.sortedWith(compareBy({ it.day }, { it.slot }))

internal fun widgetExams(rows: List<ExamReminder>, now: Long): List<ExamReminder>? {
    val upcoming = rows.filter { !it.cancelled && it.at != null && (it.end ?: it.at) > now }.sortedBy { it.at }
    return upcoming.takeUnless { it.isEmpty() && rows.any { exam -> !exam.cancelled && exam.at == null } }
}

// 旧桌面快照只能操作当时显示的那个版本，重复点按不会完成下一期任务。
internal fun widgetTaskTag(doc: JSONObject) = readOwner("widget-task",doc.toString())

internal fun widgetTaskChange(tasks: List<JSONObject>, tag: String, undo: Boolean, now: LocalDateTime, id: String): JSONObject? {
    val task = tasks.singleOrNull { it.getString("id") == id && widgetTaskTag(it) == tag } ?: return null
    if (task.optLong("removed") != 0L || task.optBoolean("abandoned")) return null
    if (undo) {
        if (!task.optBoolean("done") && task.rows("history").isEmpty()) return null
        return taskUndo(task)
    }
    if (!taskActive(task) || taskWait(task,tasks,now).isNotBlank()) return null
    return taskFinish(task,now=now)
}

internal data class WidgetSnapshot(
    val owner: String, val now: LocalDateTime, val week: Int?, val lessons: List<WidgetLesson>?,
    val exams: List<ExamReminder>?, val tasks: List<JSONObject>, val completed: Int, val undo: JSONObject?,
    val courseNames: Boolean, val places: Boolean, val titles: Boolean, val nextRefresh: Long
) {
    val day get() = now.toLocalDate()
    val dayLabel get() = "${day.monthValue}月${day.dayOfMonth}日 · 周${"一二三四五六日"[day.dayOfWeek.value-1]}"
    val today get() = lessons?.filter { it.day == day }
    val next get() = lessons?.firstOrNull { !it.ended }
    val exam get() = exams?.firstOrNull()
    val examTime get() = exam?.at?.let { Instant.ofEpochMilli(it).atZone(beijing).toLocalDateTime() }
    fun name(lesson: WidgetLesson) = if (courseNames) lesson.title else "课程"
    fun room(place: String) = if (places && place.isNotBlank()) " · $place" else ""
    fun taskName(task: JSONObject) = if (titles) task.getString("title") else "待办事项"
    fun taskTime(task: JSONObject): String {
        val raw = task.optString("deadline")
        if (raw.isBlank()) return ""
        return if (raw.startsWith(LocalDate.now().toString()) && raw.length >= 16) raw.substring(11,16)
            else raw.take(10).drop(5)
    }
}

internal fun Context.widgetPrefs(owner: String) = getSharedPreferences("campus-widgets-$owner",Context.MODE_PRIVATE)

internal suspend fun Application.widgetSnapshot(account: Account, needTasks: Boolean, needSchool: Boolean): WidgetSnapshot {
    val owner = account.owner
    val prefs = widgetPrefs(owner)
    val now = LocalDateTime.now(beijing)
    val day = now.toLocalDate()
    val wall = System.currentTimeMillis()
    val deviceDay = LocalDate.now()
    val hours = (1..6).associateWith { classTimes(this,owner,it) }
    var week: Int? = null
    var lessons: List<WidgetLesson>? = null
    var exams: List<ExamReminder>? = null
    if (needSchool && account.schoolLogin) {
        val timetable = EncryptedFile(this,"weeks-$owner").load()?.takeIf { it.optString("owner") == owner }
        val rows = timetable?.optJSONArray("weeks")
        if (rows != null && rows.length() > 0) {
            val weeks = parseWeeks(rows.toString(),rows.getJSONObject(0).getString("scope"))
            week = weeks.singleOrNull { it.onDate(day) != null }?.number
            lessons = courseDates(weeks,day)?.let { widgetLessons(it,hours,now) }
        }
        val stored = savedAcademic(EncryptedFile(this,"academic-$owner").load(),owner,owner,"exams")
        exams = stored?.items()?.let { widgetExams(it.map(::examReminder),wall) }
    }
    var refresh = minOf(day.plusDays(1).atStartOfDay(beijing).toInstant().toEpochMilli(),
        deviceDay.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        account.expiresAt * 1000)
    fun boundary(at: Long?) {
        if (at != null && at > wall && at < refresh) refresh = at
    }
    lessons.orEmpty().filter { it.day == day }.forEach { lesson ->
        boundary(lesson.start?.atZone(beijing)?.toInstant()?.toEpochMilli())
        boundary(lesson.end?.atZone(beijing)?.toInstant()?.toEpochMilli())
    }
    exams?.forEach { boundary(it.at); boundary(it.end) }
    var completed = 0
    var undo: JSONObject? = null
    val tasks = if (!needTasks) emptyList() else JournalStore(this,owner).use { db ->
        val all = db.taskDocs()
        completed = db.count(deviceDay)
        val undoId = prefs.getString("undoId",null).takeIf { prefs.getString("undoDate",null) == deviceDay.toString() }
        if (undoId != null) undo = all.find {
            it.getString("id") == undoId && widgetTaskTag(it) == prefs.getString("undo",null)
        }
        all.filter(::taskActive).forEach { doc -> boundary(doc.optString("available").takeIf { 'T' in it }?.taskEpoch()) }
        nextTaskDocs(all)
    }
    return WidgetSnapshot(owner,now,week,lessons,exams,tasks,completed,undo,
        prefs.getBoolean("courseNames",true),prefs.getBoolean("places",true),prefs.getBoolean("titles",true),refresh)
}
