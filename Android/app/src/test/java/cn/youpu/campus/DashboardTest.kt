package cn.youpu.campus

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class DashboardTest {
    @Test fun schoolFailureDoesNotCloseAnExistingAppSession() {
        assertTrue(enteredCampus(hasAccount = true, preview = false, guest = false))
        assertFalse(enteredCampus(hasAccount = false, preview = false, guest = false))
        assertTrue(enteredCampus(hasAccount = false, preview = true, guest = false))
        assertTrue(enteredCampus(hasAccount = false, preview = false, guest = true))
    }

    @Test fun todayChecksDatesAndKeepsSimultaneousLessons() {
        val day = LocalDate.of(2027, 1, 1)
        val first = Lesson("甲", 5, 1, "", "")
        val other = first.copy(name = "乙")
        val last = first.copy(slot = 4)
        val week = Week(18, "秋", "", listOf(last, first, first.copy(day = 6), other),
            listOf("12/28","12/29","12/30","12/31","01/01","01/02","01/03"))
        assertEquals(listOf(first, other, last), week.onDate(day))
        assertEquals(emptyList<Lesson>(), week.onDate(day.plusDays(2)))
        assertNull(week.onDate(day.plusWeeks(1)))
        assertNull(Week(18, "秋", "", emptyList()).onDate(day))
    }
}
