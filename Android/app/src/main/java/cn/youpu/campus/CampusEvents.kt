package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.time.LocalDateTime
import java.util.UUID

internal val eventKinds = listOf("学术讲座","文化艺术","创新创业","竞赛","志愿服务","体育运动","社团活动","实践交流","其他")
internal val eventTypes = linkedMapOf("culture" to "文化素质","innovation" to "创新","volunteer" to "志愿服务","other" to "其他")
internal enum class EventFit(val label: String) { YES("符合范围"), UNKNOWN("待核对"), NO("不在范围内") }

internal data class EventIdentity(val college: String = "", val grade: String = "",
    val orgs: Map<String,String> = emptyMap(), val colleges: List<String> = emptyList(), val grades: List<String> = emptyList())

internal data class EventScope(val colleges: List<String> = emptyList(), val grades: List<String> = emptyList()) {
    fun fit(me: EventIdentity): EventFit {
        val limits = listOf(colleges to me.college,grades to me.grade).filter { it.first.isNotEmpty() }
        if (limits.any { (allowed,value) -> value.isNotBlank() && value !in allowed }) return EventFit.NO
        return if (limits.any { it.second.isBlank() }) EventFit.UNKNOWN else EventFit.YES
    }
    val label get() = listOf(colleges,grades).filter { it.isNotEmpty() }.joinToString(" · ") { it.joinToString(" / ") }.ifEmpty { "不限学院和年级" }
    fun json() = JSONObject().put("colleges",JSONArray(colleges)).put("grades",JSONArray(grades))
}

internal data class EventBenefit(val type: String, val amount: String = "", val unit: String = "",
    val label: String = "", val condition: String = "", val scope: EventScope? = null) {
    val name get() = (eventTypes[type] ?: type) + " · " + if (amount.isBlank()) "数量未说明" else amount + unit
    fun json(eligible: EventScope) = JSONObject().put("type",type).put("amount",amount).put("unit",unit)
        .put("label",label).put("condition",condition).put("scope",(scope ?: eligible).json())
}

internal data class EventSession(val id: String, val start: LocalDateTime, val end: LocalDateTime? = null,
    val place: String = "", val limit: Int = 0, val opens: LocalDateTime? = null, val deadline: LocalDateTime? = null,
    val signup: String = "", val instructions: String = "", val full: Boolean = false) {
    fun json() = JSONObject().put("id",id).put("start",start.toString()).put("end",end?.toString().orEmpty())
        .put("place",place).put("limit",limit).put("opens",opens?.toString().orEmpty())
        .put("deadline",deadline?.toString().orEmpty()).put("signup",signup).put("instructions",instructions).put("full",full)
}

internal fun eventLink(url: String) = runCatching {
    val uri = URI(url)
    uri.scheme in setOf("https","http") && !uri.host.isNullOrBlank() && uri.userInfo == null
}.getOrDefault(false)

internal data class CampusEvent(
    val id: String = "", val version: Int = 0, val state: String = "published", val source: String = "student",
    val owned: Boolean = false, val verified: Boolean = false, val creditVerified: Boolean = false,
    val nickname: String = "", val avatar: String = "", val orgId: String = "",
    val title: String = "", val summary: String = "", val kind: String = eventKinds.first(),
    val host: String = "", val link: String = "", val poster: String = "", val qr: String = "",
    val visible: EventScope = EventScope(), val eligible: EventScope = EventScope(),
    val sessions: List<EventSession> = emptyList(), val benefits: List<EventBenefit> = emptyList(), val note: String = "",
    val orgIntro: String = ""
) {
    // 服务端活动 ID 为 UUID。本机样例不能报名、上报或同步。
    val localExample get() = source=="preview" && id.startsWith("local-example-")
    val stateText get() = if (localExample) "本机预览" else when (state) {
        "published" -> "已发布"
        "pending" -> "待审核"
        "rejected" -> "已退回"
        else -> "已取消"
    }
    val evidence get() = when {
        localExample -> "模拟数据 · 不计入认定"
        creditVerified -> "认定依据已核对"
        verified -> "组织声明 · 未核对"
        source == "school" -> "官网信息 · 未核对认定"
        else -> "同学线索 · 未核对"
    }
    fun fit(me: EventIdentity) = if (source == "school" && eligible == EventScope()) EventFit.UNKNOWN else eligible.fit(me)
    fun problem(): String? {
        if (title.isBlank() || title.length > 100) return "请填写不超过 100 字的标题"
        if (orgId.isBlank() && (nickname.isBlank() || nickname.length > 30)) return "请填写不超过 30 字的昵称"
        if (summary.length > 3000 || host.length > 100) return "概述最多 3000 字，主办方最多 100 字"
        if (link.isNotBlank() && !eventLink(link)) return "请检查活动来源链接"
        if (sessions.size !in 1..20 || sessions.distinctBy { it.id }.size != sessions.size) return "请保留 1 到 20 个不同场次"
        if (benefits.size > 10) return "认定信息最多 10 条"
        sessions.forEachIndexed { i,s ->
            val issue = when {
                s.end != null && s.end <= s.start -> "结束时间须晚于开始时间"
                s.limit < 0 -> "请检查限额"
                s.deadline != null && s.deadline > (s.end ?: s.start) -> "请检查报名截止时间"
                s.opens != null && s.opens > (s.deadline ?: s.end ?: s.start) -> "请检查开放报名时间"
                s.signup.isNotBlank() && !eventLink(s.signup) -> "请检查报名链接"
                else -> null
            }
            if (issue != null) return "第 ${i+1} 场 · $issue"
        }
        return null
    }
    fun submit(images: Map<String,String>) = JSONObject().apply {
        put("op","submit")
        if (id.isNotBlank()) { put("id",id); put("version",version) }
        put("orgId",orgId); put("nickname",nickname.trim()); put("title",title.trim())
        put("summary",summary.trim()); put("kind",kind); put("host",host.trim()); put("link",link.trim())
        put("visible",visible.json()); put("eligible",eligible.json())
        put("sessions",JSONArray(sessions.map { it.json() }))
        put("benefits",JSONArray(benefits.map { it.json(eligible) }))
        for (key in listOf("avatar","poster","qr")) images[key]?.let { put(key,it) }
    }
}

private fun JSONObject.scope(name: String): EventScope? =
    optJSONObject(name)?.let { EventScope(it.strings("colleges"),it.strings("grades")) }

private fun JSONObject.at(name: String) = optString(name).takeIf { it.isNotBlank() }?.let(LocalDateTime::parse)

internal fun readCampusEvent(row: JSONObject) = with(row) {
    CampusEvent(getString("id"),getInt("version"),optString("state"),optString("source"),
        optBoolean("owned"),optBoolean("verified"),optBoolean("creditVerified"),optString("nickname"),
        optString("avatar"),optString("orgId"),getString("title"),optString("summary"),optString("kind"),
        optString("host"),optString("link"),optString("poster"),optString("qr"),
        scope("visible") ?: EventScope(),scope("eligible") ?: EventScope(),
        rows("sessions").map {
            EventSession(it.getString("id"),requireNotNull(it.at("start")),it.at("end"),it.optString("place"),
                it.optInt("limit"),it.at("opens"),it.at("deadline"),it.optString("signup"),it.optString("instructions"),it.optBoolean("full"))
        },rows("benefits").map {
            EventBenefit(it.getString("type"),it.optString("amount"),it.optString("unit"),it.optString("label"),
                it.optString("condition"),it.scope("scope"))
        },optString("note"),optString("orgIntro"))
}

internal fun newEventSession(start: LocalDateTime) = EventSession(UUID.randomUUID().toString(),start.withSecond(0).withNano(0))
