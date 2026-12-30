package cn.youpu.admin

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID

class PostsTest {
    private val id = UUID.randomUUID().toString()
    private fun post(kind: String) = PublishedPost(JSONObject("""{"kind":"$kind","id":"$id",
        "version":"current","title":"标题","summary":"摘要","created":100}"""))

    @Test fun submittedPostSearchEncodesLiteralTextAndKeepsFiltersOnEachPage() {
        assertEquals("posts?kind=all&page=1&q=campus", postsPath("all", 1, "campus"))
        assertFalse("all" in postKinds)
        assertEquals("posts?kind=share&page=1", postsPath("share", 1, "   "))
        for (page in 1..2) for (days in listOf(7, 30)) {
            assertEquals("posts?kind=market&page=$page&q=%E4%B9%A6+%25_%2B%26%23&days=$days",
                postsPath("market", page, "  书 %_+&#  ", days))
        }
        assertTrue(validPostQuery("📝".repeat(80)))
        for (query in listOf("字".repeat(81), "abc\u0000", "abc\n123", "a\u0085b")) {
            assertFalse(validPostQuery(query))
            assertThrows(IllegalArgumentException::class.java) { postsPath("story", 1, query) }
        }
        assertThrows(IllegalArgumentException::class.java) { postsPath("story", 1, days=8) }
    }

    @Test fun publishedPostsRequireKindVersionAndValidReason() = runBlocking {
        val kinds = setOf("event","story","help","team","share","market","errand")
        assertEquals(kinds, postKinds.keys)
        for (kind in kinds) {
            assertEquals("posts?kind=$kind&page=2", postsPath(kind, 2))
            post(kind).remove("  内容过期  ") { path, body ->
                assertEquals("posts/remove", path)
                assertEquals(setOf("kind","id","version","reason"), body.keys().asSequence().toSet())
                assertEquals(kind, body.getString("kind"))
                assertEquals(id, body.getString("id"))
                assertEquals("current", body.getString("version"))
                assertEquals("内容过期", body.getString("reason"))
                JSONObject().put("ok", true)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { postsPath("profile", 1) }
        assertThrows(IllegalArgumentException::class.java) { postsPath("story", 0) }
        for (reason in listOf("  ", "内容\u0000", "字".repeat(151))) {
            assertFalse(validRemovalReason(reason))
        }
        assertTrue(validRemovalReason("📝".repeat(150)))
    }

    @Test fun postRemovalNeverReplaysWhenTheReceiptIsMissing() = runBlocking {
        var attempts = 0
        try {
            post("market").remove("已失效") { _, _ ->
                attempts++
                throw IOException()
            }
            fail("missing receipt")
        } catch (_: IOException) {
            assertEquals(1, attempts)
        }
    }
}
