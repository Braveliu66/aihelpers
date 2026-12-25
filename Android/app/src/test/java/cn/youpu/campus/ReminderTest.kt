package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReminderTest {
    @Test fun courseDateRequiresAConfirmedWeekAndHandlesNewYear() {
        val next = Week(19,"term","",listOf(Lesson("示例",5,1,"","A1")),
            listOf("12/28","12/29","12/30","12/31","01/01","01/02","01/03"))
        val rows = courseDates(listOf(next), LocalDate.of(2026,12,31))
        assertEquals("2027-01-01",requireNotNull(rows).single().getString("date"))
        assertNull(courseDates(listOf(next),LocalDate.of(2026,9,1)))
        assertNull(classRange("08:00-07:00"))
        assertNull(classRange("25:00-26:00"))
        assertNotNull(classRange("08:00-09:35"))
    }

    @Test fun onlyNewlyDueTimersFireOnceAndMissedMilestonesCollapse() {
        val times = listOf(60,30,15)
        val first = dueChecks(1_000_000L,0,0,times)
        assertTrue(first.isEmpty())
        assertEquals(listOf(15),dueChecks(1_000_000L,0,500_000L,times))
        assertTrue(dueChecks(1_000_000L,500_000L,500_001L,times).isEmpty())
        assertTrue(dueChecks(1_000_000L,0,1_000_001L,times).isEmpty())
        assertEquals(listOf(0),dueChecks(1_000_000L,0,1_000_001L,times + 0))
    }

    @Test fun examSeatChangeAndCorrectionAreMaterial() {
        fun row(time: String,seat: String,rev: Int)=JSONObject().put("scope","2026秋").put("key","x").put("revision",rev)
            .put("data",JSONObject().put("课程名称","示例").put("考试具体时间","2026年12月30日")
                .put("start",time).put("end","12:00").put("座位号",seat))
        val first = examReminder(row("09:00","1",1))
        assertEquals(first,examReminder(row("09:00","1",2)))
        assertNotEquals(first,examReminder(row("09:00","2",2)))
        assertNotEquals(first,examReminder(row("10:00","1",2)))
        assertNull(examReminder(row("待定","2",3)).at)
        val state = JSONObject()
        assertEquals("近期考试安排",examUpdates(listOf(row("09:00","1",1)),state,0,true).single().title)
        assertTrue(examUpdates(listOf(row("09:00","1",2)),state,0,true).isEmpty())
        assertTrue(examUpdates(emptyList(),state,0,true).isEmpty())
        assertEquals(1,state.rows("exams").size)
        val changed = examUpdates(listOf(row("10:00","2",3)),state,0,true).single()
        assertEquals("考试时间变更",changed.title)
        assertTrue(changed.body.contains("座位 2"))
    }

    @Test fun gradeAlertCountsOnlyMaterialVersionsWithoutExposingMarks() {
        fun score(revision: Int) = JSONObject().put("scope","2026秋").put("key","x").put("revision",revision)
            .put("data",JSONObject().put("course",JSONObject().put("成绩","98").put("课程名称","示例")))
        val state = JSONObject()
        assertNull(gradeUpdates("scores",listOf(score(1)),state))
        assertNull(gradeUpdates("scores",emptyList(),state))
        assertNull(gradeUpdates("scores",listOf(score(1)),state))
        val changed = requireNotNull(gradeUpdates("scores",listOf(score(2)),state))
        assertTrue(changed.body.contains("更新 1 条"))
        assertFalse(changed.body.contains("98"))
        assertFalse(changed.body.contains("示例"))
    }

    @Test fun deadlinesSurvivePlanReceiptRoundTrip() {
        val before = LocalTask("id","课程复习",LocalDate.of(2026,9,2),deadline=1700000000000L)
        val change = PlanChange(before,before.copy(date=before.date.plusDays(1)), emptySet(),emptySet())
        assertEquals(listOf(change),decodeChanges(encodeChanges(listOf(change))))
    }
}
