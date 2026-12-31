package cn.youpu.campus

import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ModelUsageTest {
    private val today = LocalDate.parse("2026-03-02")
    @Test fun selectedRangeIncludesBothBeijingDatesAndArchivedFreeCallsOnce() {
        val data = JSONObject()
        appendUsage(data,row("2026-02-28T15:59:59Z"))
        appendUsage(data,row("2026-02-28T16:00:00Z",cost=0))
        appendUsage(data,row(cost=-1).put("missingRate",true))
        repeat(201) { appendUsage(data,row(cost=5)) }
        appendUsage(data,row(cost=125,status="已预留"))
        appendUsage(data,row(cost=-1))
        appendUsage(data,row("2026-03-02T16:00:00Z"))
        val report = usageReport(data,StatRange(today.minusDays(1),today))
        assertEquals(205L,report.total.calls)
        assertEquals(1L,report.total.free)
        assertEquals(1L,report.total.missingRate)
        assertEquals(1L,report.total.holds)
        assertEquals(3L,report.total.unknownCost)
        assertEquals(125L,report.total.held)
        assertEquals(1005L,report.total.cost)
        assertEquals(1L,report.daily.getValue(today.minusDays(1)).free)
        assertEquals(report.total,report.daily.values.reduce(ModelUsage::plus))
    }

    @Test fun noRateIsDistinctFromMissingUsageAndFailedCalls() {
        val api = AssistantConfig("https://example.org/v1","unit","demo_key")
        val data = JSONObject()
        assertTrue(missingForegroundRate(data,api,Answer("测试"),-1))
        assertFalse(missingForegroundRate(data,api,null,-1))
        val rate = JSONObject().put("kind","token").put("input",1000).put("output",1000)
        data.put("prices",JSONObject().put(priceKey(api),rate))
        assertFalse(missingForegroundRate(data,api,Answer("测试"),-1))
    }

    @Test fun pastedKeysMustContainOnlyVisibleCharactersAndNeverClearStoredInput() {
        assertEquals("demo_key-123",pastedModelKey("  demo_key-123\r\n"))
        listOf(null,"", "  ", "line1\nline2", "two words","not\u0000valid", "one\u200Btwo", "密钥").forEach {
            assertNull(pastedModelKey(it))
        }
    }

    @Test fun copiedKeyMayHaveInvisibleFormattingAtTheEdges() {
        val key = "demo_" + "abc-DEF.123".repeat(18)
        val cleaned = pastedModelKey("\uFEFF \u200B$key\u200B\r\n")
        assertEquals(key,cleaned)
        val editor = ApiEditor(null,true)
        editor.secret = requireNotNull(cleaned)
        assertEquals(key,editor.build()?.secret)
    }

    @Test fun completeSplitCanBeSummedWithoutRelaxingBackgroundVerification() {
        val answer = Answer("",inputTokens=80,outputTokens=9)
        assertFalse(answer.metered)
        val usage = row().recordUsage(answer.withUsageTotal()).callUsage()
        assertEquals(89L,usage.tokens)
        assertEquals(9L,usage.output)
        assertFalse(answer.copy(tokens=11).withUsageTotal().metered)
        assertEquals(1L,row().recordUsage(answer.copy(tokens=11)).callUsage().missingUsage)
        assertFalse(answer.copy(inputTokens=0).withUsageTotal().metered)
    }
    private fun row(time: String = "2026-03-01T16:00:00Z", model: String = "A", purpose: String = "聊天",
                    tokens: Int = 10, cost: Long = 20, status: String = "已返回") =
        JSONObject().put("time",time).put("purpose",purpose).put("model",model)
            .put("tokens",tokens).put("cost",cost).put("status",status)

    @Test fun beijingDayAndMonthMixLegacyAndNewRowsWithoutRepricing() {
        val data = JSONObject().put("monthly",99999L)
        appendUsage(data,row("2026-02-28T15:59:59Z",tokens=12,cost=-1))
        appendUsage(data,row("2026-02-28T16:00:00Z",purpose="规划",cost=0))
        appendUsage(data,row(model="B").recordUsage(Answer("",tokens=10,inputTokens=8,outputTokens=2)))
        appendUsage(data,row(tokens=0,cost=-1,status="未完成"))
        val day = usageReport(data,today,"today")
        assertEquals(2L,day.total.calls)
        assertEquals(10L,day.total.tokens)
        assertEquals(8L,day.total.input)
        assertEquals(2L,day.total.output)
        assertEquals(1L,day.total.missingUsage)
        assertEquals(20L,day.total.cost)
        assertEquals(1L,day.total.unknownCost)
        assertEquals(20L,day.byModel.getValue("B").cost)
        val month = usageReport(data,today,"month")
        assertEquals(20L,month.total.tokens)
        assertEquals(0L,month.byPurpose.getValue("规划").unknownCost)
        assertEquals(10L,month.total.unsplit)
        val all = usageReport(data,today,"all")
        assertEquals(32L,all.total.tokens)
        assertEquals(2L,all.total.unknownCost)
        assertEquals(20L,all.total.cost)
    }

    @Test fun retainPendingAndOnlyRollOffSettledRecordsOnce() {
        val data = JSONObject()
        appendUsage(data,row(tokens=0,cost=500,status="已预留"))
        repeat(205) { appendUsage(data,row(tokens=15_000_000,cost=100_000_000)) }
        assertEquals(200,data.getJSONArray("log").length())
        val before = usageReport(data,today,"all").total
        assertEquals(500L,before.held)
        assertEquals(20_500_000_000L,before.cost)
        assertEquals(3_075_000_000L,before.tokens)
        assertEquals(206L,before.calls)
        data.getJSONArray("log").getJSONObject(0).put("status","已返回").put("cost",75).put("tokens",15)
        appendUsage(data,row())
        val restored = JSONObject(data.toString())
        val after = usageReport(restored,today,"today")
        assertEquals(0L,after.total.held)
        assertEquals(20_500_000_095L,after.total.cost)
        assertEquals(207L,after.byModel.getValue("A").calls)
        assertEquals(after,usageReport(restored,today,"today"))
        assertEquals(0L,usageReport(restored,today.plusDays(1),"today").total.calls)
    }

    @Test fun abnormalBackgroundUsageNeverTreatsAHoldAsAnInvoice() {
        val data = JSONObject()
        appendUsage(data,row(tokens=0,status="用量异常，已暂停",cost=55))
        appendUsage(data,row(status="用量异常，已暂停",cost=85).put("holdOnly",false))
        val total = usageReport(data,today,"all").total
        assertEquals(55L,total.held)
        assertEquals(85L,total.cost)
        assertEquals(1L,total.unknownCost)
    }
}
