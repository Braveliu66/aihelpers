package cn.youpu.admin

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QueueTest {
    @Test fun reportAlertsRequireSuperAdminAndTrackNewVersions() {
        fun event(role: String, version: String) = JSONObject("""{"items":[],"role":"$role",
            "reports":{"total":2,"version":"$version"}}""")
        val first = Queue().update(event("super_admin", "v1"))
        val replacement = first.update(event("super_admin", "v2"))
        assertEquals(2, first.reports?.total)
        assertNotEquals(first.reports, replacement.reports)
        assertNull(replacement.update(event("admin", "v2")).reports)
        assertNull(replacement.update(JSONObject("""{"items":[],"role":"super_admin"}""")).reports)
    }

    @Test fun feedbackPermissionChangesAndReadEventsDoNotRepeatAlerts() {
        val id = "0195ef60-7434-7380-9b76-000000000002"
        val older = "0195ef60-7434-7380-9b76-000000000001"
        fun event(role: String, unread: Int) = JSONObject("""{"items":[],"role":"$role",
            "feedback":{"total":5,"unread":$unread,"latestId":"$id"}}""")
        val ordinary = Queue().update(event("admin", 4))
        assertNull(ordinary.feedback)
        assertFalse(ordinary.superAdmin)
        assertTrue(ordinary.canManagePosts)
        assertFalse(ordinary.update(event("unknown", 1)).canManagePosts)
        val granted = ordinary.update(event("super_admin", 4))
        assertTrue(granted.superAdmin)
        assertTrue(granted.canManagePosts)
        assertEquals(4, granted.feedback?.unread)
        assertTrue(granted.hasNewFeedback(older))
        assertFalse(granted.hasNewFeedback(id))
        val read = granted.update(event("super_admin", 0))
        assertFalse(read.hasNewFeedback(older))
        assertNull(read.update(event("admin", 4)).feedback)
        assertNull(read.update(JSONObject("""{"items":[],"role":"super_admin"}""")).feedback)
        assertNull(read.update(JSONObject("""{"items":[]}""")).feedback)
        assertNull(read.update(JSONObject("""{"items":[],"role":"super_admin",
            "feedback":{"total":0,"unread":0,"latestId":null}}""")).feedback?.latestId)
    }

    private fun item(id: String, version: String) =
        """{"kind":"event","id":"$id","version":"$version","created":100}"""

    @Test fun sameSizeReplacementAndReconnectUseVersionedIds() {
        val old = item("a", "1")
        val new = item("a", "2")
        val other = item("b", "1")
        val first = Queue().update(JSONObject("""{"reset":true,"items":[$old,$other]}"""))
        val second = first.update(JSONObject("""{"removed":[$old],"items":[$new]}"""))
        assertEquals(1, (second.keys - first.keys).size)
        assertEquals(2, second.items.size)
        assertEquals(second, second.remove(first.items.first()))
        val restored = second.update(JSONObject("""{"reset":true,"items":[$other,$new]}"""))
        assertEquals(second.keys, restored.keys)
        assertTrue((restored.keys - second.keys).isEmpty())
        assertEquals(1, second.remove(second.items.first()).items.size)
    }
}
