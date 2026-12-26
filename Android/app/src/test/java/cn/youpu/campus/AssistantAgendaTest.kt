package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class AssistantAgendaTest {
    private val today = LocalDate.of(2026,12,27)
    private val query = CampusQuery(CampusSource.SCHEDULE)
    private fun week(number: Int, term: String = "2026秋", lessons: List<Lesson> = emptyList()) =
        Week(number,term,"12-26 18:00",lessons,List(7) {
            today.plusDays((number-17)*7L-6+it).format(DateTimeFormatter.ofPattern("MM/dd"))
        })

    @Test fun usesExplicitDatesBeforeToolDefaultsAndRejectsInvalidDates() {
        fun dates(question: String, tool: String = "") = agendaDates(question,query.copy(text=tool),today)
        assertEquals(listOf(today),dates("课程表"))
        assertEquals(listOf(today.plusDays(1)),dates("明天第1-2节","本周"))
        assertEquals(listOf(today.plusDays(2)),dates("安排","后天"))
        assertEquals(listOf(today.plusDays(5)),dates("下周五"))
        assertEquals(listOf(today.plusDays(5)),dates("2027年1月1日"))
        assertEquals((0..6).map { today.minusDays(6L-it) },dates("本周"))
        assertEquals((1..7).map { today.plusDays(it.toLong()) },dates("下周"))
        assertTrue(dates("2月30日","今天").isEmpty())
        assertTrue(dates("2027-02-29").isEmpty())
    }

    @Test fun onlyVerifiedWeeksAndDatesCanBeFree() {
        val current = week(17)
        val next = week(18)
        val january = today.plusDays(5)
        fun ask(weeks: List<Week>, day: LocalDate) =
            scheduleAnswer(weeks,17,today,listOf(day),query,"课表")
        assertTrue("无课" in ask(listOf(current,next),january).heading)
        assertTrue("未核实" in ask(listOf(current,week(18,"2027春")),january).heading)
        assertTrue("未核实" in ask(listOf(current,next),january.plusYears(6)).heading)
        assertTrue("未核实" in ask(listOf(week(17,"2020秋")),today).heading)
        assertTrue("未核实" in ask(listOf(Week(17,"2026秋","",emptyList()),next),january).heading)
        val partial = scheduleAnswer(listOf(current),17,today,listOf(today,today.plusDays(1)),query,"空闲")
        assertTrue("未核实" in partial.heading && today.plusDays(1).toString() in partial.heading)
    }

    @Test fun detectConflictsAndComputeFreeSlotsBeforeFilteringCourses() {
        val math = Lesson("高等数学",7,1,"","A楼")
        val lessons = listOf(math,math,math.copy(name="物理"),math.copy(name="英语",slot=2))
        fun ask(question: String) = scheduleAnswer(listOf(week(17,lessons=lessons)),17,today,
            listOf(today),query.copy(course="高数"),question)
        val row = ask("高数在哪上").rows.single()
        assertEquals("高等数学",row.title)
        assertTrue("第1–2节" in row.details && "冲突" in row.details && "A楼" in row.details)
        assertFalse("物理" in row.details)
        val free = ask("有空的节次").heading
        assertTrue("第5–6节" in free)
        assertFalse("第3–4节" in free)
        assertTrue(ask("下午高数").rows.isEmpty())
    }
}
