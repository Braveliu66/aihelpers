package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeFormatter

internal val shareTabs = mapOf("goods" to "好物", "food" to "美食")
internal val shareCategories = mapOf(
    "goods" to listOf("宿舍神器", "数码电子", "学习用品", "服饰穿搭", "生活日用", "运动户外", "其他"),
    "food" to listOf("校内食堂", "校园周边", "外卖推荐", "奶茶甜品", "零食饮料", "聚餐探店", "其他")
)
internal val shareSorts = mapOf("latest" to "最新分享", "likes" to "最多点赞", "favorites" to "最多收藏",
    "asc" to "价格从低到高", "desc" to "价格从高到低")
internal val shareTimes = mapOf(0 to "全部", 1 to "最近一个月", 3 to "最近三个月", 12 to "最近一年")
internal val shareMine = mapOf("posts" to "我的分享", "favorites" to "我的收藏", "likes" to "我的点赞")
internal val priceTypes = mapOf("item" to "单品价", "person" to "人均价")

internal fun shareCents(s: String): Int? = s.trim().takeIf { it.matches(Regex("""[0-9]{1,7}(\.[0-9]{1,2})?""")) }
    ?.toBigDecimal()?.movePointRight(2)?.intValueExact()

internal fun sharePrice(cents: Int) = cents.toBigDecimal().movePointLeft(2).stripTrailingZeros().toPlainString()

internal fun validShareRange(low: String, high: String): Boolean {
    val min = if (low.isBlank()) 0 else shareCents(low) ?: return false
    val max = if (high.isBlank()) Int.MAX_VALUE else shareCents(high) ?: return false
    return min <= max
}

internal fun shareLink(text: String): String {
    val match = Regex("""https?://[^\s，。！；、【】《》“”<>"]+""", RegexOption.IGNORE_CASE).find(text)
        ?.value?.trimEnd('.', ',', '!', ')', '）', ';') ?: return ""
    return match.takeIf {
        runCatching { val uri = URI(it); uri.host != null && uri.userInfo == null }.getOrDefault(false)
    }.orEmpty()
}

internal data class ShareFilter(
    val tab: String = "", val category: String = "", val q: String = "",
    val low: Int? = null, val high: Int? = null, val priceType: String = "",
    val tried: Boolean = false, val sort: String = "latest", val months: Int = 0, val mine: String = ""
) {
    fun path(offset: Int): String {
        val params = mapOf("tab" to tab, "category" to category, "q" to q, "minCents" to low, "maxCents" to high,
            "priceType" to priceType, "months" to months.takeIf { it > 0 }, "tried" to tried.takeIf { it },
            "sort" to sort, "mine" to mine, "offset" to offset)
        return params.filterValues { it != null && it != "" }.entries.joinToString("&", "shares?") { (k,v) ->
            "$k=" + URLEncoder.encode(v.toString(), "UTF-8")
        }
    }
}

internal data class ShareDraft(
    val tab: String = "goods", val category: String = shareCategories.getValue(tab).first(),
    val title: String = "", val price: String = "", val priceType: String = "item",
    val link: String = "", val place: String = "", val body: String = "", val tried: Boolean = false,
    val photos: List<String> = emptyList(), val orgId: String = ""
) {
    fun problem(): String? = when {
        photos.size !in 1..9 -> "请添加 1～9 张图片"
        title.isBlank() || title.length > 80 -> "请填写名称，最多 80 字"
        shareCents(price) == null -> "请输入有效价格，最多 7 位整数、2 位小数"
        link.isNotBlank() && (shareLink(link).isBlank() || shareLink(link).length > 2048) -> "未找到有效的网页链接"
        place.length > 160 -> "位置最多 160 字"
        tried && body.isBlank() -> "亲测分享请填写实际体验"
        body.length > 2000 -> "推荐理由最多 2000 字"
        else -> null
    }

    fun json() = JSONObject().put("tab",tab).put("category",category).put("title",title.trim())
        .put("cents",shareCents(price)).put("priceType",priceType).put("link",shareLink(link))
        .apply { if (orgId.isNotBlank()) put("orgId",orgId) }
        .put("place",place.trim()).put("body",body.trim()).put("tried",tried).put("photos",JSONArray(photos))
}

private val shareDate = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(beijing)
private fun JSONObject.created() = shareDate.format(Instant.ofEpochSecond(getLong("createdAt")))

internal data class ShareComment(val id: String, val author: String, val text: String, val date: String, val replyTo: String?, val byline: PublicAuthor) {
    constructor(j: JSONObject) : this(j.getString("id"),j.getString("author"),j.getString("body"),j.created(),
        if (j.isNull("replyTo")) null else j.getString("replyTo"),
        publicAuthor(j.optJSONObject("byline"),j.getString("author")))
}

internal class SharePost(j: JSONObject) {
    val id = j.getString("id")
    val byline = publicAuthor(j.optJSONObject("byline"),j.getString("author"))
    val draft = ShareDraft(j.getString("tab"), j.getString("category"), j.getString("title"),
        sharePrice(j.getInt("cents")), j.getString("priceType"), j.getString("link"), j.getString("place"),
        j.getString("body"), j.getBoolean("tried"), j.getJSONArray("photos").let { List(it.length(), it::getString) },byline.orgId)
    val author = j.getString("author")
    val date = j.created()
    val price = "¥" + draft.price + if (draft.priceType == "person") " / 人" else ""
    val owned = j.getBoolean("owned")
    val liked = j.getBoolean("liked")
    val favorited = j.getBoolean("favorited")
    val likes = j.getInt("likes")
    val favorites = j.getInt("favorites")
    fun same(other: SharePost) = id == other.id && draft == other.draft && byline == other.byline &&
        date == other.date && owned == other.owned && liked == other.liked && favorited == other.favorited &&
        likes == other.likes && favorites == other.favorites && comments == other.comments

    val comments = j.optJSONArray("comments")?.let { array ->
        List(array.length()) { ShareComment(array.getJSONObject(it)) }
    }.orEmpty()
}
