package cn.youpu.admin

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class FeedbackSummary(val total: Int, val unread: Int, val latestId: String?) {
    constructor(row: JSONObject) : this(row.getInt("total"), row.getInt("unread"),
        if (row.isNull("latestId")) null else row.getString("latestId"))
}

internal class FeedbackItem(row: JSONObject) {
    val id = UUID.fromString(row.getString("id")).toString()
    val content = row.getString("content")
    val category = when (row.getString("category")) {
        "bug" -> "功能异常"
        "suggestion" -> "改进建议"
        else -> "其他"
    }
    val platform = when (row.getString("platform")) {
        "android" -> "安卓"
        "harmony" -> "鸿蒙"
        else -> "其他"
    }
    val version = row.getString("version")
    val created = row.getLong("created")
    val unread = row.getBoolean("unread")
}

internal class FeedbackPage(response: JSONObject) {
    val items = response.getJSONArray("items").rows().map(::FeedbackItem)
    val next = if (response.getBoolean("hasMore")) items.last().id else null

    fun readPayload(): JSONObject? {
        val ids = items.filter { it.unread }.map { it.id }
        return if (ids.isEmpty()) null else JSONObject().put("ids", JSONArray(ids))
    }
}
