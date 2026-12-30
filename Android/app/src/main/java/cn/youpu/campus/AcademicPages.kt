package cn.youpu.campus

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

private val schoolZone = ZoneId.of("Asia/Shanghai")
private val shortDate = DateTimeFormatter.ofPattern("M月d日 E HH:mm", Locale.CHINA)
private val timeOnly = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun AcademicPage(
    section: String, data: JSONArray, gpa: JSONArray?, hidden: Boolean,
    onHide: (Boolean) -> Unit, onOpen: (String) -> Unit
) {
    if (section !in listOf("hub", "profile", "scores") && data.length() == 0) return
    key(section) {
        when (section) {
            "hub" -> Hub(onOpen)
            "exams" -> Exams(data)
            "scores" -> Scores(data, gpa, hidden, onHide, onOpen)
            "profile" -> Profile(data.optJSONObject(0)?.optJSONObject("data"))
            "gpa" -> Gpa(data, hidden)
            "progress" -> Progress(data)
            "cet", "innovation" -> Credits(section, data, hidden)
        }
    }
}

@Composable
private fun Sheet(body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(22.dp))
        .background(MaterialTheme.colorScheme.surface)
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Heading(title: String, end: String = "", score: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (end.isNotEmpty()) Text(end, color = MaterialTheme.colorScheme.primary,
            style = if (score) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.bodyLarge,
            fontWeight = if (score) FontWeight.Bold else FontWeight.SemiBold)
    }
}

@Composable
internal fun AcademicField(label: String, value: String?, score: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(0.42f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value ?: "未提供", Modifier.weight(0.58f),
            style = if (score) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
            fontWeight = if (score) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
private fun Choices(items: List<String>, selected: String, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { item ->
            val active = item == selected
            val background by animateColorAsState(if (active) colors.primaryContainer else colors.surface)
            Text(item, Modifier.clip(RoundedCornerShape(18.dp)).background(background).mintPress()
                .clickable { select(item) }.padding(horizontal = 13.dp, vertical = 11.dp),
                style = MaterialTheme.typography.labelLarge, color = if (active) colors.primary else colors.onSurfaceVariant,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
        }
    }
}

@Composable
private fun Exams(rows: JSONArray) {
    val colors = MaterialTheme.colorScheme
    val exams = remember(rows) { rows.objects().mapNotNull { it.optJSONObject("data")?.let(::ExamEntry) } }
    val now by produceState(LocalDateTime.now(schoolZone)) {
        while (true) {
            delay(60000 - value.second * 1000L)
            value = LocalDateTime.now(schoolZone)
        }
    }
    val groups = exams.groupBy { it.group(now) }
    val upcoming = "待考试"
    val labels = listOf(upcoming, "时间待定", "已结束")
    val counts = labels.map { "$it ${groups[it].orEmpty().size}" }
    var selected by remember { mutableIntStateOf(0) }
    Choices(counts, counts[selected]) { selected = counts.indexOf(it) }
    val list = groups[labels[selected]].orEmpty().sortedBy { it.start }
    if (list.isEmpty()) Sheet { Caption(if (exams.isEmpty()) "暂无已核实的考试记录" else "本组暂无考试") }
    (if (selected == 2) list.reversed() else list).forEachIndexed { index, entry ->
        val d = entry.data
        val next = selected == 0 && index == 0
        Sheet {
            Row(Modifier.fillMaxWidth().then(if (next) Modifier.background(colors.primaryContainer,
                RoundedCornerShape(15.dp)).padding(12.dp) else Modifier),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!next) AcademicIcon(R.drawable.mint_book_open_check, selected)
                Column(Modifier.weight(1f)) {
                    entry.countdown(now).takeIf { it.isNotEmpty() }?.let {
                        Text(it, color = colors.primary, fontWeight = FontWeight.Bold,
                            style = if (next) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.labelLarge)
                    }
                    Heading(d.optString("课程名称"))
                    Caption(d.valueOfField("type") ?: d.valueOfField("考试时间段") ?: "类型未提供")
                }
            }
            if (!next) HorizontalDivider(color = colors.onSurface.copy(alpha = .07f))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(R.drawable.mint_clock_3, size = 17)
                Text(if (selected == 1) entry.raw ?: "时间待定"
                    else "${entry.start?.format(shortDate)} – ${entry.end?.format(timeOnly)}", fontWeight = FontWeight.Medium)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(R.drawable.mint_map_pin, size = 17)
                Text("${d.valueOfField("考试地点") ?: "考场待定"}   ·   座位 ${d.valueOfField("座位号") ?: "待定"}")
            }
        }
    }
}


@Composable
private fun Hub(open: (String) -> Unit) {
    val entries = listOf("schedule" to R.drawable.mint_calendar_days, "scores" to R.drawable.mint_chart_spline,
        "exams" to R.drawable.mint_book_open_check, "rooms" to R.drawable.mint_map_pin,
        "gpa" to R.drawable.mint_chart_spline, "progress" to R.drawable.mint_graduation_cap,
        "cet" to R.drawable.mint_book_open, "innovation" to R.drawable.mint_graduation_cap,
        "profile" to R.drawable.mint_user_round)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.clip(RoundedCornerShape(22.dp)).background(colors.surface)) {
        entries.forEachIndexed { i, (id, icon) ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 68.dp), color = colors.onSurface.copy(alpha = .07f))
            Row(Modifier.fillMaxWidth().mintPress().clickable { open(id) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AcademicIcon(icon, i)
                Text(when (id) {
                    "gpa" -> "学分绩与排名"
                    "cet" -> "四六级成绩"
                    else -> schoolTitles.getValue(id)
                }, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Glyph(R.drawable.mint_chevron_right, tint = colors.onSurfaceVariant, size = 16)
            }
        }
    }
}

@Composable
private fun Profile(data: JSONObject?) {
    Sheet {
        listOf("姓名", "学号", "性别", "学院", "专业", "班级", "年级", "学校", "校区").forEach { label ->
            AcademicField(label, data?.valueOfField(label))
        }
    }
    Caption("仅供本人查看。")
}

@Composable
private fun Progress(data: JSONArray) {
    val report = data.optJSONObject(0)?.optJSONObject("data")
    if (report == null) {
        Caption("暂无已核实的学习进度")
        return
    }
    Caption("仅供参考，毕业认定以学校审核为准。")
    val labels = listOf("门数", "学分", "学分类别", "课程模块")
    var selected by remember { mutableStateOf(labels.first()) }
    Choices(labels, selected) { selected = it }
    val key = listOf("counts", "credits", "categories", "modules")[labels.indexOf(selected)]
    val rows = report.rows(key)
    if (rows.isEmpty()) Caption("暂无该项记录")
    rows.forEach { row ->
        Sheet {
            val title = row.valueOfField("学分类别") ?: row.valueOfField("模块名称")
            Heading(title ?: "学习进度 · $selected")
            val fields = listOf("是否必修", "要求门数", "已完成门数", "未完成门数", "要求学分", "已完成学分",
                "未完成学分", "已完成门数|要求门数", "已完成学分|要求学分", "已完成模块数|要求模块数", "模块是否通过")
            fields.forEach { field -> row.valueOfField(field)?.let { AcademicField(field.replace("|"," / "), it) } }
        }
    }
}

@Composable
private fun Credits(section: String, data: JSONArray, hidden: Boolean) {
    val rows = remember(data) { data.objects().mapNotNull { it.optJSONObject("data") } }
    if (rows.isEmpty()) {
        Caption("暂无已核实的记录")
        return
    }
    if (section == "cet") {
        rows.sortedByDescending { it.optString("date") }.forEach { row ->
            Sheet {
                Heading(row.optString("level"), if (hidden) "•••" else row.valueOfField("score") ?: "未公布",
                    score = !hidden && row.valueOfField("score") != null)
                Caption(row.optString("date"))
            }
        }
        return
    }
    rows.groupBy { it.optString("category") }.forEach { (group, list) ->
        Text(group, Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.SemiBold)
        for (row in list) {
            val d = row.optJSONObject("detail") ?: continue
            val names = listOf("课程名称","讲座名称","项目名称","竞赛名称","公司名称","论文名称","专利名称")
            Sheet {
                Heading(names.firstNotNullOfOrNull { d.valueOfField(it) } ?: group,
                    d.valueOfField("学分")?.let { "$it 学分" }.orEmpty())
                listOf("学年学期","年度","类别","类别名称","项目类型","成立时间","发表时间","出版年份","发表年份",
                    "结题状态","审核状态").forEach { label ->
                    d.valueOfField(label)?.let { AcademicField(label, it) }
                }
            }
        }
    }
}

@Composable
private fun Gpa(data: JSONArray, hidden: Boolean) {
    val labels = listOf("累计", "累计历史", "分学期", "分学年", "课程明细")
    var selected by remember { mutableStateOf(labels.first()) }
    Choices(labels, selected) { selected = it }
    val group = listOf("cumulative", "history", "semester", "year", "courses")[labels.indexOf(selected)]
    if (group == "history") {
        if (hidden) {
            Caption("已隐藏累计学分绩与排名")
            return
        }
        val snapshots = remember(data) { gpaHistory(data.objects()) }
        Caption(when (snapshots.size) {
            0 -> "暂无已核实的累计历史"
            1 -> "仅有一次累计记录，尚无法比较变化。"
            else -> "按核实时间倒序展示累计值的变化。分学期排名请查看「分学期」。"
        })
        snapshots.asReversed().forEach { snapshot ->
            Sheet {
                Heading(snapshot.checked,snapshot.data.valueOfField("average_text")
                    ?: snapshot.data.valueOfField("average") ?: "未提供",score = true)
                AcademicField("专业排名",schoolRank(snapshot.data))
            }
        }
        return
    }
    val rows = remember(data, group) {
        data.objects().filter { it.optString("scope") == group }
            .mapNotNull { it.optJSONObject("data") }
            .sortedByDescending { termOrder(it.optString(if (group == "courses") "term" else "from")) }
    }
    if (rows.isEmpty()) {
        Caption("暂无该范围的学分绩记录")
        return
    }
    if (group == "courses") {
        rows.forEach { row ->
            Sheet {
                Heading(row.optString("name"), if (hidden) "•••" else row.optString("score"), score = !hidden)
                Caption(listOf("term", "nature", "category").mapNotNull { row.valueOfField(it) }.joinToString(" · "))
                AcademicField("学分", row.valueOfField("credits"))
                AcademicField("学分绩", if (hidden) "•••" else row.valueOfField("points"))
            }
        }
        return
    }
    if (group == "semester" && !hidden && rows.size > 1) {
        Sheet {
            Heading("学期趋势")
            Caption("平均学分绩")
            AcademicTrend(trendPoints(rows.reversed(), false), false)
            Caption("专业排名 · 越高越靠前")
            AcademicTrend(trendPoints(rows.reversed(), true), true)
            Caption("${rows.last().optString("from")} → ${rows.first().optString("from")}，缺失学期不补零。")
        }
    }
    rows.forEach { row ->
        Sheet {
            val title = listOfNotNull(row.valueOfField("from"), row.valueOfField("to")).distinct().joinToString(" – ")
            Heading(title.ifBlank { "累计学分绩" }, if (hidden) "•••" else row.optString("average_text"), score = !hidden)
            AcademicField("专业排名", if (hidden) "•••" else schoolRank(row))
            if (!hidden) {
                AcademicField("考试课学分绩之和", row.valueOfField("exam_points"))
                AcademicField("考试课学分数之和", row.valueOfField("exam_credits"))
                AcademicField("考查课未通过学分", row.valueOfField("failed_non_exam_credits"))
                AcademicField("计算学期数", row.valueOfField("calculated_terms"))
                if (!row.optBoolean("totalsScopeVerified", true)) Caption("合计项按校方原值展示，统计范围待核实。")
            }
        }
    }
}
