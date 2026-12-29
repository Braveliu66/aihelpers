package cn.youpu.campus

import org.json.JSONObject
import java.net.URLEncoder

internal const val EVENT_PATH = "campus/events"
internal data class EventPage(val items: List<CampusEvent>,val me: EventIdentity,val version: String,val more: Boolean)

// 生命周期限于当前登录账号。每页先向服务端核对范围、身份及版本，离线或拒绝不回退到旧数据。
internal class EventPages(private val fetch: suspend (String) -> JSONObject) {
    private val pages = object : LinkedHashMap<String,EventPage>(12,.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,EventPage>) = size > 12
    }

    suspend fun load(query: String): EventPage = try {
        val old = pages[query]
        val version = old?.let { "&version=" + URLEncoder.encode(it.version,"UTF-8") }.orEmpty()
        val result = fetch("$EVENT_PATH?$query$version")
        val next = result.getString("version")
        if (result.optBoolean("unchanged")) requireNotNull(old).also { require(it.version == next) }
        else {
            val me = result.getJSONObject("me")
            val identity = EventIdentity(me.optString("college"),me.optString("grade"),
                me.rows("orgs").associate { it.getString("id") to it.getString("name") },
                me.strings("colleges"),me.strings("grades"))
            EventPage(result.getJSONArray("items").objects().map(::readCampusEvent),identity,next,result.getBoolean("more"))
                .also { pages[query] = it }
        }
    } catch (e: Exception) {
        pages.clear()
        throw e
    }

    suspend fun list(query: String,home: Boolean,registered: Set<String>, initial: EventPage? = null): EventPage {
        val first = initial ?: load(query)
        if (!first.more) return first
        // 首页只展示近期的一条建议。已报名活动不在首屏时仍取后续页，以免漏掉时间冲突。
        if (home && first.items.mapTo(hashSetOf()) { it.id }.containsAll(registered)) return first
        val items = first.items.toMutableList()
        var next = first
        while (next.more) {
            check(next.items.isNotEmpty())
            next = load("$query&offset=${items.size}")
            check(next.me == first.me)
            items += next.items
        }
        return first.copy(items=items.distinctBy { it.id },more=false)
    }
}
