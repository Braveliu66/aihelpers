package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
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
    section: String, data: JSONArray, hidden: Boolean,
    onHide: (Boolean) -> Unit, onOpen: (String) -> Unit
) {
    if (section !in listOf("hub", "profile") && data.length() == 0) return
    key(section) {
        when (section) {
            "hub" -> Hub(onOpen)
            "exams" -> Exams(data)
            "scores" -> Scores(data, hidden, onHide, onOpen)
            "profile" -> Profile(data.optJSONObject(0)?.optJSONObject("data"))
            "gpa" -> Gpa(data, hidden, onHide)
            "progress" -> Progress(data)
            "cet", "innovation" -> Credits(section, data, hidden, onHide)
        }
    }
}

@Composable
private fun Sheet(onClick: (() -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(18.dp))
        .background(MaterialTheme.colorScheme.surface)
        .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
        .padding(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp), content = body)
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
private fun Field(label: String, value: String?, score: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(0.42f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value ?: "未提供", Modifier.weight(0.58f),
            style = if (score) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
            fontWeight = if (score) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
private fun Choices(items: List<String>, selected: String, select: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item -> FilterChip(item == selected, { select(item) }, { Text(item) }) }
    }
}

@Composable
private fun Search(value: String, label: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        shape = RoundedCornerShape(16.dp),
        trailingIcon = if (value.isEmpty()) null else { { TextButton({ change("") }) { Text("清空") } } })
}

@Composable
private fun Privacy(hidden: Boolean, hide: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("隐藏成绩与排名", Modifier.weight(1f))
        Switch(hidden, hide)
    }
}

@Composable
private fun Exams(rows: JSONArray) {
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
    (if (selected == 2) list.reversed() else list).forEach { entry ->
        val d = entry.data
        Sheet {
            Heading(d.optString("课程名称"), entry.countdown(now))
            Caption(d.valueOfField("type") ?: d.valueOfField("考试时间段") ?: "类型未提供")
            Text(if (selected == 1) entry.raw ?: "时间待定"
                else "${entry.start?.format(shortDate)} – ${entry.end?.format(timeOnly)}",
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
            Text("${d.valueOfField("考试地点") ?: "考场待定"}   ·   座位 ${d.valueOfField("座位号") ?: "待定"}")
        }
    }
}


@Composable
private fun Scores(data: JSONArray, hidden: Boolean, hide: (Boolean) -> Unit, open: (String) -> Unit) {
    val scores = remember(data) { scoreEntries(data) }
    val terms = remember(scores) { scores.map { it.term }.distinct() }
    var selected by remember(terms) { mutableStateOf(terms.firstOrNull()) }
    var search by remember { mutableStateOf("") }
    var examOnly by remember { mutableStateOf(false) }
    val visible = scores.filter { it.matches(selected, search, examOnly) }
    var limit by remember(selected, search, examOnly) { mutableIntStateOf(20) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ open("gpa") }) { Text("学分绩与排名") }
        TextButton({ open("cet") }) { Text("四六级") }
        TextButton({ open("progress") }) { Text("学习进度") }
    }
    Privacy(hidden, hide)
    if (terms.isEmpty()) {
        Caption("暂无已核实的成绩")
        return
    }
    Choices(listOf("全部学期") + terms, selected ?: "全部学期") { selected = it.takeIf { it in terms } }
    Search(search, "按课程名称查询") { search = it }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Caption("共 ${visible.size} 条记录")
        Spacer(Modifier.weight(1f))
        FilterChip(examOnly, { examOnly = !examOnly }, { Text("仅看考试课") })
    }
    if (visible.isEmpty()) Caption("没有符合条件的课程")
    visible.take(limit).forEach { score ->
        val c = score.course
        val mark = c.valueOfField("最终成绩") ?: c.valueOfField("成绩") ?: c.valueOfField("总成绩")
        var expanded by remember(score) { mutableStateOf(false) }
        Sheet({ expanded = !expanded }) {
            Heading(score.name, if (hidden) "•••" else mark ?: "待公布", score = !hidden && mark != null)
            Caption(listOfNotNull(score.term, score.kind, c.valueOfField("补考重修标记"),
                c.valueOfField("学生成绩类别")).distinct().joinToString(" · "))
            Caption("${c.valueOfField("学分") ?: "—"} 学分　考试课：${score.flag}　${if (expanded) "收起" else "查看详情"}")
            if (expanded) {
                HorizontalDivider()
                val marks = listOf("成绩", "总成绩", "最终成绩", "成绩备注")
                (listOf("开课院系", "课程性质", "课程类别", "参与学分绩") + marks + "成绩提交时间").forEach { label ->
                    c.valueOfField(label)?.let {
                        Field(label, if (hidden && label in marks) "•••" else it,
                            score = !hidden && label in marks && label != "成绩备注")
                    }
                }
            }
        }
    }
    if (visible.size > limit) TextButton({ limit += 20 }) { Text("查看更多成绩") }
}

@Composable
private fun Hub(open: (String) -> Unit) {
    listOf("exams" to "考试安排", "rooms" to "空闲教室", "scores" to "查成绩", "schedule" to "课程表",
        "gpa" to "学分绩与排名", "progress" to "学习进度", "cet" to "四六级成绩",
        "innovation" to "创新学分", "profile" to "个人信息").forEach { (id, label) ->
        Sheet({ open(id) }) { Heading(label, "查看  ›") }
    }
}

@Composable
private fun Profile(data: JSONObject?) {
    Sheet {
        listOf("姓名", "学号", "性别", "学院", "专业", "班级", "年级", "学校", "校区").forEach { label ->
            Field(label, data?.valueOfField(label))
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
            fields.forEach { field -> row.valueOfField(field)?.let { Field(field.replace("|"," / "), it) } }
        }
    }
}

@Composable
private fun Credits(section: String, data: JSONArray, hidden: Boolean, hide: (Boolean) -> Unit) {
    val rows = remember(data) { data.objects().mapNotNull { it.optJSONObject("data") } }
    if (rows.isEmpty()) {
        Caption("暂无已核实的记录")
        return
    }
    if (section == "cet") {
        Privacy(hidden, hide)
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
                    d.valueOfField(label)?.let { Field(label, it) }
                }
            }
        }
    }
}

@Composable
private fun Gpa(data: JSONArray, hidden: Boolean, hide: (Boolean) -> Unit) {
    Privacy(hidden, hide)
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
                Field("专业排名",schoolRank(snapshot.data))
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
                Field("学分", row.valueOfField("credits"))
                Field("学分绩", if (hidden) "•••" else row.valueOfField("points"))
            }
        }
        return
    }
    if (group == "semester" && !hidden && rows.size > 1) {
        Sheet {
            Heading("学期趋势")
            val terms = rows.reversed()
            val averages = trendPoints(terms, false)
            val ranks = trendPoints(terms, true)
            val scroll = rememberScrollState()
            val measurer = rememberTextMeasurer()
            val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            val labels = (averages + ranks).flatMap { listOf(it.term, it.label) }
            val step = with(LocalDensity.current) {
                (labels.maxOfOrNull { measurer.measure(it, style).size.width } ?: 0).toDp() + 14.dp
            }
            Trend(averages, false, scroll, step)
            Trend(ranks, true, scroll, step)
            Caption("${rows.last().optString("from")} → ${rows.first().optString("from")}，缺失学期不补零。")
        }
    }
    rows.forEach { row ->
        Sheet {
            val title = listOfNotNull(row.valueOfField("from"), row.valueOfField("to")).distinct().joinToString(" – ")
            Heading(title.ifBlank { "累计学分绩" }, if (hidden) "•••" else row.optString("average_text"), score = !hidden)
            Field("专业排名", if (hidden) "•••" else schoolRank(row))
            if (!hidden) {
                Field("考试课学分绩之和", row.valueOfField("exam_points"))
                Field("考试课学分数之和", row.valueOfField("exam_credits"))
                Field("考查课未通过学分", row.valueOfField("failed_non_exam_credits"))
                Field("计算学期数", row.valueOfField("calculated_terms"))
                if (!row.optBoolean("totalsScopeVerified", true)) Caption("合计项按校方原值展示，统计范围待核实。")
            }
        }
    }
}

@Composable
private fun Trend(values: List<TrendPoint>, rank: Boolean, scroll: ScrollState, step: androidx.compose.ui.unit.Dp) {
    if (values.isEmpty()) return
    val high = values.maxOf { it.value }
    val low = values.minOf { it.value }
    val levels = values.map {
        val fraction = if (high == low) .5 else (it.value - low) / (high - low)
        (if (rank) fraction else 1 - fraction).toFloat()
    }
    val color = if (rank) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    Caption(if (rank) "专业排名 · 越高越靠前" else "平均学分绩")
    val textStyle = MaterialTheme.typography.labelLarge
    val labelSpace = with(LocalDensity.current) { textStyle.lineHeight.toDp() + 10.dp }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val column = maxOf(step, maxWidth / values.size)
        Box(Modifier.horizontalScroll(scroll)) {
            Canvas(Modifier.width(column * values.size).padding(top = labelSpace).height(64.dp)) {
                val points = levels.mapIndexed { i, y -> Offset((i + .5f) * column.toPx(), y * size.height) }
                points.forEachIndexed { i, point ->
                    if (i > 0 && termOrder(values[i].term) == termOrder(values[i - 1].term) + 1)
                        drawLine(color, points[i - 1], point, 2.dp.toPx())
                    drawCircle(color, 3.5.dp.toPx(), point)
                }
            }
            Row {
                values.forEachIndexed { i, point ->
                    Column(Modifier.width(column), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.height(labelSpace + 74.dp)) {
                            Text(point.label, Modifier.offset(y = 64.dp * levels[i])
                                .background(MaterialTheme.colorScheme.surface).padding(horizontal = 2.dp),
                                color = color, style = textStyle, fontWeight = FontWeight.Bold)
                        }
                        Text(point.term, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
