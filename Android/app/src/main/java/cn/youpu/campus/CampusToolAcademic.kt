package cn.youpu.campus

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

private val dayTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val clockTime = DateTimeFormatter.ofPattern("HH:mm")
private val calendarDay = Regex("""(?:(\d{4})[年/\-])?(\d{1,2})[月/\-](\d{1,2})[日号]?""")
private val weekday = Regex("(下|本|这)?(?:周|星期)([一二三四五六日天])")
private fun JSONObject.checked(field: String) = runCatching { Instant.parse(getString(field)).atZone(beijing) }.getOrNull()
private fun JSONObject.watchKey(): String {
    val scope = valueOfField("scope") ?: return ""
    val key = valueOfField("key") ?: return ""
    return "$scope:$key"
}

internal fun hiddenMarks() =
    CampusAnswer("已按教务页设置隐藏成绩与排名。如需查看，请先在成绩页取消隐藏。",attachable = false)

internal fun academicAnswer(source: CampusSource, data: JSONObject, text: String, now: LocalDateTime,
    hidden: Boolean, weeks: List<Week> = emptyList(), currentWeek: Int = 0): CampusAnswer {
    if (hidden && (source == CampusSource.GRADES || source == CampusSource.GPA))
        return hiddenMarks()
    if (source == CampusSource.ROOMS) return roomAnswer(data.optJSONObject("batch"),text,now.toLocalDate(),weeks,currentWeek)
    val rows = data.rows("items")
    val verified = rows.mapNotNull { it.checked("checkedAt") }.maxOrNull()
    val result = when (source) {
        CampusSource.EXAMS -> examAnswer(rows,text,now)
        CampusSource.GRADES -> scoreAnswer(rows,text)
        CampusSource.GPA -> gpaAnswer(rows,text)
        else -> return CampusAnswer("暂不支持该教务查询。")
    }
    val time = verified?.let { "最近核实 ${dayTime.format(it)}" } ?: "核实时间未知"
    return result.copy(heading = "${result.heading} · 教务 $time")
}

private fun queryDate(text: String, today: LocalDate): LocalDate? {
    if ("大后天" in text) return today.plusDays(3)
    calendarDay.find(text)?.let { match ->
        val (year,month,day) = match.destructured
        return runCatching { LocalDate.of(year.toIntOrNull() ?: today.year,month.toInt(),day.toInt()) }.getOrNull()
    }
    if ("明天" in text) return today.plusDays(1)
    if ("后天" in text) return today.plusDays(2)
    if ("今天" in text || "今日" in text) return today
    val match = weekday.find(text) ?: return null
    val monday = today.with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    val offset = if (match.groupValues[1] == "下") 7 else 0
    return monday.plusDays((offset + "一二三四五六日天".indexOf(match.groupValues[2]).coerceAtMost(6)).toLong())
}

private fun examAnswer(rows: List<JSONObject>, text: String, now: LocalDateTime): CampusAnswer {
    val day = queryDate(text,now.toLocalDate())
    val next = "下一场" in text || "下次" in text
    val names = rows.mapNotNull { it.optJSONObject("data")?.valueOfField("课程名称") }.filter { it in text }
    val all = rows.mapNotNull { row ->
        val data = row.optJSONObject("data") ?: return@mapNotNull null
        if (names.isNotEmpty() && data.optString("课程名称") !in names) return@mapNotNull null
        ExamEntry(data) to row.watchKey()
    }
    val pending = all.filter { it.first.group(now) == "时间待定" }
    val upcoming = all.filter { (exam,_) ->
        exam.group(now) == "待考试" && (day == null || exam.start?.toLocalDate() == day) &&
            (!next || exam.start?.isAfter(now) == true)
    }.sortedBy { it.first.start }
    val selected = when {
        next -> upcoming.take(1)
        day != null -> upcoming
        else -> upcoming + pending
    }
    val heading = when {
        selected.isEmpty() -> "未查到符合条件的已确定考试"
        next -> "下一场已确定的考试"
        else -> "${day?.toString().orEmpty()} 考试安排".trim()
    } + if (pending.isEmpty()) "" else " · ${pending.size} 场时间待定"
    return CampusAnswer(heading, selected.map { (exam,id) ->
        val whenText = if (exam.group(now) == "时间待定") "时间待定" else
            "${dayTime.format(exam.start)}–${clockTime.format(exam.end)} · ${exam.countdown(now)}"
        val place = exam.data.valueOfField("考试地点") ?: "考场待定"
        val seat = exam.data.valueOfField("座位号") ?: "待定"
        CampusItem(exam.data.valueOfField("课程名称") ?: "考试","$whenText\n$place · 座位 $seat",watchId = id)
    })
}

private fun scoreAnswer(rows: List<JSONObject>, text: String): CampusAnswer {
    val entries = rows.mapNotNull { row ->
        val data = row.optJSONObject("data") ?: return@mapNotNull null
        val course = data.optJSONObject("course") ?: return@mapNotNull null
        ScoreEntry(row.optString("scope"),data.optString("kind").removeSuffix("成绩查询"),course) to row.watchKey()
    }.sortedByDescending { termOrder(it.first.term) }
    val exact = entries.filter { it.first.name.isNotBlank() && it.first.name in text }
    val selected = exact.ifEmpty { entries }
    val label = when {
        selected.isEmpty() -> "暂无已核实的成绩"
        selected.size > 20 -> "按学期展示前 20 条，完整记录请查看成绩页"
        else -> "个人成绩 · ${selected.size} 条"
    }
    return CampusAnswer(label, selected.take(20).map { (entry,id) ->
        val mark = entry.course.valueOfField("最终成绩") ?: entry.course.valueOfField("成绩") ?:
            entry.course.valueOfField("总成绩") ?: "待公布"
        CampusItem(entry.name, listOf(entry.term,entry.kind,mark).filter(String::isNotBlank).joinToString(" · "),watchId = id)
    })
}

private fun gpaAnswer(rows: List<JSONObject>, text: String): CampusAnswer {
    val group = when {
        "学年" in text -> "year"
        "学期" in text -> "semester"
        else -> "cumulative"
    }
    val selected = rows.filter { it.optString("scope") == group }
        .sortedByDescending { termOrder(it.optJSONObject("data")?.optString("from").orEmpty()) }
    val items = selected.mapNotNull { row ->
        val data = row.optJSONObject("data") ?: return@mapNotNull null
        val title = listOfNotNull(data.valueOfField("from"),data.valueOfField("to")).distinct().joinToString(" – ")
        val mark = data.valueOfField("average_text") ?: data.valueOfField("average") ?: "未提供"
        CampusItem(title.ifBlank { "累计学分绩" },"学分绩 $mark · 专业排名 ${schoolRank(data) ?: "未提供"}",watchId = row.watchKey())
    }
    return CampusAnswer(if (items.isEmpty()) "暂无该范围的学分绩记录" else "学分绩与排名",items)
}

private val periodQuery = Regex("""第?(\d{1,2})(?:[-–、,，到至](\d{1,2}))?节""")
private fun roomAnswer(batch: JSONObject?, text: String, today: LocalDate, weeks: List<Week>, currentWeek: Int): CampusAnswer {
    if (batch == null) return CampusAnswer("尚未获取空教室快照，请在空闲教室页核对。")
    val verified = batch.checked("checked_at") ?: return CampusAnswer("快照核实时间未知，请在空闲教室页核对。")
    if (verified.toLocalDate() != today)
        return CampusAnswer("暂无今日核实的空教室快照。上次更新 ${dayTime.format(verified)}，请在空闲教室页核对。")
    val week = weeks.firstOrNull { it.number == currentWeek }
    if (week == null || week.term != batch.optString("term") || week.onDate(today) == null)
        return CampusAnswer("无法核实空教室快照与当前课表是否同一学期，请在空闲教室页核对。")
    val dayText = text.replace(periodQuery,"")
    val requested = queryDate(dayText,today)
    if (requested == null && (calendarDay.containsMatchIn(dayText) ||
            listOf("下周","下星期","本周","这周","周末","昨天","大后天","下个月").any { it in dayText }))
        return CampusAnswer("请指定可核实的日期，例如「明天第 1–2 节有哪些空教室」。")
    val day = requested ?: today
    val target = weeks.singleOrNull { it.term == week.term && it.onDate(day) != null }
    if (target == null || target.number !in batch.optInt("first_week")..batch.optInt("last_week"))
        return CampusAnswer("没有 $day 的空教室快照。")
    val match = periodQuery.find(text.replace(" ",""))
    val selection = when {
        match != null -> {
            val first = match.groupValues[1].toInt()
            val last = match.groupValues[2].toIntOrNull() ?: first
            if (first !in 1..12 || last !in first..12) return CampusAnswer("请指定第 1–12 节内的时段。")
            (first+1)/2..(last+1)/2
        }
        "上午" in text -> 1..2
        "下午" in text -> 3..4
        "晚上" in text -> 5..6
        else -> IntRange.EMPTY
    }
    val index = day.dayOfWeek.value - 1
    val block = Regex("[a-zA-Z]楼").find(text)?.value?.uppercase()
    val rooms = roomEntries(roomsForWeek(batch,target.number)).filter {
        !it.ambiguous && (block == null || it.block == block) && it.available(index,selection)
    }
    val label = when {
        rooms.isEmpty() -> "快照内没有符合条件的已核实空教室"
        rooms.size > 10 -> "按快照节选 10 间空教室"
        else -> "空教室快照 · ${rooms.size} 间"
    }
    return CampusAnswer("$day $label · 教务 ${dayTime.format(verified)}",rooms.take(10).map { room ->
        CampusItem(room.name, "$day · " + room.days[index].joinToString("、") { "${it*2-1}–${it*2}节" },
            watchId = room.name)
    })
}
