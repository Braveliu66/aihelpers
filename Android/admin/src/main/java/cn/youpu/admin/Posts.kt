package cn.youpu.admin

import org.json.JSONObject
import java.net.URLEncoder

internal val postKinds = categories.filterKeys { it in setOf("event", "story", "help", "team", "errand") } +
    mapOf("share" to "好物分享", "market" to "闲置集市")

internal fun validPostQuery(query: String) = query.codePointCount(0, query.length) <= 80 && query.none { it.isISOControl() }

internal fun postsPath(kind: String, page: Int, query: String = "", days: Int? = null): String {
    require((kind == "all" || kind in postKinds) && page >= 1 && validPostQuery(query))
    require(days == null || days == 7 || days == 30)
    return buildString {
        append("posts?kind=$kind&page=$page")
        if (query.isNotBlank()) append("&q=").append(URLEncoder.encode(query.trim(), "UTF-8"))
        if (days != null) append("&days=$days")
    }
}

internal fun validRemovalReason(reason: String) = reason.trim().let {
    '\u0000' !in it && it.codePointCount(0, it.length) in 1..150
}

internal class PublishedPost(row: JSONObject) {
    val item = Item(row)
    val title = row.getString("title")
    val summary = row.getString("summary")

    suspend fun remove(reason: String, send: suspend (String, JSONObject) -> JSONObject) {
        require(item.kind in postKinds && validRemovalReason(reason))
        val body = item.request().put("reason", reason.trim())
        check(send("posts/remove", body).getBoolean("ok"))
    }
}
