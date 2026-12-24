package cn.youpu.campus

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MarketClientTest {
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
