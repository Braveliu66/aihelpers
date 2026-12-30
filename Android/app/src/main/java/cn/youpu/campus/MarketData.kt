package cn.youpu.campus

import org.json.JSONObject
import java.util.UUID

internal fun marketArchiveKey(account: String, thread: String) = "market-" + readOwner(account, thread)

internal data class MarketSend(
    val account: String, val op: String, val target: String, val text: String,
    val clientId: String = UUID.randomUUID().toString(), val photo: String? = null
) {
    constructor(account: String, j: JSONObject) : this(account, j.getString("op"),
        j.getString(if (j.getString("op") == "ask") "item" else "thread"),
        j.optString("text"), j.optString("clientId", UUID.randomUUID().toString()), j.optString("photo").ifEmpty { null })

    fun canResume(current: String) = account == current && op in setOf("send", "ask")
    fun body() = JSONObject().put("op", op).put(if (op == "ask") "item" else "thread", target)
        .put("clientId", clientId).apply { if (photo == null) put("text", text) else put("photo", photo) }
    override fun toString() = "MarketSend(redacted)"
}

internal suspend fun <T> sendMarketMessage(
    attempt: MarketSend, prepare: suspend (MarketSend) -> Unit,
    deliver: suspend (MarketSend) -> T, clear: suspend (MarketSend) -> Unit
): T {
    prepare(attempt)
    val response = deliver(attempt)
    clear(attempt)
    return response
}

internal data class MarketPerson(
    val id: String = "", val name: String = "", val school: String = "", val label: String = "",
    val gender: String = "", val student: Boolean = false, val showGender: Boolean = false,
    val temporary: Boolean = false, val byline: PublicAuthor = PublicAuthor(name)
) {
    constructor(j: JSONObject) : this(j.getString("id"), j.getString("name"), j.getString("school"),
        j.getString("label"), j.getString("gender"), j.getBoolean("student"), j.optBoolean("showGender"),
        j.optBoolean("temporary"), publicAuthor(j.optJSONObject("byline"),j.getString("name")))
}

internal data class MarketItem(
    val id: String = "", val title: String = "", val price: Int = 0, val category: String = "",
    val condition: String = "", val description: String = "", val place: String = "", val scope: String = "",
    val seller: MarketPerson = MarketPerson(), val photo: Boolean = false, val favorite: Boolean = false,
    val reserved: Boolean = false, val reservedForMe: Boolean = false, val createdAt: Long = 0
) {
    constructor(j: JSONObject) : this(j.getString("id"), j.getString("title"), j.getInt("price"),
        j.getString("category"), j.getString("condition"), j.getString("description"), j.getString("place"),
        j.getString("scope"), MarketPerson(j.getJSONObject("seller")), j.getBoolean("photo"),
        j.getBoolean("favorite"), j.getBoolean("reserved"), j.getBoolean("reservedForMe"), j.getLong("createdAt"))
}

internal data class MarketThread(
    val id: String = "", val item: String = "", val peer: MarketPerson = MarketPerson(),
    val selling: Boolean = false, val state: String = "accepted", val ended: String = "", val title: String = "",
    val price: Int = 0, val photo: Boolean = false, val reserved: Boolean = false, val reservedHere: Boolean = false,
    val lastAt: Long = 0, val unread: Int = 0, val folded: Boolean = false, val lastId: String = "",
    val mode: String = "normal", val blocked: Boolean = false, val recallVersion: Int = 0
) {
    constructor(j: JSONObject) : this(j.getString("id"), j.getString("item"), MarketPerson(j.getJSONObject("peer")),
        j.getBoolean("selling"), j.getString("state"), j.getString("ended"), j.getString("title"),
        j.getInt("price"), j.getBoolean("photo"), j.getBoolean("reserved"), j.getBoolean("reservedHere"),
        j.getLong("lastAt"), j.getInt("unread"), j.getBoolean("folded"), j.getString("lastId"),
        j.getString("mode"), j.getBoolean("blocked"),j.optInt("recallVersion"))
}

internal data class MarketRelation(val peer: MarketPerson, val mode: String) {
    constructor(j: JSONObject) : this(MarketPerson(j.getJSONObject("peer")), j.getString("mode"))
}

internal data class MarketMessage(
    val id: String, val thread: String, val clientId: String, val at: Long, val text: String, val mine: Boolean,
    val hasPhoto: Boolean = false, val isRequest: Boolean = false, val recalled: Boolean = false
) {
    constructor(j: JSONObject, mine: Boolean) : this(j.getString("id"), j.getString("thread"),
        j.getString("clientId"), j.getLong("at"), j.getString("text"), mine, j.optBoolean("hasPhoto") || j.has("photo"),
        j.optBoolean("isRequest"),j.optBoolean("recalled"))

    fun mayRecall(now: Long) = mine && !isRequest && !recalled && now - at in 0L until 120_000L
    fun asRecalled() = MarketMessage(id,thread,"",at,"",mine,recalled=true)

    fun json(): JSONObject = JSONObject().put("id", id).put("thread", thread).put("clientId", clientId)
        .put("at", at).put("text", text).put("mine", mine).put("hasPhoto",hasPhoto)
        .put("isRequest",isRequest).put("recalled",recalled)

    override fun toString() = "MarketMessage(redacted)"
}

internal fun JSONObject.recallMarkers(thread: String) = rows("items").map {
    MarketMessage(it.getString("id"), thread, "", it.getLong("at"), "", it.getBoolean("mine"), recalled = true)
}

// 双方设备均以撤回记录为准，在途响应和重试不能让正文重新出现。
internal fun mergeMarketMessages(saved: List<MarketMessage>, incoming: List<MarketMessage>): List<MarketMessage> {
    val merged = saved.associateByTo(mutableMapOf()) { it.id }
    for (message in incoming) {
        if (message.recalled) merged[message.id] = message.asRecalled()
        else merged.putIfAbsent(message.id, message)
    }
    return merged.values.sortedWith(compareBy({ it.at }, { it.id }))
}

// 只有正文完整落盘后才允许服务端清除对应中转件。重试会收到相同的消息 ID。
internal suspend fun <T> receiveMarketMessages(
    incoming: List<T>, save: suspend (List<T>) -> Unit, ack: suspend (List<T>) -> Unit
) {
    if (incoming.isEmpty()) return
    save(incoming)
    ack(incoming)
}
