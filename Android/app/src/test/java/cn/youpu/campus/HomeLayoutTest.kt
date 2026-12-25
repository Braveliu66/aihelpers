package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class HomeLayoutTest {
    @Test fun onlyAdjacentHalfCardsShareARow() {
        val cards = listOf(HomeSlot("tasks",false),HomeSlot("ai"),HomeSlot("review",false),
            HomeSlot("focus",false),HomeSlot("exam",false))
        assertEquals(listOf(1,1,2,1), homeRows(cards, true).map { it.size })
        assertEquals(cards, homeRows(cards, true).flatten())
        assertTrue(homeRows(cards, false).all { it.size == 1 })
    }

    @Test fun editingNeverChangesSavedLayoutUntilSave() {
        val original = defaultHome.toList()
        val moved = moveHome(defaultHome, "daily", "ai")
        assertEquals(original, defaultHome)
        assertEquals("daily", moved.last().id)
        assertEquals(original, moveHome(moved, "daily", moved.first().id))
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
