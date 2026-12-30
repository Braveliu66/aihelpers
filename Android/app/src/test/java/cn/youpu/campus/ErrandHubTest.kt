package cn.youpu.campus

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ErrandHubTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Test fun privatePagesBypassContentCacheAndLockOnAccessLoss() {
        val paths = mutableListOf<String>()
        var denied = false
        val hub = ErrandHub(scope) { path, _ ->
            paths.add(path)
            if (denied) throw ApiError(403)
            JSONObject().put("id", "a").put("items", JSONArray().put(JSONObject().put("id", "a")))
        }
        hub.load()
        assertEquals(1, hub.items?.size)
        hub.open("我的")
        hub.open("详情", "a")
        assertNotNull(hub.detail)
        assertEquals(listOf("errands?scope=hall", "errands?scope=mine", "errands?id=a"), paths)
        paths.forEach { assertNull(contentModule(it)) }
        denied = true
        hub.load()
        assertNull(hub.items)
        assertNull(hub.detail)
        assertTrue(hub.error.isNotBlank())
    }

    @Test fun failedMessageRequiresManualRetryWithUnchangedNonceAndNoStaleChat() {
        val writes = mutableListOf<JSONObject>()
        val hub = ErrandHub(scope) { _, body ->
            if (body != null) {
                writes.add(body)
                if (writes.size == 1) throw IOException()
            }
            JSONObject().put("id", "a").put("state", "active").put("mine", true).put("canMessage", true)
        }
        hub.open("详情", "a")
        hub.input = "图书馆见"
        hub.sendMessage()
        assertNull(hub.detail)
        assertEquals("图书馆见", hub.input)
        hub.load()
        assertEquals(1, writes.size)
        hub.sendMessage()
        assertEquals(2, writes.size)
        assertEquals(writes[0].getString("nonce"), writes[1].getString("nonce"))
        assertEquals("a", writes[1].getString("id"))
        assertEquals("", hub.input)
        hub.input = "未发送"
        hub.lock()
        assertNull(hub.detail)
        assertEquals("", hub.input)
    }

    @Test fun anEditedMessageAfterLostAcknowledgementGetsANewNonce() {
        val writes = mutableListOf<JSONObject>()
        val hub = ErrandHub(scope) { _, body ->
            if (body != null) {
                writes.add(body)
                throw IOException()
            }
            JSONObject().put("id", "a").put("state", "active").put("mine", true).put("canMessage", true)
        }
        hub.open("详情", "a")
        hub.input = "下午"
        hub.sendMessage()
        hub.load()
        hub.input = "明天"
        hub.sendMessage()
        assertNotEquals(writes[0].getString("nonce"), writes[1].getString("nonce"))
    }

    @Test fun switchingChatTargetsDropsDraftAndRejectsLateMessagesFromThePreviousHelper() {
        val pending = CompletableDeferred<Unit>()
        var delayRead = false
        var allow = true
        val writes = mutableListOf<JSONObject>()
        val hub = ErrandHub(scope) { path, body ->
            if (body != null) writes.add(body)
            val target = path.substringAfter("&target=", "")
            if (target == "first" && delayRead) withContext(NonCancellable) { pending.await() }
            fun helper(id: String) = JSONObject().put("id", id).put("state", "accepted")
                .put("progress", "active").put("canMessage", allow)
            JSONObject().put("id", "a").put("mine", true).put("state", "open").put("capacity", 3).put("filled", 2)
                .put("applications", JSONArray().put(helper("first")).put(helper("second")))
                .put("canMessage", target.isNotEmpty() && allow)
                .put("messages", JSONArray().put(JSONObject().put("body", target)))
        }
        hub.open("详情", "a")
        hub.openChat("first")
        assertEquals("first", hub.detail!!.rows("messages").single().getString("body"))
        hub.input = "只给第一位"
        delayRead = true
        hub.load(silent = true)
        hub.openChat("second")
        pending.complete(Unit)
        assertEquals("", hub.input)
        assertEquals("second", hub.detail!!.rows("messages").single().getString("body"))
        hub.input = "第二位"
        hub.sendMessage()
        assertEquals("second", writes.single().getString("target"))
        hub.input = "未发送"
        allow = false
        hub.load()
        assertFalse(hub.chat)
        assertFalse(hub.detail!!.has("messages"))
        assertEquals("", hub.input)
    }

    @Test fun cancelledReadCannotRecoverSensitiveDetailInBackground() {
        val pending = CompletableDeferred<Unit>()
        val hub = ErrandHub(scope) { _, _ ->
            withContext(NonCancellable) { pending.await() }
            JSONObject().put("id", "a")
        }
        hub.open("详情", "a")
        hub.lock()
        pending.complete(Unit)
        assertNull(hub.detail)
    }
}
