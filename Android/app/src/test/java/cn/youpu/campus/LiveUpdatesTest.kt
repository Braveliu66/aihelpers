package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class LiveUpdatesTest {
    @Test fun revisionsAreScopedAndReadyReconcilesAll() {
        val one = LiveUpdates("one")
        val two = LiveUpdates("two")
        one.accept("ready")
        one.accept("market")
        one.accept("unknown")
        assertEquals(2, one.revision("market"))
        assertEquals(1, one.revision("market", includeReady = false))
        assertEquals(1, one.revision("friendship"))
        assertEquals(0, two.revision("market"))
        one.accept("ready")
        assertEquals(3, one.revision("market"))
        assertEquals(1, one.revision("market", includeReady = false))
        assertEquals(2, one.revision("academic"))
        assertEquals(0, one.revision("market_message", includeReady = false))
        one.accept("market_message")
        assertEquals(1, one.revision("market_message", includeReady = false))
        assertEquals(4, one.revision("market"))
    }

    @Test fun delayIsBoundedAndAuthFailureStops() {
        assertEquals(2_000L, liveRetry(0, null))
        assertEquals(60_000L, liveRetry(100, 503))
        assertEquals(60_000L, liveRetry(0, 429))
        assertNull(liveRetry(0, 401))
        assertNull(liveRetry(0, 404))
    }
}
