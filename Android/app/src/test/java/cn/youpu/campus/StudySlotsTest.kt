package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class StudySlotsTest {
    private val day = LocalDate.of(2027,1,11)
    private fun period(start: Int, end: Int) = StudyWindow(day.atTime(start,0),day.atTime(end,0))
    private fun doc(id: String, start: Int) = JSONObject().put("id",id).put("title",id)
        .put("date",day.toString()).put("done",false)
        .put("start",day.atTime(start,0).toString()).put("end",day.atTime(start+1,0).toString())
    private val a = doc("a",10).put("available",day.atTime(8,0).toString()).put("deadline",day.atTime(17,0).toString())
    private val b = doc("b",14)
    private val split = PlanItem("a",day,a.planTask(),start=LocalTime.of(10,0),end=LocalTime.of(11,0),
        source=a.toString(),extraSlots=listOf(period(11,12),period(15,16)))

    @Test fun aSplitIsOneDocumentAndChecksEveryWindowAgainstTheWholePlan() {
        val extras = mapOf("a" to listOf(period(8,9)), "b" to listOf(period(13,14)))
        fun issue(item: PlanItem) = planIssue(listOf(item),emptyList(),emptyList(),listOf(a,b),day,extras)
        assertNull(issue(split))
        assertTrue(taskSame(split.adjustedDoc(a),split.copy(extraSlots=null).adjustedDoc(a)))
        assertTrue(taskSame(a,split.adjustedDoc(a)))
        for (bad in listOf(period(7,8),period(17,18),period(10,11),period(11,11),period(11,12),
            period(13,14),period(14,15),StudyWindow(day.atTime(16,0),day.plusDays(1).atTime(8,0)))) {
            assertNotNull(issue(split.copy(extraSlots=listOf(period(11,12),bad))))
        }
        assertNotNull(issue(split.copy(title="新任务",existing=null)))
        assertNotNull(issue(split.copy(extraSlots=null,start=LocalTime.of(8,0),end=LocalTime.of(9,0))))
        assertNull(issue(split.copy(extraSlots=emptyList(),start=LocalTime.of(8,0),end=LocalTime.of(9,0))))
        val other = PlanItem("b",day,b.planTask(),extraSlots=listOf(period(15,16)))
        assertNotNull(planIssue(listOf(split,other),emptyList(),emptyList(),listOf(a,b),day,extras))
    }

    @Test fun historicalSlotsMayBeKeptButNotInvented() {
        val prior = StudyWindow(day.minusDays(1).atTime(9,0),day.minusDays(1).atTime(10,0))
        fun issue(slots: List<StudyWindow>) = planIssue(listOf(split.copy(extraSlots=slots)),emptyList(),
            emptyList(),listOf(a),day,mapOf("a" to listOf(prior)))
        assertNull(issue(listOf(prior)))
        assertNotNull(issue(listOf(prior,prior)))
        assertNotNull(issue(listOf(prior.copy(start=prior.start.minusHours(1)))))
    }

    @Test fun editingOnlyAFutureSlotCanKeepAnEarlierPrimary() {
        val tomorrow = day.plusDays(1)
        val primary = doc("a",9)
        val later = StudyWindow(tomorrow.atTime(11,0),tomorrow.atTime(12,0))
        val edit = PlanItem("a",day,primary.planTask(),start=LocalTime.of(9,0),end=LocalTime.of(10,0),
            source=primary.toString(),extraSlots=listOf(later))
        fun issue(item: PlanItem) = planIssue(listOf(item),emptyList(),emptyList(),listOf(primary),tomorrow)
        assertNull(issue(edit))
        assertNotNull(issue(edit.copy(start=LocalTime.of(8,0))))
        assertNotNull(issue(edit.copy(extraSlots=null)))
    }

    @Test fun snapshotsAreLocalAndOnlyValidForTheSameSchedule() {
        val saved = a.studyRecord(split.extraSlots!!)
        assertEquals(split.extraSlots,a.readStudySlots(saved))
        assertEquals(split.extraSlots,JSONObject(a.toString()).put("notes","新备注").readStudySlots(saved))
        for ((key,value) in listOf("repeat" to "每周","done" to true,"removed" to 3L,"abandoned" to true,
            "paused" to true,"purged" to true,"deadline" to day.atTime(9,0).toString(),
            "start" to day.atTime(9,0).toString())) {
            assertTrue(JSONObject(a.toString()).put(key,value).readStudySlots(saved).isEmpty())
        }
        assertFalse(a.has("slots"))
    }

    @Test fun draggingOneCalendarSegmentKeepsOneTaskAndEveryOtherSegment() {
        val slots = split.extraSlots!!
        val entries = studyCalendar(listOf(a),mapOf("a" to slots))
        assertEquals(3,entries.size)
        assertEquals(listOf("10:00","11:00","15:00"),entries.map { it.time })
        val moved = entries[2].move(java.time.Duration.ofHours(-1))
        assertEquals(a.planTask(),moved.existing)
        assertEquals(listOf(period(11,12),period(14,15)),moved.extraSlots)
        assertEquals(split.start,moved.start)
        assertEquals(split.end,moved.end)
        val movedMain = entries.first().move(java.time.Duration.ofHours(-1))
        assertEquals(slots,movedMain.extraSlots)
        assertEquals(LocalTime.of(9,0),movedMain.start)
    }


    @Test fun unsafeUndoAlsoBlocksTasksDependingOnItsVacatedSlot() {
        fun change(doc: JSONObject, old: Int) = PlanChange(doc.planTask(),doc.planTask(),emptySet(),emptySet(),
            doc(doc.getString("id"),old).planSlot(),doc.planSlot(),doc.planVersion())
        val first = change(a,14)
        val second = change(b,13)
        val receipt = PlanReceipt("op",1,listOf(first,second))
        assertNull(receipt.restorable(listOf(a,b,doc("fixed",13)),emptyMap()) { true })
        assertNull(receipt.copy(changes=listOf(first)).restorable(listOf(a,b),emptyMap()) { true })
        assertEquals(receipt,receipt.restorable(listOf(a,b),emptyMap()) { true })
    }

    @Test fun onlyUntouchedIndependentItemsCanBeRestoredAndStageBatchesStayTogether() {
        fun change(doc: JSONObject, old: Int) = PlanChange(doc.planTask(),doc.planTask(),emptySet(),emptySet(),
            doc(doc.getString("id"),old).planSlot(),doc.planSlot(),doc.planVersion())
        val first = change(a,8).copy(beforeExtras=listOf(period(9,10)),afterExtras=split.extraSlots!!)
        val second = change(b,13)
        val receipt = PlanReceipt("op",1,listOf(first,second))
        assertEquals(receipt,decodePlan("op",1,receipt.encode()))
        val modified = JSONObject(b.toString()).put("notes","本人修改")
        fun preview(another: JSONObject, extras: List<StudyWindow> = first.afterExtras,
                    record: PlanReceipt = receipt, more: List<JSONObject> = emptyList()) =
            record.restorable(listOf(a,another)+more,mapOf("a" to extras)) { true }
        assertEquals(receipt,preview(b))
        assertEquals(listOf(first),preview(modified)?.changes)
        assertNull(preview(modified,listOf(period(11,12))))
        assertNull(preview(modified,more=listOf(doc("other",9))))
        val stages = listOf(PlanStage(null,AgentGoal("s","阶段","g",true)))
        assertNull(preview(modified,record=receipt.copy(stages=stages)))
        assertEquals(listOf(second),receipt.remainingAfter(receipt.copy(changes=listOf(first)))?.changes)
        assertNull(receipt.remainingAfter(receipt))
    }
}
