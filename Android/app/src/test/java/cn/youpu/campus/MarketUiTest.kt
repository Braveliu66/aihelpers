package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class MarketUiTest {
    @Test fun pricesNeverRoundOrAcceptInvalidRange() {
        assertEquals(109, marketCents("1.09"))
        assertEquals("1.2", marketPrice(120))
        assertEquals(0, marketCents("0"))
        assertTrue(MarketFilter(min = "", max = "1.50").valid)
        assertFalse(MarketFilter(min = "1.51", max = "1.50").valid)
        for (bad in listOf("1e3", "0.009", "", "10000000", "-5")) assertNull(marketCents(bad))
    }

    @Test fun closedItemsStayIndependentAndOnlyVisibleMessagesAffectOrder() {
        val hidden = MarketThread(title = "", peer = MarketPerson(name = "小满"))
        assertEquals("商品暂不可见 · 小满", hidden.heading)
        val first = MarketThread(id = "1", item = "a", state = "accepted", lastAt = 1L, selling = true)
        val latest = first.copy(id = "2", item = "b", ended = "sold", lastAt = 3L, unread = 1)
        val other = first.copy(id = "3", item = "c", ended = "withdraw", lastAt = 2L, selling = false)
        val sameItem = first.copy(id = "4", lastAt = 2L)
        val rows = listOf(first, latest, other, sameItem,
            first.copy(mode = "mute", lastAt = 8L), first.copy(mode = "block", lastAt = 7L),
            first.copy(state = "pending", lastAt = 6L), first.copy(state = "closed", lastAt = 9L))
        assertEquals(listOf("b", "c", "a"), marketGroups(rows, 0).keys.toList())
        assertEquals(listOf("c"), marketGroups(rows, 1).keys.toList())
        assertEquals(listOf(sameItem, first), marketGroups(rows, 2)["a"])
        assertEquals(listOf("b"), marketGroups(rows, 3).keys.toList())
    }

    @Test fun matchedGoodsCombinePriceTimeSchoolAndText() {
        val now = 200_000_000L
        val book = MarketItem(id = "a", title = "英语教材", category = "教材", price = 250,
            createdAt = now - 1L, seller = MarketPerson(school = "甲校"), place = "校门")
        val other = book.copy(id = "b", price = 100)
        val rows = listOf(book, other, book.copy(price = 251), book.copy(category = "数码"),
            book.copy(seller = MarketPerson(school = "乙校")), book.copy(createdAt = 0L), book.copy(place = "图书馆"))
        val filter = MarketFilter(term = "校门", school = "甲校", period = 1, max = "2.5", category = "教材", sort = 1)
        assertEquals(listOf(other, book), filter.apply(rows, now))
    }

    @Test fun incomingOnSoldItemResurfacesOnlyThatItem() {
        val sold = MarketThread(item = "a", ended = "sold", folded = true, lastAt = 1L)
        val open = MarketThread(item = "b", lastAt = 3L)
        val archived = MarketThread(item = "c", folded = true, lastAt = 2L)
        val muted = sold.copy(lastAt = 10L, mode = "mute")
        val blocked = sold.copy(lastAt = 11L, blocked = true)
        fun active(a: MarketThread) = marketGroups(listOf(a, open, archived, muted, blocked), 0)
            .filterValues { group -> group.any { !it.folded } }.keys.toList()
        assertEquals(listOf("b"), active(sold))
        assertEquals(listOf("a", "b"), active(sold.copy(folded = false, lastAt = 4L)))
    }

    @Test fun faceToFaceOffersRequireFutureTimeAndPublicPlace() {
        val now = LocalDateTime.of(2026, 12, 31, 23, 30)
        assertNull(marketMeeting(now.minusMinutes(1), "校门", now))
        assertNull(marketMeeting(now, "校门", now))
        assertNull(marketMeeting(now.plusHours(1), "  ", now))
        assertEquals("2027-01-01 00:30 · 图书馆南门", marketMeeting(now.plusHours(1), " 图书馆南门 ", now))
    }
}
