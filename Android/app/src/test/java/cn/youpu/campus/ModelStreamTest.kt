package cn.youpu.campus

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ModelStreamTest {
    private fun read(events: String, search: Boolean = false, show: (String) -> Unit = {}) = runBlocking {
        readModelReply(events.trimIndent().reader().buffered(),search) { show(it) }
    }

    @Test fun functionCallArgumentsAndNamesCanBeSplitAcrossInterleavedFrames() {
        val result = read("""
            : keep-alive

            data: {"choices":[{"delta":{"reasoning_content":"内部",
            data: "tool_calls":[{"index":0,"type":"function","id":"a","function":{"name":"get_","arguments":"{\"course\":"}}]}}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"b","function":{"name":"tasks","arguments":"{}"}}]}}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"grades","arguments":"\"数学\"}"}}]},"finish_reason":"tool_calls"}]}

            data: {"choices":[],"usage":{"total_tokens":50}}

            data: [DONE]


        """) { fail("工具参数或推理内容传给了聊天界面") }
        assertEquals(listOf(ModelCall("a","get_grades","""{"course":"数学"}"""),ModelCall("b","tasks","{}")),result.calls)
        assertEquals("内部",result.reasoning)
        assertEquals(50,result.answer.tokens)
    }

    @Test fun webCitationsRequireCompletedSearchAndHttps() {
        val events = """
            data: {"choices":[{"delta":{"content":"答案","annotations":[{"type":"url_citation","url_citation":{"url":"https://example.org/"}},{"type":"url_citation","url_citation":{"url":"file:///a"}}]}}]}

            data: {"choices":[{"delta":{"server_tool_calls":[{"status":"completed"}]},"finish_reason":"stop"}]}

            data: [DONE]


        """
        assertEquals(listOf("https://example.org/"),read(events,true).answer.sources)
        assertTrue(read(events,false).answer.sources.isEmpty())
        assertTrue(read(events.replace("completed","failed"),true).answer.sources.isEmpty())
    }

    @Test fun incompleteCallsAndServerErrorsCannotBeUsed() {
        for (body in listOf(
            """{"error":{"message":"内部信息"}}""",
            """{"choices":[{"message":{"content":"部分"},"finish_reason":"length"}]}""",
            """{"choices":[{"message":{"tool_calls":[{"id":"a","function":{"name":"tasks"}}]}}]}""")) {
            assertThrows(ModelError::class.java) { read(body) }
        }
        val plain = read("""{"choices":[{"message":{"tool_calls":[{"id":"a","type":"function","function":{"name":"tasks","arguments":"{}"}}]}}]}""")
        assertEquals(listOf(ModelCall("a","tasks","{}")),plain.calls)
    }
}
