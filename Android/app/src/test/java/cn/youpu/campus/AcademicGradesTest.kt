package cn.youpu.campus

import java.time.LocalTime
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcademicGradesTest {
    private val records = listOf(
        JSONObject("""{"scope":"semester","data":{"from":"2025秋季","average_text":"90.50","rank":[6,100]}}"""),
        JSONObject("""{"scope":"semester","data":{"from":"2026春季","average_text":"91.700","rank":[4,100]}}"""),
        JSONObject("""{"scope":"cumulative","data":{"average_text":"90.90","rank":[5,101]}}""")
    )

    @Test fun summaryUsesOnlyMatchingSchoolRecords() {
        val current = gradeSummary(records, "2026春", hidden = false)!!
        assertEquals("91.700", current.average)
        assertEquals("4 / 100", current.rank)
        assertEquals("↑ 1.2", current.averageChange)
        assertEquals("↑ 2 名", current.rankChange)
        assertEquals("90.90", gradeSummary(records, null, false)!!.average)
        assertNull(gradeSummary(records, "2026夏", false)!!.average)
        assertNull(gradeSummary(records.dropLast(1), null, false)!!.rank)
        assertNull(gradeSummary(records, "2026春季", true))
    }

    @Test fun unknownRankAndMissingTermsDoNotCreateDeltas() {
        val fall = JSONObject("""{"scope":"semester","data":{"from":"2026秋季","average_text":"80","rank":[1,0]}}""")
        val missing = gradeSummary(records + fall, "2026秋季", false)!!
        assertNull(missing.rank)
        assertNull(missing.rankChange)
        assertNull(missing.averageChange)
        assertEquals(2, missing.ranks.size)
    }

    @Test fun scheduleTimelineOnlyUsesOneKnownCurrentPeriod() {
        val times = mapOf(1 to classRange("08:00-09:40"), 2 to classRange("10:00-11:40"), 3 to null)
        assertEquals(1 to 0f, currentSlotProgress(times, LocalTime.of(8,0)))
        assertEquals(1 to .5f, currentSlotProgress(times, LocalTime.of(8,50)))
        assertNull(currentSlotProgress(times, LocalTime.of(9,40)))
        assertNull(currentSlotProgress(times, LocalTime.NOON))
        assertNull(currentSlotProgress(times + (3 to times[1]), LocalTime.of(8,30)))
    }

    @Test fun nextCourseRequiresConfirmedDatesAndTimes() {
        val lessons = listOf(Lesson("甲",1,1,"",""),Lesson("乙",1,2,"",""))
        val now = LocalTime.of(10,0)
        val times = mapOf(1 to (LocalTime.of(8,0) to now), 2 to (now to LocalTime.of(11,0)))
        assertEquals(2, nextCourseSlot(lessons,times,now))
        assertNull(nextCourseSlot(null,times,now))
        assertNull(nextCourseSlot(lessons,times - 1,now))
        assertNull(nextCourseSlot(lessons,times,LocalTime.NOON))
    }
}
