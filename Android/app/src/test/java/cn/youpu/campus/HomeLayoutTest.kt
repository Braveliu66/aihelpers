package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime

class HomeLayoutTest {
    @Test fun emptyPlanningCardsShareTheEarlierSlotWithoutTakingOtherHalfCards() {
        val cards = listOf(HomeSlot("focus",false),HomeSlot("goals"),HomeSlot("course"),
            HomeSlot("tasks"),HomeSlot("ai",false),HomeSlot("links",false,listOf("课程表")))
        val saved = encodeHome(cards)
        val rows = displayHomeRows(cards,true,true)
        assertEquals(listOf(listOf("focus","ai"),listOf("goals","tasks"),listOf("course"),listOf("links")),
            rows.map { row -> row.map { it.id } })
        assertTrue(rows.last().size == 1 && !rows.last().single().wide)
        assertEquals(saved,encodeHome(cards))
        assertEquals(cards.map { listOf(it) },displayHomeRows(cards,false,true))
        assertEquals(homeRows(alignHome(cards),true),displayHomeRows(cards,true,false))
    }

    @Test fun emptyPairWaitsForBothSourcesAndNeverRecreatesARemovedCard() {
        assertFalse(pairEmptyHome(null,0))
        assertFalse(pairEmptyHome(0,null))
        assertFalse(pairEmptyHome(1,0))
        assertFalse(pairEmptyHome(0,1))
        assertTrue(pairEmptyHome(0,0))
        val cards = listOf(HomeSlot("tasks"),HomeSlot("ai"),HomeSlot("goals"))
        assertEquals(listOf("tasks","goals"),displayHomeRows(cards,true,true).first().map { it.id })
        val withoutGoal = cards.dropLast(1)
        assertEquals(withoutGoal.map { listOf(it) },displayHomeRows(withoutGoal,true,true))
    }

    @Test fun verifiedDayOffBorrowsCourseSlotWithoutChangingSavedCards() {
        val cards = listOf(HomeSlot("course"),HomeSlot("tasks"),HomeSlot("ai",false),HomeSlot("important",false))
        fun visible(important: Boolean, advice: Boolean) = dayOffCards(
            cards.filter { important || it.id != "important" },emptyList(),advice)
        assertEquals(listOf("important","tasks","ai"),visible(true,true).map { it.id })
        assertTrue(visible(true,true).first().wide)
        assertEquals(listOf("ai","tasks"),visible(false,true).map { it.id })
        assertEquals(listOf("tasks","ai"),visible(false,false).map { it.id })
        assertEquals(cards, dayOffCards(cards,null,true))
        assertEquals(cards, dayOffCards(cards,listOf(Lesson("A",1,1,"","")),true))
        assertEquals(cards.drop(1),dayOffCards(cards.drop(1),emptyList(),true))
        assertTrue(dayOffCards(cards.take(1),emptyList(),true).isEmpty())
        assertFalse(cards.last().wide)
    }

    @Test fun directResizeAndDropKeepHiddenSlotsAndLinks() {
        val links = HomeSlot("links",true,listOf("闲置集市","课程表"))
        val saved = listOf(links,HomeSlot("daily"),HomeSlot("tasks",false),HomeSlot("course"))
        val smaller = resizeHome(saved,"links")
        assertFalse(smaller.first().wide)
        assertEquals(saved, resizeHome(smaller,"links"))
        val moved = moveHome(smaller,"course","links")
        assertEquals(listOf("course","links","daily","tasks"),moved.map { it.id })
        assertEquals(links.links,moved[1].links)
        assertEquals(moved,decodeHome(encodeHome(moved)))
        assertEquals(listOf(1,2),homeRows(moved.filterNot { it.id=="daily" },true).map { it.size })
    }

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
        assertEquals(listOf("course","important","tasks","ai"), decodeHome(null).take(4).map { it.id })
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
        assertEquals(listOf("重要事情"), searchTools("已收起"))
        assertEquals(listOf("临时组队"), searchTools("拼车"))
        assertEquals(listOf("活动日历"), searchTools("校园活动"))
        assertEquals(listOf("任务委托"), searchTools("跑腿"))
        assertEquals(listOf("任务委托"), searchTools("代购"))
        assertEquals(listOf("任务委托"), commonTools("任务委托"))
        assertEquals(24, searchTools("").distinct().size)
    }

    @Test fun campusLifeSitesAreSearchableAndPinnable() {
        assertEquals(listOf("哈小工"), searchTools("哈小工"))
        assertEquals(listOf("哈威工具箱"), searchTools("工具箱"))
        assertEquals(listOf("哈威工具箱","哈小工"), commonTools("哈威工具箱,哈小工"))
        assertEquals("https://haxiaogong.online/", toolUrl("哈小工"))
        assertEquals("https://jumaoqaq.cn/index.html", toolUrl("哈威工具箱"))
        assertEquals("https://hitwh.space/", toolUrl("校园知识库"))
        assertNull(toolUrl("校园资讯"))
        assertNull(toolUrl("https://example.org/"))
    }

    @Test fun compactCardsFillGapsAndSnapToEitherRow() {
        val a = HomeSlot("tasks",false)
        val b = HomeSlot("course")
        val c = HomeSlot("ai",false)
        val d = HomeSlot("focus",false)
        val source = listOf(a,b,c,d)
        assertEquals(listOf(a,c,b,d), alignHome(source))
        assertEquals(listOf(a,d,b), alignHome(source - c))
        assertEquals(listOf(b,a,c), dropHome(listOf(a,c,b),"tasks","course"))
        assertEquals(listOf(c,a,b), dropHome(listOf(a,c,b),"ai","tasks"))
        assertEquals(source, dropHome(source,"tasks","tasks"))
        val cells = mapOf("a" to androidx.compose.ui.geometry.Rect(0f,0f,100f,90f),
            "b" to androidx.compose.ui.geometry.Rect(110f,0f,210f,90f),
            "c" to androidx.compose.ui.geometry.Rect(0f,100f,210f,200f))
        fun nearest(x: Float,y: Float) = nearestHome(cells.keys,cells,androidx.compose.ui.geometry.Offset(x,y))
        assertEquals("a", nearest(103f,25f))
        assertEquals("b", nearest(108f,40f))
        assertEquals("c", nearest(70f,98f))
        assertEquals("c", nearest(40f,215f))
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
