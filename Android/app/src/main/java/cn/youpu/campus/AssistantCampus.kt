package cn.youpu.campus

import java.time.Instant
import java.time.LocalDate

internal data class CampusItem(val title: String, val details: String = "", val link: String = "")
internal data class CampusAnswer(val heading: String, val rows: List<CampusItem> = emptyList(),
    val undo: LocalTask? = null, val attachable: Boolean = true)

internal val availableSources = listOf(CampusSource.SCHEDULE,CampusSource.TASKS,CampusSource.NOTICES,
    CampusSource.LECTURES,CampusSource.JOBS,CampusSource.DAILY)

internal suspend fun campusLookup(model: CampusModel, journal: JournalSession, source: CampusSource, today: LocalDate): CampusAnswer {
    val owner = journal.owner
    if (source == CampusSource.HELP) return CampusAnswer("想新增一条待办，可以说「明天待办：还书」。修改、删除或批量操作请到待办清单处理。")
    if (source == CampusSource.EXAMS || source == CampusSource.GRADES) {
        return CampusAnswer("手机端还没有接入${source.label}查询。请以教务系统为准。")
    }
    if (source == CampusSource.OTHER_DAY) return CampusAnswer("这里目前只查今天的课表和待办。其他日期请打开课程表或待办清单。")
    if (source == CampusSource.TASKS) {
        val tasks = journal.read { today(today) }.filter { it.finished == null }
        return CampusAnswer(if (tasks.isEmpty()) "今天和此前没有未完成的待办。" else "今天和此前未完成 · ${tasks.size} 条",
            tasks.map { CampusItem(it.title,it.date.toString()) })
    }
    if (owner == GUEST || owner != model.reader) return CampusAnswer("请先登录，再使用${source.label}。")
    if (source == CampusSource.SCHEDULE) {
        val week = model.weeks.firstOrNull { it.number == model.currentWeek }
        val lessons = week?.onDate(today)
        if (!model.academic || model.busy || model.error != null || lessons == null)
            return CampusAnswer("没有已核实的今日课表。请用教务账号登录并在课程表核对当前周。")
        return CampusAnswer(if (lessons.isEmpty()) "$today 课表上没有课。" else "$today · 第${week.number}周",
            lessons.map { CampusItem(it.name,"第${it.slot * 2 - 1}–${it.slot * 2}节  ${it.room}") })
    }
    if (source == CampusSource.DAILY) {
        val value = DailyDevice(model.getApplication(),owner).request("latest")
        val report = value.optJSONObject("report")?.let(::DailyReport) ?: return CampusAnswer("目前没有可读的 AI 日报。")
        val items = report.pages.values.flatten().filterNot { it.withdrawn }.distinctBy { it.id }
        return CampusAnswer("AIHOT · ${report.date} · 最新一期节选",items.take(6).map {
            CampusItem(it.title,it.source.ifBlank { "AIHOT" },listOf(it.original,it.url,report.url).firstOrNull(::validDailyLink).orEmpty())
        })
    }
    val filter = when (source) {
        CampusSource.LECTURES -> FeedFilter("today","lecture")
        CampusSource.NOTICES -> FeedFilter("today","notice")
        else -> FeedFilter("employment")
    }
    val page = model.feed("articles?" + filter.query())
    val items = page.items().map(::Article).filter {
        !filter.activeOnly || it.until == null || Instant.parse(it.until) > Instant.now()
    }.take(5)
    if (items.isEmpty()) return CampusAnswer("本次未查到可展示的${source.label}，请在对应栏目核对更新情况。")
    return CampusAnswer("${source.label} · 按发布日节选", items.map {
        CampusItem(it.title,"${it.date} 发布  ${it.preview()}",it.link.takeIf(::validArticleLink).orEmpty())
    })
}
