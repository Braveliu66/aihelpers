package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class StudyProgressTest {
    @Test fun reportFillsOnlyTheExplicitProgressAndNeverChoosesATask() {
        assertEquals(StudyProgress(6,10), parseProgressReport("做了6/10题")?.value())
        assertEquals(StudyProgress(4,10), parseProgressReport("数学，实际做了 4 ／ 10 道题")?.value())
        assertEquals(StudyProgress(7,10), parseProgressReport("进度改成7/10")?.value())
        assertEquals(StudyProgress(note="已整理第一章"), parseProgressReport("记进度：已整理第一章")?.value())
        assertNull(parseProgressReport("求 6/10 的最简分数"))
        assertNull(parseProgressReport("6/10 去上课"))
    }

    @Test fun invalidReportsStayInTheLocalEditorForCorrection() {
        for (text in listOf("做了11/10题", "做了1/0题", "做了99999999999/10题")) {
            val draft = parseProgressReport(text)
            assertNotNull(draft)
            assertNull(draft!!.value())
        }
        assertNull(ProgressDraft("1","","说明").value())
        assertNull(ProgressDraft("","2").value())
        assertNull(ProgressDraft("-1","4").value())
        assertEquals(StudyProgress(0,10,"暂未开始"), ProgressDraft("0","10"," 暂未开始 ").value())
    }

    @Test fun distinguishCorrectionsFromDatesAndGeneralQuestions() {
        assertEquals(StudyProgress(6,10), parseProgressReport("6/10题")?.value())
        assertEquals(StudyProgress(4,10), parseProgressReport("更正进度，实际是4/10题")?.value())
        assertNull(parseProgressReport("请把考试日期改为6/10"))
        assertNull(parseProgressReport("进度条怎么画？"))
        assertNull(parseProgressReport("学习进度如何计算？"))
    }

    @Test fun correctingACountReplacesTheValueAndPreservesTheSeparateNote() {
        val old = StudyProgress(6,10,"复查错题")
        assertEquals(old.copy(done=4), parseProgressReport("改为4/10题")!!.applyTo(old).value())
        assertEquals(old.copy(note="重读题干"), parseProgressReport("记进度 重读题干")!!.applyTo(old).value())
        assertEquals(StudyProgress(), ProgressDraft().value())
    }

    @Test fun actualSpansAreTheOnlyTimeBudgetEvenWhenTheTimerWasPaused() {
        val record = FocusRecord(6000000L,false,listOf(Span(0,600000),Span(5000000,937000)),12)
        val first = mapOf("数学" to 12,"英语" to 8)
        assertEquals(337000L,record.unassignedMs(first))
        assertEquals(337000L,record.unassignedMs(first))
        assertEquals(37000L,record.unassignedMs(first + ("数学" to 17)))
        assertEquals(record.ms,record.unassignedMs(emptyMap()))
        assertNull(record.unassignedMs(first + ("数学" to 18)))
        assertNull(record.unassignedMs(mapOf("英语" to -1)))
        assertNull(record.unassignedMs(mapOf("英语" to Int.MAX_VALUE,"数学" to Int.MAX_VALUE)))
        assertEquals(1_537_000L, totals(listOf(record),java.time.ZoneOffset.UTC).values.sumOf { it.ms })
    }

    @Test fun finishingOrStoppingCreatesOneBudgetForAllSelectedTasks() {
        fun at(ms: Long) = Moment(1000 + ms,ms,1)
        val timer = FocusTimer(FocusPrefs(focus=5))
        timer.act(Action.START,at(0))
        val record = timer.act(Action.CHECK,at(300_000)).single()
        assertTrue(record.complete)
        assertEquals(60_000L,record.unassignedMs(mapOf("a" to 1,"b" to 2,"c" to 1)))
        assertTrue(timer.act(Action.CHECK,at(300_100)).isEmpty())
        assertTrue(timer.act(Action.STOP,at(300_200)).isEmpty())
        timer.act(Action.START,at(400_000))
        val early = timer.act(Action.STOP,at(461_000)).single()
        assertFalse(early.complete)
        assertEquals(1_000L,early.unassignedMs(mapOf("a" to 1)))
        assertNull(early.unassignedMs(mapOf("a" to 1,"b" to 1)))
    }

    @Test fun minutesBelongingToTrashedTasksAreNotAssignedTwice() {
        val record = FocusRecord(300_000,true,listOf(Span(0,300_000)),7)
        val old = ProgressSnapshot(emptyMap(),emptyMap(),record,mapOf("回收站" to 3))
        assertEquals(0L,record.unassignedMs(old.reserved + ("复习" to 2)))
        assertNull(record.unassignedMs(old.reserved + ("复习" to 3)))
    }
}
