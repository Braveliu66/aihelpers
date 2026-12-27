package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class StudyPlanningTest {
    private val day = LocalDate.of(2027,1,6)
    private val examStart = day.plusDays(2).atTime(9,0)
    private val ms = examStart.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val math = InsightFact(CampusSource.EXAMS,"term:math#1","高数","期末",examStart.toLocalDate(),
        occupied=listOf(ms until ms+7200000))
    private fun task(id: String, duration:Int) = JSONObject().put("id",id).put("title","高数复习$id")
        .put("date",day.toString()).put("minutes",duration).put("done",false)

    @Test fun explicitStudyRequestOpensLocalPickerWithoutTakingOverQuestions() {
        assertTrue(requestsStudyPicker("帮我安排复习"))
        assertTrue(requestsStudyPicker("复习试排"))
        assertFalse(requestsStudyPicker("怎么安排复习才更有效？"))
        assertFalse(requestsStudyPicker("不要安排复习"))
    }

    @Test fun onlySuggestSpecificAuthorizedSittingsNeverSilentlyBindByTitle() {
        val doc = task("a",45)
        val exams = studyExams(listOf(math,math.copy(id="second"),math.copy(id="unknown",occupied=emptyList())),day.atStartOfDay())
        assertEquals(2,exams.size)
        assertEquals(2,exams.count { it.matches(doc) })
        assertFalse(exams.first().matches(doc.put("course","线代")))
        assertTrue(studyExams(listOf(math),examStart).isEmpty())
        assertTrue(studyExams(listOf(math.copy(source=CampusSource.SCHEDULE)),day.atStartOfDay()).isEmpty())
    }

    @Test fun reviewCountsOneTaskPerDayAndKeepsEverySegmentBusy() {
        val a = task("a",60).put("date",day.minusDays(1).toString())
        val b = task("b",30)
        val extras = mapOf("a" to listOf(StudyWindow(day.atTime(14,0),day.atTime(14,20)),
            StudyWindow(day.atTime(14,30),day.atTime(15,0))))
        assertEquals(listOf("a","b"),dailyStudyIds(day,listOf(a,b),extras))
        val goal = AgentGoal("g","高数",end=day.plusDays(10))
        val route = planRoute(goal,listOf(goal.copy(id="s",stage=true,status="已完成")),listOf(a,b),
            mapOf("a" to setOf("g"),"b" to setOf("g")),emptyList(),day.atStartOfDay(),14,16,45,extras)
        assertEquals("b",route.allocation.items.single().existing?.id)
        assertEquals(LocalTime.of(15,0),route.allocation.items.single().start)
        assertEquals(listOf("高数复习a · 6/10，剩余 4"),studyRemainders(listOf(a,b),
            mapOf("a" to StudyProgress(6,10,"私密备注"),"b" to StudyProgress(note="未知"))))
        assertTrue(studyRemainders(listOf(a.put("done",true)),mapOf("a" to StudyProgress(6,10))).isEmpty())
    }

    @Test fun routeUsesOnlyConfirmedExamDeadlines() {
        val goal = AgentGoal("g","高数",end=day.plusDays(10))
        val doc = task("a",45).put("date",day.plusDays(3).toString())
        fun route(links: Map<String,StudyExam>) = planRoute(goal,
            listOf(goal.copy(id="s",stage=true,status="已完成")),listOf(doc),mapOf("a" to setOf("g")),
            listOf(math),day.atStartOfDay(),14,16,45,bindings=links).allocation.items.single()
        assertEquals(day.plusDays(3),route(emptyMap()).day)
        assertEquals(day,route(mapOf("a" to studyExams(listOf(math),day.atStartOfDay()).single())).day)
    }

    @Test fun restoredDraftChecksNewLostAndSameTimeBindingsAndGoalEnd() {
        val exam = studyExams(listOf(math),day.atStartOfDay()).single()
        val a = task("a",45).put("goal","g")
        val item = PlanItem("a",day,a.planTask(),start=LocalTime.of(14,0),end=LocalTime.of(14,45),source=a.toString())
        val today = AgentGoal("g","本日任务",end=day)
        val unbound = StudyDraft(listOf(item))
        val bound = unbound.copy(deadlines=mapOf("a" to exam.epoch),examKeys=mapOf("a" to exam.key))
        fun verify(draft: StudyDraft, bindings: Map<String,StudyExam?>) =
            draft.constraints(draft.items,bindings,listOf(today),day.atStartOfDay())
        assertTrue(verify(unbound,emptyMap()).isEmpty())
        assertTrue(verify(bound,mapOf("a" to exam)).isEmpty())
        assertTrue("a" in verify(unbound,mapOf("a" to exam)))
        assertTrue("a" in verify(bound,mapOf("a" to exam.copy(key="不同场次"))))
        assertTrue("a" in verify(bound,emptyMap()))
        assertTrue("a" in verify(unbound,mapOf("a" to null)))
        val late = StudyWindow(day.plusDays(1).atTime(14,0),day.plusDays(1).atTime(15,0))
        assertTrue("a" in verify(unbound.copy(items=listOf(item.copy(extraSlots=listOf(late)))),emptyMap()))
        assertTrue("a" in verify(unbound.copy(items=listOf(item.copy(day=day.plusDays(1)))),emptyMap()))
    }

    @Test fun noEstimateNeverCountsArchivedSlotsAsNewDemand() {
        val a = task("a",0).put("start",day.atTime(14,0).toString()).put("end",day.atTime(14,45).toString())
        val past = StudyWindow(day.minusDays(1).atTime(14,0),day.minusDays(1).atTime(14,45))
        val data = StudyPlanningData(listOf(a),mapOf("a" to listOf(past)),emptyMap(),emptyMap(),
            emptyList(),emptyList(),emptyMap(),emptyList(),1L)
        assertEquals(45,data.minutes(a,day.atTime(9,0)))
    }

    @Test fun acceptedRemainderDoesNotGetProratedTwice() {
        val a = task("a",0)
        val data = StudyPlanningData(listOf(a),emptyMap(),mapOf("a" to StudyProgress(6,10)),emptyMap(),
            emptyList(),emptyList(),emptyMap(),emptyList(),1L)
        val now = day.atTime(9,0)
        val window = StudyWindow(day.atTime(14,0),day.atTime(16,0))
        fun trial() = planStudy(listOf(a),listOf(StudyNeed("a",data.minutes(a,now))),
            listOf(window),emptyList(),emptyMap(),now,true,15)
        assertEquals(18,data.minutes(a,now))
        val accepted = trial().items.single()
        a.put("start",day.atTime(accepted.start).toString()).put("end",day.atTime(accepted.end).toString())
        assertEquals(18,data.minutes(a,now))
        assertTrue(trial().items.isEmpty())
        assertEquals(48,data.minutes(a.put("minutes",120),now))
    }

    @Test fun day02NoGoalUseExistingOnlyAndRejectOrSelectOne() {
        val docs = listOf(task("a",45),task("b",30))
        val original = docs.map { it.toString() }
        val start = day.atTime(14,0)
        val windows = listOf(StudyWindow(start,start.plusHours(2)))
        val needs = listOf(StudyNeed("a",45,examStart), StudyNeed("b",30,examStart))
        val result = planStudy(docs,needs,windows,listOf(math).lessonWindows(),emptyMap(),start,false,15)
        assertEquals(0,result.missingMinutes)
        assertEquals(setOf("a","b"),result.items.map { it.existing!!.id }.toSet())
        assertTrue(result.items.all { it.goals.isEmpty() })
        assertEquals(original,docs.map { it.toString() })
        val selected = result.items.single { it.existing!!.id == "a" }
        assertNull(planIssue(listOf(selected),emptyList(),emptyList(),docs,day))
        assertEquals(original[1],docs[1].toString())
        val short = planStudy(docs,needs,listOf(StudyWindow(start,start.plusHours(1))),emptyList(),emptyMap(),start,false,0)
        assertTrue(short.missingMinutes >= 15)
    }

    @Test fun recheckOnlyAffectedRowsWithFreshCalendarAndExamEvidence() {
        val a = PlanItem("a",day,task("a",45).planTask(),start=LocalTime.of(14,0),end=LocalTime.of(14,45))
        val b = PlanItem("b",day,task("b",30).planTask(),start=LocalTime.of(15,0),end=LocalTime.of(15,30))
        val facts = listOf(math)
        val exams = studyExams(facts,day.atStartOfDay())
        val blocked = listOf(StudyWindow(day.atTime(14,30),day.atTime(15,0)))
        val items = listOf(a,b)
        val limits = mapOf("a" to ms)
        assertEquals(setOf("a"),studyIssues(items,blocked,exams,limits,day.atStartOfDay()).keys)
        assertEquals(setOf("a"),studyIssues(items,emptyList(),emptyList(),limits,day.atStartOfDay()).keys)
        assertTrue(studyIssues(items,emptyList(),exams,limits,day.atStartOfDay()).isEmpty())
        assertEquals(setOf("a"),studyIssues(items,emptyList(),exams,limits,day.atTime(14,1)).keys)
        assertTrue(studyIssues(listOf(a.copy(day=examStart.toLocalDate())),emptyList(),exams,limits,day.atStartOfDay()).isNotEmpty())
    }

    @Test fun partialWorkEstimatesAreRoundedUpButUnknownWorkIsNotZero() {
        assertEquals(19,remainingStudyMinutes(46,StudyProgress(6,10)))
        assertEquals(46,remainingStudyMinutes(46,null))
        assertEquals(46,remainingStudyMinutes(46,StudyProgress(note="看了一部分")))
        assertEquals(0,remainingStudyMinutes(46,StudyProgress(10,10)))
    }

    @Test fun keepKnownPastPortionsButNeverBackdateANewSession() {
        val old = StudyWindow(day.atTime(9,0),day.atTime(10,0))
        val row = PlanItem("a",day,task("a",45).planTask(),start=LocalTime.of(14,0),
            end=LocalTime.of(14,45),extraSlots=listOf(old))
        val now = day.atTime(13,0)
        assertTrue(studyIssues(listOf(row),listOf(old),emptyList(),emptyMap(),now,mapOf("a" to listOf(old))).isEmpty())
        assertTrue("a" in studyIssues(listOf(row),emptyList(),emptyList(),emptyMap(),now))
    }
}
