package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class AgentInsightTest {
    @Test fun adviceLinksToItsExactSource() {
        fun target(source: CampusSource) = InsightFact(source,"abc123","同名内容","详情").destination()
        assertEquals("校园资讯:abc123",target(CampusSource.NOTICES))
        assertEquals("校招信息:abc123",target(CampusSource.JOBS))
        assertEquals("考试安排",target(CampusSource.EXAMS))
        assertEquals("查成绩",target(CampusSource.GRADES))
        assertEquals("待办清单",target(CampusSource.TASKS))
    }

    private val day = LocalDate.parse("2026-12-23")
    private val exam = InsightFact(CampusSource.EXAMS,"秋:X","高等数学","周五",day.plusDays(2))
    private val task = LocalTask("one","高等数学期末复习",day.plusDays(3))

    @Test fun earlierExamNeedsAnExplicitAffectedPlanForAnAlert() {
        val note = assessFact(exam, day.plusDays(4), listOf(task), emptyList(), day, true)!!
        assertTrue(note.risk)
        assertEquals(task,note.plan.single().existing)
        assertEquals(day.plusDays(1),note.plan.single().day)
        for (other in listOf(task.copy(title="高等数学整理笔记"),task.copy(finished=1),
                task.copy(date=day.plusDays(2)),task.copy(title="数学复习"))) {
            val result = assessFact(exam,day.plusDays(4),listOf(other), emptyList(),day,true)
            assertNotEquals(true,result?.risk)
            assertTrue(result?.plan.isNullOrEmpty())
        }
        assertNotEquals(true,assessFact(exam,null,listOf(task),emptyList(),day,true)?.risk)
        assertNotEquals(true,assessFact(exam.copy(day=null),day.plusDays(4),listOf(task),emptyList(),day,true)?.risk)
    }

    @Test fun relevanceAndPrivacyAreDifferent() {
        val fact = InsightFact(CampusSource.JOBS,"a","移动端 Android 实习","明天截止")
        val goal = "Android 工程师"
        val note = assessFact(fact,null,emptyList(),listOf(goal),day,false)!!
        assertTrue(note.reason.contains(goal))
        assertFalse(note.candidate.text.contains(goal))
        assertNull(assessFact(fact,null,emptyList(),emptyList(),day,false))
        assertNotNull(assessFact(fact,null,emptyList(),emptyList(),day,true))
    }

    @Test fun deduplicateWithoutLosingChangesOrMatchingAnotherCourse() {
        assertEquals(exam.key,exam.copy(checked="新的核实时间").key)
        assertNotEquals(exam.key,exam.copy(detail="周三").key)
        assertFalse(InsightWatch(CampusSource.EXAMS,"春:X",exam.title).matches(exam))
        assertTrue(InsightWatch(CampusSource.EXAMS,exam.id,exam.title).matches(exam))
        assertFalse(InsightWatch(CampusSource.GRADES,exam.id,exam.title).matches(exam))
    }

    @Test fun individualGrantDoesNotExposeOtherRecordsOrRelatedPersonalTasks() {
        val state = InsightState()
        val other = exam.copy(id = "秋:Y",title = "线性代数")
        val watch = InsightWatch(exam.source,exam.id,exam.title)
        fun notes(item: InsightFact) = state.compare(listOf(item,other),listOf(task),emptyList(),day)
        assertTrue(notes(exam).isEmpty())
        state.toggle(watch)
        assertEquals(exam.id,notes(exam.copy(day=day.plusDays(4))).single().fact.id)
        assertFalse(notes(exam).single().risk)
        state.allow(CampusSource.TASKS,true)
        val matched = notes(exam).single()
        assertTrue(matched.risk)
        assertFalse(matched.candidate.text.contains(task.title))
        state.select(matched.candidate)
        assertNotNull(state.candidate())
        state.toggle(watch)
        assertNull(state.candidate())
        assertTrue(notes(exam).isEmpty())
    }

    @Test fun revokedExpiredAndDismissedFactsAreNeverCandidates() {
        val state = InsightState()
        state.allow(CampusSource.EXAMS,true)
        val value = InsightCandidate(exam.key,exam.source,exam.title)
        state.select(value.copy(expires=Instant.EPOCH))
        assertNull(state.candidate())
        state.select(value)
        state.data.put("advice","建议")
        state.select(value)
        assertEquals("建议",state.data.getString("advice"))
        state.dismiss(exam.key)
        assertNull(state.candidate())
        assertFalse(state.data.has("advice"))
        assertTrue(state.compare(listOf(exam),emptyList(),emptyList(),day).isEmpty())
        val moved = exam.copy(day=day.plusDays(1))
        assertEquals(moved,state.compare(listOf(moved),emptyList(),emptyList(),day).single().fact)
        state.select(value.copy(key=moved.key))
        state.allow(CampusSource.EXAMS,false)
        assertNull(state.candidate())
        assertTrue(state.compare(listOf(moved),emptyList(),emptyList(),day).isEmpty())
    }

    @Test fun duplicateExamIdentifiersCannotCreateAutomaticReschedule() {
        val state = InsightState()
        state.allow(CampusSource.EXAMS,true)
        state.allow(CampusSource.TASKS,true)
        fun notes(item: InsightFact) = state.compare(listOf(item.copy(id="x#1"),item.copy(id="x#2")),
            listOf(task),emptyList(),day)
        notes(exam.copy(day=day.plusDays(4)))
        assertTrue(notes(exam).all { !it.risk && it.plan.isEmpty() })
    }
}
