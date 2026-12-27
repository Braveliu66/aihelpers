package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class LongMemoryPageTest {
    private val day = LocalDate.of(2026,12,28)
    private val chat = MemoryRef("turn1",MemorySource.CHAT,day,true)
    private val diary = MemoryRef("entry",MemorySource.JOURNAL,day,true)
    private val mood = MemoryRef("mood",MemorySource.MOOD,day,false)

    @Test fun originalSelectionUsesOneWholeDiaryPerDayAndIndividualChatTurns() {
        val next = diary.copy(id="next",date=day.plusDays(1))
        val other = chat.copy(id="turn2")
        val originals = memoryOriginals(listOf(diary,mood,next,chat,chat,other)) { it.id }
        assertEquals(listOf(setOf(diary,mood),setOf(next),setOf(chat),setOf(other)),originals.map { it.refs })
        assertTrue(originals.first().label.contains(day.toString()))
        assertTrue(originals.first().label.contains("整篇"))
        assertTrue(originals.last().label.contains(other.id))
    }

    @Test fun unavailableVersionsAndExternalFilesCannotBeSelected() {
        val external = chat.copy(id="file",source=MemorySource.IMPORT)
        val originals = memoryOriginals(listOf(external,chat,diary,mood)) { if (it == mood) null else it.id }
        assertEquals(listOf(setOf(chat),setOf(diary)),originals.map { it.refs })
        assertTrue(memoryOriginals(listOf(chat,diary)) { null }.isEmpty())
    }

    @Test fun sourceSwitchesDoNotGrantOtherAccess() {
        val initial = MemoryPolicy(enabled=true)
        val history = initial.withSource(MemorySource.CHAT,history=true,allow=true)
        val both = history.withSource(MemorySource.CHAT,history=false,allow=true)
        val journal = both.withSource(MemorySource.JOURNAL,history=true,allow=true)
        assertEquals(initial.copy(history=setOf(MemorySource.CHAT)),history)
        assertEquals(initial.copy(history=setOf(MemorySource.JOURNAL),ongoing=setOf(MemorySource.CHAT)),
            journal.withSource(MemorySource.CHAT,history=true,allow=false))
        assertEquals(history,both.withSource(MemorySource.CHAT,history=false,allow=false))
    }
}
