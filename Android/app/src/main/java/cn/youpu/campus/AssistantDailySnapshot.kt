package cn.youpu.campus

import android.app.Application
import java.time.Instant
import org.json.JSONObject

internal suspend fun assistantDaily(model: CampusModel, owner: String, keyword: String, text: String): CampusAnswer {
    val app = model.getApplication<Application>()
    val answer = dailySnapshot(keyword,text,Instant.now(),{
        DeviceSession(app).preview(owner,"ai-daily/latest")
    }) { DailyDevice(app,owner).request("latest") }
    if (owner != model.reader) return CampusAnswer("当前账号已变更，请重新查询。",attachable = false)
    if (owner != previewOwner && model.account?.canUse(owner,Instant.now().epochSecond) != true) throw ApiError(401)
    return answer
}

private fun JSONObject.readyReport() = takeIf { it.optString("state") == "ready" }
    ?.optJSONObject("report")?.let(::DailyReport)

internal suspend fun dailySnapshot(keyword: String, text: String, now: Instant,
    preview: suspend () -> JSONObject?, fetch: suspend () -> JSONObject): CampusAnswer {
    // 会话页的 24 小时有效期可能跨日，日报还需核对北京时间的出刊日。
    val time = now.atZone(beijing)
    val local = if (time.toLocalTime() < dailyStart || requestsAcademicRefresh(text)) null else {
        preview()?.let { runCatching { it.readyReport() }.getOrNull() }
            ?.takeIf { it.date == time.toLocalDate().toString() }
    }
    val report = local ?: fetch().readyReport() ?: return CampusAnswer("目前没有可读的 AI 日报。")
    val items = report.pages.values.flatten().filterNot { it.withdrawn }.distinctBy { it.id }
        .filter { it.title.contains(keyword,true) || it.source.contains(keyword,true) }
    val origin = if (local == null) "最新一期" else "本机记录，未核实最新变化"
    val heading = "AIHOT · ${report.date} · $origin"
    if (items.isEmpty()) return CampusAnswer("$heading · AI 日报没有符合条件的内容。")
    return CampusAnswer("$heading · 节选",items.take(6).map {
        CampusItem(it.title,it.source.ifBlank { "AIHOT" },
            listOf(it.original,it.url,report.url).firstOrNull(::validDailyLink).orEmpty(),it.id)
    })
}
