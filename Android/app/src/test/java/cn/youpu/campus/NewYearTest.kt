package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class NewYearTest {
    private val midnight = ZonedDateTime.parse("2027-01-01T00:00:00+08:00[Asia/Shanghai]")

    @Test fun evePreviewDoesNotConsumeMidnightShow() {
        val eve = midnight.minusDays(1).toLocalDate()
        assertNull(eve.minusDays(1).fireworksYear())
        assertEquals(2027, eve.fireworksYear())
        assertEquals(2027, midnight.minusNanos(1).toLocalDate().fireworksYear())
        assertFalse(eve.autoFireworks(2026))
        assertTrue(eve.plusDays(1).autoFireworks(2026))
        assertFalse(eve.plusDays(1).autoFireworks(2027))
        assertEquals(2027, eve.plusDays(1).fireworksYear())
        assertNull(eve.plusDays(2).fireworksYear())
        assertTrue(LocalDate.of(2028, 1, 1).autoFireworks(2027))
    }

    @Test fun endingEvePreviewCannotCloseMidnightFireworks() {
        val eve = midnight.minusDays(1).toLocalDate()
        val state = NewYearState()
        state.today = eve
        state.playing = true
        state.today = eve.plusDays(1)
        state.close(eve)
        assertTrue(state.playing)
        state.close(state.today)
        assertFalse(state.playing)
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
        assertEquals(2029, LocalDate.of(2028, 12, 31).fireworksYear())
    }

    @Test fun countdownRoundsUpAndStopsAtLocalMidnight() {
        assertEquals("24:00:00", midnight.minusDays(1).countdownTo(2027))
        assertEquals("01:02:03", midnight.minusSeconds(3723).countdownTo(2027))
        assertEquals("00:00:01", midnight.minusNanos(1).countdownTo(2027))
        assertEquals("13:00:00", midnight.withZoneSameInstant(ZoneId.of("America/New_York")).countdownTo(2027))
        assertEquals("00:00:00", midnight.countdownTo(2027))
    }

    @Test fun consecutiveWishesAreDifferent() {
        var current: String? = null
        repeat(12) {
            val next = nextNewYearWish(current)
            assertTrue(next.isNotBlank())
            assertNotEquals(current, next)
            current = next
        }
    }
}
