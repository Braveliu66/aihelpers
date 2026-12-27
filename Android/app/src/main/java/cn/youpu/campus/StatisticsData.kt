package cn.youpu.campus

import java.time.*
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

internal data class StatRange(val first: LocalDate, val last: LocalDate) {
    val days = ChronoUnit.DAYS.between(first,last).toInt()+1
    operator fun contains(day: LocalDate) = day >= first && day <= last
    fun dates() = List(days) { first.plusDays(it.toLong()) }
    fun previous() = StatRange(first.minusDays(days.toLong()),first.minusDays(1))
    fun buckets(): List<StatRange> {
        if (days <= 62) return dates().map { StatRange(it,it) }
        return buildList {
            var start = first
            while (start <= last) {
                val end = minOf(start.with(TemporalAdjusters.lastDayOfMonth()),last)
                add(StatRange(start,end))
                start = end.plusDays(1)
            }
        }
    }
    val label get() = if (days == 1) "$first" else "${first.year}年 ${first.monthValue}月"
}

internal fun statPeriod(mode: String, day: LocalDate): StatRange = when (mode) {
    "周" -> day.with(DayOfWeek.MONDAY).let { StatRange(it,it.plusDays(6)) }
    "月" -> StatRange(day.withDayOfMonth(1),day.with(TemporalAdjusters.lastDayOfMonth()))
    "年" -> StatRange(day.withDayOfYear(1),day.with(TemporalAdjusters.lastDayOfYear()))
    else -> StatRange(day,day)
}

internal fun longestRun(days: Collection<LocalDate>): Int {
    var best = 0
    var length = 0
    var last: LocalDate? = null
    for (date in days.toSortedSet()) {
        length = if (last?.plusDays(1) == date) length+1 else 1
        best = maxOf(best,length)
        last = date
    }
    return best
}

internal data class TaskDay(var planned:Int=0, var finished:Int=0, var done:Int=0, var overdue:Int=0)
internal fun taskDays(tasks: List<LocalTask>, zone: ZoneId, now: Long = System.currentTimeMillis()): Map<LocalDate,TaskDay> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val result = mutableMapOf<LocalDate,TaskDay>()
    for (task in tasks) {
        val plan = result.getOrPut(task.date) { TaskDay() }
        plan.planned++
        if (task.finished != null) {
            plan.finished++
            if (task.finished == 0L) continue // 旧网页仅有完成标记，不能推断打卡日期。
            val day = Instant.ofEpochMilli(task.finished).atZone(zone).toLocalDate()
            result.getOrPut(day) { TaskDay() }.done++
        } else if (task.deadline?.let { it < now } ?: (task.date < today)) plan.overdue++
    }
    return result
}

// 汇总只取日期与完成状态。查看某天的完成明细时才解密当天标题。
internal fun JournalStore.taskStats(zone: ZoneId) = readableDatabase.rawQuery(
    "SELECT day,finished,deadline FROM task_work",null).use { c ->
    taskDays(buildList {
        while (c.moveToNext()) add(LocalTask("","",LocalDate.parse(c.getString(0)),
            if (c.isNull(1)) null else c.getLong(1),if (c.isNull(2)) null else c.getLong(2)))
    },zone)
}

internal data class StudyData(
    val records: List<FocusRecord>, val focus: Map<LocalDate,DayTotal>,
    val tasks: Map<LocalDate,TaskDay>, val reviews: Set<LocalDate>, val goals: List<AgentGoal>
) {
    fun duration(range: StatRange) = range.dates().sumOf { focus[it]?.ms ?: 0L }
    fun done(range: StatRange) = range.dates().sumOf { tasks[it]?.done ?: 0 }
    fun activity(day: LocalDate) = listOf((focus[day]?.ms ?: 0L)>0L, (tasks[day]?.done ?: 0)>0, day in reviews).count { it }
    fun summary(day: LocalDate) = StatPoint(day.toString(), activity(day).toDouble(),
        "专注 ${durationText(focus[day]?.ms ?: 0L)} · 完成 ${tasks[day]?.done ?: 0} 项",
        listOf(if (day in reviews) "已复盘" else "未复盘"))
}

internal fun StatRange.chartDuration(ms: (LocalDate)->Long) = buckets().map { period ->
    val total = period.dates().sumOf(ms)
    StatPoint(period.label,total.toDouble(),durationText(total))
}
