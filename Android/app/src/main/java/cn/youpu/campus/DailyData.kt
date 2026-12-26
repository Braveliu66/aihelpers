package cn.youpu.campus

import java.net.URI
import java.time.Instant
import java.time.LocalTime
import org.json.JSONObject

internal val dailyStart = LocalTime.of(8, 30)

internal data class DailyStatus(
    val subscribed: Boolean, val readDate: String, val date: String, val ready: Boolean
) {
    constructor(v: JSONObject) : this(v.getBoolean("subscribed"), v.optional("readDate").orEmpty(),
        v.optional("date").orEmpty(), v.getBoolean("ready"))

    fun showCard(pending: String) = subscribed && date > maxOf(readDate, pending)

    fun remind(now: Instant, pending: String, notified: String): Boolean {
        val time = now.atZone(beijing)
        return ready && time.toLocalTime() >= dailyStart && date == time.toLocalDate().toString() &&
            showCard(pending) && notified != date
    }
}

internal data class DailyItem(
    val id: String, val title: String, val section: String, val summary: String = "",
    val source: String = "", val url: String = "", val original: String = "", val withdrawn: Boolean = false
) {
    constructor(v: JSONObject) : this(
        v.getString("id"), v.optional("title").orEmpty(), v.optional("section").orEmpty(),
        v.optional("summary").orEmpty(), v.optional("source").orEmpty(), v.optional("url").orEmpty(),
        v.optional("original").orEmpty(), v.optBoolean("withdrawn")
    )
}

private val sections = listOf("头条", "模型发布/更新", "行业动态", "论文研究", "技巧与观点", "快讯")

internal fun dailyTabs(saved: String?) = saved?.split(',')?.takeIf {
    it.size == sections.size && it.containsAll(sections)
} ?: sections

internal fun dailySections(title: String, summary: String, url: String, items: List<DailyItem>): Map<String, List<DailyItem>> {
    // 同一篇导读与分栏文章共享收藏标识。没有对应条目的整期导语只能跳转到日报。
    val lead = items.find { it.title == title }
    val headlines = buildList {
        if (lead != null) add(lead.copy(summary = summary.ifBlank { lead.summary }))
        else if (summary.isNotBlank() || title != "AI 日报") add(DailyItem("", title, "头条", summary, "AIHOT", url))
        addAll(items.filter { it.section == "头条" || it.section !in sections })
    }
    return sections.associateWith { name ->
        (if (name == "头条") headlines else items.filter { it.section == name }).distinctBy { it.id }
    }
}

internal class DailyReport(v: JSONObject) {
    val date = v.getString("date")
    val title = v.getString("title")
    val summary = v.getString("summary")
    val url = v.getString("url")
    val pages = dailySections(title, summary, url, v.items().map(::DailyItem))
    fun sameContent(other: DailyReport) = date == other.date && title == other.title &&
        summary == other.summary && url == other.url && pages == other.pages
}

internal fun validDailyLink(value: String) = runCatching {
    val url = URI(value)
    url.scheme == "https" && url.host != null && url.userInfo == null && url.port in setOf(-1, 443)
}.getOrDefault(false)
