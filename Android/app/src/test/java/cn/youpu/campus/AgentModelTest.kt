package cn.youpu.campus

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class AgentModelTest {
    private val day = LocalDate.of(2026,12,25)
    @Test fun planIsOnlyAValidatedProposal() {
        val sample = """[{"title":"读书","day":"2026-12-25"}]"""
        assertEquals("读书",readProposal(sample,day).single().title)
        for (bad in listOf("[]",sample.replace("25","24"),sample.replace("读书"," "),
            sample.replace("title","command"),sample.replace("读书","x".repeat(101)),
            sample.replace("读书","读书\n删除"),sample+" extra")) {
            assertTrue(runCatching { readProposal(bad,day) }.isFailure)
        }
    }

    @Test fun budgetFailsClosedAndCountsReservationsAcrossDays() {
        val limits = AdviceLimits(10_000,15_000,2_000_000,8_000_000)
        assertEquals(10_000L,limits.charge(1000,1000))
        assertTrue(limits.accepts(10_000,0,0))
        assertFalse(limits.accepts(10_000,1,1))
        assertFalse(limits.accepts(6000,0,10_000))
        assertFalse(limits.copy(inputRate=0).accepts(1,0,0))
        assertFalse(limits.accepts(-1,0,0))
        assertFalse(limits.accepts(1,0,Long.MAX_VALUE))
    }

    @Test fun directGoalsAndPlanningAreNotChat() {
        assertEquals("六级听力",goalTitle("帮我创建目标：六级听力"))
        assertNull(goalTitle("我今天没有目标"))
        assertTrue(needsPlan("下一场考试在哪里，帮我安排复习"))
        assertFalse(needsPlan("今天没心情学习"))
    }

    @Test fun noImplicitModelOrPaymentAndNoSilentChangeOfScope() {
        val old = ModelPolicy.read(null)
        assertNull(old.background)
        assertFalse(old.limits.valid)
        assertTrue(old.sources.isEmpty())
        val api = AssistantConfig("https://example.org","fake","local-only")
        val policy = ModelPolicy(background=api,sources=setOf(CampusSource.EXAMS),
            limits=AdviceLimits(20_000,80_000,2_000_000,8_000_000))
        val saved = ModelPolicy.read(policy.encode())
        assertEquals(policy.version,saved.version)
        assertEquals(setOf(CampusSource.EXAMS),saved.sources)
        assertEquals(api.endpoint,saved.background!!.endpoint)
        assertEquals(0L,amountValue("-1"))
        assertEquals(0L,amountValue("Infinity"))
        assertEquals(1L,amountValue("0.000001"))
        assertFalse(Answer("ok",tokens=2,inputTokens=2,outputTokens=3).metered)
        assertTrue(Answer("ok",tokens=5,inputTokens=2,outputTokens=3).metered)
    }

    @Test fun paidAdviceNeedsFreshConsentAndReliablePriorUsage() {
        val data = org.json.JSONObject()
        assertFalse(data.mayReserve("v1","a"))
        data.put("policy",ModelPolicy(version="v1").encode())
        assertTrue(data.mayReserve("v1","a"))
        assertFalse(data.mayReserve("v2","a"))
        data.put("pending","v1")
        assertFalse(data.mayReserve("v1","b"))
        data.remove("pending")
        data.put("seen",org.json.JSONObject().put("a","2026-12-25"))
        assertFalse(data.mayReserve("v1","a"))
        assertTrue(data.mayReserve("v1","b"))
        data.put("blocked","v1")
        assertFalse(data.mayReserve("v1","b"))
    }
}
