package cn.youpu.campus

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
internal fun SchoolStatistics(model: CampusModel, owner: String, grades: Boolean) {
    if (!model.academic || model.preview || owner==GUEST || model.reader!=owner) {
        StatCard("个人教务") { StatHint("请使用教务账号登录，同步后即可查看自己的课业统计。") }
        return
    }
    val preferences=LocalContext.current.getSharedPreferences("school-display",Context.MODE_PRIVATE)
    var hidden by remember(owner) { mutableStateOf(preferences.getBoolean(owner,false)) }
    if (grades) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("隐藏成绩与排名",Modifier.weight(1f))
            Switch(hidden,{
                hidden=it
                preferences.edit().putBoolean(owner,it).apply()
            })
        }
        if (hidden) { StatHint("成绩、学分绩和排名趋势已隐藏。"); return }
    }
    val store=model.academics
    val names = if (grades) listOf("scores","gpa","progress") else listOf("exams")
    var records by remember(owner,grades,store.cleared) { mutableStateOf(emptyMap<String,JSONObject>()) }
    var issue by remember { mutableStateOf("") }
    var waiting by remember { mutableStateOf(false) }
    LaunchedEffect(owner,grades,model.academicRevision,store.changes.revision) {
        issue = ""
        try {
            store.readPage(owner,names,records) {
                if (model.reader == owner) records = it
                waiting = it.isEmpty()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is ApiError && e.status in setOf(401,403)) {
                records = emptyMap()
                issue = "请重新核验教务身份。"
                if (e.status == 401 && model.reader == owner) model.logout()
            } else issue = if (records.isEmpty()) "暂时无法读取教务记录。" else "未能更新，当前显示上次同步的记录。"
        } finally { waiting = false }
    }
    if (issue.isNotBlank()) StatHint(issue)
    if (waiting && records.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (records.isNotEmpty()) {
        val data = remember(records) { names.associateWith { records[it]?.optJSONArray("items") ?: JSONArray() } }
        if (grades) GradeStatistics(data)
        else CourseStatistics(model.weeks,data.getValue("exams"))
    }
}

@Composable
private fun CourseStatistics(weeks: List<Week>, rows: JSONArray) {
    val exams=remember(rows) { rows.objects().mapNotNull { row ->
        row.optJSONObject("data")?.let { row.optString("scope") to ExamEntry(it) }
    } }
    val terms=(weeks.map { it.term }+exams.map { it.first }).filter { it.isNotBlank() }.distinct()
        .sortedByDescending(::termOrder)
    var semester by remember { mutableStateOf("全部学期") }
    LaunchedEffect(terms) { if (semester !in terms) semester = "全部学期" }
    if (terms.isNotEmpty()) StatsTabs(listOf("全部学期")+terms,semester) { semester=it }
    val timetable=weeks.filter { semester=="全部学期" || it.term==semester }
    val selected=exams.filter { semester=="全部学期" || it.first==semester }.map { it.second }
    val now=LocalDateTime.now(beijing)
    val pending=selected.filter { it.group(now)=="时间待定" }
    val dated=selected.filter { it.group(now)!="时间待定" }.sortedBy { it.start }
    // 一门课同一大节可能有多个教师、教室，仅计一次。
    val sessions=timetable.map { week -> week to week.lessons.distinctBy { Triple(it.name,it.day,it.slot) } }
    val lessons=sessions.flatMap { it.second }
    StatHeadline("计划课程",if (timetable.isEmpty()) "暂无课表" else "${lessons.size*2} 节",
        "仅含已同步课表，每个大节计两节，不代表出勤",listOf("课程" to "${lessons.distinctBy { it.name }.size} 门",
            "考试记录" to "${selected.size} 场","待定" to "${pending.size} 场"))
    if (timetable.isNotEmpty()) {
        StatChart("每周课业负荷",sessions.map { (week,items) ->
            StatPoint("${week.term} 第${week.number}周",items.size*2.0,"${items.size*2} 节",
                items.groupingBy { it.name }.eachCount().map { "${it.key} · ${it.value*2} 节" })
        })
        StatRanking("课程分布",lessons.groupingBy { it.name }.eachCount().map { it.key to it.value*2L }
            .sortedByDescending { it.second }) { "$it 节" }
    }
    if (dated.isNotEmpty()) StatChart("考试密度",dated.groupBy { it.start!!.toLocalDate() }.map { (date,list) ->
        StatPoint("$date",list.size.toDouble(),"${list.size} 场",list.map { it.data.optString("课程名称") })
    }, legend="仅列已确认的考试日")
    StatCard("考试时间轴") {
        if(selected.isEmpty()) StatHint("暂无考试记录，请在「考试安排」核对同步状态。")
        val time=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        for (exam in dated+pending) {
            Text(exam.data.optString("课程名称"),fontWeight=FontWeight.SemiBold)
            val stamp=if(exam in pending) "时间待定" else exam.start!!.format(time)
            StatHint("$stamp · "+(exam.data.valueOfField("考试地点") ?: "考场待定"))
        }
    }
}

internal fun gradeBand(text: String?): String {
    val score=text?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: return "其他"
    return when {
        score<60 -> "<60"
        score<70 -> "60–69"
        score<80 -> "70–79"
        score<90 -> "80–89"
        else -> "90+"
    }
}

@Composable
private fun GradeStatistics(data: Map<String,JSONArray>) {
    val scores=remember(data["scores"]) { scoreEntries(data.getValue("scores")) }
    val groups=remember(data["gpa"]) { data.getValue("gpa").objects().groupBy { it.optString("scope") } }
    val summaries=groups["semester"].orEmpty().mapNotNull { it.optJSONObject("data") }
        .sortedBy { termOrder(it.optString("from")) }
    val terms=(scores.map { it.term } + summaries.mapNotNull { it.valueOfField("from") })
        .filter { it.isNotEmpty() }.distinct().sortedByDescending(::termOrder)
    var semester by remember { mutableStateOf("全部学期") }
    LaunchedEffect(terms) { if (semester !in terms) semester = "全部学期" }
    val all=semester=="全部学期"
    if(terms.isNotEmpty()) StatsTabs(listOf("全部学期")+terms,semester) { semester=it }
    val selected=scores.filter { all || it.term==semester }
    val head=if(all) groups["cumulative"]?.firstOrNull()?.optJSONObject("data")
        else summaries.firstOrNull { it.optString("from")==semester }
    val average=head?.valueOfField("average_text") ?: head?.valueOfField("average")
    StatHeadline(if (all) "累计学分绩" else "$semester · 学分绩",average ?: "未提供",
        "校方原值 · 仅统计已同步学期",listOf("专业排名" to (head?.let(::schoolRank) ?: "未提供"),
            "成绩记录" to "${selected.size} 条"))
    if (all) for (rank in listOf(false,true)) {
        val points=trendPoints(summaries,rank)
        if(points.isNotEmpty()) StatChart(if(rank) "专业排名" else "学期学分绩",
            points.map { StatPoint(it.term,it.value,it.label) },line=true,reverse=rank,
            legend=if(rank) "越高越靠前 · 未公布学期不补零" else "仅列校方已公布的学期")
    }
    if(selected.isEmpty()) StatHint("暂无成绩，请在「查成绩」核对已同步的学期。")
    else {
        val grouped=selected.map { score ->
            val course=score.course
            score to (course.valueOfField("最终成绩") ?: course.valueOfField("成绩") ?: course.valueOfField("总成绩"))
        }.groupBy { gradeBand(it.second) }
        StatChart("成绩分布",listOf("<60","60–69","70–79","80–89","90+","其他").map { band ->
            val values=grouped[band].orEmpty()
            StatPoint(band,values.size.toDouble(),"${values.size} 条",
                values.map { (s,value) -> "${s.name} · ${s.kind} · ${value ?: "待公布"}" })
        },legend="按成绩记录统计，期中、期末和补考分别计入。非百分制或待公布归入其他。")
    }
    val credits=data.getValue("progress").optJSONObject(0)?.optJSONObject("data")?.rows("credits").orEmpty()
    StatCard("培养计划 · 总学分进度") {
        if(credits.isEmpty()) StatHint("暂无学习进度记录，请在教务个人数据中同步。")
        for(row in credits) {
            val label=row.valueOfField("学分类别") ?: "累计学分"
            val earned=row.valueOfField("已完成学分")
            val required=row.valueOfField("要求学分")
            val n=earned?.toFloatOrNull()?.takeIf { it.isFinite() && it>=0 }
            val total=required?.toFloatOrNull()?.takeIf { it.isFinite() && it>0 }
            if(n!=null && total!=null) StatRing(label,"已修 $earned / 要求 $required 学分",n/total)
            else StatHint("$label · 已修 ${earned ?: "—"} / 要求 ${required ?: "—"}")
        }
    }
}
