package cn.youpu.campus

import org.json.JSONObject
import java.time.*
import java.time.temporal.ChronoUnit
import java.util.UUID

internal data class StudyWindow(val start: LocalDateTime, val end: LocalDateTime) {
    val minutes get() = Duration.between(start,end).toMinutes()
    fun overlaps(other: StudyWindow) = start < other.end && other.start < end
}

internal fun studyWindows(now: LocalDateTime, from: Int, until: Int, busy: List<StudyWindow>): List<StudyWindow> {
    val next = now.truncatedTo(ChronoUnit.MINUTES).let { if (it < now) it.plusMinutes(1) else it }
    val windows = (0L..27L).map { offset ->
        val day = now.toLocalDate().plusDays(offset)
        StudyWindow(maxOf(next,day.atTime(from,0)),day.atTime(until,0))
    }
    return freeStudyWindows(windows,busy)
}

internal fun freeStudyWindows(windows: List<StudyWindow>, busy: List<StudyWindow>): List<StudyWindow> {
    val blocks = busy.sortedBy { it.start }
    return buildList {
        for ((start,end) in windows) {
            var cursor = start
            for (item in blocks) {
                if (item.start >= end || cursor >= end) break
                if (item.end <= cursor) continue
                if (item.start > cursor) add(StudyWindow(cursor,item.start))
                cursor = item.end
            }
            if (cursor < end) add(StudyWindow(cursor,end))
        }
    }
}

internal fun routeStages(goal: AgentGoal, today: LocalDate): List<AgentGoal> {
    if (goal.stage || goal.status != "进行中") return emptyList()
    val start = maxOf(today,goal.start ?: today)
    val last = goal.end ?: start.plusDays(27)
    val days = ChronoUnit.DAYS.between(start,last) + 1
    if (days <= 0) return emptyList()
    val steps = when {
        "保研" in goal.title -> listOf("核对本校要求和现有成绩","整理科研与竞赛证明","准备材料并模拟面试")
        listOf("工作","求职","就业","实习","校招").any { it in goal.title } ->
            listOf("筛选岗位并对照要求","完善简历与项目案例","投递并复盘面试")
        "考研" in goal.title -> listOf("对照大纲梳理基础","专项练习并整理错题","限时模拟与查漏补缺")
        listOf("考试","证书","六级","四级").any { it in goal.title } ->
            listOf("做一次摸底练习","练习薄弱题型","模拟考试并订正")
        else -> listOf("梳理现状与验收标准","完成核心练习或交付","检验结果并补缺")
    }
    val count = minOf(days,3).toInt()
    return (0 until count).map { i ->
        AgentGoal(UUID.randomUUID().toString(),if (i == count-1) steps.drop(i).joinToString("、") else steps[i],
            goal.id,true,standard = if (i == count-1) goal.standard.ifBlank { "记录一次实际检验结果" }
                else if (i == 0) "列出待补项目及优先级" else "完成并核对一轮练习或材料",
            start=start.plusDays(days*i/count),end=start.plusDays(days*(i+1)/count-1),priority=goal.priority)
    }
}

// 私人文字只在本机临时匹配，不把原文、情绪或推断写进待办、反馈记录或模型输入。
internal fun reviewHint(entry: Entry?, text: Boolean, mood: Boolean): String {
    entry ?: return ""
    if (mood && (entry.mood ?: 5) <= 2) return "今天可以先休息，想聊聊时我在。也可主动缩短学习时段。"
    if (text) {
        val notes = entry.obstacle + " " + entry.win
        if (listOf("时间","忙","来不及").any { it in notes }) return "试试把下一项拆成更短的练习，留一点余量。"
        if (entry.obstacle.isNotBlank()) return "下次先处理复盘提到的困难，再继续新内容。"
        if (entry.win.isNotBlank()) return "可以沿用这次复盘中有帮助的做法。"
    }
    return ""
}

internal data class StudyRequest(
    val title: String, val goal: String, val first: LocalDateTime, val limit: LocalDateTime,
    val minutes: Int, val priority: Int, val original: JSONObject? = null, val links: Set<String> = emptySet(),
    val preferred: LocalDate? = null
)
internal data class Allocation(val items: List<PlanItem>, val missing: List<StudyRequest>)

internal fun scheduleStudy(requests: List<StudyRequest>, windows: List<StudyWindow>, rest: Long = 0): Allocation {
    val free = windows.toMutableList()
    val missed = mutableListOf<StudyRequest>()
    val items = mutableListOf<PlanItem>()
    for (r in requests.sortedWith(compareBy<StudyRequest> { it.limit }.thenByDescending { it.priority })) {
        // 硬约束先过滤。尽量保留本人的计划日，再考虑更早的空档。
        fun fits(w: StudyWindow) = maxOf(w.start,r.first).plusMinutes(r.minutes.toLong()) <= minOf(w.end,r.limit)
        val preferred = if (r.preferred == null) -1 else free.indexOfFirst { it.start.toLocalDate() == r.preferred && fits(it) }
        val i = if (preferred >= 0) preferred else free.indexOfFirst(::fits)
        if (i < 0) { missed += r; continue }
        val block = free.removeAt(i)
        val start = maxOf(block.start,r.first)
        val end = start.plusMinutes(r.minutes.toLong())
        if (end < block.end) free.add(i,StudyWindow(end,block.end))
        if (start > block.start) free.add(i,StudyWindow(block.start,start))
        if (rest > 0) {
            val remaining = freeStudyWindows(free,listOf(StudyWindow(start,end).withRest(rest)))
            free.clear()
            free.addAll(remaining)
        }
        items += PlanItem(r.title,start.toLocalDate(),r.original?.planTask(),r.goal,r.links-r.goal,
            start.toLocalTime(),end.toLocalTime(),r.original?.toString())
    }
    return Allocation(items,missed)
}

internal fun JSONObject.studyTime(field: String): LocalDateTime? {
    val value = optString(field)
    if (value.isBlank()) return null
    return if ('T' in value) LocalDateTime.parse(value)
        else LocalDate.parse(value).atTime(if (field == "deadline" || field == "end") LocalTime.of(23,59) else LocalTime.MIDNIGHT)
}

internal fun JSONObject.studyPeriod(): StudyWindow? {
    val start = studyTime("start") ?: return null
    val end = studyTime("end") ?: start.plusMinutes(optInt("minutes").coerceAtLeast(1).toLong())
    return StudyWindow(start,end).takeIf { it.minutes > 0 }
}

internal fun List<InsightFact>.lessonWindows(): List<StudyWindow> = flatMap { fact ->
    fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime()
    fact.occupied.map { StudyWindow(local(it.first),local(it.last+1)) }
}

internal data class RoutePlan(
    val stages: List<AgentGoal>, val proposed: List<AgentGoal>, val allocation: Allocation,
    val free: List<StudyWindow>, val demand: Long, val blocked: Int, val reasons: List<String>
)

internal fun planRoute(goal: AgentGoal, stages: List<AgentGoal>, docs: List<JSONObject>,
    linked: Map<String,Set<String>>, facts: List<InsightFact>, now: LocalDateTime, from: Int, until: Int,
    sessionMinutes: Int, extras: Map<String,List<StudyWindow>> = emptyMap(),
    bindings: Map<String,StudyExam?> = emptyMap(), progress: Map<String,StudyProgress> = emptyMap(),
    claimed: Set<String> = emptySet(), reservations: List<StudyWindow> = emptyList(), rest: Long = 0): RoutePlan {
    val today = now.toLocalDate()
    val horizon = today.plusDays(28).atStartOfDay()
    if (goal.status != "进行中") return RoutePlan(stages,emptyList(),Allocation(emptyList(),emptyList()),
        emptyList(),0,0,emptyList())
    val proposed = if (stages.isEmpty()) routeStages(goal,today) else emptyList()
    val current = (stages + proposed).filter { it.status == "进行中" }
    val targets = (listOf(goal) + current).associateBy { it.id }
    val active = docs.filter { taskActive(it) && !it.optBoolean("paused") }
    val fixed = facts.lessonWindows()
    val free = studyWindows(now,from,until,fixed +
        (active.flatMap { it.studyPeriods(extras) } + reservations).map { it.withRest(rest) })
    val reasons = linkedSetOf<String>()
    val requests = mutableListOf<StudyRequest>()
    var blocked = 0
    val ids = linked.filterValues { goals -> goals.any { it in targets } }.keys
    val related = active.filter { it.itemId in ids && it.itemId !in claimed }
    for (doc in related) {
        if (doc.itemId in bindings && bindings[doc.itemId] == null) {
            reasons += "部分考试关联暂不可用，请在「复习试排」核对。"
            continue
        }
        if (!extras[doc.itemId].isNullOrEmpty() || progress[doc.itemId]?.total != null) {
            reasons += "已有分段或题量进度的任务，可在「复习试排」按剩余量补排。"
            continue
        }
        val links = linked.getValue(doc.getString("id"))
        val target = links.mapNotNull(targets::get).minBy { it.end ?: LocalDate.MAX }
        val original = doc.studyPeriod()
        val title = doc.getString("title")
        val date = LocalDate.parse(doc.getString("date"))
        val exam = bindings[doc.itemId]?.start
        val limit = listOfNotNull(target.end?.plusDays(1)?.atStartOfDay(),goal.end?.plusDays(1)?.atStartOfDay(),
            doc.studyTime("deadline"),exam,horizon).min()
        val clash = original != null && fixed.any { it.overlaps(original) }
        if (original != null && original.end > now && !clash && original.end <= limit) continue
        if (original != null && original.start < now && original.end > now) continue
        if (date >= horizon.toLocalDate() && exam == null && !clash) continue
        if (doc.optString("repeat").isNotBlank() || taskWait(doc,docs,horizon).isNotEmpty()) {
            blocked++
            continue
        }
        if (clash) reasons += "已排时段与课程或考试重叠"
        if (exam != null) reasons += "按已关联的考试时间预留考前复习，原截止点不变"
        if (date < today) reasons += "有到期仍未勾选的待办，先核对实际进度"
        val first = listOfNotNull(now,doc.studyTime("available"),target.start?.atStartOfDay(),goal.start?.atStartOfDay()).max()
        val minutes = doc.optInt("minutes").takeIf { it > 0 } ?: original?.minutes?.toInt() ?: sessionMinutes
        requests += StudyRequest(title,target.id,first,limit,minutes,doc.optInt("priority",1),doc,links,date)
    }
    // 没有待办的阶段只建议一个起步动作。稳定标题避免重复确认和跨日重复创建。
    if (goal.status == "进行中") for (stage in current) {
        if (linked.values.any { stage.id in it }) continue
        val start = maxOf(now,(stage.start ?: today).atStartOfDay(),(goal.start ?: today).atStartOfDay())
        val limit = minOf(horizon,(stage.end ?: today.plusDays(27)).plusDays(1).atStartOfDay(),
            (goal.end ?: today.plusDays(27)).plusDays(1).atStartOfDay())
        if (start >= horizon || limit <= now) continue
        requests += StudyRequest(goal.title+" · "+stage.title,stage.id,start,limit,sessionMinutes,3-stage.priority)
    }
    return RoutePlan(stages+proposed,proposed,scheduleStudy(requests,free,rest),free,
        requests.sumOf { it.minutes.toLong() },blocked,reasons.toList())
}
