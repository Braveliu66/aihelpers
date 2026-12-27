package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class PlanFeedbackTest {
    private val today = LocalDate.of(2026,12,26)
    private val goal = AgentGoal("g","复习数学")
    private val memory = MemoryBook(MemoryPolicy(enabled=true))
    private fun row(day: LocalDate, task: String = day.toString()) = PlanFeedbackItem(task,goal.id,
        LocalTime.of(19,0),day.atTime(8,0),day.atTime(9,0),null)
    private fun applied(item: PlanFeedbackItem) = PlanFeedback(item.task,1L,"调整后采纳",listOf(item))
    private val first = applied(row(today.minusDays(1)))
    private val second = applied(row(today))
    private val basis = listOf(first,second)
    private fun ideas(rows: List<PlanFeedback>) = morningIdeas(rows,listOf(goal),today)

    @Test fun manualCalendarMovesAndGoalEditsHaveNoSuggestionToAdopt() {
        val rows = listOf(PlanItem("数学",today),PlanItem("英语",today))
        assertNull(feedbackProposal(rows,emptySet(),manual=true))
        assertEquals(listOf(rows.last()),feedbackProposal(rows,setOf(0),manual=false))
        assertEquals(emptyList<PlanItem>(),feedbackProposal(emptyList(),emptySet(),manual=false))
    }

    @Test fun pausedParentSuppressesChildPreferenceSuggestions() {
        val parent = AgentGoal("parent","考试")
        val child = goal.copy(parentId=parent.id)
        assertEquals(child,morningIdeas(basis,listOf(parent,child),today).single().goal)
        assertTrue(morningIdeas(basis,listOf(parent.copy(status="暂停"),child),today).isEmpty())
    }

    @Test fun adoptionExecutionAndOutcomeRemainSeparate() {
        val unknown = row(today).copy(checked=null)
        val feedback = applied(unknown)
        assertEquals("调整后采纳",feedback.choice)
        assertEquals("未知",feedback.execution())
        assertEquals("未知",feedback.effect.label)
        assertEquals("未知",feedback.copy(effect=PlanEffect.HELPFUL).execution())
        assertEquals("未知",feedback.copy(items=listOf(unknown.copy(increase=0))).execution())
        assertTrue(feedback.copy(items=listOf(unknown.copy(increase=3))).execution().contains("3"))
        assertTrue(second.execution().contains("勾选"))
        assertEquals("未知",second.effect.label)
        assertEquals("未知",PlanFeedback("skip",1L,"维持原计划").execution())
    }

    @Test fun repeatedDaysRequireRealMorningChangesAndMorningCompletionInOneGoal() {
        assertTrue(ideas(listOf(first)).isEmpty())
        val actual = row(today)
        for (item in listOf(actual.copy(goal="another"),actual.copy(goal=null),actual.copy(proposed=null),
            actual.copy(proposed=LocalTime.of(8,30)),actual.copy(checked=null,increase=1),
            actual.copy(checked=today.atTime(13,0)),actual.copy(checked=today.atTime(7,59)),
            actual.copy(scheduled=today.atTime(5,59)),row(today.minusDays(1),"other"),
            row(today.minusDays(30)),actual.copy(task=first.items.single().task))) {
            assertTrue(item.toString(),ideas(listOf(first,applied(item))).isEmpty())
        }
        assertTrue(ideas(listOf(first,second.copy(excluded=true))).isEmpty())
        assertTrue(ideas(listOf(first,second.copy(effect=PlanEffect.UNHELPFUL))).isEmpty())
        assertEquals(2,ideas(basis).single().days.size)
        assertTrue(morningIdeas(basis,listOf(goal.copy(status="已完成")),today).isEmpty())
    }

    @Test fun onlyConfirmedScopedAndUnexpiredMemoryCanGuideScheduling() {
        val idea = ideas(basis).single()
        assertEquals(today.plusDays(29),idea.until)
        assertTrue(memory.planMorningGoals(today).isEmpty())
        assertEquals(MemoryBook(),MemoryBook().confirmMorning(idea,today))
        val saved = memory.confirmMorning(idea,today)
        val restored = decodeMemory(JSONObject(encodeMemory(saved).toString()))
        assertEquals(saved,restored)
        assertEquals(setOf(goal.id),restored.planMorningGoals(idea.until))
        assertTrue(restored.planMorningGoals(idea.until.plusDays(1)).isEmpty())
        assertTrue(restored.configure(MemoryPolicy()).planMorningGoals(today).isEmpty())
        assertEquals(restored,restored.confirmMorning(idea,today))
        val id = restored.entries.single().id
        assertTrue(restored.pause(id).planMorningGoals(today).isEmpty())
        assertTrue(restored.confirm(id,"我喜欢下午复习",goal.id,idea.until,today).planMorningGoals(today).isEmpty())
        val forgotten = restored.forget(id)
        assertEquals(forgotten,forgotten.confirmMorning(idea,today))
        assertEquals(today,morningIdeas(basis,listOf(goal.copy(end=today)),today).single().until)
    }

    @Test fun onlyAUserChangeCountsAndUndoDropsItsEvidence() {
        val old = LocalTask("t","复习数学",today)
        val slot = PlanSlot("${today}T08:00","${today}T09:00","08:00")
        val change = PlanChange(old,old,setOf("g"),setOf("g"),slot.copy(time="20:00"),slot)
        val receipt = PlanReceipt("operation",12L,listOf(change))
        val morning = PlanItem(old.title,today,old,start=LocalTime.of(8,0),end=LocalTime.of(9,0))
        val evening = morning.copy(start=LocalTime.of(19,0),end=LocalTime.of(20,0))
        val auto = receipt.feedbackRecord(listOf(morning),emptyMap())
        assertEquals("采纳",auto.getString("choice"))
        assertEquals("部分采纳",receipt.feedbackRecord(listOf(morning),emptyMap(),2).getString("choice"))
        val record = receipt.feedbackRecord(listOf(evening),mapOf("t" to StudyProgress(3,20)))
        assertFalse(record.toString().contains(old.title))
        assertEquals("调整后采纳",record.getString("choice"))
        val item = record.getJSONObject("items").getJSONObject("t")
        assertEquals("19:00",item.getString("proposed"))
        assertEquals(3,item.getInt("done"))
        record.undoFeedback(receipt)
        assertEquals("已撤销",record.getString("choice"))
        assertEquals(0,record.getJSONObject("items").length())
    }

    @Test fun aSingleCompletionIsNotEvidenceForChangedSchedulesOrAmbiguousGoals() {
        val task = LocalTask("t","数学",today)
        val slot = PlanSlot("${today}T08:00","${today}T09:00","08:00")
        val change = PlanChange(task,task,setOf("g"),setOf("g"),afterSlot=slot)
        val scheduled = slot.encode().put("date",today.toString()).put("id","t").put("title","数学")
        val done = taskFinish(scheduled,now=today.atTime(8,45))
        val before = JSONObject().put("proposed","19:00").put("done",3)
        fun evidence(doc: JSONObject, goals: Set<String> = setOf("g"), applied: Long = 1L) =
            change.feedbackItem(before,doc,StudyProgress(5,10),goals,mapOf("g" to goal),applied)
        assertEquals(today,evidence(done).morningDay())
        assertEquals(2,evidence(done).increase)
        assertNull(evidence(done,applied=Long.MAX_VALUE).checked)
        assertNull(evidence(scheduled).checked)
        assertNull(evidence(done,setOf("g","other")).goal)
        assertNull(evidence(done.put("start","${today}T08:30")).morningDay())
    }
}
