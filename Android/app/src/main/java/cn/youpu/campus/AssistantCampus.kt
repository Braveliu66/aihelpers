package cn.youpu.campus

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

internal data class CampusItem(val title: String, val details: String = "", val link: String = "",
    val watchId: String = "")
internal data class CampusAnswer(val heading: String, val rows: List<CampusItem> = emptyList(),
    val undo: LocalTask? = null, val attachable: Boolean = true)

internal val availableSources = ToolRegistry.sources

internal suspend fun campusLookup(model: CampusModel, journal: JournalSession, source: CampusSource,
    today: LocalDate, text: String = ""): CampusAnswer {
    val owner = journal.owner
    val changed = CampusAnswer("当前账号已变更，请重新查询。",attachable = false)
    if (owner != GUEST && owner != model.reader) return changed
    if (source == CampusSource.HELP) return CampusAnswer("想新增一条待办，可以说「明天待办：还书」。修改、删除或批量操作请到待办清单处理。")
    if (source == CampusSource.OTHER_DAY) return CampusAnswer("这里目前只查今天的课表和待办。其他日期请打开课程表或待办清单。")
    if (source == CampusSource.TASKS) {
        val tasks = journal.read { today(today) }.filter { it.finished == null }
        if (owner != GUEST && owner != model.reader) return changed
        return CampusAnswer(if (tasks.isEmpty()) "今天和此前没有未完成的待办。" else "今天和此前未完成 · ${tasks.size} 条",
            tasks.map { CampusItem(it.title,it.date.toString(),watchId = it.id) })
    }
    if (owner == GUEST || owner != model.reader) return CampusAnswer("请先登录，再使用${source.label}。")
    if (source == CampusSource.SCHEDULE) {
        val week = model.weeks.firstOrNull { it.number == model.currentWeek }
        val lessons = week?.onDate(today)
        if (!model.academic || model.busy || model.error != null || lessons == null)
            return CampusAnswer("没有已核实的今日课表。请用教务账号登录并在课程表核对当前周。")
        val label = if (lessons.isEmpty()) "$today 课表上没有课。" else "$today · 第${week.number}周"
        return CampusAnswer("$label · 教务核实 ${week.checked}",
            lessons.map { CampusItem(it.name,"第${it.slot * 2 - 1}–${it.slot * 2}节  ${it.room}",
                watchId = "${week.term}:${week.number}:${it.name}") })
    }
    ToolRegistry.section(source)?.let { section ->
        if (!model.academic) return CampusAnswer("请先用教务账号登录，再查询${source.label}。")
        val prefs = model.getApplication<Application>().getSharedPreferences("school-display",0)
        fun hidden() = (source == CampusSource.GPA || source == CampusSource.GRADES) && prefs.getBoolean(owner,false)
        if (hidden()) return hiddenMarks()
        val data = model.academics.cached(owner,section) ?: model.academics.fetch(owner,section)
        if (model.reader != owner || !model.academic) return changed
        val calendar = model.weeks
        val current = model.currentWeek
        val result = withContext(Dispatchers.Default) {
            academicAnswer(source,data,text,LocalDateTime.now(beijing),hidden(),calendar,current)
        }
        if (model.reader != owner || !model.academic) return changed
        return if (hidden()) hiddenMarks() else result
    }
    if (source == CampusSource.DAILY) {
        val value = DailyDevice(model.getApplication(),owner).request("latest")
        if (owner != model.reader) return changed
        val report = value.optJSONObject("report")?.let(::DailyReport) ?: return CampusAnswer("目前没有可读的 AI 日报。")
        val items = report.pages.values.flatten().filterNot { it.withdrawn }.distinctBy { it.id }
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
    val page = model.feed("articles?" + filter.query())
    if (owner != model.reader) return changed
    val items = page.items().map(::Article).filter {
        !filter.activeOnly || it.until == null || Instant.parse(it.until) > Instant.now()
    }.take(5)
    if (items.isEmpty()) return CampusAnswer("本次未查到可展示的${source.label}，请在对应栏目核对更新情况。")
    return CampusAnswer("${source.label} · 按发布日节选", items.map {
        CampusItem(it.title,"${it.date} 发布  ${it.preview()}",it.link.takeIf(::validArticleLink).orEmpty(),it.id)
    })
}
