package cn.youpu.campus

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import kotlin.math.ceil
import kotlin.math.floor

private val card = RoundedCornerShape(22.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Scores(data: JSONArray, gpa: JSONArray?, hidden: Boolean, hide: (Boolean) -> Unit, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scores = remember(data) { scoreEntries(data) }
    val terms = remember(scores) { scores.map { it.term }.distinct() }
    var term by remember { mutableStateOf(terms.firstOrNull()) }
    LaunchedEffect(terms) { term?.let { if (it !in terms) term = terms.firstOrNull() } }
    var picking by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var examOnly by remember { mutableStateOf(false) }
    var rank by remember { mutableStateOf(false) }
    val visible = remember(scores, term, search, examOnly) { scores.filter { it.matches(term, search, examOnly) } }
    var limit by remember(term, search, examOnly) { mutableIntStateOf(20) }
    var expanded by remember(term, search, examOnly) { mutableStateOf<Any?>(null) }
    val summary = remember(gpa, term, hidden) { gradeSummary(gpa?.objects().orEmpty(), term, hidden) }
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text("成绩概览", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.clip(RoundedCornerShape(22.dp)).background(colors.surface.copy(alpha = .92f))
            .mintPress().clickable { picking = true }.heightIn(min = 44.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(term ?: "全部学期", color = colors.primary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Glyph(R.drawable.mint_chevron_down, "选择学期", size = 16)
        }
    }
    Column(Modifier.fillMaxWidth().background(colors.surface, card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val prefix = if (term == null) "累计" else ""
            val stack = maxWidth < 290.dp * LocalDensity.current.fontScale
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (stack) 1 else 2,
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric("${prefix}学分绩", summary?.average, summary?.averageChange, !rank, hidden, Modifier.weight(1f)) { rank = false }
                Metric("${prefix}专业排名", summary?.rank, summary?.rankChange, rank, hidden, Modifier.weight(1f)) { rank = true }
            }
        }
        if (summary == null) {
            TextButton({ hide(false) }, Modifier.align(Alignment.CenterHorizontally)) { Text("成绩与排名已隐藏，点击显示") }
        } else {
            val points = if (rank) summary.ranks else summary.averages
            if (points.isEmpty()) {
                TextButton({ open("gpa") }, Modifier.align(Alignment.CenterHorizontally)) {
                    Text("暂无分学期${if (rank) "排名" else "学分绩"}，查看学分绩记录")
                }
            } else {
                AcademicTrend(points, rank, term) { target ->
                    terms.firstOrNull { gradeTerm(it) == gradeTerm(target) }?.let { term = it }
                }
            }
        }
    }
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("课程成绩", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(" ${visible.size}", color = colors.onSurfaceVariant, fontSize = 14.sp)
        }
        Row(Modifier.clickable { examOnly = !examOnly }, verticalAlignment = Alignment.CenterVertically) {
            Text("仅看考试课", color = colors.onSurfaceVariant, fontSize = 13.sp)
            Switch(examOnly, { examOnly = it }, Modifier.padding(start = 6.dp))
        }
    }
    AcademicSearch(search, "搜索课程名称") { search = it }
    Column(Modifier.fillMaxWidth().clip(card).background(colors.surface)) {
        if (visible.isEmpty()) {
            Text(if (scores.isEmpty()) "暂无已核实的成绩" else "没有符合条件的课程",
                Modifier.padding(16.dp), color = colors.onSurfaceVariant)
            if (search.isNotEmpty() || examOnly) TextButton({ search = ""; examOnly = false }) { Text("清除筛选") }
        }
        visible.take(limit).forEachIndexed { i, score ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 64.dp, end = 16.dp), color = colors.onSurface.copy(alpha = .08f))
            val entry = score.rowKey ?: score
            key(entry) {
                CourseScore(score, term == null, hidden, expanded == entry) {
                    expanded = if (expanded == entry) null else entry
                }
            }
        }
        if (visible.size > limit) TextButton({ limit += 20 }, Modifier.fillMaxWidth()) { Text("查看更多成绩") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({ open("gpa") }) { Text("学分绩与排名") }
        TextButton({ open("cet") }) { Text("四六级") }
        TextButton({ open("progress") }) { Text("学习进度") }
    }
    if (picking) AcademicSheet("选择学期", { picking = false }) {
        (listOf(null) + terms).forEach { item ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(if (item == term) colors.primaryContainer else colors.surface)
                .mintPress().clickable { term = item; picking = false }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(item ?: "全部学期", Modifier.weight(1f))
                if (item == term) Glyph(R.drawable.mint_check, "已选择")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Metric(label: String, value: String?, change: String?, active: Boolean, hidden: Boolean,
                   modifier: Modifier, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val main = if (hidden) "•••" else value?.substringBefore(" / ") ?: "—"
    val total = value?.substringAfter(" / ", "").orEmpty()
    Column(modifier.clip(RoundedCornerShape(15.dp)).background(if (active) colors.primaryContainer else colors.background)
        .mintPress().clickable(enabled = !hidden, onClickLabel = "查看${label}趋势", onClick = select).padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (active) Glyph(R.drawable.mint_chart_spline, size = 17)
            Text(label, color = if (active) colors.primary else colors.onSurfaceVariant,
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        FlowRow(itemVerticalAlignment = Alignment.Bottom) {
            Text(main, fontSize = if (main.length >= 6 || (total.isNotEmpty() && main.length >= 3)) 27.sp else 34.sp,
                lineHeight = 41.sp, fontWeight = FontWeight.Bold, color = if (active) colors.onPrimaryContainer else colors.onSurface)
            if (total.isNotEmpty() && !hidden) Text(" / $total", Modifier.padding(bottom = 4.dp),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        if (change != null && !hidden) Row {
            Text("较上学期 ", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text(change, style = MaterialTheme.typography.bodySmall,
                color = if (change.startsWith("↓")) colors.error else colors.primary)
        }
    }
}

@Composable
private fun CourseScore(score: ScoreEntry, all: Boolean, hidden: Boolean, expanded: Boolean, toggle: () -> Unit) {
    val c = score.course
    val mark = if (hidden) "•••" else c.valueOfField("最终成绩") ?: c.valueOfField("成绩") ?: c.valueOfField("总成绩") ?: "待公布"
    val flag = when (score.flag) { "是" -> "考试课"; "否" -> "非考试课"; else -> "类型未标明" }
    val colors = MaterialTheme.colorScheme
    val angle by animateFloatAsState(if (expanded) 180f else 0f)
    Row(Modifier.fillMaxWidth().mintPress().semantics { stateDescription = if (expanded) "已展开" else "已收起" }
        .clickable(onClickLabel = if (expanded) "收起" else "查看详情", onClick = toggle)
        .padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        AcademicIcon(R.drawable.mint_book_open, score.name.hashCode())
        Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(score.name, fontWeight = FontWeight.SemiBold)
            Text(listOfNotNull(if (all) score.term else flag, score.kind.takeIf { it.isNotBlank() },
                c.valueOfField("学分")?.let { "$it 学分" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Text(mark, Modifier.widthIn(max = 86.dp), fontWeight = FontWeight.Bold,
            fontSize = if (mark.length < 5) 23.sp else 16.sp)
        Box(Modifier.padding(start = 4.dp).rotate(angle)) {
            Glyph(R.drawable.mint_chevron_down, tint = colors.onSurfaceVariant, size = 15)
        }
    }
    // 隐私切换立即销毁仍在收起动画中的明细，避免退出帧保留原值。
    key(hidden) {
        AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                .background(colors.background, RoundedCornerShape(14.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${score.term} · $flag", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                val marks = listOf("成绩", "总成绩", "最终成绩", "成绩备注")
                (listOf("补考重修标记", "学生成绩类别", "开课院系", "课程性质", "课程类别", "参与学分绩") +
                    marks + "成绩提交时间").forEach { label ->
                    c.valueOfField(label)?.let {
                        AcademicField(label, if (hidden && label in marks) "•••" else it,
                            score = !hidden && label in marks && label != "成绩备注")
                    }
                }
            }
        }
    }
}

@Composable
internal fun AcademicTrend(points: List<TrendPoint>, rank: Boolean, selected: String? = null, choose: ((String) -> Unit)? = null) {
    if (points.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val active = points.indexOfFirst { selected != null && gradeTerm(it.term) == gradeTerm(selected) }
    val low = floor(points.minOf { it.value })
    val step = ceil((points.maxOf { it.value } - low) / 3).coerceAtLeast(1.0)
    val ticks = List(4) { (low + (if (rank) it else 3 - it) * step).toInt() }
    val levels = points.map { ((it.value - ticks.first()) / (ticks.last() - ticks.first())).toFloat() }
    val fontScale = LocalDensity.current.fontScale
    val chartHeight = 98.dp * fontScale.coerceAtLeast(1f)
    val top = 32.dp * fontScale
    val ink = colors.primary
    val line = colors.onSurface.copy(alpha = .10f)
    val fill = colors.surface
    val labels = MaterialTheme.typography.bodySmall
    Row(Modifier.fillMaxWidth().mintEnter(rank)) {
        Box(Modifier.width((10 + ticks.maxOf { it.toString().length } * 8).dp * fontScale)) {
            ticks.forEachIndexed { i, tick ->
                Text("$tick", Modifier.offset(y = top + chartHeight * i / 3 - 8.dp * fontScale),
                    color = colors.onSurfaceVariant, style = labels)
            }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val width = maxOf(63.dp * fontScale, maxWidth / points.size)
            val scroll = rememberScrollState()
            val index = if (active < 0) points.lastIndex else active
            val offset = with(LocalDensity.current) { (width * index - (maxWidth - width) / 2).roundToPx() }
            LaunchedEffect(points.size, index, offset) { scroll.scrollTo(offset.coerceAtLeast(0)) }
            Box(Modifier.horizontalScroll(scroll)) {
                val drag = if (width * points.size <= this@BoxWithConstraints.maxWidth && choose != null)
                    Modifier.pointerInput(rank, points.map { it.term }) {
                        detectHorizontalDragGestures { change, _ ->
                            val i = (change.position.x * points.size / size.width).toInt().coerceIn(points.indices)
                            choose(points[i].term)
                        }
                    }
                else Modifier
                Box(Modifier.width(width * points.size).then(drag)) {
                    Canvas(Modifier.fillMaxWidth().padding(top = top).height(chartHeight)) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
                        ticks.indices.forEach { i ->
                            val y = size.height * i / 3
                            drawLine(line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = dash)
                        }
                        val locations = levels.mapIndexed { i, y -> Offset((i + .5f) * width.toPx(), y * size.height) }
                        val gradient = Brush.verticalGradient(listOf(ink.copy(alpha = .24f), ink.copy(alpha = .01f)))
                        for (i in 1..locations.lastIndex) {
                            if (termOrder(points[i].term) != termOrder(points[i - 1].term) + 1) continue
                            val a = locations[i - 1]
                            val b = locations[i]
                            val mid = (a.x + b.x) / 2
                            val path = Path().apply {
                                moveTo(a.x, a.y)
                                cubicTo(mid, a.y, mid, b.y, b.x, b.y)
                            }
                            drawPath(path, ink, style = Stroke(3.dp.toPx()))
                            path.lineTo(b.x, size.height)
                            path.lineTo(a.x, size.height)
                            path.close()
                            drawPath(path, gradient)
                        }
                        locations.forEachIndexed { i, pt ->
                            if (i == active) {
                                drawLine(ink, pt, Offset(pt.x, size.height), 1.dp.toPx(), pathEffect = dash)
                                drawCircle(ink.copy(alpha = .20f), 11.dp.toPx(), pt)
                            }
                            drawCircle(if (i == active) fill else ink, if (i == active) 7.dp.toPx() else 5.dp.toPx(), pt)
                            drawCircle(if (i == active) ink else fill, if (i == active) 5.dp.toPx() else 3.dp.toPx(), pt)
                        }
                    }
                    Row {
                        points.forEachIndexed { i, point ->
                            Column(Modifier.width(width).then(if (choose != null)
                                Modifier.clickable { choose(point.term) } else Modifier),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.height(top + chartHeight + 12.dp)) {
                                    Text(point.label, Modifier.offset(y = chartHeight * levels[i]), style = labels,
                                        color = ink, fontWeight = FontWeight.Bold)
                                }
                                Text(gradeTerm(point.term), style = labels,
                                    color = if (active == i) ink else colors.onSurfaceVariant,
                                    fontWeight = if (active == i) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
        }
    }
}
