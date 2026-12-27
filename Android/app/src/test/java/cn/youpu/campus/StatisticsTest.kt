package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class StatisticsTest {
    private val day = LocalDate.of(2026, 12, 31)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val midnight = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    @Test fun splitUsageAcrossYearWithoutCountingASecondVisit() {
        val rows = UsageSpan("首页", midnight - 15000, 40000, 1, 1).split(zone)
        assertEquals(listOf(day,day.plusDays(1)),rows.map { it.day })
        assertEquals(listOf(23,0),rows.map { it.hour })
        assertEquals(listOf(15000L,25000L),rows.map { it.ms })
        assertEquals(listOf(1,0),rows.map { it.visits })
        assertEquals(1,rows.sumOf { it.opens })
    }

    @Test fun appOpenIsDistinctFromRotationWindowFocusAndTimerNavigation() {
        val visits = UsageVisits()
        visits.start("main")
        assertEquals(1,visits.enter("首页",0).opens)
        assertEquals(0,visits.enter("首页",1).visits)
        visits.stop("main",true)
        visits.start("rotated")
        assertEquals(0,visits.enter("首页",2).visits)
        visits.start("timer")
        visits.stop("rotated",false)
        val timer=visits.enter("番茄专注",3)
        assertEquals(1,timer.visits)
        assertEquals(0,timer.opens)
        visits.stop("timer",false)
        visits.start("timer")
        assertEquals(1,visits.enter("番茄专注",4).opens)
    }

    @Test fun fractionalDaylightSavingRollbackPreservesElapsedTime() {
        val start = Instant.parse("2026-04-04T14:55:00Z").toEpochMilli()
        val rows = UsageSpan("首页",start,40*60000L,1,1).split(ZoneId.of("Australia/Lord_Howe"))
        assertEquals(40*60000L,rows.sumOf { it.ms })
        assertTrue(rows.all { it.ms>0 })
        assertEquals(1,rows.sumOf { it.visits })
    }

    @Test fun nonNumericScoresDoNotBecomeFailedCourses() {
        assertEquals("其他",gradeBand(null))
        assertEquals("其他",gradeBand("优秀"))
        assertEquals("其他",gradeBand("101"))
        assertEquals("<60",gradeBand("59.5"))
        assertEquals("60–69",gradeBand("60"))
        assertEquals("90+",gradeBand("100"))
    }

    @Test fun planRateAndWorkDoneUseDifferentDates() {
        val plan = listOf(LocalTask("a","A",day,midnight),LocalTask("b","B",day,null))
        val tasks = taskDays(plan,zone)
        assertEquals(2,tasks.getValue(day).planned)
        assertEquals(1,tasks.getValue(day).finished)
        assertEquals(0,tasks.getValue(day).done)
        assertEquals(1,tasks.getValue(day.plusDays(1)).done)
        assertEquals(0, taskDays(plan.map { it.mark(false,0) },zone).getValue(day).finished)
        val legacy = taskDays(plan.map { it.copy(finished = 0L) }, zone)
        assertEquals(plan.size, legacy.getValue(day).finished)
        assertEquals(0, legacy.values.sumOf { it.done })
    }

    @Test fun calendarBoundsAndStreaks() {
        val leap = LocalDate.of(2024,2,29)
        assertEquals(29,statPeriod("月",leap).days)
        assertEquals(366,statPeriod("年",leap).days)
        assertEquals(DayOfWeek.MONDAY,statPeriod("周",leap).first.dayOfWeek)
        assertEquals(2, longestRun(listOf(leap,leap.minusDays(1),leap.minusDays(3))))
    }
}
