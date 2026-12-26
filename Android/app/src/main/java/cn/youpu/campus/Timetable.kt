package cn.youpu.campus

import org.json.JSONArray
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class Lesson(val name: String, val day: Int, val slot: Int, val teacher: String, val room: String)
data class Week(val number: Int, val term: String, val checked: String, val lessons: List<Lesson>,
           val dates: List<String> = emptyList()) {
    val range = if (dates.size == 7) "${dates.first()} – ${dates.last()}" else null
    fun at(day: Int, slot: Int) = lessons.filter { it.day == day && it.slot == slot }
}

fun weekNumber(label: String): Int? = Regex("第(\\d+)周").matchEntire(label)
    ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..53 }

fun parseWeeks(raw: String, term: String): List<Week> {
    val records = JSONArray(raw)
    val weeks = mutableListOf<Week>()
    for (i in 0 until records.length()) {
        val row = records.getJSONObject(i)
        if (row.getString("scope") != term || row.getString("key") == "total") continue
        val data = row.getJSONObject("data")
        val number = requireNotNull(weekNumber(data.getString("week")))
        require(data.getString("term") == term && data.getString("week") == row.getString("key"))
        val checked = OffsetDateTime.parse(row.getString("checkedAt")).atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        val entries = data.getJSONArray("entries")
        val lessons = mutableListOf<Lesson>()
        for (j in 0 until entries.length()) {
            val entry = entries.getJSONObject(j)
            val day = entry.getInt("day")
            val slot = (1..6).single { entry.getString("period") == "${it*2-1}-${it*2}" }
            val name = entry.getString("name")
            require(day in 1..7 && name.isNotBlank())
            val sessions = entry.getJSONArray("sessions")
            for (s in 0 until sessions.length()) {
                val detail = sessions.getJSONObject(s)
                lessons += Lesson(name, day, slot, detail.optString("teacher"), detail.optString("place"))
            }
            require(sessions.length() > 0)
        }
        val dates = data.optJSONArray("dates")?.let { values ->
            require(values.length() == 7)
            List(7) { values.getString(it) }
        }.orEmpty()
        weeks += Week(number, term, checked, lessons, dates)
    }
    require(weeks.isNotEmpty() && weeks.distinctBy { it.number }.size == weeks.size)
    return weeks.sortedBy { it.number }
}

// 学校周表提供 MM/dd。日期不匹配时沿用同学期最近确认的周次，不推算学期边界。
internal fun savedWeek(weeks: List<Week>, today: String, previous: Int): Int =
    weeks.singleOrNull { today in it.dates }?.number
        ?: weeks.firstOrNull { it.number == previous }?.number
        ?: weeks.first().number
