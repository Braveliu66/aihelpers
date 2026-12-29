package cn.youpu.admin

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QueueTest {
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
