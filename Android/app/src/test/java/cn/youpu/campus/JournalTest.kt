package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class JournalTest {
    private val day = LocalDate.of(2026, 12, 31)

    @Test fun oneFieldIsEnoughButBlankTextIsNot() {
        assertFalse(Entry(win = "  \n").hasContent())
        assertTrue(Entry(mood = 1).hasContent())
        assertTrue(Entry(feelings = setOf("平静")).hasContent())
        assertTrue(Entry(done = 0).hasContent())
        assertTrue(Entry(next = "读书").hasContent())
    }

    @Test fun selectingTitlesDoesNotOptInToOtherData() {
        val task = LocalTask("a", "数学", day)
        val entry = Entry().toggle(task)
        assertEquals(mapOf("a" to "数学"), entry.titles)
        assertNull(entry.focus)
        assertNull(entry.done)
        assertEquals("数学", entry.titles[task.copy(title = "物理").id])
        assertFalse(entry.toggle(task).hasContent())
    }

    @Test fun completionIsIdempotentAndCarriesOverOnlyWhileOpen() {
        val task = LocalTask("id", "数学", day)
        assertFalse(task.visible(day.minusDays(1)))
        assertTrue(task.visible(day.plusDays(2)))
        val done = task.mark(true, 123)
        assertEquals(123L, done.mark(true, 456).finished)
        assertTrue(done.visible(day))
        assertFalse(done.visible(day.plusDays(1)))
        assertNull(done.mark(false, 456).finished)
    }

    @Test fun deadlinesOnlyOmitTheDateForToday() {
        val evening = day.atTime(18, 5)
        assertEquals("18:05", taskDeadlineLabel(evening, day))
        assertEquals("12/30 18:05", taskDeadlineLabel(evening.minusDays(1), day))
        assertEquals("2027/1/1 18:05", taskDeadlineLabel(evening.plusDays(1), day))
    }

    @Test fun tomorrowBelongsToTheReviewDateAndRequiresExplicitCurrentTarget() {
        assertEquals(LocalDate.of(2027, 1, 1), tomorrowFor(day, day))
        assertEquals(day.plusDays(1), tomorrowFor(day, day.plusDays(1)))
        assertNull(tomorrowFor(day, day.plusDays(2)))
    }

    @Test fun splitAcrossMidnightAndOnlyCountCompletedRoundsOnce() {
        val zone = ZoneId.of("Asia/Shanghai")
        val midnight = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val focus = FocusRecord(midnight+60000, true, listOf(Span(midnight-60000,120000)))
        val partial = FocusRecord(midnight+90000, false, listOf(Span(midnight+60000,30000)))
        val days = totals(listOf(focus,partial),zone)
        assertEquals(DayTotal(60000,0), days[day])
        assertEquals(DayTotal(90000,1), days[day.plusDays(1)])
    }
}
