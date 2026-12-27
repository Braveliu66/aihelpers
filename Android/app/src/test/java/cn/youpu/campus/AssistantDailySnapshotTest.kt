package cn.youpu.campus

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantDailySnapshotTest {
    private val publication = Instant.parse("2026-12-24T00:30:00Z")
    private fun issue(date: String = "2026-12-24"): JSONObject {
        val story = JSONObject().put("id","1").put("title","模型发布").put("source","Lab")
            .put("section","行业动态").put("original","javascript:alert(1)").put("url","https://example.org/read")
        val withdrawn = JSONObject().put("id","2").put("title","已撤回").put("source","Lab").put("withdrawn",true)
        return JSONObject().put("state","ready").put("report",JSONObject().put("date",date)
            .put("title","模型发布").put("summary","导读").put("url","https://aihot.news/daily")
            .put("items",JSONArray().put(story).put(withdrawn)))
    }

    @Test fun currentPreviewKeepsSourceFiltersWithdrawalsAndAvoidsNetwork() = runBlocking {
        val answer = dailySnapshot("lab","AI 日报",publication,{ issue() }) { error("不应联网") }
        assertEquals(listOf(CampusItem("模型发布","Lab","https://example.org/read","1")),answer.rows)
        assertTrue(answer.heading.contains("本机记录，未核实最新变化"))
        assertTrue(answer.heading.contains("2026-12-24"))
    }

    @Test fun missingInvalidOrPreviousIssueRequiresPlatformConfirmation() = runBlocking {
        for (cached in listOf(null,issue("2026-12-23"),issue().put("state","failed"),
            issue().put("report",JSONObject()))) {
            val answer = dailySnapshot("","日报",publication,{ cached }) { issue() }
            assertEquals("模型发布",answer.rows.single().title)
            assertFalse(answer.heading.contains("本机记录"))
        }
    }

    @Test fun beforePublicationAndExplicitRefreshCannotReuseOldContent() = runBlocking {
        for ((now,text) in listOf(publication.minusSeconds(1) to "日报",publication to "刷新日报")) {
            val answer = dailySnapshot("",text,now,{ issue() }) { issue().put("state","disabled") }
            assertTrue(answer.rows.isEmpty())
        }
    }
}
