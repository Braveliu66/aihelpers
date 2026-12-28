package cn.youpu.campus

import android.app.Application
import java.time.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun eventAgenda(model: CampusModel,journal: JournalSession,prefs: EventPrefs,hidden: Boolean): EventAgenda {
    val blocks = mutableListOf<EventBlock>()
    val warnings = mutableListOf<String>()
    val records = mutableListOf<String>()
    val titles = mutableSetOf<String>()
    val uncertain = mutableMapOf<LocalDate,MutableList<String>>()
    val app = model.getApplication<Application>()
    val owner = journal.owner
    val today = LocalDate.now(beijing)
    val cleared = model.academics.cleared
    val requested = buildList {
        if (prefs.school) add("exams")
        if (prefs.innovation && !hidden) add("innovation")
    }
    if (requested.isNotEmpty() && model.canReadAcademic(owner)) {
        val saved = model.academics.cachedSections(owner,requested)
        if (prefs.school) {
            val lessons = courseDates(model.weeks,today)
            if (lessons == null) warnings += "课表日期待核对"
            lessons?.forEach { row ->
                val date = LocalDate.parse(row.getString("date"))
                val slot = row.getInt("slot")
                val name = row.getString("name")
                val times = classTimes(app,owner,slot)
                if (times == null) uncertain.getOrPut(date) { mutableListOf() } += "第${slot*2-1}–${slot*2}节 · $name"
                else blocks += EventBlock("课表 · $name",date.atTime(times.first),date.atTime(times.second))
            }
            if (uncertain.isNotEmpty()) warnings += "部分课程未设节次时间"
            val exams = saved["exams"]?.rows("items")
            if (exams == null) warnings += "暂无本机考试记录"
            exams?.forEach { row ->
                val data = row.getJSONObject("data")
                val exam = ExamEntry(data)
                if (!data.optBoolean("cancelled") && exam.raw?.contains("取消")!=true) {
                    val start = exam.start
                    if (start == null || exam.group(LocalDateTime.MIN)=="时间待定") warnings += "部分考试时间待定"
                    else blocks += EventBlock("考试 · ${data.optString("课程名称")}",start,exam.end)
                }
            }
        }
        if (prefs.innovation && !hidden) {
            saved["innovation"]?.rows("items")?.forEach { row ->
                val data = row.getJSONObject("data")
                val detail = data.optJSONObject("detail")
                val score = detail?.valueOfField("学分")
                val name = listOf("课程名称","讲座名称","项目名称","竞赛名称","公司名称","论文名称","专利名称")
                    .firstNotNullOfOrNull { detail?.valueOfField(it) }?.trim()
                if (!name.isNullOrBlank()) titles += name
                records += listOfNotNull(name ?: data.valueOfField("category"),score?.let { "$it 学分" },
                    detail?.valueOfField("审核状态")).joinToString(" · ")
            }
        }
        if (cleared!=model.academics.cleared || !model.canReadAcademic(owner)) {
            return EventAgenda(warnings=listOf("教务授权变化，请刷新"))
        }
    } else if (requested.isNotEmpty()) warnings += "教务身份待核对"
    if (hidden && prefs.innovation) warnings += "已隐藏教务成绩"
    if (prefs.tasks) {
        blocks += journal.read {
            val docs = taskDocs().filter { taskActive(it) && !it.optBoolean("paused") }
            val extras = studyExtras(docs)
            fun local(time: LocalDateTime) = time.atZone(ZoneId.systemDefault()).withZoneSameInstant(beijing).toLocalDateTime()
            docs.flatMap { doc ->
                val scheduled = doc.studyPeriods(extras).map { EventBlock("待办",local(it.start),local(it.end)) }
                val due = doc.studyTime("deadline")
                if (due == null || 'T' !in doc.optString("deadline")) scheduled
                else scheduled + EventBlock("待办截止",local(due),null)
            }
        }
    }
    return withContext(Dispatchers.Default) {
        EventAgenda(blocks.sortedBy { it.start },warnings.distinct(),records.filter { it.isNotBlank() },uncertain,titles)
    }
}
