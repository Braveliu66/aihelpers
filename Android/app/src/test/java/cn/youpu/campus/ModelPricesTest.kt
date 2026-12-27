package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ModelPricesTest {
    private val api = AssistantConfig("https://example.org/v1","demo","test-secret")
    private val answer = Answer("ok",tokens=5,inputTokens=3,outputTokens=2)
    private val rates = AdviceLimits(1_000,8_000,2_000_000,8_000_000)
    private fun priced(price: JSONObject) =
        JSONObject().put("prices",JSONObject().put(priceKey(api),price))

    @Test fun sameEndpointAndModelShareOnePriceEvenAfterKeyRotation() {
        val data = priced(JSONObject().put("kind","token").put("input",500_000).put("output",2_000_000))
        val rotated = AssistantConfig(api.endpoint,api.model,"rotated")
        assertEquals(6L,foregroundCharge(data,rotated,answer))
        assertEquals(-1L,foregroundCharge(data,AssistantConfig("https://example.org/v2",api.model,api.secret),answer))
        assertEquals(-1L,foregroundCharge(data,AssistantConfig(api.base,"other",api.secret),answer))
        assertFalse(data.toString().contains(api.base))
        assertFalse(data.toString().contains(api.secret))
    }

    @Test fun onlyExplicitFreeOrPerCallWorkWithoutUsageAndFailuresStayUnknown() {
        val missing = Answer("ok")
        val free = priced(JSONObject().put("kind","free"))
        val call = priced(JSONObject().put("kind","call").put("call",12345))
        assertEquals(0L,foregroundCharge(free,api,missing))
        assertEquals(12345L,foregroundCharge(call,api,missing))
        assertEquals(-1L,foregroundCharge(free,api,null))
        assertEquals(-1L,foregroundCharge(call,api,null))
        assertEquals(-1L,foregroundCharge(JSONObject(),api,answer))
    }

    @Test fun onlyValidMatchingBackgroundPricesApplyByDefault() {
        fun ledger(limits: AdviceLimits) = JSONObject().put("policy",
            ModelPolicy(background=api,sources=setOf(CampusSource.EXAMS),limits=limits).encode())
        val data = ledger(rates)
        assertEquals(22L,foregroundCharge(data,api,answer))
        assertEquals(-1L,foregroundCharge(data,AssistantConfig(api.base,"other",api.secret),answer))
        assertEquals(-1L,foregroundCharge(data,AssistantConfig("https://example.org",api.model,api.secret),answer))
        assertEquals(-1L,foregroundCharge(ledger(rates.copy(daily=0)),api,answer))
        assertEquals(-1L,foregroundCharge(data,api,answer.copy(tokens=6)))
        data.put("prices",JSONObject().put(priceKey(api),JSONObject().put("kind","free")))
        assertEquals(0L,foregroundCharge(data,api,answer))
        assertEquals(rates,ModelPolicy.read(data.getJSONObject("policy")).limits)
    }

    @Test fun incompletePricesAndUnreliableUsageAreNotZero() {
        val token = JSONObject().put("kind","token").put("input",2_000_000)
        assertEquals(-1L,foregroundCharge(priced(token),api,answer))
        token.put("output",3_000_000)
        assertEquals(-1L,foregroundCharge(priced(token),api,Answer("ok",tokens=5)))
        assertEquals(-1L,foregroundCharge(priced(token.put("input",Long.MAX_VALUE)),api,answer))
        assertEquals(-1L,foregroundCharge(priced(JSONObject().put("kind","call").put("call",0)),api,answer))
    }
}
