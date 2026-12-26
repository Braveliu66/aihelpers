package cn.youpu.campus

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentLoopTest {
    private val api = AssistantConfig(DEEPSEEK,FLASH,"test-key")
    private val day = LocalDate.of(2026,12,25)
    private fun body(q: String) = assistantBody(api,emptyList(),q,Thinking.AUTO,false)
    private fun call(name: String, args: String = "{}", id: String = name) =
        ModelReply(Answer(""),listOf(ModelCall(id,name,args)))
    private val done = ModelReply(Answer("核对完毕"),emptyList())

    @Test fun declineCanRequestOnlyTheRelevantTermAndCompareOnDevice() = runBlocking {
        val q = "为什么我的学分绩排名下降了？"
        val gpa = JSONObject("""{"items":[
            {"scope":"semester","data":{"from":"2025春","average_text":"86","rank":[8,100]}},
            {"scope":"semester","data":{"from":"2025秋","average_text":"80","rank":[19,100]}},
            {"scope":"cumulative","data":{"average_text":"83","rank":[12,100]}}]}""")
        val grades = JSONObject("""{"items":[
            {"scope":"2025春","data":{"kind":"期末成绩查询","course":{"课程名称":"无关的课程","最终成绩":"99","学分":"2"}}},
            {"scope":"2025秋","data":{"kind":"期末成绩查询","course":{"课程名称":"样例课","最终成绩":"80","学分":"3"}}}]}""")
        val grants = mutableListOf<CampusSource>()
        var calls = 0
        val response = chatWithTools(body(q),q,day,null,{ payload ->
            val sent = payload.getJSONArray("messages").toString()
            assertFalse("GradeChart" in sent || "points" in sent)
            assertTrue("2025春" in sent && "2025秋" in sent)
            assertFalse("无关的课程" in sent || "12 / 100" in sent)
            if (++calls == 1) {
                assertEquals(listOf(CampusSource.GPA),grants)
                call("get_grades","""{"term":"2025秋","operation":"summary"}""")
            } else {
                assertTrue("加权 80.00" in sent)
                done
            }
        },prepare={ batch -> grants.addAll(batch.map { it.source }) }) { query ->
            val data = if (query.source == CampusSource.GPA) gpa else grades
            academicAnswer(query.source,data,q,day.atStartOfDay(),false,query=query)
        }
        assertEquals(listOf(8,19),response.chart?.points?.map { it.rank })
        assertEquals(listOf(CampusSource.GPA,CampusSource.GRADES),grants)
        assertEquals(2,calls)
    }

    @Test fun fourthRequestIsFinalAndCannotReadAnExtraSource() = runBlocking {
        val q = "综合分析我的学业和时间安排"
        var round = 0
        var reads = 0
        val response = chatWithTools(body(q),q,day,null,{ request ->
            round++
            assertEquals(round < 4,request.has("tools"))
            if (round == 4) done else call("get_grades","""{"term":"202${round}春","operation":"summary"}""")
        }) {
            reads++
            CampusAnswer(it.term)
        }
        assertEquals(4,round)
        assertEquals(3,reads)
        assertEquals(done.answer,response.answer)
    }

    @Test fun identicalCallsReuseDataThenCloseTools() = runBlocking {
        val q = "我有哪些可用资料"
        var rounds = 0
        var reads = 0
        chatWithTools(body(q),q,day,null,{ request ->
            rounds++
            if (request.has("tools")) call("get_gpa",id="g$rounds") else done
        }) { reads++; CampusAnswer("一条") }
        assertEquals(1,reads)
        assertEquals(3,rounds)
    }

    @Test fun confirmAgendaBeforeReadingAndLoadIndependentSourcesTogether() = runBlocking {
        val q = "今天还有什么事？"
        val started = CompletableDeferred<Unit>()
        var checked = false
        var calls = 0
        withTimeout(2000) {
            chatWithTools(body(q),q,day,null,{ request ->
                calls++
                assertTrue("课表数据" in request.toString() && "待办数据" in request.toString())
                done
            },prepare={ queries ->
                assertEquals(listOf(CampusSource.SCHEDULE,CampusSource.TASKS),queries.map { it.source })
                checked = true
            }) {
                assertTrue(checked)
                if (it.source == CampusSource.SCHEDULE) started.await() else started.complete(Unit)
                CampusAnswer(it.source.label + "数据")
            }
        }
        assertEquals(1,calls)
    }

    @Test fun negativeQuestionDoesNotPreloadOrExposeLookupTools() = runBlocking {
        val q = "别查我的学分绩排名变化"
        val reply = chatWithTools(body(q),q,day,null,{ request ->
            assertFalse(request.has("tools"))
            done
        }) { error("不允许预加载") }
        assertNull(reply.followUp)
    }

    @Test fun explicitRankHistoryKeepsScopesSeparate() {
        assertEquals("history",localQueries("我的累计排名变化",day,null).single().scope)
        assertEquals("year",localQueries("各学年学分绩排名趋势",day,null).single().scope)
        assertEquals("semester",localQueries("我的学分绩排名变化",day,null).single().scope)
    }

    @Test fun rankingChangesUseAllTermsBeforeFirstAnswer() = runBlocking {
        val q = "我的学分绩排名变化"
        var requests = 0
        val chat = chatWithTools(body(q),q,day,null,{
            requests++
            assertTrue("2025秋" in it.toString() && "2026春" in it.toString())
            done
        }) {
            assertEquals(CampusSource.GPA,it.source)
            CampusAnswer("分学期",listOf(CampusItem("2025秋","第20名"),CampusItem("2026春","第9名")))
        }
        assertEquals(1,requests)
        assertEquals(CampusSource.GPA,chat.followUp?.source)
    }

    @Test fun aSecondLookupCanUseTheFirstResult() = runBlocking {
        val q = "结合我的学业数据分析一下进步的原因"
        var rounds = 0
        val sources = mutableListOf<CampusSource>()
        val result = chatWithTools(body(q),q,day,null,{ request ->
            when (++rounds) {
                1 -> call("get_gpa")
                2 -> {
                    assertTrue(request.has("tools"))
                    assertTrue("2025秋" in request.toString())
                    call("get_grades","""{"term":"2025秋"}""")
                }
                else -> {
                    assertTrue("加权" in request.toString())
                    done
                }
            }
        }) {
            sources.add(it.source)
            if (it.source == CampusSource.GPA) CampusAnswer("2025秋") else CampusAnswer("加权")
        }
        assertEquals(3,rounds)
        assertEquals(listOf(CampusSource.GPA,CampusSource.GRADES),sources)
        assertEquals(done.answer,result.answer)
        assertTrue("学分绩" in result.detail && "成绩" in result.detail)
    }
}
