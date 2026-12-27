package cn.youpu.campus

import org.json.JSONObject
import java.time.*

internal const val WEEKLY_UNDO_VERSION = "weekly-undo-version"

internal data class GoalTradeoff(val goal: AgentGoal, val demand: Int, val missing: Int)

internal data class UnifiedPlan(
    val draft: StudyDraft, val demandMinutes: Int, val capacityMinutes: Int, val missingMinutes: Int,
    val tradeoffs: List<GoalTradeoff>, val messages: List<String>, val tasks: Map<String,String>,
    val key: String, val rejected: Boolean = false, val riskUntil: Instant? = null
) {
    val items get() = draft.items
    val netGapMinutes get() = (demandMinutes - capacityMinutes).coerceAtLeast(0)
}

internal fun JSONObject.lockedStudyIds(): Set<String> = optJSONArray("locks")?.let { ids ->
    (0 until ids.length()).map { ids.getString(it) }.toSet()
}.orEmpty()

// 暂停上级时停止整条分支的建议。共享待办仍可服务其他进行中的目标。
internal fun Map<String,AgentGoal>.activeLineage(id: String): List<AgentGoal> {
    val result = mutableListOf<AgentGoal>()
    var current = get(id) ?: return emptyList()
    while (current.status == "进行中" && current !in result) {
        result += current
        val parent = current.parentId ?: return result
        current = get(parent) ?: break
    }
    return emptyList()
}

internal fun unifiedPlan(
    goals: List<AgentGoal>, docs: List<JSONObject>, links: Map<String,Set<String>>,
    occupied: List<StudyWindow>, now: LocalDateTime, settings: JSONObject,
    extras: Map<String,List<StudyWindow>> = emptyMap(), progress: Map<String,StudyProgress> = emptyMap(),
    bindings: Map<String,StudyExam?> = emptyMap(), permission: Long = -1L,
    sessionMinutes: Int = settings.optInt("minutes",45), favoredGoal: String? = null,
    morning: Set<String> = emptySet(), undoVersion: String = ""
): UnifiedPlan {
    val today = now.toLocalDate()
    val end = today.plusDays(8L-today.dayOfWeek.value).atStartOfDay()
    val from = settings.optInt("from",18)
    val until = settings.optInt("until",21)
    val rest = settings.optInt("rest",15)
    val split = settings.optBoolean("split",true)
    val locked = settings.lockedStudyIds()
    val windows = studyWindows(now,from,until,emptyList()).filter { it.start < end }
    val byId = goals.associateBy { it.id }
    val branches = goals.associate { it.id to byId.activeLineage(it.id) }
    val active = goals.filter { !it.stage && branches.getValue(it.id).isNotEmpty() }.sortedBy { it.priority }
    val owners = mutableMapOf<String,AgentGoal>()
    val tasks = mutableMapOf<String,String>()
    val notes = mutableListOf<String>()
    val requests = mutableListOf<StudyNeed>()
    val explicit = mutableMapOf<String,LocalDateTime>()
    for (doc in docs) {
        if (!taskActive(doc) || doc.optBoolean("paused") || doc.optString("repeat").isNotBlank()) continue
        val id = doc.itemId
        val paths = links[id].orEmpty().mapNotNull { branches[it]?.takeIf { path -> path.isNotEmpty() } }
        val targets = paths.map { path -> path.first { !it.stage } }.distinct()
            .sortedWith(compareBy<AgentGoal> { it.priority }.thenBy { it.end ?: LocalDate.MAX }.thenBy { it.id })
        val owner = targets.firstOrNull() ?: continue
        val bounds = paths.flatten()
        val first = listOfNotNull(doc.studyTime("available"),bounds.mapNotNull { it.start }.maxOrNull()?.atStartOfDay()).maxOrNull()
        val deadline = doc.studyTime("deadline")
        val limit = listOfNotNull(deadline,bindings[id]?.start,
            bounds.mapNotNull { it.end }.minOrNull()?.plusDays(1)?.atStartOfDay()).minOrNull()
        val periods = doc.studyPeriods(extras).filter { it.end > now }
        val planned = LocalDate.parse(doc.getString("date"))
        if ((limit == null || limit > end) && (first != null && first >= end ||
            planned >= end.toLocalDate() && periods.none { it.start < end })) continue
        val title = doc.getString("title")
        tasks[id] = title
        if (id in bindings && bindings[id] == null) {
            notes += "「$title」关联的考试暂时无法核实，未计入本周需求。请到复习试排核对。"
            continue
        }
        val minutes = doc.optInt("minutes").takeIf { it > 0 }
        val amount = progress[id]
        val estimate = minutes ?: if (amount?.total != null) sessionMinutes else
            periods.sumOf { it.minutes.toInt() }.takeIf { it > 0 } ?: sessionMinutes
        val remaining = remainingStudyMinutes(estimate,amount)
        if (remaining <= 0) continue
        owners[id] = owner
        if (targets.size > 1) notes += "「$title」由${targets.joinToString("、") { it.title }}共享，只计入${owner.title}。"
        if (amount?.total != null && amount.done != null)
            notes += "「$title」进度 ${amount.done}/${amount.total}，抵扣已有时段前预计还需 $remaining 分钟。"
        if (minutes == null && (periods.isEmpty() || amount?.total != null)) notes += "「$title」按默认 $estimate 分钟估算。"
        if (periods.any { slot -> occupied.any(slot::overlaps) }) notes += "「$title」原时段与课考冲突，需核对。"
        if (targets.any { it.id in morning }) notes += "「$title」按你确认的偏好优先选上午，仍受可用时段和截止限制。"
        val weight = 3 - owner.priority + if (targets.any { it.id == favoredGoal }) 3 else 0
        requests += StudyNeed(id,remaining,limit,id in locked,owner.id,weight,first,targets.any { it.id in morning },planned)
        if (minutes != null && deadline != null && deadline > now && deadline <= end &&
            taskWait(doc,docs,deadline).isBlank()) explicit[id] = deadline
    }
    val result = planStudy(docs,requests,windows,occupied,extras,now,split,rest,sharedWindows=true)
    val tradeoffs = active.map { goal ->
        val ids = owners.filterValues { it == goal }.keys
        GoalTradeoff(goal,ids.sumOf { result.demand[it] ?: 0 },ids.sumOf { result.missing[it] ?: 0 })
    }
    // 只用本人明确填写且本周截止的工作证明缺口。即使不计间隔与其他待办，仍排不下才可提醒。
    val certain = explicit.keys.filter { (result.demand[it] ?: 0) > 0 }
    val risk = if (settings.has("from") && settings.has("until") && certain.size == result.demand.values.count { it > 0 } &&
        certain.sumOf { result.demand.getValue(it) } > freeStudyWindows(windows,occupied).sumOf { it.minutes })
        certain.minOf { explicit.getValue(it) }.atZone(ZoneId.systemDefault()).toInstant() else null
    // 同一日的自然时间流逝、核实时间、临时侧重与随机阶段 ID 不应让已拒绝的建议反复出现。
    val evidence = docs.filter { taskActive(it) && !it.optBoolean("paused") &&
        (it.itemId in tasks || it.studyPeriods(extras).any { w -> w.start < end && w.end.toLocalDate() >= today }) }
        .sortedBy { it.itemId }.map { listOf(it.itemId,it.studyAnchor(),it.optInt("priority"),extras[it.itemId],
            links[it.itemId]?.sorted(),bindings[it.itemId]?.epoch) }
    val key = readOwner("weekly",listOf(today,from,until,rest,split,locked.sorted(),active,evidence,
        requests.sortedBy { it.id }.map { it.copy(weight=0) },occupied.distinct().sortedBy { it.start }).joinToString())
    val exams = result.items.mapNotNull { it.existing?.id }.mapNotNull { id -> bindings[id]?.let { id to it } }.toMap()
    val draft = StudyDraft(result.items,exams.mapValues { it.value.epoch },permission,extras,
        examKeys=exams.mapValues { it.value.key },id=readOwner("weekly-draft",key + undoVersion))
    return UnifiedPlan(draft,result.demand.values.sum(),result.capacity,result.missingMinutes,tradeoffs,
        notes + result.messages,tasks,key,riskUntil=risk)
}
