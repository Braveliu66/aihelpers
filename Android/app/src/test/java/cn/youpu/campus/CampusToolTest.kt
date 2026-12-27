package cn.youpu.campus

import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CampusToolTest {
    private val today = LocalDate.of(2026, 12, 21)
    private val now = LocalDateTime.of(2026,12,21,10,0)
    @Test fun aCourseQuestionNeverFallsBackToUnrelatedScores() {
        fun course(name: String) = record(name,JSONObject().put("course",
            JSONObject().put("课程名称",name).put("最终成绩","86")))
        val data = JSONObject().put("items",JSONArray().put(course("高等数学（一）")).put(course("大学英语")))
        fun ask(text: String) = academicAnswer(CampusSource.GRADES,data,text,now,false)
        for (text in listOf("我的数学成绩是多少？","高数考了几分","高等数学(一)成绩")) {
            assertEquals(listOf("高等数学（一）"),ask(text).rows.map { it.title })
        }
        assertTrue(ask("物理成绩").rows.isEmpty())
        assertTrue(ask("我的成绩").rows.isEmpty())
        assertEquals(2,ask("列出全部成绩").rows.size)
    }

    @Test fun politeGradeRequestsKeepTheRequestedScope() {
        fun course(name: String) = record(name,JSONObject().put("course",
            JSONObject().put("课程名称",name).put("最终成绩","86")))
        val data = JSONObject().put("items",JSONArray().put(course("高等数学")).put(course("大学英语")))
        fun ask(text: String) = academicAnswer(CampusSource.GRADES,data,text,now,false,
            query = CampusQuery(CampusSource.GRADES,all = requestsAllScores(text)))
        for (text in listOf("查看全部成绩","请给我看一下所有成绩","查看我的成绩单")) {
            assertEquals(text,2,ask(text).rows.size)
        }
        for (text in listOf("帮我看一下高数的成绩","查看一下高数成绩","请问高数考了多少分？")) {
            assertEquals(text,"高等数学",ask(text).rows.single().title)
        }
        assertTrue(ask("查看物理全部成绩").rows.isEmpty())
        for (text in listOf("帮我查询一下我的成绩","帮我查一下最近的成绩","查看最新的全部成绩")) {
            val answer = ask(text)
            assertTrue(text,answer.rows.isEmpty())
            assertTrue(text,"请追问" in answer.heading)
        }
    }

    @Test fun aToolMayNotExpandTheQuestionOrDiscloseAmbiguousScores() {
        fun course(term: String, name: String, retry: String = "") = record(name,JSONObject()
            .put("kind","期末成绩查询").put("course", JSONObject().put("课程名称",name)
                .put("补考重修标记",retry).put("最终成绩","87")),term)
        val data = JSONObject().put("items",JSONArray().put(course("2025秋季","高等数学（一）"))
            .put(course("2026春季","高等数学（一）","重修")).put(course("2026秋季","大学英语")))
        fun ask(text: String, course: String = "", term: String = "", kind: String = "", all: Boolean = false) =
            academicAnswer(CampusSource.GRADES,data,text,now,false,
                query = CampusQuery(CampusSource.GRADES,course = course,term = term,kind = kind,all = all))
        val choices = ask("数学成绩",all = true)
        assertEquals(2,choices.rows.size)
        assertTrue(choices.rows.all { "数学" in it.title && "87" !in it.details && it.watchId.isEmpty() })
        assertFalse(choices.attachable)
        assertTrue("87" in ask("高数2025年秋季学期成绩","高等数学").rows.single().details)
        assertTrue("重修" in ask("那重修呢","数学",kind = "重修").rows.single().details)
        assertEquals("大学英语",ask("那英语呢","英语").rows.single().title)
        assertTrue(ask("物理成绩","英语",all = true).rows.isEmpty())
        assertTrue(ask("物理全部成绩",all = true).rows.isEmpty())
        assertTrue(ask("我的数学成绩","数学","2023春").rows.isEmpty())
        assertEquals(3,ask("列出所有成绩",all = true).rows.size)
        assertTrue(ask("高数期中成绩").rows.isEmpty())
    }

    @Test fun examToolFiltersCourseAndDistinguishesMissingSyncFromNoMatch() {
        val data = JSONObject().put("items",JSONArray().put(record("a",JSONObject().put("课程名称","高等数学")
            .put("考试具体时间","2026年12月21日").put("start","15:00").put("end","17:00"))))
        fun ask(name: String) = academicAnswer(CampusSource.EXAMS,data,name + "哪天考",now,false,
            query = CampusQuery(CampusSource.EXAMS, course = name))
        assertEquals("高等数学",ask("高数").rows.single().title)
        assertTrue(ask("英语").rows.isEmpty())
        assertTrue(academicAnswer(CampusSource.EXAMS,data,"英语什么时候考",now,false).rows.isEmpty())
        assertTrue("同步" in academicAnswer(CampusSource.GRADES,JSONObject().put("items",JSONArray()),
            "数学成绩",now,false).heading)
    }
    private fun record(key: String, data: JSONObject, scope: String = "2026秋") =
        JSONObject().put("scope",scope).put("key",key).put("checkedAt","2026-12-21T00:00:00Z").put("data",data)

    @Test fun examsPreserveUncertaintyAndLateResultsCannotReplaceTheNextExam() {
        fun exam(name: String, start: String, end: String) = record(name, JSONObject()
            .put("课程名称",name).put("考试具体时间","2026年12月21日").put("start",start).put("end",end))
        val data = JSONObject().put("items",JSONArray().put(exam("早场","8:00","9:00"))
            .put(exam("待定","","")).put(exam("物理","15:00","17:00")).put(exam("数学","11:00","13:00")))
        val next = academicAnswer(CampusSource.EXAMS,data,"下一场考试在哪",now,false)
        assertEquals("数学",next.rows.single().title)
        assertEquals("2026秋:数学",next.rows.single().watchId)
        assertTrue("考场待定" in next.rows.single().details)
        assertTrue("待定" in next.heading)
        val all = academicAnswer(CampusSource.EXAMS,data,"考试",now,false)
        assertEquals(listOf("数学","物理","待定"),all.rows.map { it.title })
        assertTrue("时间待定" in all.rows.last().details)
    }

    @Test fun hiddenMarksAreNotOfferedAsAttachmentOrInTheHeading() {
        val scores = JSONObject().put("items",JSONArray().put(record("a",JSONObject().put("course",JSONObject()
            .put("课程名称","数学").put("总成绩","91").put("最终成绩","95")))))
        val gpa = JSONObject().put("items",JSONArray().put(record("b",JSONObject().put("average_text","91.0")
            .put("rank",JSONArray("[5,30]")),"cumulative")))
        for ((source,data) in listOf(CampusSource.GRADES to scores, CampusSource.GPA to gpa)) {
            val hidden = academicAnswer(source,data,"",now,true)
            assertTrue(hidden.rows.isEmpty())
            assertFalse(hidden.attachable)
            assertFalse("91" in hidden.heading)
        }
        val score = academicAnswer(CampusSource.GRADES,scores,"",now,false).rows.single()
        assertTrue("95" in score.details && "91" !in score.details)
        assertEquals("2026秋:a",score.watchId)
        assertTrue("5 / 30" in academicAnswer(CampusSource.GPA,gpa,"",now,false).rows.single().details)
    }

    @Test fun roomsRequireValidDatesCurrentTermAndAvailableWholePeriods() {
        val week = Week(17,"2026秋","",emptyList(),(21..27).map { "12/$it" })
        val batch = JSONObject().put("term",week.term).put("first_week",17).put("last_week",18)
            .put("checked_at","2026-12-21T01:00:00Z")
            .put("rooms",JSONArray("""[{"week":17,"room":"M楼-101","availableMondayToSunday":[["1,2","5,6"],[],[],[],[],[],[]]},
            {"week":17,"room":"M楼-102","availableMondayToSunday":[["5,6"],[],[],[],[],[],[]]}]"""))
        fun ask(text: String) = academicAnswer(CampusSource.ROOMS,JSONObject().put("batch",batch),
            text,now,false,listOf(week),17)
        assertEquals("M楼-101",ask("今天第1-2节空教室").rows.single().title)
        assertEquals(2,ask("第5-6节空教室").rows.size)
        assertTrue(ask("第1-6节空教室").rows.isEmpty())
        assertTrue(ask("明天的空教室").rows.isEmpty())
        assertTrue(ask("下周有空教室吗").rows.isEmpty())
        assertTrue(ask("12月24日空教室").rows.isEmpty())
        batch.put("checked_at","2026-12-20T01:00:00Z")
        val prior = ask("今天第1-2节空教室")
        assertEquals("M楼-101",prior.rows.single().title)
        assertTrue("2026-12-20" in prior.heading && "上次" in prior.heading)
        assertTrue(ask("第1-6节空教室").rows.isEmpty())
        batch.put("checked_at","2026-12-22T01:00:00Z")
        assertTrue(ask("空教室").rows.isEmpty())
        batch.remove("checked_at")
        assertTrue(ask("空教室").rows.isEmpty())
        batch.put("checked_at","2026-12-21T01:00:00Z")
        batch.put("term","2026春")
        assertTrue(ask("空教室").rows.isEmpty())
        assertTrue(academicAnswer(CampusSource.ROOMS,JSONObject(),"",now,false).rows.isEmpty())
    }

    @Test fun routeQueriesBeforeChatWithoutConfusingVentingForAnAction() {
        val cases = mapOf(
            "我下一场考试在哪里，什么时候考，帮我安排复习" to "EXAMS",
            "高等数学什么时候考？" to "EXAMS",
            "帮我查一下专业排名" to "GPA",
            "我的学分绩是多少？" to "GPA",
            "帮我查一下本学期绩点" to "GPA",
            "我高等数学考了多少分" to "GRADES",
            "明天下午有空教室吗？" to "ROOMS",
            "帮我找个自习室" to "ROOMS",
            "我今天有几节课？" to "SCHEDULE",
            "今天还有哪些待办" to "TASKS",
            "最近有什么实习机会" to "JOBS",
            "今天有哪些校园讲座？" to "LECTURES"
        )
        for ((prompt, expected) in cases) {
            val source = parseCampusCommand(prompt,today) as? CampusSource
            assertEquals(prompt, expected, source?.name)
            assertTrue(prompt, source in availableSources)
        }
        for (prompt in listOf("我成绩不理想，有点难受", "我害怕下一场考试", "考试让我很焦虑", "我想提高绩点",
            "如何提高我的成绩", "不要查我的考试时间", "我对考试安排很不满意","我担心我的成绩")) {
            assertNull(prompt,parseCampusCommand(prompt,today))
        }
    }
}
