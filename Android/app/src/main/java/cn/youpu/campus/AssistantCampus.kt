package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

internal data class CampusItem(val title: String, val details: String = "", val link: String = "",
    val watchId: String = "")
internal data class CampusAnswer(val heading: String, val rows: List<CampusItem> = emptyList(),
    val undo: LocalTask? = null, val attachable: Boolean = true, val chart: GradeChart? = null)

internal val availableSources = ToolRegistry.sources

internal suspend fun campusLookup(model: CampusModel, journal: JournalSession, source: CampusSource,
    today: LocalDate, text: String = "", query: CampusQuery? = null): CampusAnswer = try {
    val result = readCampus(model,journal,source,today,text,query)
    if (query == null || result.rows.isEmpty()) result else projectAnswer(result,query)
} catch (e: CancellationException) {
    throw e
} catch (e: ApiError) {
    CampusAnswer(when (e.status) {
        401 -> "登录已失效，请重新登录。"
        403 -> "当前账号无权查看${source.label}，请核对教务身份。"
        else -> "${source.label}服务暂不可用，请稍后重试。"
    },attachable = false)
} catch (_: java.io.IOException) {
    CampusAnswer("连接失败，未能核实最新的${source.label}。请检查网络后再试。",attachable = false)
}

internal fun projectAnswer(answer: CampusAnswer, query: CampusQuery): CampusAnswer {
    if (query.operation == "count" && query.source !in setOf(CampusSource.GPA,CampusSource.GRADES))
        return CampusAnswer("${answer.heading} · 此范围返回 ${answer.rows.size} 条")
    val rows = if (query.order == "reverse") answer.rows.asReversed() else answer.rows
    if (query.limit !in 1 until rows.size || !answer.attachable || query.operation in listOf("trend","compare"))
        return answer.copy(rows=rows)
    return answer.copy(heading=answer.heading + " · 节选 ${query.limit} 条",rows=rows.take(query.limit),chart=null)
}

private suspend fun readCampus(model: CampusModel, journal: JournalSession, source: CampusSource,
    today: LocalDate, text: String, query: CampusQuery?): CampusAnswer {
    val owner = journal.owner
    val changed = CampusAnswer("当前账号已变更，请重新查询。",attachable = false)
    if (owner != GUEST && owner != model.reader) return changed
    if (source == CampusSource.HELP) return CampusAnswer("想新增一条待办，可以说「明天待办：还书」。修改、删除或批量操作请到待办清单处理。")
    if (source == CampusSource.OTHER_DAY) return CampusAnswer("请指定要查的日期和课表或待办。")
    val keyword = query?.keyword.orEmpty()
    if (source == CampusSource.TASKS) {
        val dates = agendaDates(text,query,today)
        if (dates.isEmpty()) return CampusAnswer("请指定有效日期或一周内的范围。")
        val tasks = journal.read {
            if (dates == listOf(today)) today(today).filter { it.finished == null }
            else pendingOn(dates)
        }.filter { it.title.contains(keyword,true) }
        if (owner != GUEST && owner != model.reader) return changed
        val range = if (dates == listOf(today)) "今天及此前" else dates.joinToString("、")
        return CampusAnswer("$range · 匹配的未完成待办 ${tasks.size} 条",
            tasks.map { CampusItem(it.title,it.date.toString(),watchId = it.id) })
    }
    if (owner == GUEST || owner != model.reader) return CampusAnswer("请先登录，再使用${source.label}。")
    if (source == CampusSource.SCHEDULE) {
        if (!model.academic || model.busy || model.error != null)
            return CampusAnswer("课表尚未核实。请用教务账号登录并在课程表核对当前周。")
        return scheduleAnswer(model.weeks,model.currentWeek,today,agendaDates(text,query,today),query,text)
    }
    ToolRegistry.section(source)?.let { section ->
        if (!model.academic) return CampusAnswer("请先用教务账号登录，再查询${source.label}。")
        val prefs = model.getApplication<Application>().getSharedPreferences("school-display",0)
        fun hidden() = (source == CampusSource.GPA || source == CampusSource.GRADES) && prefs.getBoolean(owner,false)
        if (hidden()) return hiddenMarks()
        // fetch 会复用当日有效缓存，过期或已收到变更时只向问小懂读取，不触发校方采集。
        val store = model.academics
        val revision = store.changes.revision
        val data = store.fetch(owner,section)
        if (model.reader != owner || !model.academic) return changed
        val calendar = model.weeks
        val current = model.currentWeek
        val result = withContext(Dispatchers.Default) {
            academicAnswer(source,data,text,LocalDateTime.now(beijing),hidden(),calendar,current,query)
        }
        if (model.reader != owner || !model.academic) return changed
        if (store.changes.revision != revision)
            return CampusAnswer("教务数据刚刚发生变化，请重新查询。",attachable = false)
        return if (hidden()) hiddenMarks() else result
    }
    if (source == CampusSource.DAILY) {
        val value = DailyDevice(model.getApplication(),owner).request("latest")
        if (owner != model.reader) return changed
        val report = value.optJSONObject("report")?.let(::DailyReport) ?: return CampusAnswer("目前没有可读的 AI 日报。")
        val items = report.pages.values.flatten().filterNot { it.withdrawn }.distinctBy { it.id }
            .filter { it.title.contains(keyword,true) || it.source.contains(keyword,true) }
        if (items.isEmpty()) return CampusAnswer("最新一期 AI 日报没有符合条件的内容。")
        return CampusAnswer("AIHOT · ${report.date} · 最新一期节选",items.take(6).map {
            CampusItem(it.title,it.source.ifBlank { "AIHOT" },listOf(it.original,it.url,report.url).firstOrNull(::validDailyLink).orEmpty(),it.id)
        })
    }
    val filter = when (source) {
        CampusSource.LECTURES -> FeedFilter("today","lecture")
        CampusSource.NOTICES -> FeedFilter("today","notice")
        CampusSource.JOBS -> FeedFilter("employment")
        else -> return CampusAnswer("此项查询暂不可用。")
    }
    val page = model.feed("articles?" + filter.copy(q = keyword).query())
    if (owner != model.reader) return changed
    val items = page.items().map(::Article).filter {
        !filter.activeOnly || it.until == null || Instant.parse(it.until) > Instant.now()
    }.take(5)
    if (items.isEmpty()) return CampusAnswer("本次未查到可展示的${source.label}，请在对应栏目核对更新情况。")
    return CampusAnswer("${source.label} · 按发布日节选", items.map {
        CampusItem(it.title,"${it.date} 发布  ${it.preview()}",it.link.takeIf(::validArticleLink).orEmpty(),it.id)
    })
}
