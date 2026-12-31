package cn.youpu.campus

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantFeedSnapshotTest {
    private fun page(channel: String, title: String, until: String? = null) = JSONObject().apply {
        put("items", org.json.JSONArray().put(JSONObject()
            .put("id","a").put("revision",2).put("channel",channel).put("title",title)
            .put("publishedAt","2026-01-01T06:00:00Z").put("facts",JSONObject())
            .put("link","https://today.hitwh.edu.cn/a").put("activeUntil",until)))
    }

    @Test fun exactVisitedPageIsShownReadOnlyWithoutAnotherRequest() = runBlocking {
        val result = assistantFeedAnswer(CampusSource.NOTICES,"奖 学金","学校通知",false,{ true },{
            assertEquals("articles?" + FeedFilter("today","notice","奖 学金").query(),it)
            page("notice","奖学金通知")
        }) { error("unexpected network request") }
        assertFalse(result.attachable)
        assertTrue(result.heading.contains("本机记录，未核实最新变化"))
        assertEquals("奖学金通知",result.rows.single().title)
    }

    @Test fun modelAndExplicitRefreshAlwaysRequireServerVerification() = runBlocking {
        for ((question,model) in listOf("学校讲座" to true, "最新讲座" to false)) {
            var reads = 0
            val result = assistantFeedAnswer(CampusSource.LECTURES,"",question,model,{ true },{
                error("preview must not replace verification")
            }) {
                reads++
                assertEquals("articles?" + FeedFilter("today","lecture").query(),it)
                page("lecture","新讲座")
            }
            assertEquals(1,reads)
            assertEquals("新讲座",result.rows.single().title)
            assertEquals(model,result.attachable)
        }
    }

    @Test fun manuallyFetchedArticlesCannotBeAttachedToALaterRequest() = runBlocking {
        for ((source,channel) in listOf(CampusSource.NOTICES to "notice",CampusSource.LECTURES to "lecture",
            CampusSource.JOBS to "internship")) {
            val result = assistantFeedAnswer(source,"","",false,{ true },{ null }) { page(channel,"校内资料") }
            assertEquals("校内资料",result.rows.single().title)
            assertFalse(result.attachable)
        }
    }

    @Test fun revokedAccessDuringVerificationDiscardsEvenFreshRows() = runBlocking {
        var current = true
        val result = assistantFeedAnswer(CampusSource.NOTICES,"","通知",true,{ current },{ null }) {
            current = false
            page("notice","受限内容")
        }
        assertTrue(result.rows.isEmpty())
        assertFalse(result.attachable)
    }

    @Test fun unavailableOrInvalidPreviewUsesOriginalQueryAndFiltersExpiredJobs() = runBlocking {
        for (cache in listOf(null,JSONObject())) {
            var reads = 0
            val result = assistantFeedAnswer(CampusSource.JOBS,"实习","实习",false,{ true },{ cache }) {
                reads++
                assertEquals("articles?" + FeedFilter("employment",q="实习").query(),it)
                page("internship","已结束","2020-01-01T00:00:00Z")
            }
            assertEquals(1,reads)
            assertTrue(result.rows.isEmpty())
        }
    }

    @Test fun cachedInternshipCannotOutliveItsApplicationDeadline() = runBlocking {
        val result = assistantFeedAnswer(CampusSource.JOBS,"","校招",false,{ true },{
            page("internship","已结束","2020-01-01T00:00:00.123456+08:00")
        }) { error("unexpected network request") }
        assertTrue(result.rows.isEmpty())
        assertFalse(result.attachable)
    }

    @Test fun deniedVerificationNeverFallsBackToLocalArticles() {
        val error = assertThrows(ApiError::class.java) {
            runBlocking {
                assistantFeedAnswer(CampusSource.NOTICES,"","通知",true,{ true },{
                    page("notice","旧内容")
                }) { throw ApiError(403) }
            }
        }
        assertEquals(403,error.status)
    }

    @Test fun ownerChangeDuringPreviewDiscardsRowsAndDoesNotQueryTheNewAccount() = runBlocking {
        var current = true
        val result = assistantFeedAnswer(CampusSource.NOTICES,"","通知",false,{ current },{
            current = false
            page("notice","原账号内容")
        }) { error("account changed") }
        assertFalse(result.attachable)
        assertTrue(result.rows.isEmpty())
    }
}
