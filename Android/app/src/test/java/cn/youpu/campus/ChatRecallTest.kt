package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatRecallTest {
    private val sent = MarketMessage("m","room","c",1000,"图片",true,hasPhoto=true)

    @Test fun recallWindowExcludesRequestsAndOtherSenders() {
        assertTrue(sent.mayRecall(120999))
        assertFalse(sent.mayRecall(121000))
        assertFalse(sent.copy(isRequest=true).mayRecall(2000))
        assertFalse(sent.copy(mine=false).mayRecall(2000))
        assertFalse(sent.asRecalled().mayRecall(2000))
    }

    @Test fun recalledPlaceholderWinsOverLocalHistoryDeliveryAndRetry() {
        val recalled = sent.asRecalled()
        assertFalse(recalled.hasPhoto)
        assertTrue(recalled.text.isEmpty())
        assertEquals(recalled, MarketMessage(recalled.json(),true))
        assertEquals(listOf(recalled),mergeMarketMessages(listOf(sent),listOf(recalled)))
        assertEquals(listOf(recalled),mergeMarketMessages(listOf(recalled),listOf(sent,sent)))
        assertEquals(sent,MarketMessage(sent.json().apply { remove("recalled"); remove("isRequest") },true))
    }

    @Test fun missingDeliveryStillGetsAnOrderedRecallMarker() {
        val result = JSONObject("""{"ids":["m"],"items":[{"id":"m","mine":true,"at":1000}]}""")
        val another = sent.copy(id="other",at=2000)
        assertEquals(listOf(sent.asRecalled(),another), mergeMarketMessages(listOf(another),result.recallMarkers("room")))
        assertNull(contentModule("market/recalls?thread=room"))
        assertNull(contentModule("friendship/recalls?thread=room"))
    }

    @Test fun pageRefreshCannotResurrectRecalledTeamPost() {
        val first = JSONObject().put("seq",1).put("body","正文")
        val recalled = JSONObject().put("seq",1).put("recalled",true)
        assertSame(recalled,mergeTeamPosts(listOf(first),listOf(recalled)).single())
        assertSame(recalled,mergeTeamPosts(listOf(recalled),listOf(first)).single())
    }
}
