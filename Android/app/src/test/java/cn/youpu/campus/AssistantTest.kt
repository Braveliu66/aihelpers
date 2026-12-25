package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.time.LocalDate

class AssistantTest {
    private val day = LocalDate.of(2026,12,23)
    private val service = AssistantConfig(DEEPSEEK,FLASH,"test-only")
    private val turn = Exchange("私密片段",Answer("个人资料"),service.endpoint,Thinking.AUTO)

    @Test fun shortHistoryIsNotCutOffAfterSixTurns() {
        val turns = (1..12).map { turn.copy(question = "第${it}次提问") }
        val messages = assistantBody(service,turns,"继续",Thinking.AUTO,false).getJSONArray("messages")
        assertEquals(26,messages.length())
        assertEquals("第1次提问",messages.getJSONObject(1).getString("content"))
        assertEquals("继续",messages.getJSONObject(25).getString("content"))
    }

    @Test fun ordinaryChatExcludesOtherProvidersAndSearchAndDoesNotSendKeysInBody() {
        val body = assistantBody(service,listOf(turn,turn.copy(question="其他服务",service="https://elsewhere.example"),
            turn.copy(question="联网记录",search=true)),"你好",Thinking.AUTO,false)
        assertEquals(4,body.getJSONArray("messages").length())
        assertTrue(body.toString().contains("私密片段"))
        for (sentinel in listOf("其他服务","联网记录",service.secret)) assertFalse(body.toString().contains(sentinel))
        assertFalse(body.has("tools"))
        assertEquals("disabled",body.getJSONObject("thinking").getString("type"))
    }

    @Test fun publicSearchDoesNotSendChatHistory() {
        val body = assistantBody(service,listOf(turn),"招生目录",Thinking.DEEP,true)
        assertFalse(body.toString().contains("私密片段"))
        assertEquals("high",body.getString("reasoning_effort"))
        assertEquals("deepseek_web_search",body.getJSONArray("tools").getJSONObject(0).getString("type"))
    }

    @Test fun genericEndpointNeverGetsVendorFlags() {
        val api = AssistantConfig("https://example.org/v1",FLASH,"test-only")
        val body = assistantBody(api,emptyList(),"为什么错了",Thinking.DEEP,false)
        assertFalse(body.has("tools") || body.has("thinking") || body.has("reasoning_effort"))
        assertThrows(IllegalArgumentException::class.java) { assistantBody(api,emptyList(),"test",Thinking.AUTO,true) }
    }

    @Test fun onlySuccessfulCallsSupplyPublicCitations() {
        val payload = """{"choices":[{"message":{"content":"答复","server_tool_calls":[{"status":"completed"}],
            "annotations":[{"type":"url_citation","url_citation":{"url":"https://example.org/notice"}},
            {"type":"url_citation","url_citation":{"url":"file:///test"}}]}}],"usage":{"total_tokens":71}}"""
        assertEquals(Answer("答复",listOf("https://example.org/notice"),71),parseAnswer(JSONObject(payload),true))
        assertTrue(parseAnswer(JSONObject(payload.replace("completed","failed")),true).sources.isEmpty())
        assertTrue(parseAnswer(JSONObject(payload),false).sources.isEmpty())
    }

    @Test fun historyRoundTripsIsolationAndNeverContainsApiKey() {
        val chats = listOf(ChatThread(true,turns=listOf(turn)),ChatThread(false,turns=listOf(turn.copy(search=true))))
        val text = encodeChats(chats).toString()
        assertFalse(text.contains(service.secret))
        assertEquals(chats,decodeChats(JSONObject(text)))
    }

    @Test fun onlyExplicitSingleAddsAreDirect() {
        assertEquals(AddTask("还书",day.plusDays(2)),parseCampusCommand("周五待办：还书",day))
        assertEquals(AddTask("实验预习",day.plusDays(1)),parseCampusCommand("把实验预习加入明天待办",day))
        for (text in listOf("帮我选个实习加入明天待办","删除今天待办","不要把复习加入今天待办","把它加入今天待办","今天待办：买书、写报告",
            "把看书和写报告加入今天待办","把你觉得合适的讲座加到明天待办","今天待办：帮我选一个活动")) {
            assertFalse(text,parseCampusCommand(text,day) is AddTask)
        }
    }

    @Test fun privateQueriesDoNotFallThroughToModel() {
        assertEquals(CampusSource.TASKS,parseCampusCommand("今天有哪些待办？",day))
        assertEquals(CampusSource.SCHEDULE,parseCampusCommand("今天有什么课",day))
        assertEquals(CampusSource.GRADES,parseCampusCommand("查一下我的成绩",day))
        assertEquals(CampusSource.EXAMS,parseCampusCommand("下一场考试在哪？",day))
        assertNull(parseCampusCommand("我今天有点累，只想聊一聊",day))
        assertNull(parseCampusCommand("我成绩不理想，有点难受",day))
        assertNull(parseCampusCommand("我感觉待办太多了，先听我说说",day))
        assertFalse(parseCampusCommand("明天的课表",day) == CampusSource.SCHEDULE)
    }

    @Test fun modeCanOverrideAutomaticChoiceForThisTurn() {
        assertTrue(useReasoning(Thinking.AUTO,"分析两条研究方向"))
        assertFalse(useReasoning(Thinking.FAST,"分析两条研究方向"))
        assertTrue(useReasoning(Thinking.DEEP,"聊聊职业目标"))
        assertFalse(useReasoning(Thinking.AUTO,"我今天只想聊聊"))
    }

    @Test fun endpointMustBeAnUnambiguousHttpsDestination() {
        assertEquals("https://api.deepseek.com/chat/completions",chatEndpoint("https://api.deepseek.com/"))
        val url = "https://example.org/v1/chat/completions"
        assertEquals(url,chatEndpoint(url))
        for (bad in listOf("http://example.org","https://alice@example.org","https://example.org?key=x","https://example.org/#frag","https://","not an address")) {
            assertNull(bad,chatEndpoint(bad))
        }
    }
}
