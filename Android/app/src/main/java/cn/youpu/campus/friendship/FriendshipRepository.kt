package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal class FriendshipRepository(private val app: Application, val owner: String) {
    private val session = DeviceSession(app)
    private val lock = Mutex()
    fun file(name: String) = EncryptedFile(app, friendshipFile(owner, name))
    // 仅缓存本人资料与报名摘要。揭晓和好友卡必须在线核实权限，不落盘。
    suspend fun cache(name: String, value: JSONObject) = lock.withLock {
        val store = file("snapshot")
        val current = store.load() ?: JSONObject()
        current.put(name,value).put("updated", System.currentTimeMillis())
        store.save(current)
    }

    suspend fun forgetSnapshot() = lock.withLock { file("snapshot").forget() }

    suspend fun request(path: String, method: String = "GET", data: JSONObject? = null) =
        session.request(owner, "friendship/$path", method, data)

    fun events(after: Long) = callbackFlow {
        val conn = session.friendEvents(owner, after)
        val job = launch(Dispatchers.IO) {
            try {
                if (conn.responseCode != 200) throw ApiError(conn.responseCode)
                conn.inputStream.bufferedReader().use { input ->
                    while (isActive) {
                        val line = input.readLine() ?: break
                        if (line.startsWith("data:")) send(Unit)
                    }
                }
                close()
            } catch (e: Exception) { close(e) }
        }
        awaitClose {
            job.cancel()
            conn.disconnect()
        }
    }.flowOn(Dispatchers.IO).conflate()

    private fun threadStore(thread: String) = file("messages-" + UUID.fromString(thread))
    private suspend fun load(thread: String) =
        threadStore(thread).load()?.rows("messages").orEmpty().map {
            MarketMessage(it, it.getBoolean("mine")).also { message -> require(message.thread == thread) }
        }

    suspend fun history(thread: String) = lock.withLock { load(thread) }
    private suspend fun save(messages: List<MarketMessage>) {
        messages.groupBy { it.thread }.forEach { (thread, batch) ->
            val merged = mergeMarketMessages(load(thread), batch)
            threadStore(thread).save(friendJson("messages" to JSONArray(merged.map { it.json() })))
            check(load(thread) == merged)
        }
    }

    suspend fun receive() {
        do {
            val batch = request("messages/pending")
            val incoming = batch.rows("messages").map { MarketMessage(it, false) } + batch.rows("expired").map {
                MarketMessage(it.getString("id"),it.getString("thread"),"",it.getLong("at"),"此消息超过 72 小时未收取，已过期",false)
            }
            receiveMarketMessages(incoming, { lock.withLock { save(it) } }, {
                request("messages/ack", "POST", friendJson("ids" to JSONArray(it.map { row -> row.id })))
            })
        } while (incoming.isNotEmpty() && batch.optBoolean("more"))
    }

    // 每个会话一份加密待发件。只有服务端回执和本机历史都已保存才可清除。
    private fun outbox(thread: String) = file("unsent-" + UUID.fromString(thread))
    suspend fun unsent(thread: String) = lock.withLock { outbox(thread).load()?.getString("text") }
    suspend fun discard(thread: String) = lock.withLock { outbox(thread).forget() }
    suspend fun send(thread: String, text: String) {
        val pending = lock.withLock {
            val file = outbox(thread)
            file.load()?.also { check(it.getString("text") == text) } ?:
                friendJson("clientId" to UUID.randomUUID().toString(),"text" to text).also { file.save(it) }
        }
        val result = request("conversations/$thread/messages","POST",pending)
        check(result.getString("thread") == thread)
        lock.withLock {
            save(listOf(MarketMessage(result.getString("id"),thread,pending.getString("clientId"),
                result.getLong("at"),text,true)))
            outbox(thread).forget()
        }
    }
}
