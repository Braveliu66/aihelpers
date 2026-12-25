package cn.youpu.campus

import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcademicRecordsTest {
    @Test fun weeksUseSchoolDatesIncludingNewYear() {
        val start = LocalDate.of(2026,12,21)
        fun dates(offset: Int) = List(7) { start.plusDays(offset + it.toLong()).format(java.time.format.DateTimeFormatter.ofPattern("MM/dd")) }
        assertEquals("12月21日–27日 · 第17周", roomWeekTitle(17, dates(0)))
        assertEquals("12月28日–1月3日 · 第18周", roomWeekTitle(18, dates(7)))
        assertEquals("1月4日–10日 · 第19周", roomWeekTitle(19, dates(14)))
        assertEquals("第18周 · 日期待核实", roomWeekTitle(18, emptyList()))
    }

    @Test fun roomGridGroupsLabelsWithoutLosingOccupiedRoomsOrMixedBuildings() {
        fun room(name: String) = RoomEntry(JSONObject().put("room", name).put("building","宁学楼")
            .put("availableMondayToSunday", JSONArray("[[],[],[],[],[],[],[]]")))
        val rows = listOf(room("M楼-102"), room("M楼-108"), room("M楼-201"), room("E楼-406"), room("工程训练中心"))
        assertEquals("M102", rows.first().shortName)
        assertEquals("E楼", rows[3].block)
        assertEquals(0, rows.last().floor)
        assertEquals(2, roomGrid(rows, "M楼", 1, "", IntRange.EMPTY, 0).size)
        assertTrue(roomGrid(rows, "M楼", 1, "", 1..2, 0).isEmpty())
        assertEquals("M201", roomGrid(rows, "E楼", 4, "m20", IntRange.EMPTY, 0).single().shortName)
        assertEquals(2, room("7公寓-东211").floor)
        assertEquals(2, room("12公寓-二楼讲竹堂").floor)
        assertEquals(0, room("H楼-1301").floor)
        assertFalse(RoomEntry(JSONObject()).known(0))
        assertTrue(rows.first().known(0))
    }

    @Test fun examsRespectEndTimeAndUnknownDates() {
        val now = LocalDateTime.parse("2026-01-01T09:30")
        val data = JSONObject("""{"课程名称":"示例","考试具体时间":"2026年01月01日(第1周 星期四)09:00-10:00","start":"9:00","end":"10:00"}""")
        val exam = ExamEntry(data)
        assertEquals("进行中", exam.countdown(now))
        assertEquals("已结束", exam.group(now.plusMinutes(30)))
        assertEquals("待考试", exam.group(now.minusDays(1)))
        assertEquals("时间待定", ExamEntry(JSONObject()).group(now))
        assertEquals("时间待定", ExamEntry(data.put("考试具体时间","2026年2月30日")).group(now))
    }

    @Test fun everySelectedPeriodMustBeAvailableAndDuplicatesSurvive() {
        val obj = JSONObject("""{"room":"101","building":"A","ambiguous":true,"availableMondayToSunday":[["1,2","3,4","7,8"],[],[],[],[],[],[]]}""")
        val list = roomEntries(JSONArray().put(obj).put(obj))
        assertEquals(2, list.size)
        assertTrue(list.all { it.available(0, 1..2) && it.ambiguous })
        assertFalse(list.first().available(0, 2..4))
        assertFalse(list.first().available(1, IntRange.EMPTY))
        assertEquals(2..4, toggleRange(2..2, 4))
        assertEquals(4..4, toggleRange(2..4, 3))
    }

    @Test fun scoresUseSchoolFlagAndKeepEveryAttempt() {
        fun row(term: String, flag: String?) = JSONObject().put("scope", term)
            .put("data", JSONObject().put("kind", "期末成绩查询")
                .put("course", JSONObject().put("课程名称", "示例课程").put("是否考试课", flag)))
        val rows = JSONArray().put(row("2025夏季", "是")).put(row("2025春季", "是"))
            .put(row("2025秋季", null)).put(row("2025秋季", "否")).put(row("2025秋季", "是"))
        val scores = scoreEntries(rows)
        assertEquals("2025秋季", scores.first().term)
        assertEquals(3, scores.count { it.matches("2025秋季", "示例", false) })
        assertEquals(3, scores.count { it.matches(null, "", true) })
        assertFalse(scores.any { it.matches(null, "不存在", false) })
    }

    @Test fun summaryPreservesSchoolPrecisionAndRank() {
        val summary = JSONObject("""{"from":"2025秋季","to":"2025秋季","average_text":"85.700","rank":[3,98]}""")
        assertEquals("85.700", summary.valueOfField("average_text"))
        assertEquals("3 / 98", schoolRank(summary))
        assertNull(schoolRank(JSONObject()))
        assertNull(schoolRank(JSONObject("""{"rank":[1]}""")))
        assertEquals(2, termOrder("2025秋季") - termOrder("2025春季"))
    }

    @Test fun chartLabelsKeepPrecisionAndNeverInventMissingTermsOrRank() {
        val first = JSONObject("""{"from":"2025春季","average":85.7,"average_text":"85.700","rank":[3,98]}""")
        val next = JSONObject("""{"from":"2025秋季","average":88.0,"average_text":"88.00"}""")
        val terms = listOf(first, JSONObject(), next)
        assertEquals(listOf("85.700", "88.00"), trendPoints(terms, false).map { it.label })
        assertEquals(listOf("第3名"), trendPoints(terms, true).map { it.label })
        assertEquals(listOf("2025春季","2025秋季"), trendPoints(terms, false).map { it.term })
    }
}
