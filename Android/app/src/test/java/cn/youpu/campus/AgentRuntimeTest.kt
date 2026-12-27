package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AgentRuntimeTest {
    private val today = LocalDate.of(2026,12,28)
    private val turn = Exchange("我喜欢早上学习",Answer("我喜欢晚上学习"),"test",Thinking.AUTO,
        day=today,goalId="exam")
    private val chat = ChatThread(false,"a",listOf(turn))

    @Test fun localAndModelPlanningUseTheSameScopedSelectionWithSeparateConsent() {
        val policy = MemoryPolicy(enabled=true,ongoing=setOf(MemorySource.CHAT))
        val book = MemoryBook(policy).learn(listOf(turn.copy(day=LocalDate.now()).evidence()))
        val preference = book.entries.single()
        val step = LibraryStep("听力训练","听写\n跟读","手动","exam",mode=SkillMode.AUTO)
        val skills = listOf(LibraryItem("drill",false,listOf(step)))
        val query = "帮我安排听力训练和复习"
        val local = agentContext(book,skills,query,"exam",localOnly=true,planning=true)
        assertEquals(setOf("drill",preference.id),local.keys)
        assertEquals(setOf("drill"),agentContext(book,skills,query,"exam").keys)
        val allowed = book.copy(policy=policy.copy(model=true))
        assertTrue(agentContext(allowed,skills,query,"other").options.isEmpty())
        assertTrue(agentContext(allowed,skills,query,"exam",isolated=true).options.isEmpty())
        val omitted = agentContext(allowed,skills,query,"exam",excluded=local.keys)
        assertEquals(query,omitted.augment(query))
        val prompt = agentContext(allowed,skills,query,"exam",planning=true).augment(query)
        val request = assistantBody(AssistantConfig(DEEPSEEK,FLASH,"test-only"),emptyList(),prompt,Thinking.AUTO,false)
        assertFalse(request.has("tools"))
        val body = request.getJSONArray("messages").let { it.getJSONObject(it.length()-1).getString("content") }
        assertTrue(preference.text in body && "跟读" in body && body.endsWith(query))
        assertFalse(turn.origin in body || turn.answer.text in body)
    }

    @Test fun historyIsOptInAndOnlyUserTurnsAreEvidence() {
        val chats = listOf(chat,chat.copy(id="isolated",isolated=true),chat.copy(id="web",turns=listOf(turn.copy(search=true))))
        assertTrue(memoryHistory(chats,MemoryPolicy()).isEmpty())
        val policy = MemoryPolicy(enabled=true,history=setOf(MemorySource.CHAT))
        val source = memoryHistory(decodeChats(encodeChats(chats)),policy).single()
        assertEquals(turn.question,source.text)
        assertEquals("exam",source.goalId)
        assertEquals(today,source.date)
    }

    @Test fun forgettingKeepsOriginalByDefaultAndDropsSummaryAndFutureModelContext() {
        val thread = chat.copy(summary=ChatSummary("test",1,"过去的偏好","test"))
        val id = turn.origin
        val kept = thread.forgetTurns(setOf(id),emptySet())
        assertEquals(turn.question,kept.turns.single().question)
        assertTrue(kept.turns.single().forgotten)
        assertNull(kept.summary)
        assertTrue(thread.forgetTurns(setOf(id),setOf(id)).turns.isEmpty())
        assertEquals(kept,decodeChats(JSONObject(encodeChats(listOf(kept)).toString())).single())
        assertTrue(historyMatches(listOf(kept),"学习").isEmpty())
    }

    @Test fun independentSourcesNeverSharePrivateFields() {
        val entry = SavedEntry("j",1,Entry(4,setOf("平静"),"我喜欢早上学习","时间少","复习",titles=mapOf("t" to "任务密码")))
        val rows = entry.memoryEvidence(today,setOf(MemorySource.JOURNAL,MemorySource.MOOD))
        assertTrue("早上" in rows.single { it.source == MemorySource.JOURNAL }.text)
        assertFalse("平静" in rows.single { it.source == MemorySource.JOURNAL }.text)
        assertFalse("早上" in rows.single { it.source == MemorySource.MOOD }.text)
        assertFalse("任务密码" in rows.toString())
        assertTrue(entry.memoryEvidence(today,emptySet()).isEmpty())
    }

    @Test fun updatingMoodDoesNotReactivateOrMineOldDiaryText() {
        val before = SavedEntry("j",1,Entry(3,win="我喜欢早上学习"))
        val after = before.copy(rev=2,entry=before.entry.copy(mood=4))
        val empty = MemoryBook(MemoryPolicy(enabled=true,ongoing=setOf(MemorySource.JOURNAL)))
        assertTrue(empty.entryChanged(today,before,after).entries.isEmpty())
        val active = empty.entryChanged(today,null,before)
        val paused = active.pause(active.entries.single().id).entryChanged(today,before,after)
        assertTrue(paused.entries.single().paused)
        assertEquals("j/2",paused.entries.single().refs.single().id)
        assertTrue(paused.entryChanged(today,after,null).entries.isEmpty())
    }

    @Test fun removingOneFactKeepsUnrelatedMemoryFromSameTurn() {
        val statement = turn.copy(question="我喜欢晚上学习。我喜欢听音乐")
        val policy = MemoryPolicy(enabled=true,ongoing=setOf(MemorySource.CHAT))
        val book = MemoryBook(policy).learn(listOf(statement.evidence()),today=today)
        assertEquals(2,book.entries.size)
        val left = book.forget(book.entries.first().id)
        val kept = chat.copy(turns=listOf(statement)).forgetTurns(setOf(statement.origin),emptySet())
        val result = left.pruneSources(MemorySource.CHAT,listOf(kept).liveChatIds())
        assertEquals("我喜欢听音乐",result.entries.single().text)
    }
}
