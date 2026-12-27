package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

class GoalReviewTest {
    private val day = LocalDate.of(2026,12,28)
    private val goal = AgentGoal("g","考研数学",end=day.plusDays(83))

    @Test fun fourWeeksRespectBlockedTimeAndDates() {
        val stages = routeStages(goal,day)
        assertEquals(3, stages.size)
        assertEquals(goal.end,stages.last().end)
        assertEquals("g",stages.first().parentId)
        val busy = (0L..27L).map { StudyWindow(day.plusDays(it).atTime(18,0),day.plusDays(it).atTime(19,0)) }
        val free = studyWindows(day.atStartOfDay(),18,20,busy)
        assertEquals(28,free.size)
        assertTrue(free.all { it.start.toLocalTime() == LocalTime.of(19,0) })
        assertEquals(0,studyWindows(day.atStartOfDay(),18,19,busy).size)
        assertTrue(routeStages(goal.copy(status="暂停"),day).isEmpty())
        assertTrue(routeStages(goal.copy(end=day.minusDays(1)),day).isEmpty())
    }

    @Test fun missingAndPrivateDataAreNotSignals() {
        val private = Entry(mood=1,win="敏感内容",obstacle="时间不够")
        assertEquals(reviewHint(null,false,false),reviewHint(private,false,false))
        assertFalse(reviewHint(private,true,false).contains("敏感内容"))
        assertNotEquals(reviewHint(null,false,false),reviewHint(private,false,true))
        assertNotEquals(reviewHint(null,false,false),reviewHint(private,true,false))
    }

    @Test fun preserveDayWithoutBreakingDeadlinesOrColliding() {
        val open = studyWindows(day.atStartOfDay(),18,19,emptyList())
        val hard = StudyRequest("截止前","g",day.atStartOfDay(),day.atTime(19,0),60,1)
        val flex = hard.copy(title="灵活",limit=day.plusDays(6).atStartOfDay(),preferred=day.plusDays(3))
        val impossible = hard.copy(title="超出",minutes=61)
        val plan = scheduleStudy(listOf(flex,hard,impossible),open)
        assertEquals(listOf(day,day.plusDays(3)),plan.items.map { it.day })
        assertEquals(listOf(impossible),plan.missing)
        assertEquals(420L,scheduleStudy(listOf(hard.copy(minutes=420)),emptyList()).missing.sumOf { it.minutes.toLong() })
    }

    @Test fun fourWeeksCorrectOnlyAffectedWork() {
        val events = listOf(InsightFact(CampusSource.SCHEDULE,"m","数学","临时补课",
            occupied=listOf(day.atTime(18,0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() until
                day.atTime(19,0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())))
        val docs = (0..3).map { n -> val d = day.plusWeeks(n.toLong())
            JSONObject().put("id","id$n").put("title","第$n 周").put("date",d.toString())
                .put("start",d.atTime(18,0).toString()).put("end",d.atTime(19,0).toString()) }
        val linked = docs.associate { it.getString("id") to setOf("g","shared") }
        fun runPlan(events: List<InsightFact>) = planRoute(goal,listOf(goal.copy(id="s",stage=true,status="已完成")),
            docs,linked,events,day.atStartOfDay(),18,21,45)
        val proposal = runPlan(events).allocation.items.single()
        assertEquals(LocalTime.of(19,0),proposal.start)
        assertEquals("id0",proposal.existing?.id)
        assertEquals(setOf("g","shared"),proposal.goals)
        assertTrue(runPlan(emptyList()).allocation.items.isEmpty())
        assertTrue(docs.first().getString("start").endsWith("18:00"))
    }

    @Test fun executionNeedsPartialEvidenceOnThreeCompletedDays() {
        val unknown = (0L..7L).map { ReviewDay(day.minusDays(it),3,0,0,null,null,"") }
        assertEquals(45,reviewPace(unknown,45).first)
        val partial = unknown.mapIndexed { i,d -> if (i<=3) d.copy(completed=6,asPlanned=1) else d }
        assertEquals(25,reviewPace(partial,45).first)
        assertEquals(45,reviewPace(partial.drop(1),45).first)
        assertEquals(15,reviewPace(partial,15).first)
    }
}
