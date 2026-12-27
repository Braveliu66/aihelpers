package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class UnifiedPlannerTest {
    private val day = LocalDate.of(2027,1,4)
    private val now = day.atTime(8,0)
    private val math = AgentGoal("math","数学",priority=1)
    private val paper = AgentGoal("paper","论文",priority=3)
    private val goals = listOf(paper,math)
    private val settings = JSONObject().put("from",18).put("until",21).put("rest",0)
    private fun at(minute: Long) = day.atTime(18,0).plusMinutes(minute)
    private fun slot(start: Long, end: Long) = StudyWindow(at(start),at(end))
    private fun task(id: String, minutes: Int, period: StudyWindow? = null) = JSONObject()
        .put("id",id).put("title",id).put("date",day.toString()).put("minutes",minutes)
        .put("start",period?.start?.toString()).put("end",period?.end?.toString())
        .put("deadline",day.plusDays(6).atTime(21,0).toString())
    private val links = mapOf("a" to setOf("math"),"b" to setOf("paper"))

    @Test fun goal15UsesOneWeeklyBudgetAndShowsTheTradeOffWithoutWriting() {
        val docs = listOf(task("b",12*60),task("a",15*60))
        val originals = docs.map { it.toString() }
        val busy = listOf(slot(0,50),slot(25,60))
        fun trial(favor: String? = null) = unifiedPlan(goals,docs,links,busy,now,settings,favoredGoal=favor)
        val plan = trial()
        assertEquals(27*60,plan.demandMinutes)
        assertEquals(20*60,plan.capacityMinutes)
        assertEquals(420,plan.netGapMinutes)
        assertEquals(420,plan.missingMinutes)
        assertEquals(420,plan.tradeoffs.single { it.goal == paper }.missing)
        assertEquals(420,trial("paper").tradeoffs.single { it.goal == math }.missing)
        assertTrue(plan.draft.selected.isEmpty())
        assertEquals(originals,docs.map { it.toString() })
        assertNull(planIssue(plan.items,emptyList(),goals,docs,day))
        assertNotNull(plan.riskUntil)
        assertEquals(plan.key,unifiedPlan(goals,docs,links,busy,now.plusMinutes(1),settings).key)
        assertNull(unifiedPlan(goals,docs,links,busy,now,JSONObject()).riskUntil)
        docs.first().remove("deadline")
        assertNull(trial().riskUntil)
    }

    @Test fun sharedWorkAndExistingBlocksCountOnceAndProgressIsAppliedOnlyOnce() {
        val docs = listOf(task("a",180,slot(0,30)),task("b",30),task("other",30,slot(60,90)))
        val extra = mapOf("a" to listOf(slot(30,60)))
        val shared = links + ("a" to setOf("math","paper"))
        val plan = unifiedPlan(goals,docs,shared,listOf(slot(75,90)),now,settings,extra,
            progress=mapOf("a" to StudyProgress(5,10)))
        assertEquals(60,plan.demandMinutes)
        assertEquals(21*60-90,plan.capacityMinutes)
        assertEquals(60,plan.tradeoffs.sumOf { it.demand })
        assertEquals(setOf("a","b"),plan.items.map { it.existing!!.id }.toSet())
        val first = plan.items.first { it.existing!!.id == "a" }
        assertEquals(LocalTime.of(18,0),first.start)
        assertEquals(listOf(slot(30,60),slot(90,120)),first.extraSlots)
        assertNull(planIssue(plan.items,emptyList(),goals,docs,day,extra))
        assertTrue(plan.items.all { planIssue(listOf(it),emptyList(),goals,docs,day,extra) == null })
    }

    @Test fun deadlineAndContinuityAreDistinctFromRawCapacityAndLockedRowsStayPut() {
        val docs = listOf(task("a",60).put("deadline",at(75).toString()),task("b",60,slot(90,120)))
        settings.put("split",false).put("locks",JSONArray().put("b"))
        val plan = unifiedPlan(goals,docs,links,listOf(slot(25,35)),now,settings)
        assertEquals(0,plan.netGapMinutes)
        assertEquals(90,plan.missingMinutes)
        assertTrue(plan.items.isEmpty())
        assertNull(plan.riskUntil)
        assertTrue(plan.messages.any { "连续" in it && "截止" in it })
        assertTrue(plan.messages.any { "锁定" in it })
    }

    @Test fun keepInactiveAndLaterTasksOutAndRespectActiveStageAndParentDates() {
        val stage = AgentGoal("s","数学基础",parentId=math.id,stage=true,start=day.plusDays(1))
        val paused = paper.copy(status="暂停")
        val child = AgentGoal("child","挂起的子任务",parentId=paused.id)
        val docs = listOf(task("a",45),task("b",90),task("c",60).put("date",day.plusDays(10).toString()).apply { remove("deadline") })
        val linked = mapOf("a" to setOf("s","paper"),"b" to setOf("child"),"c" to setOf("math"))
        val plan = unifiedPlan(listOf(stage,paused,math,child),docs,linked,emptyList(),now,settings)
        assertEquals(45,plan.demandMinutes)
        assertEquals(day.plusDays(1),plan.items.single().day)
        assertEquals(math,plan.tradeoffs.single().goal)
    }

    @Test fun interruptedDraftKeepsIdAndOperationScopedToTheSelectedTasks() {
        val docs = listOf(task("a",45),task("b",30))
        val plan = unifiedPlan(goals,docs,links,emptyList(),now,settings)
        val chosen = plan.draft.copy(selected=setOf("a","b"))
        val saved = chosen.record()
        val restored = saved.restoreStudyDraft("current",docs.associateBy { it.itemId },emptyMap(),-1L,0L)!!
        assertEquals(chosen.id,restored.id)
        assertEquals(chosen.operation(),restored.copy(selected=setOf("b","a")).operation())
        assertNotEquals(chosen.operation(),restored.copy(selected=setOf("a")).operation())
        assertEquals(restored.operation(),restored.forStorage(restored.key,"原方案").operation())
        assertNotEquals(restored.operation(),restored.forStorage("alternate","备选").operation())
    }

    @Test fun undoAllowsANewWeeklyTrialWithoutReplayingTheSavedCopy() {
        val docs = listOf(task("a",45))
        fun trial(version: String) = unifiedPlan(goals,docs,links,emptyList(),now,settings,undoVersion=version)
        val first = trial("")
        val saved = first.draft.copy(selected=setOf("a"))
        val original = saved.record()
        val after = trial("new-confirmed-undo")
        assertEquals(first.key,after.key)
        assertEquals(first.draft.id,trial("").draft.id)
        assertNotEquals(saved.operation(),after.draft.copy(selected=setOf("a")).operation())
        val restored = original.restoreStudyDraft("current",docs.associateBy { it.itemId },emptyMap(),-1L,0L)!!
        assertEquals(saved.operation(),restored.operation())
    }

    @Test fun reopeningEditedDraftKeepsTheOriginalSuggestionOnlyWhileTracking() {
        val docs = listOf(task("a",45))
        val initial = unifiedPlan(goals,docs,links,emptyList(),now,settings).draft
        val morning = initial.items.single().copy(start=LocalTime.of(8,0),end=LocalTime.of(8,45))
        val edited = initial.copy(items=listOf(morning))
        val saved = edited.record(initial.proposalOrigins())
        fun reopen(row: JSONObject) = row.restoreStudyDraft("key",docs.associateBy { it.itemId },emptyMap(),-1L,0L)!!
        val after = PlanSlot(day.atTime(morning.start).toString(),day.atTime(morning.end).toString(),"08:00")
        val change = PlanChange(morning.existing,morning.existing!!,setOf("math"),setOf("math"),afterSlot=after)
        val restored = reopen(saved)
        val receipt = PlanReceipt("op",1L,listOf(change))
        val feedback = receipt.feedbackRecord(restored.items,emptyMap(),origins=restored.origins)
        assertEquals("调整后采纳",feedback.getString("choice"))
        assertEquals("18:00",feedback.getJSONObject("items").getJSONObject("a").getString("proposed"))
        assertEquals(restored.origins,reopen(restored.record(restored.proposalOrigins())).origins)
        assertTrue(reopen(edited.record()).origins.isEmpty())
        saved.clearStudyOrigins()
        assertTrue(reopen(saved).origins.isEmpty())
        assertEquals(LocalTime.of(8,0),reopen(saved).items.single().start)
        val cleared = receipt.feedbackRecord(restored.items,emptyMap(),origins=reopen(saved).origins)
        assertFalse(cleared.getJSONObject("items").getJSONObject("a").has("proposed"))
    }

    @Test fun confirmedMorningPreferenceCanUseTomorrowButNeverMissTonightsDeadline() {
        val windows = listOf(slot(0,60),slot(840,900))
        fun plan(deadline: Long) = planStudy(listOf(task("a",45)),listOf(StudyNeed("a",45,at(deadline),morning=true)),
            windows,emptyList(),emptyMap(),now,true,0).items.single()
        assertEquals(day.plusDays(1),plan(900).day)
        assertEquals(day,plan(60).day)
    }

    @Test fun midweekNeverBorrowsNextMondayAndLaterMilestonesOnlyUseUnclaimedSlots() {
        val wednesday = now.plusDays(2)
        val docs = listOf(task("a",16*60).apply { remove("deadline") })
        val plan = unifiedPlan(goals,docs,links,emptyList(),wednesday,settings)
        assertEquals(15*60,plan.capacityMinutes)
        assertEquals(60,plan.netGapMinutes)
        val used = plan.items.flatMap { it.periods() }
        assertTrue(used.all { it.end.toLocalDate() <= day.plusDays(6) })
        val next = planRoute(math,emptyList(),docs,links,emptyList(),wednesday,18,21,45,
            claimed=plan.tasks.keys,reservations=used)
        assertTrue(next.allocation.items.isNotEmpty())
        assertTrue(next.allocation.items.all { it.existing == null && it.day >= day.plusDays(7) })
        assertTrue(next.allocation.missing.none { it.original?.itemId == "a" })
    }

    @Test fun keepThePlannedDayWhenPossibleButApplyEveryActiveSharedDeadlineAndLock() {
        val a = task("a",45).put("date",day.plusDays(3).toString())
        val shared = mapOf("a" to setOf("math","paper"))
        fun trial(targets: List<AgentGoal>) = unifiedPlan(targets,listOf(a),shared,emptyList(),now,settings)
        val original = trial(goals)
        assertEquals(day.plusDays(3),original.items.single().day)
        val earlier = listOf(math,paper.copy(end=day))
        assertEquals(day,trial(earlier).items.single().day)
        val draft = original.draft
        assertTrue("a" in draft.constraints(draft.items,emptyMap(),earlier,now,shared))
        assertTrue("a" in draft.constraints(draft.items,emptyMap(),goals,now,shared,setOf("a")))
    }

    @Test fun unknownEstimateNeverEnlargesAStrongReminder() {
        val docs = listOf(task("a",22*60),task("b",0))
        val plan = unifiedPlan(goals,docs,links,emptyList(),now,settings)
        assertTrue(plan.netGapMinutes > 0)
        assertNull(plan.riskUntil)
    }

    @Test fun conflictingExtraIsReplacedWithoutMovingTheGoodOriginalOrTheUnselectedTask() {
        val docs = listOf(task("a",90,slot(0,30)),task("other",40,slot(80,120)))
        val extras = mapOf("a" to listOf(slot(60,90)))
        val plan = unifiedPlan(goals,docs,links,emptyList(),now,settings,extras)
        assertEquals(60,plan.demandMinutes)
        assertEquals(listOf(slot(0,30),slot(120,180)),plan.items.single().periods())
        assertEquals(listOf(slot(60,90)),extras["a"])
        assertNull(planIssue(plan.items,emptyList(),goals,docs,day,extras))
        val handEdit = mapOf("a" to listOf(slot(60,75)))
        assertTrue("a" in plan.draft.issues(docs,handEdit,goals,day,emptyMap()))
    }
}
