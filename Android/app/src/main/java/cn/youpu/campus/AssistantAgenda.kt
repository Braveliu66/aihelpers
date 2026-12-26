package cn.youpu.campus

import java.time.LocalDate
import java.time.temporal.ChronoUnit

private val agendaPeriod = Regex("""第?(\d{1,2})(?:[-–到至](\d{1,2}))?节""")
private val dayLabel = Regex("""(?:\d{4}[年/-])?\d{1,2}[月/-]\d{1,2}[号日]?|大后天|明天|后天|今天|今日|昨天|(?:下|本|这)?(?:周|星期)[一二三四五六日天]""")
private val weekLabel = Regex("(下|本|这)?(?:周|星期)(末)?")

internal fun agendaDates(question: String, query: CampusQuery?, today: LocalDate): List<LocalDate> {
    // 用户明确指定的日期优先。先去掉节次，避免把“1-2节”看作一月二日。
    for (raw in listOf(question,query?.text.orEmpty())) {
        val text = raw.replace(" ","").replace(agendaPeriod,"")
        if (Regex("上周|上星期|下下周|下个月|下月|第\\d+周").containsMatchIn(text)) return emptyList()
        val days = dayLabel.findAll(text).map { it.value }.toList()
        if (days.isNotEmpty()) {
            return days.map {
                if (it == "昨天") today.minusDays(1) else queryDate(it,today) ?: return emptyList()
            }.distinct().sorted().takeIf { it.size <= 7 }.orEmpty()
        }
        val week = weekLabel.find(text) ?: continue
        val monday = today.minusDays(today.dayOfWeek.value-1L).plusWeeks(if (week.value.startsWith("下")) 1 else 0)
        return (if (week.value.endsWith("末")) 5..6 else 0..6).map { monday.plusDays(it.toLong()) }
    }
    return listOf(today)
}

private fun agendaSlots(text: String): IntRange {
    val period = agendaPeriod.find(text.replace(" ",""))
    if (period != null) {
        val first = period.groupValues[1].toInt()
        val last = period.groupValues[2].toIntOrNull() ?: first
        if (first !in 1..12 || last !in first..12) return IntRange.EMPTY
        return (first+1)/2..(last+1)/2
    }
    return when {
        "上午" in text -> 1..2
        "下午" in text -> 3..4
        "晚上" in text -> 5..6
        else -> 1..6
    }
}

private fun slotLabel(slot: Int) = "第${slot*2-1}–${slot*2}节"

internal fun scheduleAnswer(weeks: List<Week>, currentWeek: Int, today: LocalDate,
    dates: List<LocalDate>, query: CampusQuery?, question: String): CampusAnswer {
    if (dates.isEmpty() || dates.size > 7) return CampusAnswer("请指定有效日期或一周内的范围。")
    val current = weeks.singleOrNull { it.number == currentWeek }
    if (current == null || current.term.isBlank() || current.onDate(today) == null)
        return CampusAnswer("当前教学周日期未核实，请先在课表核对。")
    val year = current.term.take(4).toIntOrNull()
    if (year != null && year != today.year &&
        !(year == today.year-1 && "秋" in current.term && today.monthValue <= 2))
        return CampusAnswer("当前学期年份未核实，请核对课表。")

    val request = "$question ${query?.text.orEmpty()}"
    val slots = agendaSlots(request)
    if (slots.isEmpty()) return CampusAnswer("请指定第 1–12 节内的时段。")
    val free = Regex("有空|空闲|没课|无课|空档|安排学习|安排复习").containsMatchIn(request)
    val course = query?.course.orEmpty()
    val rows = mutableListOf<CampusItem>()
    val notes = linkedSetOf<String>()
    val monday = today.minusDays(today.dayOfWeek.value-1L)
    for (date in dates.distinct().sorted()) {
        // 校方周表只有月日。先从已验证的当前周算出周次，再校验该学期的星期和月日。
        val number = currentWeek + ChronoUnit.WEEKS.between(monday,date.minusDays(date.dayOfWeek.value-1L))
        val week = weeks.singleOrNull { it.term == current.term && it.number.toLong() == number }
        val lessons = week?.onDate(date)
        if (week == null || lessons == null) {
            notes.add("$date 课表未核实")
            continue
        }
        val selected = lessons.filter { it.slot in slots }.distinctBy { Triple(it.slot,it.name,it.room) }
        val occupied = selected.groupingBy { it.slot }.eachCount()
        val matches = selected.filter { matchesCourse(it.name,course) }
        notes.add("${week.term} 第${number}周 · 教务核实 ${week.checked.ifBlank { "时间未知" }}")
        if (matches.isEmpty()) notes.add(if (course.isBlank()) "$date 所查时段无课" else "$date 所查时段无匹配课程")
        if (free) {
            val open = slots.filterNot { it in occupied }.joinToString("、",transform=::slotLabel)
            notes.add("$date 课表空闲节次 ${open.ifEmpty { "无" }}")
        }
        for (lesson in matches) {
            val conflict = if (occupied.getValue(lesson.slot) > 1) " · 同节次冲突" else ""
            rows.add(CampusItem(lesson.name,"$date ${slotLabel(lesson.slot)} ${lesson.room}$conflict",
                watchId = "${week.term}:$number:${lesson.name}"))
        }
    }
    return CampusAnswer(notes.joinToString(" · "),rows)
}
