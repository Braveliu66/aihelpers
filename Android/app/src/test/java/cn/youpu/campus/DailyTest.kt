package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DailyTest {
    @Test fun recheckingSameIssueDetectsCorrectionsAndWithdrawalsInsideSections() {
        fun report(title: String, withdrawn: Boolean = false) = DailyReport(org.json.JSONObject()
            .put("date","2026-12-24").put("title","本期日报").put("summary","导读").put("url","")
            .put("items",org.json.JSONArray().put(org.json.JSONObject().put("id","one")
                .put("section","行业动态").put("title",title).put("withdrawn",withdrawn))))
        val cached = report("原条目")
        assertTrue(cached.sameContent(report("原条目")))
        assertFalse(cached.sameContent(report("已更正")))
        assertFalse(cached.sameContent(report("原条目",true)))
    }

    @Test fun sixSectionsKeepUserOrderWithoutDuplicates() {
        val defaults = listOf("头条","模型发布/更新","行业动态","论文研究","技巧与观点","快讯")
        assertEquals(defaults, dailyTabs(null))
        val reordered = moveJobTab(defaults, 5, 0)
        assertEquals(reordered, dailyTabs(reordered.joinToString(",")))
        assertEquals(defaults, dailyTabs("头条,头条,快讯"))
    }

    @Test fun headlineIncludesLeadAndHighlightsOnlyOnce() {
        val first = DailyItem("a","新闻一","行业动态","短摘要")
        val highlight = DailyItem("b","新闻二","今日看点","第二条")
        val flash = DailyItem("c","短讯","快讯")
        val pages = dailySections("新闻一","今日导读","https://aihot.news/daily", listOf(
            first,first.copy(section="今日看点"),highlight,flash))
        assertEquals(listOf("a","b"),pages.getValue("头条").map { it.id })
        assertEquals("今日导读",pages.getValue("头条").first().summary)
        assertEquals(listOf(first),pages["行业动态"])
        assertEquals(listOf(flash),pages["快讯"])
        assertTrue(pages.getValue("论文研究").isEmpty())
    }
    private val date = "2026-12-24"
    private val now = Instant.parse("2026-12-24T00:30:00Z")
    private val issue = DailyStatus(true, "", date, true)

    @Test fun liveHomeChecksLessOftenButStillCatchesPublicationTime() {
        val beijingNow = now.atZone(beijing)
        assertEquals(900_000L, dailyCheckDelay(beijingNow, true))
        assertEquals(300_000L, dailyCheckDelay(beijingNow, false))
        assertEquals(60_000L, dailyCheckDelay(beijingNow.minusMinutes(1), true))
    }

    @Test fun onlyFinishedHidesTheCardAndOnlyForItsIssue() {
        assertTrue(issue.showCard(""))
        assertTrue(issue.showCard("2026-12-23"))
        assertFalse(issue.showCard(date))
        assertFalse(issue.copy(readDate = date).showCard(""))
        assertTrue(issue.copy(date = "2026-12-25", readDate = date).showCard(date))
        assertFalse(issue.copy(subscribed = false).showCard(""))
        assertFalse(issue.copy(date = "").showCard(""))
    }

    @Test fun finishingOfflineClearsTheCachedIssueEvenAfterPendingIsFlushed() {
        val (through,unread) = dailyAfterFinish(date,"",date)
        assertEquals(date,through)
        assertNull(unread)
        assertNull(dailyAfterFinish(date,"","2026-12-23").second)
        assertNull(dailyAfterFinish(date,"",null).second)
    }

    @Test fun finishingAnOlderIssueKeepsANewerCardAndNeverRollsBackPending() {
        val newer = "2026-12-25"
        assertEquals(date to newer,dailyAfterFinish(date,"",newer))
        assertEquals(newer to null,dailyAfterFinish(date,newer,newer))
    }

    @Test fun reminderRequiresConfirmedUnreadNewIssueAfterBeijing0830() {
        assertFalse(issue.remind(now.minusSeconds(1), "", ""))
        assertTrue(issue.remind(now, "", ""))
        assertFalse(issue.remind(now.plusSeconds(86400), "", ""))
        assertFalse(issue.copy(ready = false).remind(now, "", ""))
        assertFalse(issue.remind(now, date, ""))
        assertFalse(issue.remind(now, "", date))
        assertFalse(issue.copy(readDate = date).remind(now, "", ""))
        assertFalse(issue.copy(subscribed = false).remind(now, "", ""))
    }

    @Test fun rejectUntrustedLinkSchemes() {
        assertTrue(validDailyLink("https://aihot.news/daily/2026-12-24"))
        assertFalse(validDailyLink("intent://example.org"))
        assertFalse(validDailyLink("https://user@example.org/"))
        assertFalse(validDailyLink("javascript:alert(1)"))
    }
}
