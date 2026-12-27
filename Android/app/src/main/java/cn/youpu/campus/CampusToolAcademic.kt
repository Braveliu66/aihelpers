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
    hidden: Boolean, weeks: List<Week> = emptyList(), currentWeek: Int = 0, query: CampusQuery? = null): CampusAnswer {
    if (hidden && (source == CampusSource.GRADES || source == CampusSource.GPA))
        return hiddenMarks()
    val request = if (query?.text.isNullOrBlank()) text else "$text ${query.text}"
    if (source == CampusSource.ROOMS) return roomAnswer(data.optJSONObject("batch"),request,now.toLocalDate(),weeks,currentWeek)
    val rows = data.rows("items")
    if (source == CampusSource.GPA && query?.scope == "courses") return countedCourses(rows,text,query)
    if (source == CampusSource.GPA && data.has("savedCumulative") &&
        (query?.scope == "history" || ("累计" in text && wantsGpaTrend(text))))
        return gpaOverview(data.rows("savedCumulative"),"累计历史",query,emptyList())
    if (rows.isEmpty()) return CampusAnswer("暂无已同步的${source.label}记录，请在教务页核对同步情况。")
    val term = if (source == CampusSource.GRADES)
        requestedTerm(text,query?.term.orEmpty(),weeks.firstOrNull { it.number == currentWeek }?.term)
            ?: return CampusAnswer("无法核实所指学期，请指定年份和季节，例如 2025 秋季。")
        else ""
    val result = when (source) {
        CampusSource.EXAMS -> examAnswer(rows,request,now,query?.course.orEmpty().ifBlank { examCourse(text) })
        CampusSource.GRADES -> query?.let { gradeAnalysis(data,text,it.copy(term=term)) }
            ?: scoreAnswer(rows,text,term,query)
        CampusSource.GPA -> return gpaAnswer(rows,text,query,weeks.firstOrNull { it.number == currentWeek }?.term)
        else -> return CampusAnswer("暂不支持该教务查询。")
    }
    val keys = result.rows.map { it.watchId }.filter(String::isNotBlank).toSet()
    val verified = rows.filter { it.watchKey() in keys || (source == CampusSource.GRADES && keys.isEmpty()) }
        .mapNotNull { it.checked("checkedAt") }.minOrNull()
    val time = verified?.let { "最近核实 ${dayTime.format(it)}" } ?: "核实时间未知"
    return result.copy(heading = "${result.heading} · 教务 $time")
}

internal fun queryDate(text: String, today: LocalDate): LocalDate? {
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

private fun examCourse(text: String): String {
    val name = Regex("^([一-龥A-Za-z0-9（）()]+?)(?:什么时候|几点|哪天|在哪里?)考").find(text)?.groupValues?.get(1) ?: return ""
    val course = name.replaceFirst(Regex("^(?:请)?(?:帮我)?(?:查一下|查查|查询|查)?(?:我的?)?"),"").removeSuffix("考试").removeSuffix("的")
    return if (course in listOf("下一场","下次","最近","今天","明天","后天")) "" else course
}

private fun examAnswer(rows: List<JSONObject>, text: String, now: LocalDateTime, course: String): CampusAnswer {
    val day = queryDate(text,now.toLocalDate())
    val next = "下一场" in text || "下次" in text
    val names = rows.mapNotNull { it.optJSONObject("data")?.valueOfField("课程名称") }.filter { it in text }
    val all = rows.mapNotNull { row ->
        val data = row.optJSONObject("data") ?: return@mapNotNull null
        if (course.isNotBlank() && !matchesCourse(data.optString("课程名称"),course)) return@mapNotNull null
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

private val semester = Regex("""(\d{4})\s*年?\s*([春夏秋])季?(?:学期)?""")
private val relativeTerm = Regex("(?:上|本|这)个?学期")

private fun requestedTerm(text: String, argument: String, current: String?): String? {
    val raw = listOf(text,argument).firstOrNull { semester.containsMatchIn(it) || relativeTerm.containsMatchIn(it) }
        ?: return if (argument.isBlank()) "" else null
    val match = semester.find(raw)
    if (match != null) return match.groupValues[1] + match.groupValues[2]
    // 客户端只知道校方当前学期，不能把最近一次有成绩的学期当成上一学期。
    if (relativeTerm.find(raw)?.value?.startsWith("上") == true) return null
    return current?.takeIf { it.isNotBlank() }
}

private val coursePunctuation = Regex("[()（）\\s]")
private fun courseKey(s: String) = s.lowercase().replace(coursePunctuation,"")
    .replace("高数","高等数学").replace("大英","大学英语").replace("线代","线性代数").replace("大物","大学物理")

internal fun matchesCourse(name: String, course: String) =
    course.isBlank() || courseKey(course).let { it.isNotEmpty() && it in courseKey(name) }

private val scoreKind = Regex("期中|期末|重修|补考")
private val allScores = Regex("所有|全部|完整|各科|每门|成绩单")
internal fun requestsAllScores(text: String) = allScores.containsMatchIn(text)
private val scoreWords = Regex("请问?|帮我|给我|(?:查看|查询|查查|查)(?:一下)?|列出|显示|看看|看一下|告诉我|我的?|那|的|这门|课程|科目|成绩|分数|考了|是多少分?|多少分?|几分|出来了|出了|公布了|怎么样|如何|呢|呀|啊|吗|[？?，。！!]")

internal fun requestedScoreCourse(text: String) = text.replace(semester,"").replace(relativeTerm,"")
    .replace(scoreKind,"").replace(allScores,"").replace(scoreWords,"").trim()

private fun ScoreEntry.category() = listOfNotNull(kind,course.valueOfField("补考重修标记"),
    course.valueOfField("学生成绩类别")).filter(String::isNotBlank).distinct().joinToString(" · ")

private fun scoreAnswer(rows: List<JSONObject>, text: String, term: String, query: CampusQuery?): CampusAnswer {
    if ("最近" in text || "最新" in text)
        return CampusAnswer("请追问具体课程或学期。核实时间无法说明成绩的公布顺序。")
    val entries = rows.mapNotNull { row ->
        val data = row.optJSONObject("data") ?: return@mapNotNull null
        val course = data.optJSONObject("course") ?: return@mapNotNull null
        ScoreEntry(row.optString("scope"),data.optString("kind").removeSuffix("成绩查询"),course) to row.watchKey()
    }.sortedByDescending { termOrder(it.first.term) }
    val manual = query == null && text.isBlank()
    val all = manual || (requestsAllScores(text) && query?.all != false)
    val kinds = scoreKind.findAll(text).map { it.value }.toList().ifEmpty {
        listOfNotNull(query?.kind?.takeIf { it.isNotBlank() })
    }
    val original = requestedScoreCourse(text)
    val course = when {
        original.isNotBlank() && entries.any { matchesCourse(it.first.name,original) } -> original
        !query?.course.isNullOrBlank() && (original.isBlank() || courseKey(query.course) in courseKey(text)) -> query.course
        else -> original
    }
    if (!all && course.isBlank()) return CampusAnswer("请追问具体课程名称。要看全表可说「查看全部成绩」，查排名可说「我的学分绩排名」。")
    val selected = entries.filter { (entry,_) ->
        matchesCourse(entry.name,course) && entry.term.startsWith(term) && kinds.all { it in entry.category() }
    }
    if (selected.isEmpty()) return CampusAnswer("已同步成绩中没有匹配的课程、学期或考试类别，请核对查询条件。")
    if (!all && selected.size > 1) return CampusAnswer("请追问具体课程、学期或考试类别，尚未提供分数。",
        selected.map { (entry,_) -> CampusItem(entry.name,"${entry.term} · ${entry.category()}") }.distinct(),
        attachable = false)
    val label = if (manual && selected.size > 20) "按学期展示前 20 条，完整记录请查看成绩页"
        else "个人成绩 · ${selected.size} 条"
    return CampusAnswer(label, (if (manual) selected.take(20) else selected).map { (entry,id) ->
        val mark = entry.course.valueOfField("最终成绩") ?: entry.course.valueOfField("成绩") ?:
            entry.course.valueOfField("总成绩") ?: "未提供分数"
        CampusItem(entry.name, listOf(entry.term,entry.category(),mark).filter(String::isNotBlank).joinToString(" · "),watchId = id)
    })
}

private fun countedCourses(rows: List<JSONObject>, text: String, query: CampusQuery): CampusAnswer {
    if (!Regex("学分绩|计入|贡献|影响|拖累|排名|名次|加权").containsMatchIn(text))
        return CampusAnswer("请明确要核对哪些计入学分绩的课程。")
    val courses = rows.filter { it.optString("scope") == "courses" }.mapNotNull { it.optJSONObject("data") }
        .filter { matchesCourse(it.optString("name"),query.course) && it.optString("term").startsWith(query.term) }
    if (courses.isEmpty()) return CampusAnswer("没有对应的校方计入课程明细。")
    val selected = if (query.course.isNotBlank() || requestsAllScores(text)) courses else emptyList()
    if (selected.isEmpty()) return CampusAnswer("按学期统计校方计入课程，需要核对单门时请指定课程",
        courses.groupBy { it.optString("term") }.map { (term,items) ->
            val credits = items.mapNotNull { it.valueOfField("credits")?.toBigDecimalOrNull() }
            val points = items.mapNotNull { it.valueOfField("points")?.toBigDecimalOrNull() }
            fun total(values: List<java.math.BigDecimal>) = if (values.size == items.size)
                values.fold(java.math.BigDecimal.ZERO,java.math.BigDecimal::add).toPlainString() else "不完整"
            CampusItem(term,"${items.size} 门 · 学分 ${total(credits)} · 学分绩之和 ${total(points)}")
        })
    return CampusAnswer("校方计入课程明细",selected.map { course ->
        CampusItem(course.optString("name"),listOf("term","credits","score","points").zip(listOf("学期","学分","成绩","学分绩"))
            .mapNotNull { (key,label) -> course.valueOfField(key)?.let { "$label $it" } }.joinToString(" · "))
    })
}

private fun gpaAnswer(rows: List<JSONObject>, text: String, query: CampusQuery?, current: String?): CampusAnswer {
    val request = if (semester.containsMatchIn(text) || relativeTerm.containsMatchIn(text)) text
        else listOfNotNull(query?.term,query?.text).joinToString(" ")
    val terms = semester.findAll(request).map { it.groupValues[1] + it.groupValues[2] }.distinct().toMutableList()
    if (relativeTerm.containsMatchIn(request)) {
        val term = requestedTerm(request,"",current)
            ?: return CampusAnswer("无法核实所指学期，请指定年份和季节，例如 2025 秋季。")
        terms.add(term)
    }
    return gpaOverview(rows,text,query,terms)
}

private val periodQuery = Regex("""第?(\d{1,2})(?:[-–、,，到至](\d{1,2}))?节""")
private fun roomAnswer(batch: JSONObject?, text: String, today: LocalDate, weeks: List<Week>, currentWeek: Int): CampusAnswer {
    if (batch == null) return CampusAnswer("尚未获取空教室快照，请在空闲教室页核对。")
    val verified = batch.checked("checked_at") ?: return CampusAnswer("快照核实时间未知，请在空闲教室页核对。")
    if (verified.toLocalDate().isAfter(today)) return CampusAnswer("空教室快照时间异常，请核对设备日期。")
    val week = weeks.firstOrNull { it.number == currentWeek }
    if (week == null || week.term != batch.optString("term") || week.onDate(today) == null)
        return CampusAnswer("无法核实空教室快照与当前课表是否同一学期，请在空闲教室页核对。")
    val year = week.term.take(4).toIntOrNull()
    if (year != null && year != today.year && !(year == today.year-1 && "秋" in week.term && today.monthValue <= 2))
        return CampusAnswer("当前学期年份未核实，请核对课表。")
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
    val checked = if (verified.toLocalDate() == today) "教务核实" else "上次教务核实"
    return CampusAnswer("$day $label · $checked ${dayTime.format(verified)}",rooms.take(10).map { room ->
        CampusItem(room.name, "$day · " + room.days[index].joinToString("、") { "${it*2-1}–${it*2}节" },
            watchId = room.name)
    })
}
