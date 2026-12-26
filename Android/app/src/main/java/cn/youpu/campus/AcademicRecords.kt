package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

internal fun JSONObject.valueOfField(key: String): String? =
    if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }

private val datePart = Regex("""(\d{4})[年/-](\d{1,2})[月/-](\d{1,2})""")
private val examTime = DateTimeFormatter.ofPattern("H:mm").withResolverStyle(java.time.format.ResolverStyle.STRICT)
internal class ExamEntry(val data: JSONObject) {
    val raw = data.valueOfField("考试具体时间")
    private val date = datePart.find(raw.orEmpty())?.destructured?.let { (y, m, d) ->
        runCatching { LocalDate.of(y.toInt(), m.toInt(), d.toInt()) }.getOrNull()
    }
    private fun time(key: String) = data.valueOfField(key)?.let {
        runCatching { date?.atTime(LocalTime.parse(it, examTime)) }.getOrNull()
    }
    val start = time("start")
    val end = time("end")
    fun group(now: LocalDateTime) = when {
        data.optBoolean("pending") || start == null || end == null || end <= start -> "时间待定"
        end <= now -> "已结束"
        else -> "待考试"
    }
    fun countdown(now: LocalDateTime): String {
        if (group(now) != "待考试") return ""
        val seconds = Duration.between(now, start).seconds
        return when {
            seconds <= 0 -> "进行中"
            seconds < 3600 -> "还有 ${(seconds + 59) / 60} 分钟"
            seconds < 86400 -> "还有 ${seconds / 3600} 小时"
            else -> "还有 ${seconds / 86400} 天"
        }
    }
}

internal fun roomWeekTitle(number: Int, dates: List<String>): String {
    val fallback = "第${number}周 · 日期待核实"
    if (dates.size != 7) return fallback
    val first = runCatching { java.time.MonthDay.parse("--" + dates.first().replace('/', '-')) }.getOrNull() ?: return fallback
    val last = runCatching { java.time.MonthDay.parse("--" + dates.last().replace('/', '-')) }.getOrNull() ?: return fallback
    val month = if (last.month == first.month) "" else "${last.monthValue}月"
    return "${first.monthValue}月${first.dayOfMonth}日–$month${last.dayOfMonth}日 · 第${number}周"
}

// 服务端一周七列，每列为可用大节（1,2 至 11,12）。不拆成可独立预约的小节。
private val buildingPrefix = Regex("^([A-Z])楼[-－ ]*")
private val roomNumber = Regex("(?<![0-9])([1-9])[0-9]{2}(?![0-9])")
private val floorName = Regex("([一二三四五六七八九1-9])楼")
internal const val FLOOR_NAMES = "其一二三四五六七八九"

internal class RoomEntry(row: JSONObject) {
    val building = row.optString("building")
    val name = row.optString("room")
    val ambiguous = row.optBoolean("ambiguous")
    // 校方同一筛选项可能包含其他楼号。保留原名供详情核对。
    private val prefix = buildingPrefix.find(name)
    val block = prefix?.let { it.groupValues[1] + "楼" } ?: building
    val shortName = prefix?.let { it.groupValues[1] + name.removePrefix(it.value) } ?: name
    val floor = floorName.find(name)?.groupValues?.get(1)?.let {
        it.toIntOrNull() ?: FLOOR_NAMES.indexOf(it)
    } ?: roomNumber.find(name)?.groupValues?.get(1)?.toInt() ?: 0
    private val raw = row.optJSONArray("availableMondayToSunday")
    fun known(day: Int): Boolean {
        val slots = raw?.optJSONArray(day) ?: return false
        return (0 until slots.length()).all { i -> (1..6).any { slots.optString(i) == "${it*2-1},${it*2}" } }
    }
    val days = List(7) { index ->
        val slots = raw?.optJSONArray(index)
        (1..6).filter { slot ->
            slots != null && (0 until slots.length()).any { slots.optString(it) == "${slot * 2 - 1},${slot * 2}" }
        }
    }
    fun available(day: Int, selection: IntRange) =
        known(day) && days[day].isNotEmpty() && selection.all { it in days[day] }
}

internal fun roomGrid(rows: List<RoomEntry>, block: String, floor: Int, search: String, slots: IntRange, day: Int) =
    rows.filter { room ->
        val selected = if (search.isBlank()) room.block == block && room.floor == floor
            else listOf(room.name, room.shortName, room.building).any { it.contains(search.trim(), true) }
        selected && (slots.isEmpty() || room.available(day, slots))
    }.sortedBy { it.shortName }

internal fun roomEntries(array: JSONArray) = array.objects().map(::RoomEntry)
internal fun toggleRange(range: IntRange, slot: Int) = when {
    range.isEmpty() -> slot..slot
    slot !in range -> minOf(slot, range.first)..maxOf(slot, range.last)
    slot == range.last -> range.first until slot
    else -> slot + 1..range.last
}

internal fun schoolRank(summary: JSONObject): String? {
    val rank = summary.optJSONArray("rank") ?: return null
    val place = rank.optInt(0)
    val total = rank.optInt(1)
    return if (place in 1..total) "$place / $total" else null
}

internal fun termOrder(term: String): Int {
    val year = term.take(4).toIntOrNull() ?: return 0
    return year * 3 + "春夏秋".indexOf(term.getOrNull(4) ?: ' ')
}

internal class TrendPoint(val term: String, val value: Double, val label: String)

internal fun trendPoints(terms: List<JSONObject>, rank: Boolean) = terms.mapNotNull { row ->
    val term = row.valueOfField("from") ?: return@mapNotNull null
    if (rank) {
        if (schoolRank(row) == null) return@mapNotNull null
        val place = row.getJSONArray("rank").getInt(0)
        TrendPoint(term, place.toDouble(), "第${place}名")
    } else {
        val label = row.valueOfField("average_text") ?: row.valueOfField("average") ?: return@mapNotNull null
        val value = row.optDouble("average", label.toDoubleOrNull() ?: Double.NaN)
        if (value.isFinite()) TrendPoint(term, value, label) else null
    }
}

internal class ScoreEntry(val term: String, val kind: String, val course: JSONObject, key: String = "") {
    val rowKey = key.takeIf { it.isNotEmpty() }?.let { Triple(term,kind,it) }
    val name = course.optString("课程名称")
    val flag = course.valueOfField("是否考试课") ?: "未知"
    fun matches(semester: String?, search: String, examOnly: Boolean) =
        (semester == null || semester == term) && name.contains(search.trim(), ignoreCase = true) &&
            (!examOnly || flag == "是")
}

internal fun scoreEntries(array: JSONArray) = array.objects().mapNotNull { row ->
    val data = row.optJSONObject("data") ?: return@mapNotNull null
    val course = data.optJSONObject("course") ?: return@mapNotNull null
    ScoreEntry(row.optString("scope"), data.optString("kind").removeSuffix("成绩查询"), course, row.optString("key"))
}.sortedByDescending { termOrder(it.term) }
