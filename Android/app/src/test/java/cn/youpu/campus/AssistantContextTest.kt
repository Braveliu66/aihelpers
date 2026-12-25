package cn.youpu.campus

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantContextTest {
    private val api = AssistantConfig(DEEPSEEK,FLASH,"chat-only",2048)
    private fun turn(i: Int) = Exchange("任务第${i}项：" + "甲".repeat(64),
        Answer("已记录第${i}项" + "乙".repeat(61)),api.endpoint,Thinking.AUTO)
    private val thread = ChatThread(false,turns = (1..15).map(::turn))

    @Test fun localCompressionKeepsOriginalsNewestAndTaskBoundary() = runBlocking {
        val summary = compactContext(api,thread,"继续") { _,_ -> error("local only") }!!
        assertTrue(summary.covered in 1..14)
        assertTrue(summary.text.contains("任务第1项"))
        val restored = decodeChats(encodeChats(listOf(thread.copy(summary = summary)))).single()
        assertEquals(thread.turns,restored.turns)
        val context = chatContext(api,restored.turns,restored.summary)
        assertTrue(context.withDraft("继续") < api.threshold)
        assertEquals(thread.turns.last(),context.recent.last())
        assertEquals(summary,compactContext(api,restored,"继续") { _,_ -> error("already compact") })
        val fresh = ChatThread(false)
        assertNull(compactContext(api,fresh,"新任务") { _,_ -> error("new chat") })
        val body = assistantBody(api,restored.turns,"继续",Thinking.AUTO,false,summary)
        assertTrue(body.toString().contains("任务第15项"))
        assertEquals(3 + context.recent.size * 2,body.getJSONArray("messages").length())
    }

    @Test fun configuredApiGetsOnlyEligibleOldText() = runBlocking {
        val custom = AssistantConfig("https://summary.example/v1","short","summary-only",2048)
        val cfg = AssistantConfig(DEEPSEEK,FLASH,"chat-only",2048,Compression.CUSTOM,custom)
        val recovered = decodeConfig(JSONObject(cfg.encode().toString()))
        assertEquals("summary-only",recovered.custom?.secret)
        val excluded = listOf(turn(0).copy(question = "公开搜索",search=true),
            turn(0).copy(question = "不同来源",service="https://other.example/chat/completions"))
        val chat = thread.copy(turns = excluded + thread.turns)
        var calls = 0
        val summary = compactContext(recovered,chat,"新问题") { service, body ->
            calls++
            assertSame(recovered.custom,service)
            assertEquals("short",body.getString("model"))
            assertFalse(body.has("tools"))
            for (word in listOf("公开搜索","不同来源","chat-only","summary-only","任务第15项","新问题"))
                assertFalse(body.toString().contains(word))
            Answer("保留的目标")
        }!!
        assertEquals(1,calls)
        assertTrue(assistantBody(cfg,chat.turns,"继续",Thinking.AUTO,false,summary).toString().contains("保留的目标"))
        assertFalse(assistantBody(cfg,chat.turns,"只查公开信息",Thinking.AUTO,true,summary).toString().contains("保留的目标"))
        assertFalse(assistantBody(custom,chat.turns,"继续",Thinking.AUTO,false,summary).toString().contains("保留的目标"))
    }

    @Test fun previousSummaryRollsForwardWithNewTurns() = runBlocking {
        val cfg = AssistantConfig(DEEPSEEK,FLASH,"chat-only",2048,Compression.SAME)
        val first = compactContext(cfg,thread,"继续") { _, _ -> Answer("第一阶段") }!!
        val second = compactContext(cfg,thread.copy(summary=first,turns = thread.turns + (16..30).map(::turn)),"继续") { service, body ->
            assertSame(cfg,service)
            assertTrue(body.toString().contains("第一阶段"))
            assertFalse(body.toString().contains("任务第1项"))
            Answer("第二阶段")
        }!!
        assertTrue(second.covered > first.covered)
    }

    @Test fun oldConfigNeedsNoExtraApiAndTooLargeDraftIsNeverClipped() {
        val old = decodeConfig(JSONObject().put("base",DEEPSEEK).put("model",FLASH).put("key","demo"))
        assertEquals(Compression.LOCAL,old.compression)
        assertThrows(ModelError::class.java) {
            runBlocking { compactContext(api,thread,"题".repeat(2000)) { _,_ -> error("not dispatched") } }
        }
    }
}
