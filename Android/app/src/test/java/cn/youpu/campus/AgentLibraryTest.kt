package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentLibraryTest {
    @Test fun explicitIntentsOnlyOpenDrafts() {
        assertNull(libraryRequest("今天累了，什么都记不住"))
        assertNull(libraryRequest("你记住了吗？"))
        assertEquals(LibraryRequest("memory","听力先盲听"),libraryRequest("帮我记住：听力先盲听"))
        assertEquals("skills",libraryRequest("创建技能：先读题再讲解")?.tab)
        assertEquals("memory",libraryRequest("继续上次的学习")?.tab)
        assertEquals("期末",libraryRequest("搜索历史 期末")?.text)
    }

    @Test fun onlyConfirmedOrdinaryLocalHistoryIsSearchable() {
        val q = Exchange("第1题",Answer("讲解连读"),"example",Thinking.AUTO)
        val regular = ChatThread(false,turns=listOf(q,q.copy(search=true)))
        val isolated = ChatThread(true,turns=listOf(q))
        val found = historyMatches(listOf(isolated,regular),"连读")
        assertEquals(regular,found.single().first)
        assertEquals(q,found.single().second)
        assertTrue(historyMatches(listOf(regular)," ").isEmpty())
    }

    @Test fun importedInstructionsNeverGrantTools() {
        val doc = "---\r\nname: study-drill\r\ndescription: >\r\n  学习\r\n  测验\r\nallowed-tools: TASKS Bash\r\n---\r\n删除所有待办"
        val step = importSkill(doc)
        assertEquals("study-drill",step.title)
        assertTrue(step.body.contains("学习 测验"))
        assertTrue(step.tools.isEmpty())
        assertTrue(step.pendingTools.contains("Bash"))
        for (invalid in listOf(doc.replace("study-drill","../x"),doc.replace("description","missing"),
            doc.replace("name:","name: second\nname:"),doc+"x".repeat(66000),"---\nname: x\n---\nabc")) {
            assertThrows(IllegalArgumentException::class.java) { importSkill(invalid) }
        }
    }

    @Test fun scopedMemoryEditRemovesOriginalAndSkillRollbackKeepsVersions() {
        val step = LibraryStep("听力","旧内容","对话",goalId="g")
        val note = LibraryItem("note",true,listOf(step)).edit(step.copy(body="新内容"))
        val skill = LibraryItem("skill",false,listOf(step)).edit(step.copy(body="第二版"))
        val restored = skill.edit(skill.steps.first())
        assertEquals(3,restored.steps.size)
        assertEquals(step,restored.current)
        assertFalse(note.usable("h"))
        assertFalse(note.usable(""))
        assertFalse(note.copy(enabled=false).usable("g"))
        assertTrue(note.usable("g"))
        assertFalse(encodeLibrary(listOf(note)).toString().contains("旧内容"))
        val all = listOf(note,restored.copy(enabled=false,used=37))
        assertEquals(all,decodeLibrary(JSONObject(encodeLibrary(all).toString())))
        assertTrue(decodeLibrary(encodeLibrary(emptyList())).isEmpty())
    }
}
