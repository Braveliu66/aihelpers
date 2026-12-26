package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContentCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun campusRequiresBindingEvenOnLegacyServers() {
        requireCampusBinding(JSONObject().put("bound", true).put("verified", false))
        for (status in listOf(JSONObject(), JSONObject().put("bound", false).put("authorized", true))) {
            val error = assertThrows(ApiError::class.java) { requireCampusBinding(status) }
            assertEquals(403, error.status)
        }
    }

    @Test fun exactPageAndCorruption() {
        val page = ContentPage("\"v1\"", "{\n\"items\":[]}")
        assertEquals(page, ContentPage.decode(page.encode()))
        assertTrue(runCatching { ContentPage.decode("bad".toByteArray()) }.isFailure)
        assertTrue(runCatching { ContentPage.decode(page.encode().dropLast(1).toByteArray()) }.isFailure)
    }

    @Test fun onlyCurrentParentsGrantImages() {
        val access = PhotoAccess()
        val result = JSONObject("""{"items":[{"id":"a","photo":true,"photos":["b"]}]}""")
        assertFalse(access.allows("a", "market/photo/a"))
        access.remember("a", "market/items?scope=city", result)
        assertTrue(access.allows("a", "market/photo/a"))
        assertFalse(access.allows("b", "market/photo/a"))
        access.remember("a", "market/items?scope=city", JSONObject("""{"items":[]}"""))
        assertFalse(access.allows("a", "market/photo/a"))
        assertFalse(access.allows("a", "shares/photos/b"))
        access.remember("a", "shares?tab=goods", result)
        assertTrue(access.allows("a", "shares/photos/b"))
        assertFalse(access.allows("a", "experiences/photos/b"))
        access.remember("b", "shares?tab=goods", result)
        assertFalse(access.allows("a", "shares/photos/b"))
        assertTrue(access.allows("b", "shares/photos/b"))
        access.reset()
        assertFalse(access.allows("b", "shares/photos/b"))
        assertFalse(access.allows("a", "shares/photos/b"))
        assertEquals("market", contentModule("market/inbox"))
        assertNull(contentModule("market/pending"))
        assertNull(contentModule("school/schedule"))
        assertEquals("ai-daily", contentModule("ai-daily/latest"))
    }

    @Test fun browseRoutesExcludeDeliveryAndSecrets() {
        for (path in listOf("friendship/rounds/a/result", "friendship/rounds/a/candidates", "friendship/relationships", "friendship/conversations",
                "friendship/status", "friendship/history", "notices?limit=20", "ai-daily/favorites")) {
            assertEquals(path.substringBefore('?').substringBefore('/'), contentModule(path))
        }
        for (path in listOf("friendship/messages/pending", "friendship/events", "friendship/sync",
                "school/login", "auth/refresh", "market/pending")) assertNull(contentModule(path))
    }

    @Test fun evictionAndCleanupAreScoped() {
        val root = temp.newFolder()
        val personal = temp.newFile()
        val files = ContentFiles(root, 10)
        val a = files.entry("a", "shares?tab=goods", false)
        val b = files.entry("b", "shares?tab=goods", false)
        val photo = files.entry("a", "market/photo/a", true)
        assertNotEquals(a, files.entry("a", "shares?tab=food", false))
        listOf(a,b,photo).forEachIndexed { i, file ->
            file.parentFile!!.mkdirs()
            file.writeBytes(ByteArray(5))
            assertTrue(file.setLastModified((i + 1) * 10000L))
        }
        assertEquals(ContentSize(5,10), files.size())
        files.trim()
        assertFalse(a.exists())
        assertEquals(ContentSize(5,5), files.size())
        files.clear("a","market")
        assertFalse(photo.exists())
        assertTrue(b.exists())
        files.clear(null,null)
        assertEquals(0L, files.size().total)
        assertTrue(personal.exists())
    }

    @Test fun absoluteExpiryAndMonthEnd() {
        val start = java.time.Instant.parse("2028-01-31T02:00:00Z").toEpochMilli()
        val page = ContentPage("\"v1\"", "{}", start)
        for ((route, days) in mapOf("campus/articles?limit=5" to 7, "shares/1" to 7,
            "experiences" to 7, "market/photo/1" to 7, "friendship/history" to 7,
            "campus/articles/abc" to 3, "school/rooms" to 1, "campus/job-options" to 29)) {
            val end = start + days * 86400000L
            assertTrue(page.valid(route, end - 1))
            assertFalse(ContentPage.decode(page.encode()).valid(route, end))
            assertFalse(page.valid(route, start - 1))
        }
        assertEquals(500L * 1024 * 1024, CACHE_BYTES)
        assertTrue(memoryOnly("friendship/rounds/1/result"))
        assertTrue(memoryOnly("friendship/rounds/1/candidates"))
        assertTrue(memoryOnly("market/inbox"))
    }

    @Test fun originalPictureAndClockTagRoundTrip() {
        val photo = ContentPage("", """{"jpeg":"AQID"}""", 123)
        assertEquals(photo, ContentPage.fromJpeg(photo.jpeg()))
        val status = ContentPage("W/\"v1\"", "{}", 456)
        assertEquals(status, ContentPage.decode(status.encode()))
    }

    @Test fun scopedModuleClearAndServiceSeparation() {
        val files = ContentFiles(temp.newFolder())
        val a = files.entry("a", "shares", false, "test")
        val b = files.entry("a", "shares", false, "daily")
        val c = files.entry("a", "market/items", false)
        assertNotEquals(a,b)
        for (f in listOf(a,b,c)) { f.parentFile!!.mkdirs(); f.writeBytes(ByteArray(4)) }
        assertEquals(mapOf("shares" to 8L, "market" to 4L), files.modules())
        files.clear(null, "shares")
        assertFalse(a.exists() || b.exists())
        assertTrue(c.exists())
    }
}
