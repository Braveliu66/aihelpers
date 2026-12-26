package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime

class HomeLayoutTest {
    @Test fun courseHeroUsesRealBellTimesAndDoesNotGuessMissingSlots() {
        val first = Lesson("A", 1, 1, "", "")
        val second = first.copy(slot = 2)
        val bells = mapOf(1 to classRange("08:00-09:40"), 2 to classRange("10:00-11:40"))
        fun at(time: String) = courseFocus(listOf(second, first), bells, LocalTime.parse(time))
        assertEquals(first, at("07:00"))
        assertEquals(first, at("08:45"))
        assertEquals(second, at("09:40"))
        assertNull(at("11:40"))
        assertEquals(first, courseFocus(listOf(first, second), bells - 2, LocalTime.NOON))
    }

    @Test fun freshLayoutPrioritizesClassTasksAndAssistantWithoutRewritingSavedOrder() {
        assertEquals(listOf("course","tasks","ai"), decodeHome(null).take(3).map { it.id })
        assertTrue(defaultHome.first().wide)
        val old = "daily:1:;tasks:1:;course:0:;goals:0:;ai:1:"
        assertEquals(old, encodeHome(decodeHome(old)))
    }

    @Test fun pinnedToolsCanBeClearedReorderedAndSearchedSeparately() {
        assertEquals(listOf("课程表","查成绩","考试安排","空闲教室"), commonTools(null))
        assertTrue(commonTools("").isEmpty())
        assertEquals(listOf("好物分享","查成绩"), commonTools("好物分享,未知项,查成绩,好物分享"))
        assertEquals(4, commonTools("查成绩,课程表,考试安排,空闲教室,闲置集市").size)
        assertEquals(listOf("个人知识库"), searchTools("个人资料库"))
        assertEquals(listOf("查成绩"), searchTools("查分"))
        assertEquals(listOf("好物分享"), searchTools("美食"))
        assertEquals(18, searchTools("").distinct().size)
    }

    @Test fun onlyAdjacentHalfCardsShareARow() {
        val cards = listOf(HomeSlot("tasks",false),HomeSlot("ai"),HomeSlot("review",false),
            HomeSlot("focus",false),HomeSlot("exam",false))
        assertEquals(listOf(1,1,2,1), homeRows(cards, true).map { it.size })
        assertEquals(cards, homeRows(cards, true).flatten())
        assertTrue(homeRows(cards, false).all { it.size == 1 })
    }

    @Test fun editingNeverChangesSavedLayoutUntilSave() {
        val original = defaultHome.toList()
        val moved = moveHome(defaultHome, "course", "daily")
        assertEquals(original, defaultHome)
        assertEquals("course", moved.last().id)
        assertEquals(original, moveHome(moved, "course", moved.first().id))
        assertEquals(moved, moveHome(moved, "stale", "ai"))
    }

    @Test fun removalAndShortcutsSurviveRestartEvenWhenAllCardsAreGone() {
        assertEquals(defaultHome, decodeHome(null))
        assertTrue(decodeHome(encodeHome(emptyList())).isEmpty())
        val saved = listOf(HomeSlot("tasks",false),HomeSlot("links",true,listOf("同频交友","闲置集市")))
        assertEquals(saved, decodeHome(encodeHome(saved + saved)))
        assertEquals(saved, decodeHome("unknown:1;" + encodeHome(saved)))
    }
}
