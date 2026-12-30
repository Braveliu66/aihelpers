package cn.youpu.campus

import android.app.Application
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
    private fun active() = app.getSharedPreferences("active-session", Application.MODE_PRIVATE)
        .getString("owner",null) == owner
    var snapshotAllowed = false
    suspend fun snapshot(): JSONObject? = lock.withLock {
        if (!snapshotAllowed || !active()) return@withLock null
        try {
            val store=file("snapshot")
            val data=store.load() ?: return@withLock null
            val now=System.currentTimeMillis()
            if(!active() || !snapshotAllowed || now-data.optLong("used",data.optLong("updated")) !in 0..604800000L)return@withLock null
            data.put("used",now)
            store.save(data)
            data.takeIf {active() && snapshotAllowed}
        }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    suspend fun cache(name: String, value: JSONObject) = lock.withLock {
        require(name in setOf("round","portrait","profile"))
        if (!snapshotAllowed || !active()) return@withLock
        val store = file("snapshot")
        val now=System.currentTimeMillis()
        val current = store.load()?.takeIf { now-it.optLong("used",it.optLong("updated")) in 0..604800000L } ?: JSONObject()
        if (current.optJSONObject(name)?.toString() != value.toString()) current.put(name,value).put("updated",now)
        current.put("used",now)
        store.save(current)
    }

    suspend fun forgetSnapshot() = lock.withLock { file("snapshot").forget() }

    suspend fun request(path: String, method: String = "GET", data: JSONObject? = null) =
        session.request(owner, "friendship/$path", method, data)

    private fun threadStore(thread: String) = file("messages-" + UUID.fromString(thread))
    private suspend fun load(thread: String) =
        threadStore(thread).load()?.rows("messages").orEmpty().map {
            MarketMessage(it, it.getBoolean("mine")).also { message -> require(message.thread == thread) }
        }

    private val verified = mutableMapOf<String,Int>()
    suspend fun history(thread: String, recallVersion: Int = 0): List<MarketMessage> {
        // 旧客户端可能跳过撤回事件后推进游标。重启或目录版本变化时补查本人可见的撤回记录。
        if (recallVersion > 0 && verified[thread] != recallVersion) {
            val markers = request("recalls?thread=${UUID.fromString(thread)}").recallMarkers(thread)
            lock.withLock { save(markers) }
            verified[thread] = recallVersion
        }
        return lock.withLock { if (!active()) emptyList() else load(thread).takeIf { active() }.orEmpty() }
    }

    suspend fun recall(row: MarketMessage) {
        request("conversations/${UUID.fromString(row.thread)}/messages/${UUID.fromString(row.id)}/recall","POST")
        lock.withLock { save(listOf(row.asRecalled())) }
    }

    suspend fun applyRecalls(events: List<JSONObject>) {
        val changed = events.filter { it.field("type") == "recall" }.groupBy { it.getString("ref") }
        for ((thread, batch) in changed) lock.withLock {
            val removed = batch.mapTo(hashSetOf()) { it.getString("messageId") }
            save(load(thread).filter { it.id in removed }.map { it.asRecalled() })
        }
    }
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
            val sent = MarketMessage(result.getString("id"),thread,pending.getString("clientId"),
                result.getLong("at"),text,true)
            save(listOf(if (result.optBoolean("recalled")) sent.asRecalled() else sent))
            outbox(thread).forget()
        }
    }
}
