package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(beijing)
private val fields = arrayOf("from","to","average_text","average","rank")

internal class GpaSnapshot(val instant: Instant, val data: JSONObject) {
    val checked get() = stamp.format(instant)
    fun encode() = JSONObject().put("checkedAt",instant.toString()).put("data",data)
}

private fun JSONObject.average() = valueOfField("average_text") ?: valueOfField("average")
private fun JSONObject.averageValue() = average()?.toBigDecimalOrNull()?.stripTrailingZeros()

// 旧服务只有当前累计行。新服务的历史可能包含当前值，也可能比手机最早的记录更早。
internal fun gpaHistory(rows: List<JSONObject>): List<GpaSnapshot> {
    val timeline = sortedMapOf<Instant,JSONObject>()
    for (row in rows) {
        if (row.optString("scope") != "cumulative") continue
        val history = row.optJSONArray("history") ?: JSONArray()
        for (i in 0..history.length()) {
            val entry = if (i == history.length()) row else history.optJSONObject(i) ?: continue
            val data = entry.optJSONObject("data") ?: continue
            if (data.average() == null && schoolRank(data) == null) continue
            val checked = runCatching { parseApiInstant(entry.getString("checkedAt")) }.getOrNull() ?: continue
            timeline[checked] = JSONObject(data,fields)
        }
    }
    val points = mutableListOf<GpaSnapshot>()
    for ((checked,data) in timeline) {
        val last = points.lastOrNull()?.data
        if (last != null && last.averageValue() == data.averageValue() && schoolRank(last) == schoolRank(data) &&
            last.optString("from") == data.optString("from") && last.optString("to") == data.optString("to")) continue
        points.add(GpaSnapshot(checked,data))
    }
    return points
}

internal fun mergeGpaHistory(previous: JSONObject?, fresh: JSONObject) {
    val items = fresh.rows("items")
    val cumulative = items.firstOrNull { it.optString("scope") == "cumulative" }
    val prior = previous?.rows("items").orEmpty() + previous?.rows("savedCumulative").orEmpty()
    val history = gpaHistory(prior + items)
    if (history.isEmpty()) return
    val values = JSONArray(history.map { it.encode() })
    // 临时缺失累计行时只保留历史，不能把旧记录当成此次查询的当前值。
    if (cumulative == null) fresh.put("savedCumulative",JSONArray().put(
        JSONObject().put("scope","cumulative").put("history",values)))
    else cumulative.put("history",values)
}

private val gpaSubject = Regex("学分绩|专业排名|排名|名次|绩点|gpa",RegexOption.IGNORE_CASE)
private val gpaTrend = Regex("变化|趋势|历史|历次|历年|各学期|各个学期|每学期|对比|比较|进步|退步|上升|下降|下滑|掉了|提高了|提升|降低了|变动|波动|最好|最差|最高|最低")
internal fun wantsGpaTrend(text: String) =
    (gpaSubject.containsMatchIn(text) || "学期" in text) && gpaTrend.containsMatchIn(text) &&
        !Regex("(怎么|如何|想|帮我|能否).{0,5}(提升|提高)").containsMatchIn(text)

private fun JSONObject.rankPercent(): Double? {
    if (schoolRank(this) == null) return null
    return getJSONArray("rank").let { it.getInt(0) * 100.0 / it.getInt(1) }
}

private fun details(data: JSONObject, previous: JSONObject?) = buildList {
    add("学分绩 ${data.average() ?: "未提供"}")
    add("专业排名 ${schoolRank(data) ?: "未提供"}")
    val pct = data.rankPercent()
    if (pct != null) add(String.format(Locale.ROOT,"名次占比 %.2f%%",pct))
    if (previous == null) return@buildList
    val last = previous.averageValue()
    val current = data.averageValue()
    if (last != null && current != null) {
        val difference = (current - last).stripTrailingZeros()
        add("学分绩变化 " + (if (difference.signum() > 0) "+" else "") + difference.toPlainString())
    }
    val before = previous.rankPercent()
    if (before == null || pct == null) return@buildList
    val a = previous.getJSONArray("rank")
    val b = data.getJSONArray("rank")
    val delta = a.getInt(0) - b.getInt(0)
    add(when {
        delta > 0 -> "前进 $delta 名"
        delta < 0 -> "后退 ${-delta} 名"
        else -> "名次不变"
    })
    add(String.format(Locale.ROOT,"名次占比变化 %+.2f 个百分点",pct-before))
    if (a.getInt(1) != b.getInt(1)) add("人数变化 ${a.getInt(1)} → ${b.getInt(1)}，名次不宜直接比较")
}.joinToString(" · ")

internal data class GradePoint(val label: String, val rank: Int?, val total: Int?, val average: String?)
internal data class GradeChart(val title: String, val points: List<GradePoint>) {
    val ranks = points.count { it.rank != null } >= 2
    val averages = points.count { it.average != null } >= 2
}

internal fun gpaOverview(rows: List<JSONObject>, text: String, query: CampusQuery?, terms: List<String>): CampusAnswer {
    val compare = query?.operation == "compare" || "对比" in text || "比较" in text
    val trend = compare || query?.operation == "trend" || gpaTrend.containsMatchIn(text)
    val scope = when {
        "累计" in text || "累积" in text -> if (trend) "history" else "cumulative"
        "学年" in text -> "year"
        "学期" in text || terms.isNotEmpty() -> "semester"
        wantsGpaTrend(text) -> "semester"
        query?.scope == "history" || (query?.scope == "cumulative" && trend) -> "history"
        query?.scope == "year" -> "year"
        query?.scope == "semester" || trend -> "semester"
        else -> "cumulative"
    }
    val label = when (scope) {
        "history" -> "累计历史（按核实时间）"
        "year" -> "学年"
        "semester" -> "单学期"
        else -> "当前累计"
    }
    val values = if (scope == "history") gpaHistory(rows).map { point ->
        point.checked to point.data
    } else rows.filter { it.optString("scope") == scope }.mapNotNull { row ->
        val data = row.optJSONObject("data") ?: return@mapNotNull null
        val title = listOfNotNull(data.valueOfField("from"),data.valueOfField("to")).distinct().joinToString(" – ")
        title.ifBlank { label } to data
    }.sortedBy { termOrder(it.first) }
    val selected = when {
        scope != "semester" -> values
        terms.isNotEmpty() -> values.filter { (name,_) -> terms.any(name::startsWith) }
        Regex("近[两二2]个?学期").containsMatchIn(text) -> values.takeLast(2)
        else -> values
    }
    if (scope == "semester" && terms.isNotEmpty()) {
        val missing = terms.filter { t -> selected.none { it.first.startsWith(t) } }
        if (missing.isNotEmpty()) return CampusAnswer("缺失 ${missing.joinToString("、")} 的单学期记录，无法核实。")
    }
    if (selected.isEmpty()) return CampusAnswer("暂无已核实的${label}学分绩记录，不推算历史。")
    if (scope == "semester" && compare && terms.size == 1)
        return CampusAnswer("请再指定要对比的另一个学期。")
    val items = selected.mapIndexed { i,(title,data) ->
        val key = rows.firstOrNull { it.optJSONObject("data") === data }?.valueOfField("key")
        CampusItem(title,details(data,selected.getOrNull(i-1)?.second),watchId = key?.let { "$scope:$it" }.orEmpty())
    }
    val heading = buildString {
        append("$label · 学分绩与专业排名 · 名次占比为名次除以人数，越小越靠前")
        if (items.size == 1 && (trend || scope == "history")) append(" · 仅有一条记录，无法计算变化")
        if (items.size > 1) append(" · 按时间升序，与前一条已核实记录比较，缺失不补值")
        if (scope != "history") {
            val checked = rows.filter { row -> selected.any { it.second === row.optJSONObject("data") } }
                .mapNotNull { runCatching { parseApiInstant(it.getString("checkedAt")) }.getOrNull() }.minOrNull()
            append(" · 教务核实 ${checked?.let(stamp::format) ?: "时间未知"}")
        }
    }
    val chart = if (selected.size < 2) null else GradeChart(label,selected.map { (title,data) ->
        val rank = data.optJSONArray("rank")?.takeIf { schoolRank(data) != null }
        val average = data.averageValue()?.takeIf { it.toDouble().isFinite() }?.toPlainString()
        GradePoint(title,rank?.getInt(0),rank?.getInt(1),average)
    }).takeIf { it.ranks || it.averages }
    return CampusAnswer(heading,items,chart = chart)
}
