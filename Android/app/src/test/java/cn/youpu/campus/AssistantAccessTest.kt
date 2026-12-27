package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class AssistantAccessTest {
    private val original = AssistantAccess(cleared=1,visibility=0,hidden=false,academic=true,
        signedIn=true,campusDenied=false)

    private fun blocked(now: AssistantAccess) = availableSources.filterNot { now.permits(it,original) }.toSet()

    @Test fun clearingSchoolDataInvalidatesAllAcademicResultsIncludingRoomsAndExams() {
        assertTrue(blocked(original).isEmpty())
        val cleared = original.copy(cleared=2)
        assertEquals(setOf(CampusSource.GRADES,CampusSource.GPA,CampusSource.EXAMS,
            CampusSource.ROOMS,CampusSource.SCHEDULE),blocked(cleared))
        assertEquals(blocked(cleared),blocked(original.copy(academic=false)))
        assertTrue(cleared.permits(CampusSource.ROOMS,cleared))
    }

    @Test fun hidingAndShowingGradesAgainLeavesOnlyEarlierGradeResultsInvalid() {
        val grades = setOf(CampusSource.GRADES,CampusSource.GPA)
        assertEquals(grades,blocked(original.copy(hidden=true)))
        assertEquals(grades,blocked(original.copy(visibility=1)))
    }

    @Test fun campusDenialInvalidatesRestrictedArticlesOnly() {
        assertEquals(setOf(CampusSource.NOTICES,CampusSource.LECTURES,CampusSource.JOBS),
            blocked(original.copy(campusDenied=true)))
        val expired = original.copy(signedIn=false)
        assertFalse(expired.permits(CampusSource.EXAMS,original))
        assertFalse(expired.permits(CampusSource.NOTICES,original))
    }
}
