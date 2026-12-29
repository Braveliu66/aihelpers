package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class ShareTest {
    @Test fun verifiedShareDetectsChangedComments() {
        fun post(text: String) = SharePost(org.json.JSONObject("""
            {"id":"one","tab":"goods","category":"其他","title":"笔","cents":100,"priceType":"item",
             "link":"","place":"","body":"","tried":false,"photos":["p"],"author":"A","createdAt":1000,
             "owned":false,"liked":false,"favorited":false,"likes":0,"favorites":0,
             "comments":[{"id":"r","author":"B","body":"$text","createdAt":1000,"replyTo":null}]}
        """))
        assertTrue(post("好用").same(post("好用")))
        assertFalse(post("好用").same(post("已换新")))
    }

    @Test fun pricesAreExactAndBounded() {
        assertEquals(1, shareCents("0.01"))
        assertEquals(0, shareCents("0"))
        assertEquals(1090, shareCents("10.9"))
        assertEquals("19.99", sharePrice(1999))
        assertEquals("10", sharePrice(1000))
        assertEquals(999999999, shareCents("9999999.99"))
        for (bad in listOf("-1", "1.003", "1e2", "0x2", "10000000", "", "abc"))
            assertNull(shareCents(bad))
        assertFalse(validShareRange("8", "7.99"))
        assertTrue(validShareRange("8", "8.00"))
        assertTrue(validShareRange("", "12"))
        assertTrue(validShareRange("9", ""))
        assertFalse(validShareRange("", "12.123"))
    }

    @Test fun queryCombinesFiltersAndKeepsTabsIndependent() {
        val goods = ShareFilter("goods")
        val food = ShareFilter("food", category = "校园周边", q = "奶 茶&", low = 0, high = 5000,
            priceType = "person", tried = true, sort = "likes", months = 1)
        val path = food.path(20)
        for (part in listOf("tab=food", "minCents=0", "maxCents=5000", "priceType=person",
            "category=%E6%A0%A1", "q=%E5%A5%B6+%E8%8C%B6%26", "months=1", "tried=true", "sort=likes", "offset=20"))
            assertTrue(part, path.contains(part))
        assertFalse(goods.path(0).contains("months="))
        assertFalse(goods.path(0).contains("maxCents="))
        for (n in listOf(1,3,12)) assertTrue(goods.copy(months = n).path(0).contains("months=$n"))
        assertFalse(ShareFilter(mine = "favorites").path(0).contains("tab="))
    }

    @Test fun sharingTextExtractsOnlyWebLinks() {
        assertEquals("https://example.org/p?a=1&b=2", shareLink("【好物】https://example.org/p?a=1&b=2，复制这段！"))
        assertEquals("https://example.org/x", shareLink("试试 (https://example.org/x)"))
        for (bad in listOf("file:///tmp/x", "javascript:alert(1)", "https://a:b@evil.org", "https:///"))
            assertEquals("", shareLink(bad))
    }

    @Test fun linksAndFoodLocationAreOptionalAndTrialsNeedText() {
        val draft = ShareDraft(title = "烤鸡", price = "15", place = "二餐", photos = listOf("photo"))
        assertNull(draft.problem())
        assertNull(draft.copy(place = "").problem())
        assertNotNull(draft.copy(link = "file:///tmp/invalid").problem())
        val food = draft.copy(tab = "food", category = "校内食堂")
        assertNull(food.problem())
        assertNull(food.copy(place = "").problem())
        assertEquals("org", food.copy(orgId = "org").json().getString("orgId"))
        assertNotNull(food.copy(tried = true).problem())
        assertNull(food.copy(tried = true, body = "外脆里嫩").problem())
        assertNotNull(food.copy(photos = List(10) { "x" }).problem())
        assertNotNull(food.copy(photos = emptyList()).problem())
    }
}
