package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException
import org.json.JSONObject

class FeedTest {
    @Test fun articleTimesPreserveOffsetsAndRejectInvalidDeadlinesBeforeRendering() {
        val item = JSONObject("""{"id":"a","revision":1,"title":"示例","channel":"job","link":"","facts":{},
            "publishedAt":"2026-12-31T16:00:00.123456+00:00"}""")
        val original = Article(item)
        assertEquals(LocalDate.of(2027,1,1), original.date)
        assertNull(original.until)
        assertNull(Article(item.put("activeUntil",JSONObject.NULL)).until)
        val end = Instant.parse("2026-12-31T16:00:00.123456Z")
        for (stamp in listOf(end.toString(), "2027-01-01T00:00:00.123456+08:00", "2026-12-31T11:00:00.123456-05:00")) {
            assertEquals(end, Article(item.put("activeUntil",stamp)).until)
        }
        for (invalid in listOf("2026-12-31T16:00:00", "2026-02-30T12:00:00Z")) {
            assertThrows(DateTimeParseException::class.java) { Article(item.put("activeUntil",invalid)) }
        }
    }

    @Test fun freshPageReusesUnchangedCardsAndDropsWithdrawnArticles() {
        fun article(id: String, title: String = id, revision: Int = 1) = Article(org.json.JSONObject()
            .put("id",id).put("title",title).put("revision",revision).put("channel","notice")
            .put("link","").put("publishedAt","2026-12-24T08:00:00Z").put("facts",org.json.JSONObject()))
        val cached = listOf(article("a"),article("b"),article("c"),article("d"))
        val latest = listOf(article("d"),article("a",revision = 2),article("b","新标题"))
        val updated = reuseArticles(cached,latest)
        assertEquals(listOf("d","a","b"),updated.map { it.id })
        assertSame(cached.last(),updated.first())
        assertSame(latest[1],updated[1])
        assertSame(latest[2],updated[2])
        assertEquals(cached,reuseArticles(cached,cached.map { article(it.id) }))
    }

    @Test fun recruitmentFiltersApplyToPagesAndVersionsOnlyWhenChosen() {
        val jobs = FeedFilter("employment", degree = "本科", major = " 计算机 ")
        val query = jobs.query()
        assertTrue(query.contains("degree=%E6%9C%AC%E7%A7%91"))
        assertTrue(query.contains("major=%E8%AE%A1%E7%AE%97%E6%9C%BA"))
        assertEquals("$query&cursor=next", jobs.query("next"))
        assertTrue(jobs.copy(channel = "fair").query().contains("major="))
        assertEquals(FeedFilter("employment").query(), jobs.resetConditions().query())
        assertFalse(jobs.copy(site = "today").query().contains("degree="))
        assertFalse(jobs.copy(site = "today").query().contains("major="))
    }

    @Test fun jobOrderCountsAllAsFirstAndKeepsChannelIds() {
        val tabs = jobTabs(null)
        assertEquals(listOf("全部", "就业信息", "专场招聘", "实习信息", "创新创业"),
            tabs.map { channels[it] ?: "全部" })
        val reordered = moveJobTab(tabs, 2, 1)
        assertEquals("fair", reordered[1])
        assertEquals("fair", tabs[2])
        assertTrue(FeedFilter("employment", reordered[1]).query().contains("channel=fair"))
        assertEquals(tabs, moveJobTab(reordered, 1, 2))
    }

    @Test fun jobOrderSurvivesReloadAndRejectsBrokenSettings() {
        val expected = listOf("internship", "job", "startup", "fair", "")
        assertEquals(expected, jobTabs(expected.joinToString(",")))
        for (invalid in listOf("", ",job,job,internship,startup", ",job,fair", ",job,fair,notice,startup")) {
            assertEquals(jobTabs(null), jobTabs(invalid))
        }
    }

    @Test fun effectiveAndExpired() {
        val now = Instant.parse("2026-12-24T08:00:00Z")
        assertEquals("今天截止", deadlineLabel(parseApiInstant("2026-12-24T16:00:00Z"), false, now))
        assertEquals("已结束", deadlineLabel(parseApiInstant("2026-12-24T16:00:00+08:00"), true, now))
        assertNull(deadlineLabel(null, false, now))
    }

    @Test fun feedIdentityAndRead() {
        assertNotEquals(readOwner("account", "a"), readOwner("school", "a"))
        assertNotEquals(readOwner("account", "a"), readOwner("account", "b"))
        assertTrue(isRead(2, 2))
        assertFalse(isRead(2, 3))
        assertFalse(isRead(null, 1))
        assertTrue(validArticleLink("https://today.hitwh.edu.cn/2026/abc.htm"))
        assertFalse(validArticleLink("https://today.hitwh.edu.cn.example.com/"))
    }
}
