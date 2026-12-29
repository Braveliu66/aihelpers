package cn.youpu.admin

import org.json.JSONObject
import java.util.UUID

internal val reportKinds = linkedMapOf(
    "event" to "校园活动", "team" to "组队", "experience" to "经验与求助",
    "friendship" to "交友", "share" to "好物分享", "market" to "闲置集市",
    "errand" to "任务委托"
)

internal data class ReportSummary(val total: Int, val version: String) {
    constructor(row: JSONObject) : this(row.getInt("total"), row.getString("version"))
}

internal fun reportsPath(kind: String, page: Int): String {
    require((kind.isEmpty() || kind in reportKinds) && page >= 1)
    return "reports?page=$page" + if (kind.isEmpty()) "" else "&kind=$kind"
}

internal class Report private constructor(row: JSONObject, detailed: Boolean) {
    constructor(row: JSONObject) : this(row, false)

    val item = Item(row)
    val title = row.getString("title")
    val reason = row.getString("reason")
    val isAppeal = row.getString("state") == "appeal"
    val friendship = item.kind == "friendship"
    val post = row.optJSONObject("post")?.let(::PublishedPost)
    private val inspected = friendship && detailed
    val evidence = if (inspected) row.opt("evidence") as? String else null
    val appeal = if (inspected) row.opt("appeal") as? String else null
    val reply = if (inspected) row.opt("reply") as? String else null

    fun detailPath(): String {
        require(friendship)
        return "reports?kind=friendship&id=${UUID.fromString(item.id)}"
    }

    fun detail(response: JSONObject): Report {
        require(friendship)
        val row = response.getJSONArray("items").rows().singleOrNull() ?: throw ResponseError(409)
        val current = Report(row, true)
        if (current.item.key != item.key || current.isAppeal != isAppeal) throw ResponseError(409)
        return current
    }

    fun resolution(reason: String, reply: String): JSONObject {
        require(item.kind in reportKinds && validRemovalReason(reason))
        val body = item.request().put("reason", reason.trim())
        if (friendship) {
            require(inspected && validRemovalReason(reply))
            body.put("reply", reply.trim())
        }
        return body
    }
}
