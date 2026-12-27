package cn.youpu.campus

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

internal data class StudyNeed(
    val id: String, val minutes: Int, val deadline: LocalDateTime? = null, val locked: Boolean = false,
    val subject: String = "", val weight: Int = 0, val earliest: LocalDateTime? = null,
    val morning: Boolean = false, val preferredDay: LocalDate? = null
)

internal data class StudyProposal(
    val items: List<PlanItem>, val messages: List<String>, val missingMinutes: Int, val missingCount: Int = 0,
    val demand: Map<String,Int> = emptyMap(), val missing: Map<String,Int> = emptyMap(),
    val capacity: Int = 0
)

private fun LocalDateTime.nextMinute() = truncatedTo(ChronoUnit.MINUTES).let { if (it < this) it.plusMinutes(1) else it }

internal fun StudyWindow.withRest(rest: Long) = StudyWindow(start.minusMinutes(rest),end.plusMinutes(rest))

// 待办主段只有一个日期，跨午夜的窗口需要按自然日分开。
private fun dailyWindows(windows: List<StudyWindow>, now: LocalDateTime): List<StudyWindow> {
    val result = mutableListOf<StudyWindow>()
    for (window in windows.sortedBy { it.start }) {
        var start = maxOf(now,window.start).nextMinute()
        while (start < window.end) {
            val end = minOf(window.end,start.toLocalDate().atTime(23,59))
            val previous = result.lastOrNull()
            if (previous != null && previous.end >= start) {
                result[result.lastIndex] = StudyWindow(previous.start,maxOf(end,previous.end))
            } else if (start < end) result += StudyWindow(start,end)
            start = start.toLocalDate().plusDays(1).atStartOfDay()
        }
    }
    return result
}

private class StudyWork(
    val need: StudyNeed, val doc: JSONObject, val first: LocalDateTime, val limit: LocalDateTime,
    val history: List<StudyWindow>, val kept: List<StudyWindow>, var left: Int
) {
    val subject = need.subject.ifBlank { need.id }
    val added = mutableListOf<StudyWindow>()

    fun item(): PlanItem {
        val earliest = (kept + added).minBy { it.start }
        val main = doc.studyPeriod()?.takeIf {
            it in kept && it.start.toLocalDate() == earliest.start.toLocalDate()
        } ?: earliest
        val extras = (history + kept + added - main).sortedBy { it.start }
        return PlanItem(doc.getString("title"),main.start.toLocalDate(),doc.planTask(),
            start=main.start.toLocalTime(),end=main.end.toLocalTime(),source=doc.toString(),extraSlots=extras)
    }
}

internal fun planStudy(
    docs: List<JSONObject>, requests: List<StudyNeed>, windows: List<StudyWindow>, occupied: List<StudyWindow>,
    extras: Map<String,List<StudyWindow>>, now: LocalDateTime, split: Boolean, restMinutes: Int,
    sharedWindows: Boolean = false
): StudyProposal {
    val all = docs.associateBy { it.getString("id") }
    val reserved = all.filterValues { taskActive(it) && !it.optBoolean("paused") }
        .mapValues { it.value.studyPeriods(extras) }.filterValues { it.isNotEmpty() }
    val open = dailyWindows(windows,now)
    val rest = restMinutes.coerceAtLeast(0).toLong()
    // 联合方案只用已统一扣过原时段的空档，逐项确认时不依赖另一项被移走。
    val available = if (sharedWindows)
        freeStudyWindows(open,occupied + reserved.values.flatten().map { it.withRest(rest) }) else open
    val pending = mutableListOf<StudyWork>()
    val coveredSubjects = mutableSetOf<String>()
    val messages = mutableListOf<String>()
    val missing = mutableMapOf<String,Int>()
    val demand = mutableMapOf<String,Int>()
    fun report(id: String, title: String, minutes: Int, reason: String) {
        missing[id] = minutes
        messages += "「$title」$reason，还缺 $minutes 分钟。"
    }
    for (need in requests.distinctBy { it.id }.filter { it.minutes > 0 }) {
        demand[need.id] = need.minutes
        val doc = all[need.id]
        if (doc == null || !taskActive(doc)) {
            report(need.id,doc?.optString("title") ?: "原待办",need.minutes,"已不可用")
            continue
        }
        val title = doc.getString("title")
        val first = maxOf(now,doc.studyTime("available") ?: now,need.earliest ?: now)
        val limit = minOf(need.deadline ?: LocalDateTime.MAX,doc.studyTime("deadline") ?: LocalDateTime.MAX)
        // 排期会改计划日，只有本人明确设置的可做时间才是固定下界。
        val adjusted = JSONObject(doc.toString()).put("date",first.toLocalDate().toString())
        val wait = taskWait(adjusted,docs,first)
        val (history,future) = reserved[need.id].orEmpty().partition { it.end <= now }
        val conflicts = if (future.isEmpty()) emptyList() else occupied + reserved.filterKeys { it != need.id }.values.flatten()
        val kept = future.filter { slot ->
            maxOf(now,slot.start) >= first && slot.end <= limit && conflicts.none(slot::overlaps)
        }
        val covered = dailyWindows(kept,now).sumOf { it.minutes.toInt() }
        val left = need.minutes - covered
        demand[need.id] = left.coerceAtLeast(0)
        if (covered > 0) coveredSubjects += need.subject.ifBlank { need.id }
        when {
            left <= 0 -> messages += "「$title」已有时段足够，无需补排。"
            doc.optString("repeat").isNotBlank() || wait.isNotBlank() ->
                report(need.id,title,left,wait.ifBlank { "重复事项请单独调整" })
            need.locked -> report(need.id,title,left,"已锁定，保留原安排")
            future.any { it.start < now && (it !in kept || it.start.toLocalDate() < now.toLocalDate()) } ->
                report(need.id,title,left,"进行中的时段需先核对，保留原安排")
            first >= limit -> report(need.id,title,left,"截止前没有可用时段")
            else -> pending += StudyWork(need,doc,first,limit,history,kept,left)
        }
    }
    pending.sortWith(compareBy<StudyWork> { it.limit }.thenByDescending { it.need.weight }
        .thenByDescending { it.doc.optInt("priority",1) })
    val scheduled = mutableListOf<StudyWindow>()
    fun allocate(work: StudyWork, reserve: List<StudyWork>) {
        // 其他待办的原时段始终占用，即使只确认当前一项也不会撞上未采纳的安排。
        val free = if (sharedWindows) freeStudyWindows(available,scheduled) else {
            val fixed = reserved.filterKeys { it != work.need.id }.values.flatten() + work.history + work.kept
            freeStudyWindows(open,occupied + fixed.map { it.withRest(rest) } + scheduled)
        }
        var budget = work.left.toLong()
        if (split && reserve.isNotEmpty()) {
            val capacity = free.sumOf { it.minutes }
            val share = (capacity - rest * reserve.size) / (reserve.size + 1)
            val base = reserve.sumOf { minOf(15,it.left) + rest }
            if (share > 0) {
                val minimum = if (work.subject in coveredSubjects) 0L else share
                budget = minOf(budget,maxOf(minimum,capacity - base))
            }
        }
        fun fits(start: LocalDateTime, window: StudyWindow) = start.plusMinutes(budget) <= minOf(window.end,work.limit)
        val morning = if (!work.need.morning) null else free.firstNotNullOfOrNull { window ->
            val start = maxOf(window.start,work.first,window.start.toLocalDate().atTime(6,0)).nextMinute()
            if (start.hour in 6..11 && fits(start,window)) StudyWindow(start,window.end) else null
        }
        val preferred = morning ?: work.need.preferredDay?.let { day -> free.find {
            it.start.toLocalDate() == day && fits(maxOf(it.start,work.first).nextMinute(),it)
        } }
        var earliest = work.first
        for (window in preferred?.let { listOf(it) } ?: free) {
            if (budget <= 0) break
            val start = maxOf(window.start,earliest).nextMinute()
            val room = StudyWindow(start,minOf(window.end,work.limit)).minutes
            if (room <= 0 || !split && room < work.left) continue
            val minutes = minOf(room,budget)
            val slot = StudyWindow(start,start.plusMinutes(minutes))
            work.added += slot
            scheduled += slot.withRest(rest)
            earliest = slot.end.plusMinutes(rest)
            work.left -= minutes.toInt()
            budget -= minutes
        }
    }

    // 每科先留一份基础时间；未能利用的预留再按截止、本人权重和优先级补排。
    val firstRound = if (split) pending else pending.filter { it.subject !in coveredSubjects }.distinctBy { it.subject }
    for ((index,work) in firstRound.withIndex()) {
        val reserve = firstRound.drop(index+1).filter { it.subject != work.subject && it.subject !in coveredSubjects }
            .distinctBy { it.subject }
        allocate(work,reserve)
        if (work.added.isNotEmpty()) coveredSubjects += work.subject
    }
    for (work in pending) {
        if (work.left > 0) allocate(work,emptyList())
        if (work.left > 0) {
            val limit = if (work.limit <= (open.lastOrNull()?.end ?: now)) "截止前" else ""
            report(work.need.id,work.doc.getString("title"),work.left,
                limit + if (split) "可用时间不足" else "没有足够的连续时间")
        }
    }
    return StudyProposal(pending.filter { it.added.isNotEmpty() }.map { it.item() },messages,
        missing.values.sum(),missing.size,demand,missing,if (sharedWindows) available.sumOf { it.minutes.toInt() } else 0)
}
