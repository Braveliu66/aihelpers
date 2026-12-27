package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class SkillImportTest {
    private fun file(name: String = "drill", body: String = "先读题") =
        importSkill("---\nname: $name\ndescription: 复习\n---\n$body","fixture")

    @Test fun batchSkipsLockedAndDuplicateSourcesAndKeepsTheChosenScope() {
        val old = LibraryItem("a",false,listOf(file()),locked=true)
        val rows = skillCandidates(listOf(file(),file("b"),file("b"),file("c")),listOf(old),"g")
        assertTrue(rows.take(3).all { !it.selected && it.problem.isNotBlank() })
        assertTrue(rows.last().selected)
        assertEquals("g",rows.last().step.goalId)
        assertEquals(SkillMode.MANUAL,rows.last().step.mode)
        assertNull(rows.last().previous)
    }

    @Test fun updateNeedsExplicitChoicesAndKeepsScopeAndPause() {
        val initial = file().copy(goalId="own",mode=SkillMode.PAUSED)
        val item = LibraryItem("a",false,listOf(initial)).edit(initial.copy(body="复习\n\n读两次"))
        val row = skillCandidates(listOf(file(body="先列公式")),listOf(item),"other").single()
        assertFalse(row.ready)
        val local = row.resolve(0,false)
        assertTrue(local.ready)
        assertEquals(item.current.body,local.step.body)
        val incoming = row.resolve(0,true)
        assertTrue(incoming.step.body.endsWith("先列公式"))
        assertEquals("own",incoming.step.goalId)
        assertEquals(SkillMode.PAUSED,incoming.step.mode)
        assertEquals(item,incoming.previous)
    }

    @Test fun restoringContentCannotReactivateOrReattachAnOldVersion() {
        val old = file().copy(goalId="",mode=SkillMode.AUTO,tools=listOf(CampusSource.TASKS))
        val current = old.copy(goalId="g",body="新版",mode=SkillMode.PAUSED,tools=emptyList(),origin=null)
        val item = LibraryItem("a",false,listOf(old,current))
        val restored = item.restoreDraft(old)
        assertEquals(old.body,restored.body)
        assertNull(restored.origin)
        assertEquals("g",restored.goalId)
        assertEquals(SkillMode.PAUSED,restored.mode)
        assertTrue(restored.tools.isEmpty())
    }

    @Test fun methodCardShowsTheSelectedEvidenceAndRemainsEditable() {
        val card = LibraryRequest("skills","先试一遍\n核对答案","g",basis="我标记了这次练习有效").libraryDraft()
        assertFalse(card.memory)
        assertNull(card.previous)
        assertEquals("我标记了这次练习有效",card.draft.basis)
        assertEquals("g",card.draft.goalId)
        assertEquals("先试一遍",card.draft.title)
        assertEquals(SkillMode.AUTO,card.draft.mode)
    }
}
