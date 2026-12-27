package cn.youpu.campus

import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AdviceChatTest {
    private val day = LocalDate.of(2026,12,27)
    private val exam = InsightFact(CampusSource.EXAMS,"private-id","数学","08:00 · A101",day)

    @Test fun followUpIncludesOnlySelectedFactAndCompleteTurns() {
        val chat = AdviceChat(exam,"先核对考场") { true }
        chat.turns = listOf(LiveTurn("在哪","A101","未选资料",false,0),
            LiveTurn("哪天","周日","",false,0),LiveTurn("未完成","中断","",true,0))
        val prompt = chat.prompt("那几点到")
        for (value in listOf("数学","08:00","先核对考场","在哪","A101","哪天","周日","那几点到"))
            assertTrue(value in prompt)
        for (value in listOf("private-id","未选资料","未完成","中断")) assertFalse(value in prompt)
        assertTrue(chat.thread.turns.isEmpty())
        assertFalse("A101" in AdviceChat(exam.copy(detail="B102"),"") { true }.prompt("在哪"))
    }

    @Test fun followUpUsesSelectedDayAndNeverGuessesMissingDates() {
        val chat = AdviceChat(exam,"") { true }
        val today = day.minusDays(3)
        assertEquals(listOf(day),agendaDates(chat.lookupText("和当天的课冲突吗"),null,today))
        assertEquals(listOf(today),agendaDates(chat.lookupText("今天呢"),null,today))
        assertThrows(ModelError::class.java) { AdviceChat(exam.copy(day=null),"") { true }.lookupText("那天有课吗") }
    }

    @Test fun staleOrRevokedDataCannotPassReview() = runBlocking {
        var granted = true
        val chat = AdviceChat(exam,"") { granted }
        val decision = async(start = CoroutineStart.UNDISPATCHED) { runCatching { chat.review("本次课表") } }
        assertEquals("本次课表",chat.preview)
        granted = false
        chat.confirm(true)
        assertTrue(decision.await().exceptionOrNull() is ModelError)
        assertTrue(chat.preview.isEmpty())
        assertThrows(ModelError::class.java) { AdviceChat(exam.copy(expires=Instant.EPOCH),"") { true }.verify() }
        Unit
    }
}
