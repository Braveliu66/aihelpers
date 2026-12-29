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
    if (source == CampusSource.GRADES || source == CampusSource.GPA) {
        val hint = "暂时连不上问小懂，未能核实${source.label}。请到「功能 → 查成绩」核对本机记录或稍后再试。"
        if (query != null) throw ModelError(hint)
        else CampusAnswer(hint,attachable = false)
    } else CampusAnswer("连接失败，未能核实最新的${source.label}。请检查网络后再试。",attachable = false)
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
    if (owner != GUEST && (owner != model.reader || !journal.canExport)) return changed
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
        if (owner != GUEST && (owner != model.reader || !journal.canExport)) return changed
        val range = if (dates == listOf(today)) "今天及此前" else dates.joinToString("、")
        return CampusAnswer("$range · 匹配的未完成待办 ${tasks.size} 条",
            tasks.map { CampusItem(it.title,it.date.toString(),watchId = it.id) })
    }
    if (owner == GUEST || owner != model.reader) return CampusAnswer("请先登录，再使用${source.label}。")
    if (source == CampusSource.SCHEDULE || ToolRegistry.section(source) != null) {
        if (!model.academic) return CampusAnswer("请先用教务账号登录，再查询${source.label}。")
        if (!model.canReadAcademic(owner)) throw ApiError(401)
    }
    if (source == CampusSource.SCHEDULE) {
        if (model.weeks.isEmpty())
            return CampusAnswer(model.scheduleMessage ?: "课表尚未核实，请在课程表中同步。")
        val current = model.weeks.singleOrNull { it.onDate(today) != null }?.number ?: model.currentWeek
        val result = scheduleAnswer(model.weeks,current,today,agendaDates(text,query,today),query,text)
        val label = if (model.localAcademics || model.busy || model.error != null || model.scheduleMessage != null)
            "本机课表，未核实最新变化" else "本机课表"
        return result.copy(heading = "$label · ${result.heading}")
    }
    ToolRegistry.section(source)?.let { section ->
        val prefs = model.getApplication<Application>().getSharedPreferences("school-display",0)
        val grades = source == CampusSource.GPA || source == CampusSource.GRADES
        fun hidden() = grades && prefs.getBoolean(owner,false)
        fun valid() = model.account?.canUse(owner,Instant.now().epochSecond) == true
        if (hidden()) return hiddenMarks()
        val store = model.academics
        val revision = store.changes.revision
        val cleared = store.cleared
        // 与功能页共用当前账号的加密副本。用户主动刷新或无记录时才读平台快照。
        if (!valid()) throw ApiError(401)
        val saved = store.cached(owner,section)
        if (!valid() || store.cleared != cleared) return changed
        if (hidden()) return hiddenMarks()
        val snapshot = academicSnapshot(saved,text,store.changes.pending(owner,section)) {
            try { store.fetch(owner,section,force=true) }
            catch (e: ApiError) {
                // 与功能页一致，仅在平台续签后仍确认会话失效时退出，不将断网当作失效。
                if (e.status == 401 && model.reader == owner) model.logout()
                throw e
            }
        }
        if (!valid() || !model.academic || cleared != store.cleared) return changed
        if (hidden()) return hiddenMarks()
        val calendar = model.weeks
        val current = calendar.singleOrNull { it.onDate(today) != null }?.number ?: model.currentWeek
        val result = withContext(Dispatchers.Default) {
            academicAnswer(source,snapshot.data,text,LocalDateTime.now(beijing),hidden(),calendar,current,query)
        }
        if (!valid() || !model.academic || cleared != store.cleared) return changed
        if (store.changes.revision != revision)
            return CampusAnswer("教务数据刚刚发生变化，请重新查询。",attachable = false)
        if (hidden()) return hiddenMarks()
        return if (snapshot.notice.isEmpty()) result else result.copy(heading = "${snapshot.notice} · ${result.heading}")
    }
    val result = if (source == CampusSource.DAILY) assistantDaily(model,owner,keyword,text)
        else assistantFeed(model,owner,source,keyword,text,forModel = query != null)
    return if (model.reader == owner && journal.canExport) result else changed
}
