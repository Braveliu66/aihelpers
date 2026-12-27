package cn.youpu.campus

import android.icu.util.ChineseCalendar
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

internal fun taskActive(doc: JSONObject) = doc.optString("kind") != "folder" &&
    !doc.optBoolean("purged") && doc.optLong("removed") == 0L &&
    !doc.optBoolean("done") && !doc.optBoolean("abandoned")

private fun taskReady(doc: JSONObject, now: LocalDateTime): Boolean {
    val start = doc.optString("available").ifBlank { doc.getString("date") }
    return if ('T' in start) LocalDateTime.parse(start) <= now else LocalDate.parse(start) <= now.toLocalDate()
}

internal fun taskWait(doc: JSONObject, all: List<JSONObject>, now: LocalDateTime = LocalDateTime.now()): String =
    taskWait(doc,now) { id -> all.firstOrNull { it.optString("id") == id } }

private fun taskWait(doc: JSONObject, now: LocalDateTime, find: (String) -> JSONObject?): String {
    if (doc.optBoolean("paused")) return "已暂停"
    val parents = doc.optJSONArray("parents")
    val waiting = buildList {
        if (parents != null) for (i in 0 until parents.length()) {
            val parent = find(parents.getString(i)) ?: continue
            if (!taskActive(parent)) continue
            if (parent.optString("repeat").isNotBlank() && (parent.optJSONArray("history")?.length() ?: 0) > 0 &&
                !taskReady(parent, now) && !parent.optBoolean("paused")) continue
            add(parent.getString("title"))
        }
    }
    if (waiting.isNotEmpty()) return if (waiting.size == 1) "等待 " + waiting.first() else "等待 ${waiting.size} 项"
    return if (taskReady(doc,now)) "" else doc.optString("available").ifBlank { doc.getString("date") }
        .replace('T',' ') + " 起可做"
}

internal fun nextTaskDocs(all: List<JSONObject>, now: LocalDateTime = LocalDateTime.now()): List<JSONObject> {
    val byId = all.associateBy { it.getString("id") }
    return all.filter { taskActive(it) && taskWait(it,now,byId::get).isEmpty() }
        .sortedWith(compareBy<JSONObject> { it.optString("deadline").ifBlank { "~" } }
            .thenByDescending { it.optInt("priority",1) }.thenBy { it.optDouble("order",0.0) })
}

// 同时检查文件夹层级和事项前置，按入度逐层消去，避免长链递归。
internal fun taskCycle(all: List<JSONObject>): Boolean {
    val degrees = all.associate { it.getString("id") to 0 }.toMutableMap()
    val following = mutableMapOf<String,MutableList<String>>()
    for (doc in all) {
        val id = doc.getString("id")
        fun edge(pre: String) {
            if (pre !in degrees) return
            following.getOrPut(pre) { mutableListOf() }.add(id)
            degrees[id] = degrees.getValue(id) + 1
        }
        edge(doc.optString("folder"))
        doc.optJSONArray("parents")?.let { for (i in 0 until it.length()) edge(it.getString(i)) }
    }
    val ready = ArrayDeque(degrees.filterValues { it == 0 }.keys)
    while (ready.isNotEmpty()) {
        val id = ready.removeFirst()
        degrees.remove(id)
        for (next in following[id].orEmpty()) {
            val left = degrees.getValue(next) - 1
            if (left == 0) ready.addLast(next)
            degrees[next] = left
        }
    }
    return degrees.isNotEmpty()
}

// ChineseLunisolarCalendar 1901–2100. A–L 为正月至腊月，大写 30 天，小写 29 天，闰月重复字母。
private val lunarYears by lazy {
    val stream = JournalStore::class.java.getResourceAsStream("/lunar-years.json")
    JSONArray(checkNotNull(stream).bufferedReader().use { it.readText() })
}

private fun nextLunarDate(date: LocalDate): LocalDate {
    var start = LocalDate.of(1901, 2, 19)
    var target: Char? = null
    var offset = 0L
    for (year in 0 until lunarYears.length()) {
        val nextYear = target != null
        for (month in lunarYears.getString(year)) {
            val length = if (month.isUpperCase()) 30L else 29L
            val next = start.plusDays(length)
            if (target == null && date >= start && date < next) {
                target = month.lowercaseChar()
                offset = ChronoUnit.DAYS.between(start, date)
            } else if (nextYear && month.lowercaseChar() == target) {
                return start.plusDays(minOf(offset, length - 1))
            }
            start = next
        }
    }

    val calendar = ChineseCalendar()
    fun lunar(d: LocalDate): Pair<Int, Int> {
        calendar.timeInMillis = d.atTime(12,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return calendar.get(ChineseCalendar.MONTH) to calendar.get(ChineseCalendar.DAY_OF_MONTH)
    }
    val fallback = lunar(date)
    return (320L..1500L).asSequence().map(date::plusDays).first { lunar(it) == fallback }
}

private fun advanceTask(doc: JSONObject, date: LocalDate): LocalDate = when (doc.optString("repeat")) {
    "每周" -> date.plusWeeks(1)
    "单周", "双周", "每两周" -> date.plusWeeks(2)
    "每月" -> date.plusMonths(1)
    "每年" -> date.plusYears(1)
    "农历每年" -> nextLunarDate(date)
    "自定义" -> date.plusDays(doc.optLong("interval",1).coerceAtLeast(1))
    "工作日", "调休工作日" -> {
        val exceptions = if (doc.optString("repeat") == "调休工作日")
            doc.optString("exceptions").split(Regex("[,，\\s]+")).toSet() else emptySet()
        generateSequence(date.plusDays(1)) { it.plusDays(1) }.first {
            "+$it" in exceptions || "-$it" !in exceptions && it.dayOfWeek < DayOfWeek.SATURDAY
        }
    }
    else -> date.plusDays(1)
}

private val periodFields = listOf("date","deadline","available","start","end")

internal fun taskFinish(doc: JSONObject, skip: Boolean = false, now: LocalDateTime = LocalDateTime.now()): JSONObject {
    if (doc.optBoolean("done") || doc.optBoolean("abandoned")) return taskUndo(doc)
    val result = JSONObject(doc.toString()).put("paused",false)
    val stamp = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    fun close() = result.put("done",true).put("finished",stamp)
    if (doc.optString("repeat").isBlank()) return close()
    val event = JSONObject().put("at",stamp).put("skip",skip)
    for (field in periodFields) event.put(field,doc.opt(field))
    result.put("history",(result.optJSONArray("history") ?: JSONArray()).put(event))
    val date = LocalDate.parse(doc.optString("deadline").ifBlank { doc.getString("date") }.take(10))
    val until = doc.optString("until").takeIf { it.isNotBlank() }?.let(LocalDate::parse)
    var next = advanceTask(doc,date)
    while (next < now.toLocalDate() && (until == null || next <= until)) next = advanceTask(doc,next)
    if (until != null && next > until) return close()
    val delta = ChronoUnit.DAYS.between(date,next)
    for (field in periodFields) {
        val value = doc.optString(field)
        if (value.isNotBlank()) result.put(field,LocalDate.parse(value.take(10)).plusDays(delta).toString() + value.drop(10))
    }
    return result
}

internal fun taskUndo(doc: JSONObject): JSONObject {
    val result = JSONObject(doc.toString()).put("done",false)
    result.remove("finished")
    if (doc.optBoolean("abandoned")) return result.put("abandoned",false)
    val history = result.optJSONArray("history") ?: return result
    if (history.length() == 0) return result
    val last = history.remove(history.length() - 1) as JSONObject
    for (key in periodFields) if (key !in listOf("start","end") || last.has(key)) result.put(key,last.opt(key))
    return result
}

internal fun quickTask(raw: String, folders: List<JSONObject>, folder: String? = null,
                       today: LocalDate = LocalDate.now()): JSONObject {
    val doc = JSONObject().put("id",UUID.randomUUID().toString()).put("done",false).put("folder",folder)
    val tags = JSONArray()
    var title = Regex("#([^\\s#@]+)").replace(raw) { tags.put(it.groupValues[1]); "" }
    title = Regex("@([^\\s#@]+)").replace(title) { match ->
        val f = folders.firstOrNull { it.optString("title") == match.groupValues[1] }
        if (f == null) match.value else { doc.put("folder",f.getString("id")); "" }
    }
    Regex("每天|每周|每月|每年").find(title)?.let { doc.put("repeat",it.value); title = title.removeRange(it.range) }
    var day = today
    Regex("今天|明天|后天").find(title)?.let {
        day = day.plusDays(listOf("今天","明天","后天").indexOf(it.value).toLong())
        title = title.removeRange(it.range)
    }
    Regex("(上午|下午|晚上|早上)?(\\d{1,2})(?:点|:|：)(\\d{1,2}|半)?分?").find(title)?.let {
        val (period,h,m) = it.destructured
        var hour = h.toInt()
        if ((period == "下午" || period == "晚上") && hour < 12) hour += 12
        val minute = if (m == "半") 30 else m.toIntOrNull() ?: 0
        if (hour <= 23 && minute <= 59) {
            doc.put("deadline",day.atTime(hour,minute).toString())
            title = title.removeRange(it.range)
        }
    }
    return doc.put("date",day.toString()).put("title",title.trim()).put("tags",tags)
}

internal fun taskSame(a: Any?, b: Any?): Boolean = when {
    a is JSONObject && b is JSONObject -> a.length() == b.length() &&
        a.keys().asSequence().all { b.has(it) && taskSame(a.opt(it),b.opt(it)) }
    a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { taskSame(a.opt(it),b.opt(it)) }
    a is Number && b is Number -> a.toDouble() == b.toDouble()
    else -> a == b
}

internal fun taskCombine(base: JSONObject?, local: JSONObject, remote: JSONObject): JSONObject? {
    if (taskSame(local,remote) || taskSame(local,base)) return remote
    if (taskSame(remote,base)) return local
    if (base == null || local.optLong("removed") != remote.optLong("removed") ||
        local.optBoolean("purged") || remote.optBoolean("purged")) return null
    val result = JSONObject(remote.toString())
    for (key in (base.keys().asSequence() + local.keys().asSequence()).distinct()) {
        val before = base.opt(key)
        val modified = local.opt(key)
        if (taskSame(before,modified)) continue
        if (!taskSame(remote.opt(key),before) && !taskSame(remote.opt(key),modified)) return null
        result.put(key,modified)
    }
    return result
}
