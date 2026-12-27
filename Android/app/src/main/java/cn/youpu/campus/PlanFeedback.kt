package cn.youpu.campus

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

internal enum class PlanEffect(val label: String) {
    UNKNOWN("未知"), HELPFUL("有帮助"), UNHELPFUL("没帮助")
}

internal data class PlanFeedbackItem(val task: String, val goal: String?, val proposed: LocalTime?,
    val scheduled: LocalDateTime?, val checked: LocalDateTime?, val increase: Int?, val title: String = "") {
    // 勾选仅证明本人记录了完成。没有时段依据的题量变化不能推断学习时间。
    fun morningDay(): LocalDate? {
        if (scheduled == null || checked == null || proposed == null || proposed.hour < 18 ||
            scheduled.hour !in 6..11 || checked < scheduled || checked.hour >= 12 ||
            checked.toLocalDate() != scheduled.toLocalDate()) return null
        return scheduled.toLocalDate()
    }
}

internal data class PlanFeedback(val key: String, val time: Long, val choice: String,
    val items: List<PlanFeedbackItem> = emptyList(), val excluded: Boolean = false,
    val effect: PlanEffect = PlanEffect.UNKNOWN) {
    fun execution(): String {
        val checked = items.count { it.checked != null }
        val progress = items.mapNotNull { it.increase?.takeIf { n -> n > 0 } }
        return listOfNotNull(if (checked > 0) "勾选完成 $checked/${items.size} 项" else null,
            if (progress.isNotEmpty()) "累计题量增加 ${progress.sum()}" else null)
            .joinToString(" · ").ifEmpty { "未知" }
    }
}

internal data class MorningIdea(val goal: AgentGoal, val days: List<LocalDate>, val until: LocalDate)

// 手动编辑只保留撤销回执。只有阶段的建议可以没有待办，所以空列表仍表示助手建议。
internal fun feedbackProposal(items: List<PlanItem>, skipped: Set<Int>, manual: Boolean) =
    if (manual) null else items.filterIndexed { i,_ -> i !in skipped }

internal fun morningIdeas(rows: List<PlanFeedback>, goals: List<AgentGoal>, today: LocalDate): List<MorningIdea> {
    val byId = goals.associateBy { it.id }
    val evidence = rows.asSequence().filterNot { it.excluded || it.effect == PlanEffect.UNHELPFUL }
        .flatMap { it.items }.distinctBy { it.task }.mapNotNull { item ->
            val day = item.morningDay() ?: return@mapNotNull null
            if (day > today || day <= today.minusDays(30)) null else item.goal?.let { it to day }
        }.groupBy({ it.first },{ it.second })
    return goals.mapNotNull { goal ->
        val days = evidence[goal.id].orEmpty().distinct().sorted()
        val until = minOf(today.plusDays(29),goal.end ?: LocalDate.MAX)
        if (days.size < 2 || goal.stage || byId.activeLineage(goal.id).isEmpty() || until < today) null
        else MorningIdea(goal,days,until)
    }
}

private const val MORNING = "我偏好上午学习，试排时优先安排在 06:00 至 12:00。"
private fun morningFact(goal: String) = memoryFact("plan-morning/$goal")

internal fun MemoryEntry.isMorningPreference() = independent && !general && goalId.isNotBlank() &&
    text == MORNING && morningFact(goalId) in facts

internal fun MemoryBook.planMorningGoals(today: LocalDate): Set<String> = entries.filter {
    it.isMorningPreference() && status(it,today) == "生效中"
}.map { it.goalId }.toSet()

internal fun MemoryBook.canSuggestMorning(idea: MorningIdea): Boolean {
    val fact = morningFact(idea.goal.id)
    return policy.enabled && fact !in forgotten && memoryFact(MORNING) !in forgotten &&
        entries.none { fact in it.facts || it.goalId == idea.goal.id && it.topic == memoryTopic(MORNING) }
}

// 只在本人确认后写入独立偏好。依据仍受执行跟踪控制，不复制到记忆库或模型上下文。
internal fun MemoryBook.confirmMorning(idea: MorningIdea, today: LocalDate): MemoryBook {
    if (!canSuggestMorning(idea) || idea.until < today) return this
    val entry = MemoryEntry(MORNING,idea.goal.id,MemoryKind.PREFERENCE,emptyList(),
        until=idea.until,independent=true,confirmed=today,facts=setOf(morningFact(idea.goal.id)))
    return copy(entries=entries+entry)
}

// 只记原建议与进度基线。应用结果复用回执，勾选、题量和目标随每次复盘重新核对。
internal fun PlanReceipt.feedbackRecord(proposed: List<PlanItem>, progress: Map<String,StudyProgress>,
    proposedCount: Int = proposed.size, origins: Map<String,StudyOrigin>? = null): JSONObject {
    val rows = JSONObject()
    var adjusted = false
    changes.forEachIndexed { index,change ->
        val task = change.after
        val initial = proposed.getOrNull(index)?.takeIf { it.existing?.id == change.before?.id }
        val origin = origins?.get(task.id)
        if (origin != null) {
            if (origin.stamp != studyTimeStamp(change.afterSlot?.start,change.afterSlot?.end,change.afterExtras))
                adjusted = true
        } else if (initial != null && (initial.title.trim() != task.title || initial.day != task.date ||
            initial.start != null && (initial.day.atTime(initial.start).toString() != change.afterSlot?.start ||
                initial.end?.let { initial.day.atTime(it).toString() } != change.afterSlot.end) ||
            initial.extraSlots != null && initial.extraSlots != change.afterExtras)) adjusted = true
        // 实时预览有原建议。恢复的旧草案若没有跟踪依据，不能将保存时的手改当成新建议。
        val start = if (origins == null) initial?.start?.toString() else origin?.start
        rows.put(task.id,JSONObject().put("proposed",start).put("done",progress[task.id]?.done))
    }
    val choice = (if (adjusted) "调整后" else "") + if (proposedCount > proposed.size) "部分采纳" else "采纳"
    return JSONObject().put("time",time).put("choice",choice).put("items",rows)
}

internal fun PlanChange.feedbackItem(baseline: JSONObject, doc: JSONObject, progress: StudyProgress?,
    currentLinks: Set<String>, goals: Map<String,AgentGoal>, applied: Long): PlanFeedbackItem {
    val same = doc.optString("date") == after.date.toString() && doc.planSlot() == afterSlot &&
        !doc.optBoolean("abandoned") && !doc.optBoolean("paused") && doc.optString("repeat").isBlank()
    val goal = links.map { goals[it] }.map { if (it?.stage == true) it.parentId else it?.id }
        .distinct().singleOrNull()?.takeIf { same && currentLinks == links }
    val checked = doc.optLong("finished").takeIf { same && it >= applied && doc.optBoolean("done") }
        ?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime() }
    val increase = progress?.done?.takeIf { same && baseline.has("done") }?.minus(baseline.optInt("done"))
    return PlanFeedbackItem(after.id,goal,baseline.optional("proposed")?.let(LocalTime::parse),
        doc.studyTime("start"),checked,increase,doc.optString("title"))
}

internal fun JSONObject.undoFeedback(approved: PlanReceipt) {
    val items = getJSONObject("items")
    approved.changes.forEach { items.remove(it.after.id) }
    put("choice",if (items.length() == 0) "已撤销" else "部分撤销")
    remove("effect")
}
