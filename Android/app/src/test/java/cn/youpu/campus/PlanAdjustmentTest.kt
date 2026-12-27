package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class PlanAdjustmentTest {
    private val day = LocalDate.of(2027,1,11)
    private val goal = AgentGoal("g","考研")
    private val stage = PlanStage(null,AgentGoal("s","基础阶段","g",true,start=day,end=day.plusWeeks(4)))
    private val original = JSONObject().put("id","t").put("title","数学").put("date",day.toString())
        .put("start","${day}T08:00").put("end","${day}T09:00").put("deadline","${day}T18:00")
        .put("notes","错题本").put("attachments",JSONArray().put(JSONObject().put("hash","abc")))
    private fun move(doc: JSONObject = original) = PlanItem("数学",day,doc.planTask(),stage.after.id,
        start=LocalTime.NOON,end=LocalTime.of(13,0),source=doc.toString())

    @Test fun moveKeepsDeadlineAndExtraFieldsAndDetectsEditedSnapshot() {
        val item = move()
        val updated = item.adjustedDoc(original)
        assertEquals("${day}T12:00",updated.getString("start"))
        assertEquals("${day}T13:00",updated.getString("end"))
        for (key in listOf("deadline","notes","attachments")) assertTrue(taskSame(original.get(key),updated.get(key)))
        assertEquals("${day}T08:00",original.getString("start"))
        assertNull(planIssue(listOf(item),listOf(stage),listOf(goal),listOf(original),day))
        original.put("notes","已修改")
        assertNotNull(planIssue(listOf(item),listOf(stage),listOf(goal),listOf(original),day))
    }

    @Test fun stageSelectionCannotOrphanTasksOrReplaceChangedStages() {
        assertNotNull(planIssue(listOf(move()),emptyList(),listOf(goal),listOf(original),day))
        assertNull(planIssue(emptyList(),listOf(stage),listOf(goal),emptyList(),day))
        val changed = stage.after.copy(result="本人填写")
        val adjust = PlanStage(stage.after,stage.after.copy(end=day.plusWeeks(5)))
        assertNotNull(planIssue(emptyList(),listOf(adjust),listOf(goal,changed),emptyList(),day))
        assertNull(planIssue(emptyList(),listOf(adjust),listOf(goal,stage.after),emptyList(),day))
    }

    @Test fun blockRepeatPausedDependencyOverlapAndInvalidTimes() {
        fun blocked(item: PlanItem, vararg more: JSONObject) = assertNotNull(planIssue(listOf(item),listOf(stage),
            listOf(goal),listOf(JSONObject(item.source!!),*more),day))
        blocked(move().copy(end=LocalTime.NOON))
        blocked(move().copy(end=LocalTime.of(18,1)))
        blocked(move(JSONObject(original.toString()).put("available","${day}T12:01")))
        blocked(move(JSONObject(original.toString()).put("repeat","每周")))
        blocked(move(JSONObject(original.toString()).put("paused",true)))
        val other = JSONObject().put("id","b").put("title","物理").put("date",day.toString())
        blocked(move(JSONObject(original.toString()).put("parents",JSONArray().put("b"))),other)
        blocked(move(),other.put("start","${day}T12:59").put("end","${day}T14:00"))
        other.remove("end")
        blocked(move(),other.put("start","${day}T11:30").put("minutes",45))
        other.put("minutes",30)
        assertNull(planIssue(listOf(move()),listOf(stage),listOf(goal),listOf(original,other),day))
    }

    @Test fun dateOnlyMoveShiftsExistingTimesButNotDeadline() {
        val item = move().copy(day=day.plusDays(1),start=null,end=null)
        val adjusted = item.adjustedDoc(original)
        assertEquals("${day.plusDays(1)}T08:00",adjusted.getString("start"))
        assertEquals("${day.plusDays(1)}T09:00",adjusted.getString("end"))
        assertEquals("${day}T18:00",adjusted.getString("deadline"))
        assertNotNull(planIssue(listOf(item),listOf(stage),listOf(goal),listOf(original),day))
    }

    @Test fun bothLegacyAndTimedReceiptsRoundTrip() {
        val before = original.planTask()
        val after = move().adjustedDoc(original)
        val change = PlanChange(before,after.planTask(),emptySet(),setOf("s"),
            original.planSlot(),after.planSlot(),after.planVersion())
        val receipt = PlanReceipt("op",100,listOf(change),listOf(stage))
        assertEquals(receipt,decodePlan("op",100,receipt.encode()))
        assertEquals(PlanReceipt("op",100,emptyList()),decodePlan("op",100,"[]"))
        assertNotEquals(change.version,after.put("notes","另有更改").planVersion())
    }
}
