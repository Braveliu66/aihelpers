package cn.youpu.campus

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.Instant

internal suspend fun assistantFeed(model: CampusModel, owner: String, source: CampusSource,
    keyword: String, text: String, forModel: Boolean): CampusAnswer =
    assistantFeedAnswer(source,keyword,text,forModel,{
        model.reader == owner && !model.campusDenied && model.account?.canUse(owner,Instant.now().epochSecond) == true
    },model::feedPreview,model::feed)

internal suspend fun assistantFeedAnswer(source: CampusSource, keyword: String, text: String, forModel: Boolean,
    current: () -> Boolean, preview: suspend (String) -> JSONObject?, fetch: suspend (String) -> JSONObject): CampusAnswer {
    val filter = when (source) {
        CampusSource.LECTURES -> FeedFilter("today","lecture",keyword)
        CampusSource.NOTICES -> FeedFilter("today","notice",keyword)
        CampusSource.JOBS -> FeedFilter("employment",q = keyword)
        else -> return CampusAnswer("此项查询暂不可用。")
    }
    val path = "articles?" + filter.query()
    val changed = CampusAnswer("账号或校园访问权限已变化，请重新核对。",attachable = false)
    if (!current()) return changed
    // 仅同一会话已核验的完整筛选页可只读显示。外发和主动刷新沿用平台权限与 ETag 校验。
    if (!forModel && !requestsAcademicRefresh(text)) {
        val page = preview(path)
        if (!current()) return changed
        if (page != null) {
            val saved = try {
                articleAnswer(source,filter,page)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
            if (saved != null) return saved.copy(
                heading = "本机记录，未核实最新变化 · ${saved.heading}",attachable = false)
        }
    }
    val page = fetch(path)
    if (!current()) return changed
    // 手动查到的正文仅供查看，稍后提问仍需重新核对权限与内容版本。
    return articleAnswer(source,filter,page).copy(attachable = forModel)
}

private fun articleAnswer(source: CampusSource, filter: FeedFilter, page: JSONObject): CampusAnswer {
    val now = Instant.now()
    val items = page.items().map(::Article).filter {
        !filter.activeOnly || it.until == null || Instant.parse(it.until) > now
    }.take(5)
    if (items.isEmpty()) return CampusAnswer("本次未查到可展示的${source.label}，请在对应栏目核对更新情况。")
    return CampusAnswer("${source.label} · 按发布日节选",items.map {
        CampusItem(it.title,"${it.date} 发布  ${it.preview()}",it.link.takeIf(::validArticleLink).orEmpty(),it.id)
    })
}
