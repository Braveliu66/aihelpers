package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SkillFeedbackTest {
    private val day = LocalDate.of(2026,12,20)
    private val chat = setOf(MemorySource.CHAT)
    private val history = MemoryBook(MemoryPolicy(enabled=true,history=chat))
    private fun turn(text: String) = Exchange(text,Answer("番茄钟很有效"),"test",Thinking.AUTO,goalId="math",day=day)
    private val first = turn("我用番茄钟，确实很有效。")
    private val second = turn("番茄钟对我很有帮助！")

    private fun suggest(vararg turns: Exchange,
        book: MemoryBook = history.learn(turns.map { it.evidence() },history=true,today=day), items: List<LibraryItem> = emptyList()) =
        methodSuggestion(book,listOf(ChatThread(false,turns=turns.toList())),items,"math")

    @Test fun onlyProcessedFeedbackSurvivesWithItsOriginalGrant() {
        val rows = listOf(first,second).map { it.evidence() }
        assertNull(suggest(first,second,book=history))
        val organized = history.learn(rows,history=true,today=day)
        assertNotNull(suggest(first,second,book=decodeMemory(encodeMemory(organized))))
        val cleared = organized.configure(MemoryPolicy()).configure(history.policy)
        assertNull(suggest(first,second,book=cleared))
        assertNull(suggest(first,second,book=organized.pruneSources(MemorySource.CHAT,setOf(first.origin))))
        val ongoing = MemoryBook(MemoryPolicy(enabled=true,ongoing=chat))
        val before = ongoing.learn(rows.take(1),today=day)
        assertNull(suggest(first,second,book=before))
        val after = before.learn(rows.takeLast(1),today=day)
        assertNotNull(suggest(first,second,book=after))
        assertTrue(after.entries.isEmpty())
        assertNull(suggest(first,second,book=after.copy(policy=history.policy)))
    }

    @Test fun twoDifferentAuthorizedUserObservationsOnlyProposeAnEditableCard() {
        val draft = suggest(first,second,first)!!
        assertEquals("番茄钟",draft.text)
        assertEquals("math",draft.goalId)
        assertEquals("skills",draft.tab)
        assertTrue(draft.basis.contains("2 次"))
        assertFalse(draft.basis.contains("番茄钟"))
        assertFalse(draft.basis.contains(first.origin))
        val proposed = draft.libraryDraft().draft
        assertEquals("番茄钟",proposed.title)
        assertTrue(proposed.body.lines().size >= 2)
        assertTrue(proposed.basis.contains("示例"))
        assertFalse(first.question in proposed.body || second.question in proposed.body)
        assertEquals("math",proposed.goalId)
        assertTrue(history.entries.isEmpty())
        assertNull(suggest(first,first))
        assertNull(suggest(first,second.copy(goalId="other")))
        assertNull(suggest(first,second.copy(forgotten=true)))
        assertNull(suggest(first,second.copy(search=true)))
        assertNull(suggest(first,turn("思维导图很有效")))
        assertNull(suggest(first,second,turn("番茄钟对我没用")))
        assertNull(methodSuggestion(history,listOf(ChatThread(true,turns=listOf(first,second))),emptyList(),"math"))
        val saved = LibraryItem("method",false,listOf(LibraryStep("我的方法","番茄钟","本人","math")),enabled=false)
        assertNull(suggest(first,second,items=listOf(saved)))
    }

    @Test fun likesGuessesQuestionsAndReportsAreNotEvidenceOfEffectiveness() {
        for (text in listOf("我喜欢番茄钟","我觉得番茄钟可能很有效","番茄钟有效吗？","番茄钟没有效果","同学说番茄钟很有效",
            "同学说。番茄钟很有效。","我以前用番茄钟有效","这次暂时用番茄钟有效","假如番茄钟很有效","“番茄钟很有效”",
            "这个办法有效","我做了两次练习","谢谢","效果不错")) {
            assertNull(text,suggest(first,turn(text)))
            assertNull(text,suggest(turn(text),turn(text)))
        }
    }

    @Test fun multipleStepsStayTogetherAndRequireTwoObservationsOfTheSameMethod() {
        val combined = turn("我发现先盲听，再跟读很有效。")
        assertNull(suggest(combined,turn("盲听真的很有效。")))
        assertEquals("先盲听再跟读",suggest(combined,turn("先盲听再跟读对我来说特别有用！"))?.text)
        assertNull(suggest(combined,turn("先盲听再跟读效果不错。"),turn("先盲听，再跟读没有效果。")))
    }

    @Test fun continuingPermissionOnlyCountsLiveMatchingReferences() {
        val ongoing = MemoryBook(MemoryPolicy(enabled=true,ongoing=chat))
        val turns = List(2) { turn("我喜欢番茄钟。番茄钟对我很有效。") }
        val rows = turns.map { MemoryEvidence(it.origin,MemorySource.CHAT,it.question,"math",day) }
        assertNull(suggest(*turns.toTypedArray(),book=ongoing))
        val book = ongoing.learn(rows,today=day)
        assertNotNull(suggest(*turns.toTypedArray(),book=book))
        val entry = book.entries.single()
        assertNull(suggest(*turns.toTypedArray(),book=book.pause(entry.id)))
        assertNull(suggest(*turns.toTypedArray(),book=book.forget(entry.id)))
        assertNull(suggest(*turns.toTypedArray(),book=book.configure(MemoryPolicy()).configure(ongoing.policy)))
        assertNull(suggest(*turns.toTypedArray(),book=book.copy(entries=listOf(entry.copy(text="我喜欢英语")))))
        assertNull(suggest(*turns.toTypedArray(),book=history.learn(rows,history=true,today=day).copy(policy=ongoing.policy)))
        assertNull(suggest(first,second,book=MemoryBook()))
        assertNull(suggest(first,second,book=history.copy(forgotten=setOf(memoryFact("我喜欢番茄钟")))))
    }
}
