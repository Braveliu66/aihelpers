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
        assertFalse(access.allows("market/photo/a"))
        access.remember("market/items?scope=city", result)
        assertTrue(access.allows("market/photo/a"))
        access.remember("market/items?scope=city", JSONObject("""{"items":[]}"""))
        assertFalse(access.allows("market/photo/a"))
        assertFalse(access.allows("shares/photos/b"))
        access.remember("shares?tab=goods", result)
        assertTrue(access.allows("shares/photos/b"))
        assertFalse(access.allows("experiences/photos/b"))
        access.reset()
        assertFalse(access.allows("shares/photos/b"))
        assertNull(contentModule("market/inbox"))
        assertNull(contentModule("market/pending"))
        assertNull(contentModule("school/schedule"))
        assertNull(contentModule("ai-daily/latest"))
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
}
