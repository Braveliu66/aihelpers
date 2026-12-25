package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AgentPlanTest {
    private val day = LocalDate.of(2026,12,23)
    private val old = LocalTask("a","复习",day)
    private val move = PlanItem("复习微积分",day.plusDays(1),old,"math")
    private val add = PlanItem("练习听力",day,goalId="english")

    @Test fun encryptedPayloadRoundTripsGoalAndBatchSnapshots() {
        val goal = AgentGoal("math","数学","exams",true,"暂停","一百分",day,day.plusMonths(1),1,"92 分",30)
        assertEquals(goal,decodeGoal(goal.id,goal.encode()))
        val changes = listOf(
            PlanChange(old,old.copy(title=move.title,date=move.day),setOf("exam"),setOf("exam","math")),
            PlanChange(null,LocalTask("b",add.title,day),emptySet(),setOf("english"))
        )
        assertEquals(changes,decodeChanges(encodeChanges(changes)))
    }

    @Test fun batchRejectsEmptyDuplicatesCompletedAndPastDates() {
        assertTrue(validPlan(listOf(add,move),day))
        assertFalse(validPlan(emptyList(),day))
        assertFalse(validPlan(listOf(move,move.copy(title="重复")),day))
        assertFalse(validPlan(listOf(add,add.copy(title=" 练习听力 ")),day))
        assertFalse(validPlan(listOf(move.copy(existing=old.copy(finished=1L))),day))
        assertFalse(validPlan(listOf(move.copy(day=day.minusDays(1))),day))
    }

    @Test fun undoRequiresUnmodifiedTaskAndLinks() {
        val after = old.copy(date=move.day)
        val change = PlanChange(old,after,emptySet(),setOf("math"))
        assertTrue(change.matches(after,setOf("math")))
        assertFalse(change.matches(null,setOf("math")))
        assertFalse(change.matches(after.copy(finished=5L),setOf("math")))
        assertFalse(change.matches(after.copy(title="个人修改"),setOf("math")))
        assertFalse(change.matches(after,setOf("math","exam")))
    }

    @Test fun stagesAndResultsAreIndependentOfTaskCompletion() {
        val goal = AgentGoal("x","阶段","math",true,start=day,end=day)
        assertTrue(goal.valid())
        assertFalse(goal.copy(end=day.minusDays(1)).valid())
        assertFalse(goal.copy(parentId=null).valid())
        assertFalse(goal.copy(parentId=goal.id).valid())
        assertFalse(goal.copy(minutes=-1).valid())
    }
}
