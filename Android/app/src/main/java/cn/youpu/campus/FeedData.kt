package cn.youpu.campus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal val channels = linkedMapOf(
    "notice" to "通知公告", "lecture" to "学术讲座", "abroad" to "留学咨询", "disclosure" to "信息公开",
    "job" to "就业信息", "internship" to "实习信息", "startup" to "创新创业", "fair" to "专场招聘"
)

// 空标识与 FeedFilter 一致，代表「全部」，也可以移动。
private val defaultJobTabs = listOf("", "job", "fair", "internship", "startup")

internal fun jobTabs(saved: String?): List<String> = saved?.split(',')?.takeIf {
    it.size == defaultJobTabs.size && it.containsAll(defaultJobTabs)
} ?: defaultJobTabs

internal fun moveJobTab(tabs: List<String>, from: Int, to: Int) =
    tabs.toMutableList().apply { add(to, removeAt(from)) }.toList()

internal val factNames = linkedMapOf(
    "eventDate" to "举办日期", "eventTime" to "时间", "location" to "地点", "meeting" to "线上参会",
    "deadline" to "截止时间", "registrationTime" to "报名时间", "startDate" to "开始日期",
    "speaker" to "主讲人", "affiliation" to "所属单位", "organizer" to "主办单位",
    "audience" to "面向对象", "project" to "项目", "university" to "院校", "positions" to "招聘岗位",
    "jobCategories" to "岗位类别", "degrees" to "学历", "majors" to "专业", "requirements" to "要求",
    "industry" to "行业"
)

internal fun validArticleLink(url: String) = runCatching {
    val u = URI(url)
    u.scheme == "https" && u.host in setOf("today.hitwh.edu.cn", "job.hitwh.edu.cn") &&
        u.userInfo == null && u.port in setOf(-1, 443)
}.getOrDefault(false)

internal val beijing = ZoneId.of("Asia/Shanghai")

// 旧版 Android 的 Instant.parse 只接受 Z，服务端和旧缓存中还会出现 +00:00 等偏移。
internal fun parseApiInstant(value: String): Instant = OffsetDateTime.parse(value).toInstant()

internal fun deadlineLabel(end: Instant?, fair: Boolean, now: Instant): String? {
    if (end == null) return null
    if (now >= end) return if (fair) "已结束" else "已截止"
    val last = end.minusMillis(1).atZone(beijing).toLocalDate()
    val days = ChronoUnit.DAYS.between(now.atZone(beijing).toLocalDate(), last)
    val suffix = if (fair) "举办" else "截止"
    return when (days) {
        0L -> "今天$suffix"
        1L -> "明天$suffix"
        in 2..7 -> "$days 天后$suffix"
        else -> null
    }
}

internal data class FeedFilter(
    val site: String, val channel: String = "", val q: String = "",
    val activeOnly: Boolean = site == "employment", val publisher: String = "",
    val from: String = "", val to: String = "", val degree: String = "", val major: String = ""
) {
    fun resetConditions() = copy(publisher = "", from = "", to = "", degree = "", major = "")

    fun query(cursor: String? = null) = mapOf("site" to site, "channel" to channel,
        "q" to q.trim(), "activeOnly" to activeOnly.toString(), "publisher" to publisher.trim(),
        "degree" to if (site == "employment") degree else "",
        "major" to if (site == "employment") major.trim() else "",
        "from" to from, "to" to to, "cursor" to cursor.orEmpty())
        .filterValues { it.isNotBlank() }.entries.joinToString("&") { (key, value) ->
            "$key=" + URLEncoder.encode(value, "UTF-8")
        }
}

internal class Article(v: JSONObject) {
    val id = v.getString("id")
    val revision = v.getInt("revision")
    val channel = v.getString("channel")
    val title = v.getString("title")
    val link = v.getString("link")
    val publisher = v.optional("publisher")
    val summary = v.optional("summary")
    val body = v.optional("body")
    val until = v.optional("activeUntil")?.let(::parseApiInstant)
    val date = parseApiInstant(v.getString("publishedAt")).atZone(beijing).toLocalDate()
    val facts = buildMap {
        val f = v.getJSONObject("facts")
        for (k in factNames.keys + "meetingUrl") {
            val array = f.optJSONArray(k)
            val value = if (array != null) (0 until array.length()).joinToString(" · ") { array.getString(it) }
                else f.optional(k)
            if (!value.isNullOrBlank()) put(k, value)
        }
    }
    fun sameContent(other: Article) = id == other.id && revision == other.revision &&
        channel == other.channel && title == other.title && link == other.link && publisher == other.publisher &&
        summary == other.summary && body == other.body && until == other.until && date == other.date && facts == other.facts

    fun preview() = when (channel) {
        "job", "internship" -> listOfNotNull(facts["positions"] ?: facts["jobCategories"], facts["degrees"], facts["location"], facts["deadline"]?.let { "截止 $it" })
        "fair", "lecture" -> listOfNotNull(facts["speaker"], facts["eventDate"], facts["eventTime"], facts["location"] ?: facts["meeting"])
        else -> listOfNotNull(facts["deadline"]?.let { "截止 $it" }, facts["eventTime"], facts["location"], facts["audience"], facts["registrationTime"])
    }.joinToString("  ·  ")
}

internal fun reuseArticles(previous: List<Article>, latest: List<Article>): List<Article> {
    if (previous.isEmpty()) return latest
    val prior = previous.associateBy { it.id }
    return latest.map { item -> prior[item.id]?.takeIf { it.sameContent(item) } ?: item }
}

internal fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key)
internal fun JSONObject.items() = getJSONArray("items").let { a -> List(a.length()) { a.getJSONObject(it) } }

internal fun readOwner(kind: String, name: String): String =
    MessageDigest.getInstance("SHA-256").digest("hitwh:$kind:$name".toByteArray()).joinToString("") { "%02x".format(it) }
internal fun isRead(stored: Int?, revision: Int) = stored != null && stored >= revision

// 手机只存账号分区、学期和已读版本，不保存文章或会话。
internal class ReadStore(context: Context) : SQLiteOpenHelper(context, "feed-read.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE seen(owner TEXT, term TEXT, id TEXT, revision INTEGER, PRIMARY KEY(owner,term,id))")
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    suspend fun update(owner: String, term: String, entries: Map<String, Int> = emptyMap()) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // 文章 UUID 跨学期唯一。迁移已有标记，滚动窗口每天前移时保留阅读进度。
            db.execSQL("UPDATE OR REPLACE seen SET term=? WHERE owner=? AND term<>?", arrayOf(term, owner, term))
            for ((id, revision) in entries) {
                db.execSQL("INSERT OR REPLACE INTO seen VALUES(?,?,?,?)", arrayOf<Any>(owner, term, id, revision))
            }
            val result = buildMap {
                db.rawQuery("SELECT id,revision FROM seen WHERE owner=? AND term=?", arrayOf(owner, term)).use {
                    while (it.moveToNext()) put(it.getString(0), it.getInt(1))
                }
            }
            db.setTransactionSuccessful()
            result
        } finally { db.endTransaction() }
    }
}
