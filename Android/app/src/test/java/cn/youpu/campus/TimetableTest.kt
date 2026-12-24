package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class TimetableTest {
    @Test fun weekShowsCrossYearDatesOnlyWhenSupplied() {
        val dates = listOf("12/28","12/29","12/30","12/31","01/01","01/02","01/03")
        val week = Week(18,"秋季","10:15",emptyList(),dates)
        assertEquals("12/28 – 01/03",week.range)
        assertEquals("01/01",week.dates[4])
        assertNull(Week(1,"秋季","10:15",emptyList()).range)
    }
    @Test fun exactWeekAndEmptyWeek() {
        assertEquals(17, weekNumber("第17周"))
        assertNull(weekNumber("总课表"))
        assertNull(weekNumber("第0周"))
        assertNull(weekNumber("第54周"))
        val week = Week(19, "2026秋季", "12-24 10:15", emptyList())
        assertTrue(week.at(7,6).isEmpty())
    }
    @Test fun simultaneousCoursesAreNotOverwritten() {
        val a = Lesson("甲", 2, 3, "教师一", "A")
        val b = Lesson("乙", 2, 3, "教师二", "B")
        val week = Week(5, "2026秋季","10:15", listOf(a,b))
        assertEquals(listOf(a,b),week.at(2,3))
        assertTrue(week.at(3,2).isEmpty())
    }
}
