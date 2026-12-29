package cn.youpu.campus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class FeedbackTest {
    private fun receipt() = JSONObject().put("id", UUID.randomUUID().toString())

    @Test fun feedbackRequiresCurrentLoginAndValidText() = runBlocking {
        val draft = FeedbackDraft("owner")
        for (text in listOf("  \n", "abc\u0000", "a".repeat(1001))) {
            draft.content = text
            draft.submit({ "owner" }) { error("invalid feedback was sent") }
            assertFalse(draft.canSubmit)
            assertTrue(draft.error.isEmpty())
        }
        draft.content = "🥝".repeat(1000)
        assertTrue(draft.canSubmit)
        for (current in listOf(null, GUEST, previewOwner, "someone-else")) {
            draft.submit({ current }) { error("feedback was sent under the wrong account") }
            assertTrue(draft.error.isEmpty())
        }
        draft.submit({ "owner" }) { receipt() }
        assertTrue(draft.sent)
        assertEquals("", draft.content)
    }

    @Test fun previewAndGuestNeverUseAnAuthenticatedEndpoint() = runBlocking {
        for (owner in listOf(GUEST, previewOwner)) {
            val draft = FeedbackDraft(owner)
            draft.content = "建议"
            draft.submit({ owner }) { fail("visitor submitted feedback"); receipt() }
            assertFalse(draft.sent)
        }
    }

    @Test fun retriesKeepOnlyTheAllowedFieldsAndReuseTheIdUntilTheDraftChanges() = runBlocking {
        val draft = FeedbackDraft("owner")
        draft.content = "  课表没有更新  "
        val calls = mutableListOf<JSONObject>()
        suspend fun send(reply: JSONObject) = draft.submit({ "owner" }) {
            calls.add(it)
            reply
        }
        send(JSONObject())
        assertFalse(draft.sent)
        assertEquals("  课表没有更新  ", draft.content)
        val body = calls.first()
        assertEquals(setOf("requestId", "content", "category", "platform", "version"), body.keys().asSequence().toSet())
        UUID.fromString(body.getString("requestId"))
        assertEquals("课表没有更新", body.getString("content"))
        assertEquals("bug", body.getString("category"))
        assertEquals("android", body.getString("platform"))
        assertEquals(BuildConfig.VERSION_NAME, body.getString("version"))

        draft.content = "课表没有更新"
        send(JSONObject().put("id", "1-1-1-1-1"))
        assertFalse(draft.sent)
        draft.content = "更换教室后课表没有更新"
        send(JSONObject())
        draft.category = "suggestion"
        send(receipt())
        send(receipt())
        assertTrue(draft.sent)
        assertEquals(4, calls.size)
        val ids = calls.map { it.getString("requestId") }
        assertEquals(ids[0], ids[1])
        assertEquals(3, ids.distinct().size)
        assertEquals("suggestion", calls.last().getString("category"))
    }

    @Test fun doubleTapAndLateReceiptsCannotAffectAnotherAccount() = runBlocking {
        var owner = "owner"
        val draft = FeedbackDraft(owner)
        draft.content = "希望增加夜间模式"
        draft.submit({ owner }) {
            assertTrue(draft.busy)
            draft.submit({ owner }) { fail("duplicate submission"); receipt() }
            owner = "other"
            receipt()
        }
        assertFalse(draft.sent)
        assertFalse(draft.busy)
        assertTrue(draft.error.isEmpty())
    }

    @Test fun errorsAreSafeAndKeepTheOriginalText() = runBlocking {
        val draft = FeedbackDraft("owner")
        draft.content = "建议"
        for ((failure, expected) in listOf(ApiError(429) to "每小时", ApiError(404) to "未开放",
            ApiError(401) to "登录", ApiError(400) to "内容", ApiError(409) to "重试",
            java.io.IOException("private") to "重试")) {
            draft.submit({ "owner" }) { throw failure }
            assertTrue(draft.error.contains(expected))
            assertFalse(draft.error.contains("private"))
            assertEquals("建议", draft.content)
        }
        try {
            draft.submit({ "owner" }) { throw CancellationException() }
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {
            assertFalse(draft.busy)
            assertTrue(draft.error.isEmpty())
        }
    }
}
