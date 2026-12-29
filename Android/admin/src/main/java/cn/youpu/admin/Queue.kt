package cn.youpu.admin

import org.json.JSONArray
import org.json.JSONObject

internal val categories = linkedMapOf(
    "event" to "校园活动", "story" to "经验分享", "help" to "求助",
    "team" to "组队招募", "friendship" to "交友资料", "profile" to "头像昵称"
)

internal data class Item(val kind: String, val id: String, val version: String, val created: Long) {
    val key get() = "$kind/$id/$version"
    fun request(): JSONObject = JSONObject().put("kind",kind).put("id",id).put("version",version)
    constructor(row: JSONObject) : this(row.getString("kind"), row.getString("id"),
        row.getString("version"), row.optLong("created"))
}

internal fun JSONArray.rows() = List(length()) { getJSONObject(it) }

internal data class Queue(val items: List<Item> = emptyList()) {
    val keys get() = items.mapTo(mutableSetOf()) { it.key }

    fun update(event: JSONObject): Queue {
        val byKey = if (event.optBoolean("reset")) mutableMapOf() else items.associateByTo(mutableMapOf()) { it.key }
        event.optJSONArray("removed")?.rows()?.forEach { byKey.remove(Item(it).key) }
        event.getJSONArray("items").rows().map(::Item).forEach { byKey[it.key] = it }
        return Queue(byKey.values.sortedBy { it.created })
    }

    fun remove(item: Item) = Queue(items.filterNot { it.key == item.key })
}
