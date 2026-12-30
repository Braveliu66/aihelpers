package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AgentQuotaTest {
    private val today = LocalDate.parse("2026-01-18")
    @Test fun simultaneousAndArchivedCallsCount() {
        val d = JSONObject().put("quota",JSONObject().put("",JSONObject().put("calls",205)))
        assertTrue(quotaAllows(d,"m",today,100,-1))
        repeat(205) {
            appendUsage(d,JSONObject().put("time","2026-01-18T00:00:00Z").put("model","m").put("purpose","规划")
                .put("status",if (it == 204) "已预留" else "已返回").put("cost",3).put("tokens",12))
        }
        assertFalse(quotaAllows(d,"other",today,1,0))
        assertTrue(quotaAllows(d,"other",today.plusDays(1),1,0))
    }
    @Test fun unknownTotalsKeepHeldBudgetUntilPeriodChanges() {
        val d = JSONObject().put("quota",JSONObject().put("",JSONObject().put("day",100).put("month",100).put("tokens",800)))
        appendUsage(d,JSONObject().put("time","2026-01-18T00:00:00Z").put("model","m").put("purpose","摘要")
            .put("holdOnly",true).put("status","未完成").put("cost",60).put("reservedTokens",600))
        assertTrue(quotaAllows(d,"other",today,200,40))
        assertFalse(quotaAllows(d,"other",today,201,1))
        assertFalse(quotaAllows(d,"other",today.plusDays(1),100,41))
        assertTrue(quotaAllows(d,"other",today.plusMonths(1),100,41))
    }

    @Test fun modelScopeAndUnknownPrice() {
        val d = JSONObject().put("quota",JSONObject().put("m",JSONObject().put("tokens",50).put("month",5)))
        assertTrue(quotaAllows(d,"other",today,80,-1))
        assertFalse(quotaAllows(d,"m",today,50,-1))
        assertFalse(quotaAllows(d,"m",today,51,1))
        assertFalse(quotaAllows(d,"m",today,1,6))
        assertTrue(quotaAllows(d,"m",today,50,5))
    }
}
