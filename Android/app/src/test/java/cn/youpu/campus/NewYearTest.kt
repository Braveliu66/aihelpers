package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class NewYearTest {
    private val midnight = ZonedDateTime.parse("2027-01-01T00:00:00+08:00[Asia/Shanghai]")

    @Test fun noPreviewBeforeLocalMidnight() {
        val eve = midnight.minusDays(1).toLocalDate()
        assertNull(eve.minusDays(1).fireworksYear())
        assertNull(eve.fireworksYear())
        assertNull(midnight.minusNanos(1).toLocalDate().fireworksYear())
        assertFalse(eve.autoFireworks(2026))
        assertTrue(eve.plusDays(1).autoFireworks(2026))
        assertFalse(eve.plusDays(1).autoFireworks(2027))
        assertEquals(2027, eve.plusDays(1).fireworksYear())
        assertNull(eve.plusDays(2).fireworksYear())
        assertTrue(LocalDate.of(2028, 1, 1).autoFireworks(2027))
    }

    @Test fun alertOnceAtMidnightWithOneHourForDelayedDelivery() {
        assertFalse(midnight.minusNanos(1).newYearAlertDue(2026))
        assertTrue(midnight.newYearAlertDue(2026))
        assertFalse(midnight.newYearAlertDue(2027))
        assertTrue(midnight.plusMinutes(59).newYearAlertDue(2026))
        assertFalse(midnight.plusHours(1).newYearAlertDue(2026))
        assertFalse(midnight.plusDays(1).newYearAlertDue(2026))
    }

    @Test fun midnightFollowsLocalTimeAndSchedulesTheNextYearAfterDelivery() {
        val west = midnight.withZoneSameInstant(ZoneId.of("America/New_York"))
        assertFalse(west.newYearAlertDue(2026))
        assertEquals(midnight, midnight.minusSeconds(1).nextNewYear())
        assertEquals(midnight.plusYears(1), midnight.nextNewYear())
        assertEquals(midnight.toInstant().plusSeconds(13 * 3600L), west.nextNewYear().toInstant())
        assertNull(LocalDate.of(2028, 12, 31).fireworksYear())
    }
}
