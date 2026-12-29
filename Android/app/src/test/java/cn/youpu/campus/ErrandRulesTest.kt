package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ErrandRulesTest {
    @Test fun pricesAreExactCentsAndNeverSilentlyRounded() {
        assertEquals(1, errandCents("0.01"))
        assertEquals(1010, errandCents("10.1"))
        assertEquals(100000, errandCents("1000.00"))
        assertEquals("¥10.10", errandPrice(1010))
        for (value in listOf("", "1.001", "1e2", "-2", "1000.01", "999999999999")) {
            assertNull(errandCents(value))
        }
    }

    @Test fun rewardAndPurchaseLimitAreIndependentAndInstantIsOptIn() {
        val draft = ErrandDraft(category = "代购", title = " 顺路买文具 ", body = "一支铅笔", area = "图书馆",
            deadline = 200, budget = "8.99")
        val nonce = UUID.randomUUID().toString()
        val free = draft.request(nonce)
        assertFalse(free.getBoolean("instant"))
        assertEquals("顺路买文具", free.getString("title"))
        assertEquals(0, free.getInt("reward"))
        assertEquals(899, free.getInt("budget"))
        val paid = draft.copy(reward = "1.25", instant = true)
        assertEquals(125, paid.request(nonce).getInt("reward"))
        assertTrue(paid.request(nonce).getBoolean("instant"))
        assertEquals(nonce, paid.request(nonce).getString("nonce"))
        val tutor = paid.changeCategory("辅导").request(nonce)
        assertFalse(tutor.getBoolean("instant"))
        assertEquals(0, tutor.getInt("budget"))
        assertEquals(125, tutor.getInt("reward"))
    }

    @Test fun invalidAmountsAndOutOfWindowDeadlinesBlockSubmission() {
        val draft = ErrandDraft(category = "跑腿", title = "代取资料", body = "两本书", area = "校内", deadline = 200)
        assertNull(draft.problem(100))
        assertNotNull(draft.problem(200))
        assertNotNull(draft.copy(deadline = 100 + 31 * 86400L).problem(100))
        assertNotNull(draft.copy(reward = "0").problem(100))
        assertNotNull(draft.copy(category = "代购", budget = "1.111").problem(100))
        assertNotNull(draft.copy(title = " ").problem(100))
    }

    @Test fun onlyAssignedStudentsCanChatAndAdvanceTheirSideOfCompletion() {
        fun actions(state: String, mine: Boolean = false, application: String? = null, canCancel: Boolean = state != "submitted", canMessage: Boolean = true) =
            errandActions(JSONObject().put("state", state).put("mine", mine).put("deadline", 200)
                .put("canCancel", canCancel).put("canMessage", canMessage).put("myApplication", application?.let { JSONObject().put("state", it) }), 100)
        assertEquals(setOf("apply"), actions("open"))
        assertEquals(setOf("withdraw"), actions("open", application = "pending"))
        assertEquals(setOf("cancel", "accept", "decline"), actions("open", mine = true))
        assertEquals(setOf("cancel"), actions("pending", mine = true))
        assertTrue(actions("active", application = "declined").isEmpty())
        assertEquals(setOf("message", "cancel", "submit"), actions("active", application = "accepted"))
        assertEquals(setOf("message", "cancel"), actions("active", mine = true))
        assertEquals(setOf("message"), actions("submitted", application = "accepted"))
        assertEquals(setOf("message", "complete"), actions("submitted", mine = true))
        assertEquals(setOf("cancel"), actions("submitted", application = "accepted", canMessage = false, canCancel = true))
        assertEquals(setOf("cancel"), actions("active", application = "accepted", canMessage = false))
        assertEquals(setOf("cancel"), actions("submitted", mine = true, canMessage = false, canCancel = true))
        assertEquals(setOf("apply"), actions("open", application = "withdrawn"))
        assertTrue(actions("open", application = "declined").isEmpty())
        assertFalse("cancel" in actions("active", mine = true, canCancel = false))
        for (state in listOf("done", "cancelled", "removed", "expired", "rejected", "unknown")) {
            assertTrue(actions(state, mine = true).isEmpty())
            assertTrue(actions(state, application = "accepted").isEmpty())
        }
        assertTrue(errandActions(JSONObject().put("state", "open").put("deadline", 100), 100).isEmpty())
    }
}
