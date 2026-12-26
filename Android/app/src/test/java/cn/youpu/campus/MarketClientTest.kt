package cn.youpu.campus

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MarketClientTest {
    @Test fun photoRetryKeepsItsOwnerAndDirection() {
        val attempt = MarketSend("me","send","thread","",photo = "sensitive")
        assertTrue(attempt.canResume("me"))
        assertFalse(attempt.canResume("other"))
        assertFalse(attempt.toString().contains("sensitive"))
        val mine = MarketMessage("mine","thread",attempt.clientId,2,"[图片]",true,true)
        val peer = mine.copy(id="other",mine=false,at=1)
        val rows = mergeMarketMessages(listOf(mine),listOf(peer,mine))
        assertEquals(listOf(false,true),rows.map { it.mine })
        assertTrue(rows.all { it.hasPhoto })
    }

    @Test fun marketHealthControlsFallbackAndRetriesAreBounded() {
        assertEquals(60_000L, marketCheckDelay(true, 0))
        assertEquals(15_000L, marketCheckDelay(false, 0))
        assertEquals(5_000L, marketCheckDelay(true, 1))
        assertEquals(10_000L, marketCheckDelay(false, 2))
        assertEquals(120_000L, marketCheckDelay(false, 100))
        assertEquals(60_000L, marketCheckDelay(true, 1, relayUnavailable = true))
        assertEquals(60_000L, marketCheckDelay(false, 0, relayUnavailable = true))
        assertEquals(120_000L, marketCheckDelay(false, 10, relayUnavailable = true))
    }

    @Test fun statusUpdatesAndReconnectsDoNotWakeMessageNotices() {
        val live = LiveUpdates("account")
        fun notices() = live.revision("market_message", includeReady = false)
        val initial = notices()
        live.accept("ready")
        live.accept("market")
        assertEquals(initial, notices())
        val inbox = live.revision("market")
        live.accept("market_message")
        assertEquals(initial + 1, notices())
        assertEquals(inbox + 1, live.revision("market"))
    }

    @Test fun onlyNewVisibleUnreadMessagesAndRequestsAreAnnounced() {
        val thread = MarketThread(lastId = "1", unread = 1)
        val request = thread.copy(lastId = "2", state = "pending")
        val ignored = listOf(thread.copy(mode = "mute"), thread.copy(mode = "block"),
            thread.copy(blocked = true), thread.copy(state = "closed"), thread.copy(unread = 0))
        val known = mutableSetOf<String>()
        fun update(rows: List<MarketThread>) = known.addAll(rows.mapNotNull { it.alertId() })
        assertFalse(update(ignored))
        assertTrue(update(listOf(thread, request)))
        assertFalse(update(listOf(request, thread)))
        assertTrue(update(listOf(thread.copy(lastId = "3", ended = "sold"))))
    }

    @Test fun chatTrafficDoesNotReloadListingsButEndReservationAndBlockDo() {
        val thread = MarketThread(id = "1")
        fun changed(next: MarketThread) = marketListingChanged(listOf(thread), listOf(next))
        assertFalse(changed(thread.copy(unread = 1, lastId = "2")))
        assertTrue(changed(thread.copy(ended = "withdraw")))
        assertTrue(changed(thread.copy(reserved = true)))
        assertTrue(changed(thread.copy(blocked = true)))
    }

    @Test fun recoveredSendBelongsOnlyToOriginalAccount() {
        val pending = MarketSend("alice", "send", "thread", "hi")
        val recovered = pending.copy()
        assertEquals(pending.clientId, recovered.clientId)
        assertTrue(recovered.canResume("alice"))
        assertFalse(recovered.canResume("bob"))
        assertNotEquals(pending.clientId, MarketSend("alice", "send", "thread", "hi").clientId)
        assertFalse(pending.toString().contains("hi"))
    }

    @Test fun savingReplyFailedRetryReusesSameClientId() = runBlocking {
        val pending = MarketSend("alice", "ask", "book", "interested")
        var durable: MarketSend? = null
        val attempts = mutableListOf<String>()
        suspend fun submit(attempt: MarketSend, fail: Boolean) = sendMarketMessage(
            attempt, prepare = { durable = it }, deliver = {
                attempts.add(it.clientId)
                if (fail) throw IOException("local save failed")
                "saved"
            }, clear = { durable = null }
        )
        assertTrue(runCatching { submit(pending, true) }.isFailure)
        assertEquals("saved", submit(requireNotNull(durable), false))
        assertEquals(listOf(pending.clientId, pending.clientId), attempts)
        assertNull(durable)
    }

    @Test fun localCopiesAreSeparatedByAccountAndThread() {
        val key = marketArchiveKey("alice", "thread-1")
        assertNotEquals(key, marketArchiveKey("bob", "thread-1"))
        assertNotEquals(key, marketArchiveKey("alice", "thread-2"))
        assertFalse(key.contains("alice"))
    }

    @Test fun overlappingBatchesDeduplicateAndSortByServerTime() {
        val a = MarketMessage("a", "thread", "request1", 2, "hello", true)
        val b = MarketMessage("b", "thread", "request2", 2, "hello", false)
        val c = MarketMessage("c", "thread", "request3", 1, "earlier", false)
        assertEquals(listOf(c, a, b), mergeMarketMessages(listOf(b), listOf(a, c, a, b)))
        assertFalse(a.toString().contains("hello"))
    }

    @Test fun relayNeverAcknowledgesFailedWrites() = runBlocking {
        var acked = false
        val result = runCatching {
            receiveMarketMessages(listOf("a"), { throw IOException("disk full") }, { acked = true })
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertFalse(acked)
    }

    @Test fun acknowledgmentCanRetryAfterConnectionLoss() = runBlocking {
        val saved = mutableSetOf<String>()
        val messages = listOf("a", "b")
        val first = runCatching {
            receiveMarketMessages(messages, { saved.addAll(it) }, { throw IOException("offline") })
        }
        assertTrue(first.exceptionOrNull() is IOException)
        assertEquals(messages.toSet(), saved)
        val acked = mutableListOf<String>()
        receiveMarketMessages(messages, { saved.addAll(it) }, { acked.addAll(it) })
        assertEquals(messages, acked)
        assertEquals(messages.toSet(), saved)
    }

    @Test fun noEmptyWritesOrAcknowledgments() = runBlocking {
        receiveMarketMessages(emptyList<String>(), { fail("empty write") }, { fail("empty ack") })
    }
}
