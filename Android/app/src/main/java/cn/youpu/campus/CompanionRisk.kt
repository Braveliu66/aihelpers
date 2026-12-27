package cn.youpu.campus

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

// 只有明确的起止时间用于判断重叠。单独的日期、截止点或预计耗时均不代表整段占用。
internal data class TimedPlan(
    val id: String, val title: String, val slot: LongRange?, val deadline: Long?,
    val minutes: Int, val available: Long?, val extraSlots: List<LongRange> = emptyList()
) {
    val slots = listOfNotNull(slot) + extraSlots

    fun gap(now: Instant, occupied: List<LongRange>): InsightNote? {
        val at = deadline ?: return null
        val earliest = available ?: return null
        // 开始后无法推断已投入的时间，不能把原预计耗时当作剩余耗时。
        if (at <= now.toEpochMilli() || earliest < now.toEpochMilli() || minutes <= 0) return null
        var cursor = earliest
        var free = 0L
        for (fixed in occupied) {
            if (fixed.first >= at || cursor >= at) break
            if (fixed.first > cursor) free += fixed.first - cursor
            cursor = maxOf(cursor,fixed.last + 1)
        }
        free += maxOf(0L,at-cursor)
        if (free >= minutes * 60000L) return null
        val fact = InsightFact(CampusSource.TASKS,id,title,"预计需要 $minutes 分钟，已设置截止时间。",
            revision="$earliest:$at:$minutes", expires=Instant.ofEpochMilli(at))
        return InsightNote(fact,"按当前安排，截止前可用 ${free/60000} 分钟，请核对时间或预计耗时。",95,true)
    }
}

// 首页和延迟复核都在待办授权内读取。一个待办只有一个截止点和耗时估计。
internal fun JournalStore.timedPlans(): List<TimedPlan> {
    val docs = taskDocs()
    val extras = studyExtras(docs)
    return docs.mapNotNull { timedPlan(it,extras[it.getString("id")].orEmpty()) }
}

internal fun timedPlan(doc: JSONObject, extras: List<StudyWindow> = emptyList()): TimedPlan? {
    if (!taskActive(doc) || doc.optBoolean("paused")) return null
    fun time(key: String) = doc.optString(key).takeIf { it.length > 10 }?.taskEpoch()
    val start = time("start")
    val end = time("end")
    val slot = if (start != null && end != null && start < end) start until end else null
    val additional = extras.mapNotNull { window ->
        val zone = ZoneId.systemDefault()
        val from = window.start.atZone(zone).toInstant().toEpochMilli()
        val finish = window.end.atZone(zone).toInstant().toEpochMilli()
        if (from < finish) from until finish else null
    }
    val deadline = time("deadline")
    val minutes = doc.optInt("minutes")
    // 用户可先锁定较晚的主时段，较早的分段也可能已经开始。
    val first = listOfNotNull(start,additional.minOfOrNull { it.first }).minOrNull()
    val available = listOfNotNull(time("available"),first).maxOrNull()
    if (slot == null && additional.isEmpty() && (minutes <= 0 || available == null || deadline == null)) return null
    return TimedPlan(doc.getString("id"),doc.getString("title"),slot,deadline,minutes,available,additional)
}

internal fun overlapRisk(fact: InsightFact, moved: Boolean, plans: List<TimedPlan>, now: Instant): InsightNote? {
    val reason = when (fact.source) {
        CampusSource.EXAMS -> "考试"
        CampusSource.SCHEDULE -> if (moved) "调整后的课程" else return null
        else -> return null
    }
    for (period in fact.occupied) {
        if (period.first <= now.toEpochMilli()) continue
        for (plan in plans) {
            if (plan.slots.any { period.first <= it.last && it.first <= period.last })
                return InsightNote(fact.copy(expires=Instant.ofEpochMilli(period.first)),
                    "$reason 与待办「${plan.title}」时间重叠，请核对安排。",98,true)
        }
    }
    return null
}

internal enum class Delivery { InApp, Later, Notify }

internal fun companionQuiet(focus: Boolean, inClass: Boolean, night: Boolean, system: Boolean) =
    focus || inClass || night || system

// 旧快照可能只有明确的占用时段，最晚在开始前提醒。
private val InsightFact.interventionEnd get() =
    expires ?: occupied.minOfOrNull { it.first }?.let(Instant::ofEpochMilli)

private fun InsightState.canAlert(note: InsightNote, now: Instant, seen: Boolean): Boolean {
    val fact = note.fact
    return notify && !seen && note.risk && accepts(fact) && CampusSource.TASKS in enabled &&
        !ignored(fact.key) && fact.interventionEnd?.isAfter(now) == true
}

internal fun InsightState.delivery(note: InsightNote, now: Instant, allowed: Boolean, quiet: Boolean,
                                   seen: Boolean = false, readings: Map<InterventionSignal,TimingReading> = emptyMap()) =
    if (!allowed || !canAlert(note,now,seen)) Delivery.InApp
    else intervention.decide(now,note.fact.interventionEnd,quiet,readings)

internal fun InsightState.nextRisk(notes: List<InsightNote>, shown: Set<String>, now: Instant) =
    notes.firstOrNull { note ->
        canAlert(note,now,seen="risk-${note.fact.key}" in shown)
    }
