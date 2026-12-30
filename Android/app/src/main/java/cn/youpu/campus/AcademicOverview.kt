package cn.youpu.campus

import java.math.BigDecimal
import java.time.LocalTime
import org.json.JSONObject

internal fun currentSlotProgress(times: Map<Int, Pair<LocalTime, LocalTime>?>, now: LocalTime): Pair<Int, Float>? {
    val (slot, period) = times.entries.singleOrNull { (_, range) ->
        range != null && now >= range.first && now < range.second
    } ?: return null
    val (start, end) = requireNotNull(period)
    return slot to (now.toSecondOfDay() - start.toSecondOfDay()).toFloat() / (end.toSecondOfDay() - start.toSecondOfDay())
}

internal fun nextCourseSlot(lessons: List<Lesson>?, times: Map<Int, Pair<LocalTime, LocalTime>?>, now: LocalTime): Int? {
    if (lessons == null || lessons.any { times[it.slot] == null }) return null
    return lessons.firstOrNull { now < times.getValue(it.slot)!!.second }?.slot
}

internal class GradeSummary(
    val average: String?, val rank: String?, val averageChange: String?, val rankChange: String?,
    val averages: List<TrendPoint>, val ranks: List<TrendPoint>
)

internal fun gradeTerm(term: String) = term.removeSuffix("学期").removeSuffix("季")

private fun delta(change: BigDecimal): String = when (change.signum()) {
    0 -> "持平"
    else -> (if (change.signum() > 0) "↑ " else "↓ ") + change.abs().stripTrailingZeros().toPlainString()
}

// 课程分数和学分绩分栏同步，只使用校方同范围的原值。缺学期或排名人数变化时不展示对应差值。
internal fun gradeSummary(records: List<JSONObject>, term: String?, hidden: Boolean): GradeSummary? {
    if (hidden) return null
    val terms = records.filter { it.optString("scope") == "semester" }.mapNotNull { it.optJSONObject("data") }
        .sortedBy { termOrder(it.optString("from")) }
    val current = if (term == null) records.firstOrNull { it.optString("scope") == "cumulative" }?.optJSONObject("data")
        else terms.singleOrNull { gradeTerm(it.optString("from")) == gradeTerm(term) }
    val previous = if (term == null || current == null) null else terms.singleOrNull {
        termOrder(it.optString("from")) + 1 == termOrder(term)
    }
    fun JSONObject.average() = valueOfField("average_text") ?: valueOfField("average")
    val a = current?.average()?.toBigDecimalOrNull()
    val b = previous?.average()?.toBigDecimalOrNull()
    val rank = current?.let(::schoolRank)
    val priorRank = previous?.let(::schoolRank)
    val rankChange = if (rank != null && priorRank != null && rank.substringAfter('/') == priorRank.substringAfter('/')) {
        val change = priorRank.substringBefore(' ').toInt() - rank.substringBefore(' ').toInt()
        if (change == 0) "持平" else "${delta(change.toBigDecimal())} 名"
    } else null
    return GradeSummary(current?.average(), rank, if (a != null && b != null) delta(a - b) else null, rankChange,
        trendPoints(terms, false), trendPoints(terms, true))
}
