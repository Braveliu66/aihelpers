package cn.youpu.campus

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

internal fun JSONObject.planTask() = LocalTask(getString("id"),getString("title"),LocalDate.parse(getString("date")),
    optLong("finished").takeIf { optBoolean("done") },optString("deadline").taskEpoch())

// 保存回执时不复制附件、备注和完整重复历史。任何后续修改都要求重新核对。
internal fun JSONObject.planVersion() = readOwner("plan-task",toString())

internal fun PlanItem.adjustedDoc(original: JSONObject): JSONObject {
    val result = JSONObject(original.toString()).put("title",title.trim()).put("date",day.toString())
    if (start != null && end != null) {
        // 单独调整本机分段时，旧记录没有的 time 等字段也保持原样，避免产生同步变更。
        if (existing?.date == day && original.studyPeriod() == StudyWindow(day.atTime(start),day.atTime(end)))
            return result
        result.put("start",day.atTime(start).toString()).put("end",day.atTime(end).toString()).put("time",start.toString())
    } else if (existing != null && existing.date != day) {
        // 旧日期草案只移动已排时段。可做与截止时间是约束，不随安排平移。
        val days = ChronoUnit.DAYS.between(existing.date,day)
        for (key in listOf("start","end")) original.optional(key)?.let {
            result.put(key,LocalDate.parse(it.take(10)).plusDays(days).toString() + it.drop(10))
        }
    }
    return result
}

// 草案预览和事务内复核共享规则。阶段没有勾选时，不偷偷创建或解除关联。
internal fun planIssue(items: List<PlanItem>, stages: List<PlanStage>, goals: List<AgentGoal>,
                       docs: List<JSONObject>, today: LocalDate,
                       extras: Map<String,List<StudyWindow>> = emptyMap()): String? {
    if (items.isEmpty() && stages.isEmpty()) return "请勾选需要应用的调整。"
    if (items.isNotEmpty() && !validPlan(items,today)) return "请核对标题、日期、时段和重复项。"
    val byGoal = goals.associateBy { it.id }.toMutableMap()
    if (stages.distinctBy { it.after.id }.size != stages.size) return "阶段重复，请重新生成。"
    for ((before,after) in stages) {
        val parent = byGoal[after.parentId]
        if (!after.stage || !after.valid() || after.id.isBlank() || parent == null || parent.stage ||
            parent.status != "进行中" || before != byGoal[after.id] || before != null &&
            (!before.stage || before.parentId != after.parentId || before.id != after.id))
            return "阶段或上级目标已变更，请重新核对。"
        byGoal[after.id] = after
    }
    if (items.isEmpty()) return null
    val all = docs.associateBy { it.getString("id") }
    val moved = items.mapNotNull { it.existing?.id }.toSet()
    val fixed = docs.filter { taskActive(it) && !it.optBoolean("paused") && it.getString("id") !in moved }
    val windows = fixed.flatMap { it.studyPeriods(extras) }.toMutableList()
    for (item in items) {
        if (item.goals.any { it !in byGoal }) return "请勾选关联的新增阶段，或取消该关联。"
        val old = item.existing
        val doc = if (old == null) JSONObject() else {
            val current = all[old.id] ?: return "原待办已移除。"
            if (!taskActive(current) || current.planTask() != old ||
                item.source != null && !taskSame(JSONObject(item.source),current)) return "原待办已修改，请重新生成。"
            if (current.optString("repeat").isNotBlank()) return "重复事项请在待办详情中调整。"
            current
        }
        if (fixed.any { it.optString("date") == item.day.toString() && it.optString("title").trim() == item.title.trim() })
            return "同一天已有「${item.title}」，请核对。"
        val adjusted = item.adjustedDoc(doc)
        val start = adjusted.studyTime("start")
        val end = adjusted.studyTime("end")
        val slot = adjusted.studyPeriod()
        if (item.day < today && (slot == null || slot != doc.studyPeriod()))
            return "「${item.title}」不能新增或改动过去的时段。"
        val additional = item.extraSlots ?: extras[old?.id].orEmpty()
        if (additional.isNotEmpty() && slot == null) return "「${item.title}」请先安排主时段。"
        val deadline = adjusted.studyTime("deadline")
        val whenReady = start ?: item.day.atTime(LocalTime.MAX)
        if (taskWait(adjusted,docs,whenReady).isNotEmpty())
            return "「${item.title}」未到可做时间、已暂停或前置未完成。"
        if (deadline != null && (slot?.end ?: end ?: start ?: item.day.atStartOfDay()) > deadline)
            return "「${item.title}」超出原截止时间。"
        if (start != null && (slot == null || windows.any { it.overlaps(slot) }))
            return "「${item.title}」时段冲突，请调整。"
        if (slot != null) windows.add(slot)
        val previous = extras[old?.id].orEmpty() + listOfNotNull(doc.studyPeriod())
        if (additional.distinct().size != additional.size) return "「${item.title}」存在重复分段。"
        for (extra in additional) {
            if (extra.start.toLocalDate() < today && extra in previous) continue
            if (extra.minutes <= 0 || extra.start.toLocalDate() != extra.end.toLocalDate() ||
                extra.start.toLocalDate() < today) return "「${item.title}」请核对分段日期和起止时间。"
            val constraints = if (extra in previous && adjusted.optString("available").isBlank())
                JSONObject(adjusted.toString()).put("available",extra.start.toLocalDate().toString()) else adjusted
            if (taskWait(constraints,docs,extra.start).isNotEmpty()) return "「${item.title}」分段尚不可做。"
            if (deadline != null && extra.end > deadline) return "「${item.title}」分段超出原截止时间。"
            if (windows.any { it.overlaps(extra) }) return "「${item.title}」分段与其他安排冲突，请调整。"
            windows.add(extra)
        }
    }
    return null
}
