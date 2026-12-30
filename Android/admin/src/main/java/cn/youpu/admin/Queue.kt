package cn.youpu.admin

import org.json.JSONArray
import org.json.JSONObject

internal val categories = linkedMapOf(
    "event" to "校园活动", "story" to "经验分享", "help" to "求助",
    "team" to "组队招募", "friendship" to "交友资料", "profile" to "头像昵称",
    "errand" to "任务委托"
)

internal data class Item(val kind: String, val id: String, val version: String, val created: Long) {
    val key get() = "$kind/$id/$version"
    fun request(): JSONObject = JSONObject().put("kind",kind).put("id",id).put("version",version)
    constructor(row: JSONObject) : this(row.getString("kind"), row.getString("id"),
        row.getString("version"), row.optLong("created"))
}

internal fun JSONArray.rows() = List(length()) { getJSONObject(it) }

internal data class Queue(val items: List<Item> = emptyList(), val role: String = "",
                          val feedback: FeedbackSummary? = null, val reports: ReportSummary? = null) {
    val superAdmin get() = role == "super_admin"
    val canManagePosts get() = superAdmin || role == "admin"
    fun canViewResources(online: Boolean) = online && superAdmin
    val keys get() = items.mapTo(mutableSetOf()) { it.key }

    fun update(event: JSONObject): Queue {
        val byKey = if (event.optBoolean("reset")) mutableMapOf() else items.associateByTo(mutableMapOf()) { it.key }
        event.optJSONArray("removed")?.rows()?.forEach { byKey.remove(Item(it).key) }
        event.getJSONArray("items").rows().map(::Item).forEach { byKey[it.key] = it }
        // 每次事件重新核对角色和摘要，缺少授权的入口立即收回。
        val role = event.optString("role")
        val feedback = if (role == "super_admin") event.optJSONObject("feedback")?.let(::FeedbackSummary) else null
        val reports = if (role == "super_admin") event.optJSONObject("reports")?.let(::ReportSummary) else null
        return Queue(byKey.values.sortedBy { it.created }, role, feedback, reports)
    }

    fun remove(item: Item) = copy(items = items.filterNot { it.key == item.key })

    fun hasNewFeedback(previous: String?): Boolean {
        val latest = feedback?.latestId ?: return false
        return feedback.unread > 0 && (previous == null || latest > previous)
    }
}
