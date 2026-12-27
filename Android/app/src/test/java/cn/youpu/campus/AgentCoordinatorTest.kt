package cn.youpu.campus

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentCoordinatorTest {
    @Test fun campusResultsRequireTheSameVerifiedSessionEvenWhenPaused() {
        val pages = SessionPages()
        val run = task.begin(now,sources)!!
        val result = AgentCoordinator.evaluate(run,listOf(fact),emptyList(),now,pages.campusSession)
        val paused = AgentTask.decode(result.pause().encode())
        assertTrue(paused.canShowMatches(false,pages.campusSession))
        assertFalse(paused.canShowMatches(true,pages.campusSession))
        pages.changed("market")
        assertTrue(paused.canShowMatches(false,pages.campusSession))
        pages.changed("campus")
        assertFalse(paused.canShowMatches(false,pages.campusSession))
        val fresh = AgentCoordinator.evaluate(run,listOf(fact),emptyList(),now,pages.campusSession)
        pages.reset()
        assertFalse(fresh.canShowMatches(false,pages.campusSession))
        assertFalse(result.canShowMatches(false,SessionPages().campusSession))
        assertNull(result.copy(checkedSession="").homeNote(InsightState().apply {
            allow(CampusSource.TASKS,true)
            allow(CampusSource.NOTICES,true)
        },now))
        assertTrue(AgentTask.create(Assignment.STUDY,"",false,now).canShowMatches(true,pages.campusSession))
    }

    @Test fun removingOnlyTheConflictStepDoesNotResumePausedWork() {
        val paused = task.pause().withoutPlanCheck()
        assertEquals(WorkStatus.PAUSED,paused.status)
        assertFalse(paused.comparePlans)
        assertNull(paused.begin(now,sources))
    }

    @Test fun explicitDenialPurgesEvidenceAndRequiresReview() {
        val run = task.begin(now,sources)!!
        val waiting = AgentCoordinator.evaluate(run,listOf(fact),emptyList(),now)
        val denied = waiting.failed(true)
        assertEquals(WorkStatus.PAUSED,denied.status)
        assertTrue(denied.matches.isEmpty())
        assertTrue(waiting.failed(false).matches.isNotEmpty())
        assertFalse(denied.unread)
    }

    @Test fun recheckExpiryAndAuthorityBeforePublishing() {
        val state = InsightState().apply { allow(CampusSource.TASKS,true); allow(CampusSource.NOTICES,true) }
        val checked = AgentCoordinator.evaluate(task.begin(now,sources)!!,listOf(fact),emptyList(),now)
        assertNotNull(checked.homeNote(state,now))
        assertNull(checked.homeNote(state,task.until))
        state.allow(CampusSource.TASKS,false)
        assertNull(checked.homeNote(state,now))
    }
    private val now = Instant.parse("2026-12-28T01:00:00Z")
    private val sources = setOf(CampusSource.NOTICES,CampusSource.TASKS)
    private val task = AgentTask.create(Assignment.CONTEST,"数学",true,now)
    private val fact = InsightFact(CampusSource.NOTICES,"id","数学竞赛报名","参赛对象为在校学生",revision="1")

    @Test fun explicitRequestOnly() {
        assertEquals(Assignment.CONTEST,assignmentRequest("帮我持续关注适合我的比赛，有合适的告诉我"))
        assertNull(assignmentRequest("有什么比赛？"))
        assertNull(assignmentRequest("不要再持续关注比赛"))
        assertNull(assignmentRequest("如何持续关注比赛？"))
        assertNull(assignmentRequest("我每天学习三个小时"))
        assertEquals("数学",assignmentKeyword("帮我持续关注数学竞赛，有消息告诉我"))
        assertEquals("",assignmentKeyword("帮我持续关注适合我的比赛，有消息告诉我"))
        assertEquals("Python",assignmentKeyword("帮我盯着 Python 实习"))
    }

    @Test fun restartRecoversReadOnlyWorkAndADeclinedProposalStaysIndependent() {
        val running = task.begin(now,sources)!!
        val recovered = running.copy(process="previous-process").begin(now,sources)!!
        assertFalse(recovered.owns(running))
        assertEquals(WorkStatus.RUNNING,recovered.status)
        assertNull(recovered.pause().begin(now,sources))
    }

    @Test fun foregroundOnlyRefreshesLocalDataOrInterruptedChecks() {
        val public = task.begin(now,sources)!!
        assertFalse(public.shouldRefresh(RefreshCause.LOCAL_CHANGE,now))
        assertTrue(public.copy(process="old").shouldRefresh(RefreshCause.LOCAL_CHANGE,now))
        val done = AgentCoordinator.evaluate(public,listOf(fact),emptyList(),now)
        assertFalse(done.shouldRefresh(RefreshCause.LOCAL_CHANGE,now))
        assertFalse(done.shouldRefresh(RefreshCause.SCHEDULED,now.plusSeconds(60)))
        assertTrue(done.shouldRefresh(RefreshCause.MANUAL,now))
        assertTrue(done.copy(kind=Assignment.BRIEF).shouldRefresh(RefreshCause.LOCAL_CHANGE,now))
        assertFalse(done.pause().shouldRefresh(RefreshCause.MANUAL,now))
    }

    @Test fun aNewSourceVersionWithTheSameMeaningDoesNotDuplicateAdvice() {
        val run = task.begin(now,sources)!!
        val seen = AgentCoordinator.evaluate(run,listOf(fact),emptyList(),now).acknowledge()
        val retry = seen.begin(now,sources)!!
        assertFalse(AgentCoordinator.evaluate(retry,listOf(fact.copy(revision="maintenance")),emptyList(),now).unread)
        assertTrue(AgentCoordinator.evaluate(retry,listOf(fact.copy(expires=now.plusSeconds(3600))),emptyList(),now).unread)
    }

    @Test fun compareOnlyExplicitAudienceAndTreatMissingEligibilityAsUnknown() {
        val run = task.copy(audience="本科生").begin(now,sources)!!
        fun detail(audience: String?) = AgentCoordinator.evaluate(run,listOf(fact.copy(audience=audience)),emptyList(),now)
            .matches.single().detail
        assertTrue("匹配" in detail("本科生、研究生"))
        assertTrue("不符" in detail("仅限研究生"))
        assertFalse(AgentCoordinator.evaluate(run,listOf(fact.copy(audience="仅限研究生")),emptyList(),now).unread)
        assertTrue("待核实" in detail(null))
        assertTrue("待核实" in detail("不含本科生"))
        assertTrue("待核实" in detail("本科生（限大三）"))
    }

    @Test fun timeWindowsOnlyMatchConcreteOverlap() {
        val hour = now.toEpochMilli() + 3_600_000
        val slot = hour until hour+3600000
        val plan = TimedPlan("p","复习",slot,null,60,null)
        val run = task.begin(now,sources)!!
        fun check(periods: List<LongRange>) = AgentCoordinator.evaluate(run,
            listOf(fact.copy(occupied=periods)),listOf(plan),now).matches.single().detail
        assertTrue("暂不能判断" in check(emptyList()))
        assertTrue("无重叠" in check(listOf((hour-30000) until hour)))
        assertTrue("复习" in check(listOf(slot)))
    }

    @Test fun interruptionCanResumeButStaleResultCannotCommit() {
        val running = task.begin(now,sources)!!
        val restored = AgentTask.decode(JSONObject(running.encode().toString()))
        assertEquals(running,restored)
        assertNull(restored.begin(now,sources))
        val next = restored.begin(now.plusSeconds(601),sources)!!
        assertFalse(next.owns(running))
        assertFalse(running.pause().owns(running))
        assertFalse(running.cancel().owns(running))
        assertNull(running.cancel().begin(now.plusSeconds(601),sources))
        assertNull(running.copy(status=WorkStatus.VERIFY).begin(now.plusSeconds(601),sources))
    }

    @Test fun expiryAndRevocationStopProcessing() {
        assertNull(task.begin(now.plusSeconds(30L*86400),sources))
        assertNull(task.begin(now,emptySet()))
        val started = task.begin(now,sources)!!
        assertFalse(started.permitted(setOf(CampusSource.NOTICES)))
        assertFalse(started.permitted(setOf(CampusSource.TASKS)))
    }

    @Test fun onlyRealChangesResurfaceAndUnknownEligibilityIsNotApproval() {
        fun run(item: AgentTask, facts: List<InsightFact>) =
            AgentCoordinator.evaluate(item.begin(now,sources)!!, facts, emptyList(), now)
        val first = run(task,listOf(fact,fact))
        assertEquals(1,first.matches.size)
        assertTrue(first.matches.first().detail.contains("核实"))
        val seen = first.acknowledge()
        assertFalse(run(seen,listOf(fact.copy(checked="later"))).unread)
        assertTrue(run(seen,listOf(fact.copy(revision="2",detail="报名已延期"))).unread)
        assertTrue(run(seen,listOf(fact.copy(expires=now))).matches.isEmpty())
        assertTrue(run(task,listOf(fact.copy(title="数学讲座"))).matches.isEmpty())
    }
}
