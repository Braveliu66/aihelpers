package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class StudyDraftTest {
    private val day = LocalDate.of(2027,1,11)
    private fun time(hour: Int) = day.atTime(hour,0)
    private fun millis(hour: Int) = time(hour).toString().taskEpoch()!!
    private fun task(id: String) = JSONObject().put("id",id).put("title","待办$id")
        .put("date",day.toString()).put("notes","私人原文")
    private val docs = listOf(task("a").put("start",time(8).toString()).put("end",time(9).toString()),task("b"),task("c"))
    private fun move(index: Int, hour: Int) = docs[index].let {
        PlanItem(it.getString("title"),day,it.planTask(),start=LocalTime.of(hour,0),
            end=LocalTime.of(hour+1,0),source=it.toString())
    }
    private val rows = listOf(move(0,10),move(1,8),move(2,14))
    private val draft = StudyDraft(rows,permission=12,expectedExtras=emptyMap())
    private val all = draft.copy(selected=setOf("a","b","c"))

    @Test fun aMovedTaskMayFreeASlotButAConflictBlocksItsDependentsOnly() {
        assertTrue(draft.chosen.isEmpty())
        assertTrue(all.issues(docs,emptyMap(),emptyList(),day,emptyMap()).isEmpty())
        val issues = all.issues(docs,emptyMap(),emptyList(),day,mapOf("a" to "课程冲突"))
        assertEquals(setOf("a","b"),issues.keys)
        // 出现新冲突时不偷偷缩减本次写入范围。
        assertEquals(rows,all.chosen)
        val separate = all.copy(selected=all.selected-issues.keys)
        assertEquals(listOf(rows.last()),separate.chosen)
        assertEquals(setOf("b"),separate.issues(docs,emptyMap(),emptyList(),day,emptyMap()).keys)
    }

    @Test fun changedSourceAndOverlappingExtraSlotsAreMarkedByTask() {
        val extra = StudyWindow(time(14),time(15))
        val edited = all.copy(items=rows.mapIndexed { i,row -> if (i == 1) row.copy(extraSlots=listOf(extra)) else row })
        assertEquals(setOf("b","c"),edited.issues(docs,emptyMap(),emptyList(),day,emptyMap()).keys)
        assertEquals(setOf("c"),all.issues(docs,mapOf("c" to listOf(extra)),emptyList(),day,emptyMap()).keys)
        docs.last().put("notes","后来修改")
        assertEquals(setOf("c"),all.issues(docs,emptyMap(),emptyList(),day,emptyMap()).keys)
    }

    @Test fun minimalLocalRecordRestoresOnlyLiveRowsAndRequiresNewReviewOnChange() {
        val item = rows.first().copy(extraSlots=listOf(StudyWindow(time(16),time(17))))
        val saved = all.copy(items=listOf(item,rows[2]),name="下午",deadlines=mapOf("a" to millis(18))).record()
        assertFalse(saved.toString().contains("私人原文"))
        assertFalse(saved.toString().contains("待办a"))
        fun restored(hour: Int, permission: Long = 12) = saved.restoreStudyDraft("key",docs.associateBy {
            it.getString("id")
        },emptyMap(),permission,millis(hour))
        assertNull(restored(7,13))
        val reopened = restored(7)!!
        assertEquals("下午",reopened.name)
        assertEquals(setOf("a","c"),reopened.selected)
        assertEquals(item.extraSlots,reopened.items.first().extraSlots)
        assertEquals(mapOf("a" to millis(18)),reopened.deadlines)
        docs.first().put("notes","已变更")
        assertEquals(setOf("a"),restored(7)!!.changed)
        assertEquals(setOf("c"),restored(7)!!.selected)
        assertEquals(1,restored(15)!!.items.size)
        assertNull(restored(17))
        docs.forEach { it.put("done",true) }
        assertNull(restored(7))
    }

    @Test fun aConfirmedExamEndsDraftRetentionEvenIfTheSlotIsLater() {
        val saved = draft.copy(items=listOf(rows[2]),deadlines=mapOf("c" to millis(12))).record()
        assertNull(saved.restoreStudyDraft("key",mapOf("c" to docs[2]),emptyMap(),12,millis(12)))
    }

    @Test fun simultaneousExamsRestoreByTaskAndDiscardExpiredKeysWithoutKeepingTitles() {
        val keys = mapOf("a" to readOwner("insight","数学补考"),"c" to readOwner("insight","数学重修"))
        val limits = keys.mapValues { millis(18) }
        val record = draft.copy(deadlines=limits,examKeys=keys).record()
        val current = docs.associateBy { it.getString("id") }
        fun restored(at: Int) = JSONObject(record.toString()).restoreStudyDraft("key",current,emptyMap(),12,millis(at))!!
        assertFalse(record.toString().contains("数学"))
        assertEquals(limits,restored(7).deadlines)
        assertEquals(keys,restored(7).examKeys)
        assertEquals(mapOf("c" to keys.getValue("c")),restored(11).examKeys)
        val legacy = draft.copy(deadlines=limits).record()
        assertTrue(legacy.restoreStudyDraft("key",current,emptyMap(),12,millis(7))!!.examKeys.isEmpty())
    }

    @Test fun aNewPastSegmentCannotPassPreviewAsItsOwnHistory() {
        val yesterday = listOf(StudyWindow(time(8).minusDays(1),time(9).minusDays(1)))
        val moved = all.copy(items=listOf(rows.last().copy(extraSlots=yesterday)),selected=setOf("c"))
        assertEquals(setOf("c"),moved.issues(docs,emptyMap(),emptyList(),day,emptyMap()).keys)
        val before = mapOf("c" to yesterday)
        assertTrue(moved.copy(expectedExtras=before).issues(docs,before,emptyList(),day,emptyMap()).isEmpty())
    }

    @Test fun adoptionKeepsUnrelatedSelectionsAndForcesReviewOfTheSameTaskInAlternatives() {
        val adopted = setOf("c")
        val saved = all.record()
        val remaining = saved.afterStudyAdoption(adopted,true)
        assertEquals(listOf("a","b"),remaining.map { it.getString("id") })
        val alternative = all.copy(name="备选").record()
        alternative.afterStudyAdoption(adopted,false)
        val reopened = alternative.restoreStudyDraft("alt",docs.associateBy { it.getString("id") },
            emptyMap(),12,millis(7))!!
        assertEquals(setOf("c"),reopened.changed)
        assertEquals(setOf("a","b"),reopened.selected)
    }
}
