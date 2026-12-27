package cn.youpu.campus

import java.time.LocalDate
import java.time.Instant
import org.json.JSONObject

internal data class InsightCandidate(val key: String, val source: CampusSource, val text: String, val expires: Instant? = null)

internal data class InsightFact(
    val source: CampusSource, val id: String, val title: String, val detail: String,
    val day: LocalDate? = null, val checked: String = "", val revision: String = "", val link: String = "",
    val channel: String? = null, val expires: Instant? = null, val occupied: List<LongRange> = emptyList(),
    val audience: String? = null
) {
    fun destination(): String? = if (id == "weekly-plan") "联合规划"
        else if (id.startsWith("delegation/")) "奶蛙工作台" else when (source) {
        CampusSource.NOTICES, CampusSource.LECTURES -> "校园资讯:$id"
        CampusSource.JOBS -> "校招信息:$id"
        CampusSource.EXAMS -> "考试安排"
        CampusSource.GRADES, CampusSource.GPA -> "查成绩"
        CampusSource.TASKS -> "待办清单"
        CampusSource.SCHEDULE -> "课程表"
        CampusSource.ROOMS -> "空闲教室"
        CampusSource.DAILY -> "AI 日报"
        else -> null
    }
    // 核实时间改变不等于事实发生变化。
    val ref get() = "${source.name}:$id"
    val key get() = readOwner("insight",listOf(ref,title,detail,day,revision).joinToString("\u0000"))
}

internal data class InsightWatch(val source: CampusSource, val id: String, val title: String) {
    fun matches(fact: InsightFact) = source == fact.source &&
        if (id.isEmpty()) title == fact.title else id == fact.id
    fun encode() = JSONObject().put("source",source.name).put("id",id).put("title",title)
}

internal data class InsightNote(
    val fact: InsightFact, val reason: String, val rank: Int,
    val risk: Boolean = false, val plan: List<PlanItem> = emptyList()
) {
    // 本地关联理由可能引用其他授权类别。模型输入仅限该条来源事实。
    val candidate get() = InsightCandidate(fact.key, fact.source,
        "${fact.source.label} · ${fact.title}\n${fact.detail}".take(500),fact.expires)
}

private val topics = Regex("[a-zA-Z0-9+#]{2,}|[\\u4e00-\\u9fff]{2,}")
private val common = setOf("准备","参加","报名","计划","学习","完成","复习","今天","本周","我的")
private fun sharedTopic(label: String, value: String): Boolean = topics.findAll(label).any { word ->
    val text = word.value
    if (text.first() in '一'..'龥') text.windowed(2).any { it !in common && it in value }
    else value.contains(text,true)
}

internal fun assessFact(
    fact: InsightFact, previous: LocalDate?, tasks: List<LocalTask>, goals: List<String>,
    today: LocalDate, watched: Boolean, changed: Boolean = false
): InsightNote? {
    if (fact.title.isBlank() || (fact.day != null && fact.day < today)) return null
    val active = tasks.filter { it.finished == null }
    val subject = fact.title + " " + fact.detail
    val goal = goals.firstOrNull { sharedTopic(it,subject) }
    val task = active.firstOrNull { sharedTopic(it.title,subject) }
    val why = when {
        watched -> "你正在关注这件事"
        goal != null -> "与你的目标「$goal」相关"
        task != null -> "可能和待办「${task.title}」有关"
        else -> null
    }
    return when (fact.source) {
        CampusSource.EXAMS -> {
            val day = fact.day
            if (day != null && previous != null && day < previous) {
                // 仅把明确指向该考试的复习任务判为风险。日期相同无法判断先后。
                val review = active.filter {
                    fact.title in it.title && listOf("期末","期中","考试","备考").any { word -> word in it.title } &&
                        listOf("复习","刷题","备考","模拟卷").any { word -> word in it.title } &&
                        it.date > day && it.date <= previous
                }
                if (review.isNotEmpty()) return InsightNote(fact,
                    "考试从 $previous 提前到 $day，有 ${review.size} 项复习排在考后。请核对是否需要提前。",100,true,
                    review.map { PlanItem(it.title,maxOf(today,day.minusDays(1)),it) })
                return InsightNote(fact,"考试由 $previous 提前到 $day，请核对复习安排。",85)
            }
            if (day == null) {
                if (watched || changed) InsightNote(fact,"时间待定，请到考试安排核对。",40) else null
            } else when {
                changed -> InsightNote(fact,"考试安排有更新，请核对时间和考场，重新安排复习进度。",80)
                day == today -> InsightNote(fact,"今天考试，请核对考场、证件和出发时间。",90)
                previous == null -> InsightNote(fact,
                    "距离考试还有 ${java.time.temporal.ChronoUnit.DAYS.between(today,day)} 天，建议先核对考场，再安排复习和模拟练习。",60)
                why != null || day <= today.plusDays(7) -> InsightNote(fact,
                    (why ?: "考试临近") + "，建议先核对考场和复习进度。",56)
                else -> null
            }
        }
        CampusSource.GRADES, CampusSource.GPA -> if (changed)
            InsightNote(fact,"成绩信息已更新，可在教务页核对后调整学习目标。",65) else null
        CampusSource.SCHEDULE -> if (changed || watched)
            InsightNote(fact,if (changed) "课表有变化，请核对上课地点和节次。" else "留意已关注课程的时间与地点。",74) else null
        CampusSource.NOTICES -> when {
            importantNotice(fact.title,fact.expires?.toEpochMilli(),System.currentTimeMillis()) ->
                InsightNote(fact,"请先核对适用对象和截止时间，确认是否需要调整安排。",72)
            why != null -> InsightNote(fact,why + "，请核对原文。",if (watched) 63 else 38)
            else -> null
        }
        CampusSource.TASKS -> if (watched || fact.revision < today.toString())
            InsightNote(fact,"尚未勾选完成，可先核对进度。需要时把任务拆小或调整日期。",50) else null
        CampusSource.ROOMS -> if (watched || active.any { "自习" in it.title && it.date == today } ||
            goals.any { "自习" in it }) InsightNote(fact,"可用于自习，到达前请核实占用情况。",27) else null
        else -> if (why == null) null else InsightNote(fact,why + "，可先核对原文，再决定是否安排时间。",
            if (watched) 63 else 38)
    }
}
