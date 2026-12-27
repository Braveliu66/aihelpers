package cn.youpu.campus

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AssistantToolsTest {
    private val api = AssistantConfig(DEEPSEEK,FLASH,"test-key")
    private val day = LocalDate.of(2026,12,26)
    private fun body(text:String) = assistantBody(api,emptyList(),text,Thinking.AUTO,false)
    private val question = "我的数学成绩是多少？"
    private val grade = ModelCall("id1","get_grades","""{"course":"数学"}""")
    private val result = ModelReply(Answer("高等数学（一）86 分"),emptyList())

    @Test fun reviewFreshDataBeforeAnyToolResultIsSent() = runBlocking {
        var calls = 0
        val seen = mutableListOf<String>()
        chatWithTools(body(question),question,day,null,{
            if (++calls == 1) ModelReply(Answer(""),listOf(grade))
            else {
                assertTrue(seen.single().contains("数学 86"))
                assertFalse(seen.single().contains("private-id"))
                result
            }
        },review = { seen.add(it) }) {
            CampusAnswer("本学期",listOf(CampusItem("数学 86",watchId = "private-id")))
        }
        assertEquals(2,calls)
    }

    @Test fun refusingPreloadedFactsStopsBeforeRequest() = runBlocking {
        var sent = false
        try {
            chatWithTools(body(question),question,day,null,{ sent = true; result },
                fastSources = setOf(CampusSource.GRADES),review = { throw ModelError("取消") }) {
                CampusAnswer("成绩")
            }
            fail()
        } catch (_: ModelError) { assertFalse(sent) }
    }

    @Test fun legacyLocalGrantsNeverEnableExternalSharing() {
        val prefs = JSONObject("""{"allowed":["GRADES","TASKS"]}""")
        assertTrue(CampusSource.GRADES in savedSources(prefs,"allowed"))
        assertTrue(savedSources(prefs,"shared").isEmpty())
        prefs.put("shared",org.json.JSONArray("""["TASKS","HELP","UNKNOWN"]"""))
        assertEquals(setOf(CampusSource.TASKS),savedSources(prefs,"shared"))
    }

    @Test fun allRegisteredToolsRoundTripWithoutInternalIdentifiers() = runBlocking {
        val seen = mutableSetOf<CampusSource>()
        val q = "我想了解今天的安排和校园情况"
        var attempts = 0
        chatWithTools(body(q),q,day,null,{ request ->
            if (++attempts == 1) {
                val tools = request.getJSONArray("tools")
                ModelReply(Answer(""),List(tools.length()) { index ->
                    ModelCall("call$index",tools.getJSONObject(index).getJSONObject("function").getString("name"),"{}")
                })
            } else {
                assertFalse(request.has("tools"))
                assertFalse(request.toString().contains("private-id"))
                assertEquals(3 + availableSources.size,request.getJSONArray("messages").length())
                result
            }
        }) { query ->
            seen.add(query.source)
            CampusAnswer("核实时间",listOf(CampusItem(query.source.label,watchId = "private-id")))
        }
        assertEquals(availableSources.toSet(),seen)
        assertEquals(2,attempts)
    }

    @Test fun mathQuestionFiltersBeforeSendingToTheModel() = runBlocking {
        val rows = org.json.JSONArray()
        for ((name,score) in listOf("高等数学（一）" to "86","大学英语" to "92"))
            rows.put(JSONObject().put("scope","2026秋").put("data",JSONObject().put("course",
                JSONObject().put("课程名称",name).put("最终成绩",score))))
        var calls = 0
        chatWithTools(body(question),question,day,null,{ request ->
            if (++calls == 1) ModelReply(Answer(""),listOf(grade)) else {
                val data = request.getJSONArray("messages").getJSONObject(3).getString("content")
                assertTrue("高等数学（一）" in data && "86" in data)
                assertFalse("大学英语" in data || "92" in data)
                result
            }
        }) {
            academicAnswer(it.source,JSONObject().put("items",rows),question,day.atStartOfDay(),false,query = it)
        }
        assertEquals(2,calls)
    }

    @Test fun explicitAllGradesDoesNotDependOnTheModelsOptionalFlag() = runBlocking {
        val previous = CampusQuery(CampusSource.GRADES,course="数学")
        for (q in listOf("列出全部成绩","列出2026秋全部成绩")) {
            var calls = 0
            val chat = chatWithTools(body(q),q,day,previous,{
                if (++calls == 1) ModelReply(Answer(""),listOf(grade.copy(arguments="{}"))) else result
            }) { query ->
                assertTrue(query.all)
                assertTrue(query.course.isBlank())
                CampusAnswer("已核实")
            }
            assertEquals(CampusSource.GRADES,chat.followUp?.source)
        }
    }

    @Test fun termFollowUpKeepsTheCourseUnlessAllGradesAreRequested() = runBlocking {
        val previous = CampusQuery(CampusSource.GRADES,course="数学")
        for ((q,course) in listOf("那期末呢" to "数学","列出2026秋全部成绩" to "")) {
            val chat = chatWithTools(body(q),q,day,previous,{ result },fastSources=setOf(CampusSource.GRADES)) {
                assertEquals(course,it.course)
                CampusAnswer("已核实")
            }
            assertEquals(course,chat.followUp?.course)
        }
    }

    @Test fun genericGradesDoNotUseAGuessedCourseOrExpandToAllGrades() = runBlocking {
        for (q in listOf("查成绩","查一下我的成绩","请问，我的成绩？")) {
            var calls = 0
            val chat = chatWithTools(body(q),q,day,null,{
                if (++calls == 1) ModelReply(Answer(""),listOf(grade.copy(arguments="""{"course":"高数","all":true}""")))
                else ModelReply(Answer("想看哪门课？"),emptyList())
            }) { query ->
                assertTrue(query.course.isBlank())
                assertFalse(query.all)
                CampusAnswer("请追问具体课程名称。")
            }
            assertEquals(CampusSource.GRADES,chat.followUp?.source)
            assertEquals("",chat.followUp?.course)
        }
    }

    @Test fun sharedGradesStillRequireANamedCourseWhenPunctuationAllowsToolCalls() = runBlocking {
        val rows = org.json.JSONArray().put(JSONObject().put("scope","2026秋").put("data",JSONObject()
            .put("course",JSONObject().put("课程名称","高等数学").put("最终成绩","86"))))
        for ((q,named) in listOf("请问，我的成绩？" to false,"查待办，还有我的高数成绩" to true)) {
            var calls = 0
            val chat = chatWithTools(body(q),q,day,null,{ request ->
                if (++calls == 1 && request.has("tools")) {
                    ModelReply(Answer(""),listOf(grade.copy(arguments="""{"course":"高数"}""")))
                } else {
                    assertEquals(named,"86" in request.toString())
                    ModelReply(Answer("已核对"),emptyList())
                }
            },fastSources=setOf(CampusSource.GRADES)) {
                academicAnswer(it.source,JSONObject().put("items",rows),q,day.atStartOfDay(),false,query=it)
            }
            assertEquals(if (named) "高数" else "",chat.followUp?.course)
        }
    }

    @Test fun toolRequestIsReadOnlyAndReturnsOnlySelectedFields() = runBlocking {
        val sent = mutableListOf<String>()
        val chat = chatWithTools(body(question),question,day,null,{ request ->
            sent += request.toString()
            if (sent.size == 1) ModelReply(Answer(""),listOf(grade)) else result
        }) { query ->
            assertEquals("数学",query.course)
            assertEquals(CampusSource.GRADES,query.source)
            CampusAnswer("教务核实 12月26日",listOf(CampusItem("高等数学（一）","86","https://private.example","private-key")))
        }
        assertEquals(2,sent.size)
        assertEquals(10,JSONObject(sent.first()).getJSONArray("tools").length())
        assertFalse(sent.first().contains("86"))
        assertTrue(sent.last().contains("86"))
        assertFalse(sent.last().contains("private"))
        assertEquals("tool",JSONObject(sent.last()).getJSONArray("messages").getJSONObject(3).getString("role"))
        assertEquals("高等数学（一）86 分",chat.answer.text)
        assertTrue(chat.detail.contains("教务核实"))
        assertEquals(CampusSource.GRADES,chat.followUp?.source)
    }

    @Test fun ordinaryQuestionsAndOptOutDoNotQueryPersonalData() = runBlocking {
        for (q in listOf("你好","不要查我的成绩，只想聊聊")) {
            var calls = 0
            val answer = chatWithTools(body(q),q,day,null,{ request ->
                calls++
                if (q.startsWith("不要")) assertFalse(request.has("tools"))
                ModelReply(Answer("你好"),emptyList())
            }) { error("不应查询") }
            assertEquals(1,calls)
            assertTrue(answer.detail.isEmpty())
        }
    }

    @Test fun noWritesOrMalformedCallsCanReachTheDevice() {
        for (call in listOf(grade.copy(name="delete_tasks"),grade.copy(arguments="[]"),
            grade.copy(arguments="""{"course":"数学","sql":"select"}"""))) {
            assertThrows(ModelError::class.java) {
                runBlocking {
                    chatWithTools(body(question),question,day,null,{ ModelReply(Answer(""),listOf(call)) }) {
                        error("不应查询")
                    }
                }
            }
        }
    }

    @Test fun refusalAndProviderFailureNeverResubmitSensitiveData() {
        var attempts = 0
        assertThrows(ModelError::class.java) {
            runBlocking {
                chatWithTools(body(question),question,day,null,{ attempts++; ModelReply(Answer(""),listOf(grade)) }) {
                    throw ModelError("拒绝授权")
                }
            }
        }
        assertEquals(1,attempts)
        assertThrows(ModelError::class.java) {
            runBlocking {
                chatWithTools(body(question),question,day,null,{ attempts++; throw ModelError("断流") }) { error("不应查询") }
            }
        }
        assertEquals(2,attempts)
    }

    @Test fun unsupportedToolsUseNewCourseInFollowUpWithoutPreviousScore() = runBlocking {
        val previous = CampusQuery(CampusSource.GRADES,course="数学")
        var calls = 0
        val q = "那英语呢？"
        chatWithTools(body(q),q,day,previous,{ request ->
            if (++calls == 1) throw ToolsUnsupported()
            assertFalse(request.has("tools"))
            assertTrue(request.toString().contains("大学英语"))
            ModelReply(Answer("英语 92 分"),emptyList())
        }) {
            assertEquals(CampusSource.GRADES,it.source)
            assertEquals("英语",it.course)
            CampusAnswer("成绩",listOf(CampusItem("大学英语","92")))
        }
        assertEquals(2,calls)
    }

    @Test fun aProviderIgnoringToolsMustNotInventAGradeOrBroadenTheRequest() = runBlocking {
        for (calls in listOf(emptyList(),listOf(grade,ModelCall("unrelated","get_tasks","{}")))) {
            var requests = 0
            val actual = chatWithTools(body(question),question,day,null,{ request ->
                if (++requests == 1) ModelReply(Answer("未核实的成绩"),calls) else {
                    assertFalse("未核实的成绩" in request.toString())
                    result
                }
            }) { query ->
                assertEquals(CampusSource.GRADES,query.source)
                CampusAnswer("已核实",listOf(CampusItem("高等数学（一）","86")))
            }
            assertEquals(result.answer,actual.answer)
            assertEquals(2,requests)
        }
    }
}
