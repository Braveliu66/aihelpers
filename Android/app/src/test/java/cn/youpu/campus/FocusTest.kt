package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class FocusTest {
    private val start = Instant.parse("2026-01-01T23:59:30Z").toEpochMilli()
    private fun at(s: Int) = Moment(start + s * 1000L, s * 1000L, 1)
    private val t = FocusTimer(FocusPrefs(focus = 1, short = 1, long = 2, every = 2))

    @Test fun singleStopsAfterBreakAndCountsAcrossStarts() {
        t.act(Action.START, at(0))
        assertTrue(t.act(Action.CHECK, at(60)).single().complete)
        assertEquals(Phase.SHORT, t.phase)
        assertTrue(t.act(Action.CHECK, at(120)).isEmpty())
        assertEquals(Status.IDLE, t.status)
        t.act(Action.START, at(121))
        t.act(Action.CHECK, at(181))
        assertEquals(Phase.LONG, t.phase)
        t.act(Action.SKIP, at(182))
        assertEquals(Status.IDLE, t.status)
    }

    @Test fun delayedGroupAndDuplicateAlarm() {
        t.prefs = t.prefs.copy(mode = Mode.GROUP)
        t.act(Action.START, at(0))
        assertEquals(2, t.act(Action.CHECK, at(600)).size)
        assertEquals(Status.IDLE, t.status)
        assertTrue(t.act(Action.CHECK, at(600)).isEmpty())
    }

    @Test fun manualWaitAndSkip() {
        t.prefs = t.prefs.copy(mode = Mode.MANUAL)
        t.act(Action.START, at(0))
        t.act(Action.CHECK, at(1000))
        assertEquals(Status.WAIT, t.status)
        assertEquals(Phase.SHORT, t.phase)
        t.act(Action.SKIP, at(1001))
        assertEquals(Phase.FOCUS, t.phase)
        assertEquals(Status.WAIT, t.status)
    }

    @Test fun pausedMidnightAndEarlyFinish() {
        t.act(Action.START, at(0))
        t.act(Action.PAUSE, at(20))
        t.act(Action.RESUME, at(50))
        val record = t.act(Action.STOP, at(65)).single()
        assertFalse(record.complete)
        val days = totals(listOf(record), ZoneOffset.UTC)
        assertEquals(20000L, days.getValue(LocalDate.parse("2026-01-01")).ms)
        assertEquals(15000L, days.getValue(LocalDate.parse("2026-01-02")).ms)
        assertEquals(0, t.rounds)
    }

    @Test fun changedSettingsAndMonotonicTime() {
        t.act(Action.START, at(0))
        t.prefs = t.prefs.copy(focus = 10, short = 3)
        assertEquals(40000L, t.left(at(20).copy(wall = start + 1000000)))
        val r = t.act(Action.CHECK, at(70).copy(boot = 2, elapsed = 5000)).single()
        assertEquals(170000L, t.left(at(70).copy(boot = 2, elapsed = 5000)))
        assertEquals(1, totals(listOf(r), ZoneOffset.UTC).getValue(LocalDate.parse("2026-01-02")).count)
    }
}
