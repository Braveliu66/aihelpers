package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class GpaHistoryTest {
    private fun row(term: String, mark: String, rank: Int, total: Int, day: Int, scope: String = "semester") =
        JSONObject().put("scope",scope).put("key",term).put("checkedAt","2026-12-${day}T08:00:00Z")
            .put("data",JSONObject().put("from",term).put("to",term).put("average_text",mark)
                .put("rank",JSONArray().put(rank).put(total)).put("extra","private"))
    private fun packet(vararg records: JSONObject) = JSONObject().put("items",JSONArray(records.toList()))
    private fun ask(data: JSONObject, text: String, scope: String = "", operation: String = "", hidden: Boolean = false) =
        academicAnswer(CampusSource.GPA,data,text,LocalDateTime.of(2026,12,26,10,0),hidden,
            query = CampusQuery(CampusSource.GPA,scope = scope,operation = operation))

    @Test fun oldCacheAndServerBaselineAreMergedByInstantWithoutInventingChanges() {
        fun summary(day: Int, mark: String) = row("2025秋季",mark,2,20,day,"cumulative")
        val old = packet(summary(12,"84.0"))
        val server = summary(16,"87.0").put("history",JSONArray()
            .put(summary(14,"86.0")).put(summary(11,"83.0"))
            .put(summary(12,"84.0").put("checkedAt","2026-12-12T16:00:00+08:00")))
        val fresh = packet(server)
        mergeGpaHistory(old,fresh)
        assertFalse(server.getJSONArray("history").toString().contains("private"))
        val unchanged = packet(summary(19,"87.0"))
        mergeGpaHistory(fresh,unchanged)
        val next = packet(summary(20,"84.0"))
        mergeGpaHistory(unchanged,next)
        val history = ask(next,"累计排名的历史变化")
        assertEquals(listOf("83.0","84.0","86.0","87.0","84.0"),
            history.rows.map { it.details.substringAfter("学分绩 ").substringBefore(" ") })
        assertTrue("2026-12-11" in history.rows.first().title)
        assertTrue(ask(next,"累计历史",hidden = true).rows.isEmpty())
        val other = packet(summary(22,"90.0"))
        mergeGpaHistory(savedAcademic(JSONObject().put("owner","a").put("gpa",next),"b","b","gpa"),other)
        assertEquals(1,ask(other,"累计历史").rows.size)
        assertTrue("仅有" in ask(other,"累计历史").heading)
    }

    private val terms = packet(row("2026秋季","87.100",9,90,22),row("2026春季","86.000",10,80,17),
        row("2025秋季","85.700",12,80,12),row("2025秋季","88.000",5,80,21,"year"),
        row("2025秋季","90.100",3,80,23,"cumulative"))

    @Test fun defaultTrendReportsEverySemesterInOrderWithRelativeRankAndDenominator() {
        assertTrue(wantsGpaTrend("我的学分绩排名变化"))
        assertFalse(wantsGpaTrend("我的累计排名是多少"))
        assertFalse(wantsGpaTrend("我想提高绩点"))
        for (text in listOf("我的排名下滑了多少","我的专业排名掉了几名","专业名次有提升吗",
            "哪个学期学分绩最高","哪个学期排名最好","哪个学期最好")) {
            assertTrue(text,wantsGpaTrend(text))
        }
        assertFalse(wantsGpaTrend("我在专业前百分之几"))
        assertFalse(wantsGpaTrend("怎么提升绩点"))
        assertTrue("3.75%" in ask(terms,"我在专业前百分之几").rows.single().details)
        val response = ask(terms,"我的学分绩排名变化")
        assertEquals(listOf("2025秋季","2026春季","2026秋季"),response.rows.map { it.title })
        assertTrue("85.700" in response.rows.first().details)
        assertTrue("12 / 80" in response.rows.first().details)
        assertTrue("15.00%" in response.rows.first().details)
        assertTrue("前进 2 名" in response.rows[1].details)
        assertTrue("人数变化" in response.rows.last().details)
        assertTrue("+1.1" in response.rows.last().details)
        assertEquals(1,ask(terms,"学年学分绩变化").rows.size)
        assertTrue("90.100" in ask(terms,"累计排名").rows.single().details)
        assertEquals(2,ask(terms,"比较最近两个学期的学分绩").rows.size)
    }

    @Test fun transientEmptyResponsesDoNotEraseOrDisplayTheLastCurrentValue() {
        val original = packet(row("2025秋季","85.70",4,80,14,"cumulative"))
        val empty = packet()
        mergeGpaHistory(original,empty)
        assertTrue(ask(empty,"我的排名").rows.isEmpty())
        val fresh = packet(row("2025秋季","85.7",4,80,16,"cumulative"))
        mergeGpaHistory(empty,fresh)
        val history = ask(fresh,"累计排名变化")
        assertEquals(1,history.rows.size)
        assertTrue("2026-12-14" in history.rows.single().title)
    }

    @Test fun comparisonDoesNotSilentlySubstituteAnotherTermOrFillInMissingRanks() {
        val answer = ask(terms,"比较2026秋和2025秋的排名","semester","compare")
        assertEquals(listOf("2025秋季","2026秋季"),answer.rows.map { it.title })
        assertTrue("前进 3 名" in answer.rows.last().details)
        assertTrue("2024春" in ask(terms,"对比2024春和2025秋的学分绩").heading)
        val missing = packet(row("2025秋季","85",3,80,12),row("2026秋季","87",0,0,13))
        val response = ask(missing,"各学期学分绩排名变化")
        assertTrue("未提供" in response.rows.last().details)
        assertFalse("前进" in response.rows.last().details)
        assertTrue("缺失" in response.heading)
    }
}
