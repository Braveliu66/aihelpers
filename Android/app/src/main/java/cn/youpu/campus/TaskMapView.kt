package cn.youpu.campus

import android.app.DatePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.util.UUID

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity

private fun layoutTasks(rows: List<JSONObject>): Map<String, Pair<Int, Int>> {
    val pending = rows.associateBy { it.itemId }.toMutableMap()
    val positions = mutableMapOf<String, Pair<Int, Int>>()
    var y = 0
    while (pending.isNotEmpty()) {
        val roots = pending.values.filter { it.strings("parents").none(pending::containsKey) }
        if (roots.isEmpty()) break
        roots.forEachIndexed { x, row ->
            positions[row.itemId] = x to y
            pending.remove(row.itemId)
        }
        y++
    }
    return positions
}

@Composable
internal fun TaskGraphView(rows: List<JSONObject>, edit: (JSONObject) -> Unit, update: (JSONObject) -> Unit) {
    val c = MaterialTheme.colorScheme
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var mode by remember { mutableStateOf("查看") }
    var focus by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<Pair<JSONObject, JSONObject>?>(null) }
    val docs = rows.associateBy { it.itemId }
    val positions = remember(rows) { layoutTasks(rows) }
    val links = remember(focus, rows) {
        val result = mutableSetOf<String>()
        if (focus != null) {
            result += focus!!
            for (forward in listOf(true, false)) {
                val ids = mutableSetOf(focus!!)
                var count: Int
                do {
                    count = ids.size
                    for (r in rows) {
                        if (forward && r.strings("parents").any { it in ids }) ids.add(r.itemId)
                        if (!forward && r.itemId in ids) ids.addAll(r.strings("parents"))
                    }
                } while (count != ids.size)
                result.addAll(ids)
            }
        }
        result
    }
    val chosen = docs[focus.orEmpty()]
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            listOf("查看","连线","断开").forEach { label ->
                FilterChip(mode == label, { mode = label; focus = null }, { Text(label) }, Modifier.padding(end = 8.dp))
            }
            TextButton({ pan = Offset.Zero; scale = 1f; focus = null }) { Text("复位") }
            if (chosen != null) TextButton({ edit(chosen) }) { Text("详情") }
        }
        Text(if (rows.isEmpty()) "在下方添加事项" else if (mode == "查看") "拖动、双指缩放，点击高亮先后关系"
            else if (chosen == null) "先点前置事项" else "再点后续事项 · " + chosen.itemTitle, fontSize = 13.sp, color = c.onSurfaceVariant)
        Box(Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) {
            detectTransformGestures { point, shift, zoom, _ ->
                val next = (scale * zoom).coerceIn(.35f,2.4f)
                pan = point - (point - pan) * (next / scale) + shift
                scale = next
            }
        }) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                transformOrigin = TransformOrigin(0f,0f)
                scaleX = scale; scaleY = scale; translationX = pan.x; translationY = pan.y
            }) {
                Canvas(Modifier.fillMaxSize()) {
                    for (row in rows) {
                        val (x, y) = positions[row.itemId] ?: continue
                        for (parent in row.strings("parents")) {
                            val (px,py) = positions[parent] ?: continue
                            val a = Offset((px * 164 + 84).dp.toPx(),(py * 108 + 68).dp.toPx())
                            val b = Offset((x * 164 + 84).dp.toPx(),(y * 108 + 8).dp.toPx())
                            val ink = if (parent in links && row.itemId in links) c.primary else c.outline
                            val mid = (a.y + b.y)/2
                            drawPath(Path().apply { moveTo(a.x,a.y); cubicTo(a.x,mid,b.x,mid,b.x,b.y) }, ink, style = Stroke(2.dp.toPx()))
                            for (direction in listOf(-1,1)) drawLine(ink,b,b + Offset((direction * 5).dp.toPx(),-6.dp.toPx()),2.dp.toPx())
                        }
                    }
                }
                rows.forEach { row ->
                    val (x,y) = positions[row.itemId] ?: return@forEach
                    val selected = focus == row.itemId
                    Surface(Modifier.absoluteOffset((x * 164 + 10).dp,(y * 108 + 8).dp).size(148.dp,60.dp)
                        .clickable {
                            when {
                                chosen == null -> focus = row.itemId
                                selected && mode == "查看" -> edit(row)
                                mode == "查看" -> focus = row.itemId
                                selected -> focus = null
                                mode == "连线" -> {
                                    val parents = (row.strings("parents") + chosen.itemId).distinct()
                                    update(row.edited("parents" to JSONArray(parents)))
                                    focus = null
                                }
                                chosen.itemId in row.strings("parents") -> remove = chosen to row
                            }
                        }, shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (row.itemId in links) c.primary else c.outlineVariant),
                        color = if (selected) c.primary else if (row.itemId in links) c.primaryContainer else c.surface) {
                        Box(contentAlignment = Alignment.Center) {
                            Text((if (taskActive(row)) "" else "✓ ") + row.itemTitle, Modifier.padding(horizontal = 8.dp),
                                maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
    remove?.let { (parent, child) ->
        AlertDialog(onDismissRequest = { remove = null }, text = { Text("断开 " + parent.itemTitle + " → " + child.itemTitle + "？") },
            confirmButton = { TextButton({
                update(child.edited("parents" to JSONArray(child.strings("parents") - parent.itemId)))
                remove = null; focus = null
            }) { Text("断开") } }, dismissButton = { TextButton({ remove = null }) { Text("取消") } })
    }
}

@Composable
internal fun TaskCalendarView(session: JournalSession, model: CampusModel?, rows: List<JSONObject>, date: LocalDate,
                              choose: (LocalDate) -> Unit, edit: (JSONObject) -> Unit, update: (JSONObject) -> Unit) {
    val owner = session.owner
    var adjustment by remember(session) { mutableStateOf<PlanItem?>(null) }
    var entries by remember(session,rows,session.version) { mutableStateOf<List<StudyCalendarEntry>?>(null) }
    LaunchedEffect(session,rows,session.version) {
        session.attempt { entries = session.read { studyCalendar(rows,studyExtras(rows)) } }
    }
    val c = MaterialTheme.colorScheme
    val today = localToday()
    var view by remember { mutableStateOf("月") }
    val monday = date.minusDays(date.dayOfWeek.value - 1L)
    val first = date.withDayOfMonth(1)
    val start = if (view == "月") first.minusDays(first.dayOfWeek.value - 1L) else monday
    val courses = remember(model?.weeks, today) { model?.weeks?.let { courseDates(it,today) } }
    var exams by remember(owner) { mutableStateOf<List<ExamEntry>?>(null) }
    LaunchedEffect(owner,model?.academicRevision) {
        exams = model?.academics?.cached(owner,"exams")?.optJSONArray("items")?.objects()?.mapNotNull {
            it.optJSONObject("data")?.let(::ExamEntry)?.takeUnless { exam ->
                exam.data.optBoolean("cancelled") || exam.raw?.contains("取消") == true
            }
        }
    }
    adjustment?.let {
        AgentPlanDraft(session,listOf(it),emptyList(),{ adjustment = null },manual=true)
        return
    }
    if (entries == null) {
        LinearProgressIndicator()
        return
    }
    val byDay = entries.orEmpty().groupBy { it.day }
    val items = byDay[date.toString()].orEmpty().sortedBy { it.time }
    val hours = items.groupBy { it.time.take(2).toIntOrNull() ?: -1 }
    fun shift(n: Long) = choose(when (view) {
        "年" -> date.plusYears(n)
        "月" -> date.plusMonths(n)
        "周" -> date.plusWeeks(n)
        else -> date.plusDays(n)
    })
    val slots = if (view == "时间轴") (-1..23).toList() else listOf(-1)
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ shift(-1) }) { Text("‹") }
            Text(date.toString(), Modifier.weight(1f), fontWeight = FontWeight.Bold)
            TextButton({ shift(1) }) { Text("›") }
            TaskMenu(view, listOf("日","周","月","年","时间轴").map { name -> name to { view = name } })
            TextButton({ choose(today) }) { Text("今天") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                if (view == "年") {
                    val totals = byDay.entries.groupBy { it.key.take(7) }
                    repeat(4) { row ->
                        Row {
                            repeat(3) { column ->
                                val month = first.withMonth(row * 3 + column + 1)
                                val count = totals[month.toString().take(7)].orEmpty().sumOf { it.value.size }
                                Surface(onClick = { choose(month); view = "月" },
                                    modifier = Modifier.weight(1f).padding(4.dp),shape = RoundedCornerShape(16.dp),
                                    color = if (month == first) c.primaryContainer else c.surfaceVariant) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(month.monthValue.toString() + " 月",fontWeight = FontWeight.Bold)
                                        Text("$count 项",fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                } else if (view != "日") {
                Row { "一二三四五六日".forEach { d -> Box(Modifier.weight(1f),contentAlignment = Alignment.Center) { Text(d.toString()) } } }
                repeat(if (view == "月") 6 else 1) { week ->
                    Row {
                        repeat(7) { column ->
                            val d = start.plusDays((week * 7 + column).toLong())
                            val count = byDay[d.toString()].orEmpty().size
                            Column(Modifier.weight(1f).height(42.dp).background(if (date == d) c.primaryContainer else Color.Transparent,
                                RoundedCornerShape(9.dp)).clickable { choose(d); if (view == "月") view = "日" },horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(d.dayOfMonth.toString(),color = if (view == "月" && d.month != date.month) c.outline else c.onSurface)
                                if (count > 0) Box(Modifier.size(6.dp).background(c.primary, RoundedCornerShape(50)))
                            }
                        }
                    }
                }
                }
                Text("长按事项上下拖动调整" + (if (view == "时间轴") "时刻（半小时）" else "计划日") + "，截止时间不变",
                    fontSize = 12.sp,color = c.onSurfaceVariant)
                if (courses == null || exams == null) Text("课表或考试安排待核实", color = c.onSurfaceVariant, fontSize = 13.sp)
                courses.orEmpty().filter { it.optString("date") == date.toString() }.sortedBy { it.optInt("slot") }.forEach {
                    Text("第" + it.getInt("slot") + "节　" + it.getString("name") + "　" + it.optString("room"), color = c.primary)
                }
                exams.orEmpty().filter { it.start?.toLocalDate() == date }.forEach {
                    Text("考试　" + it.start?.toLocalTime() + "　" + it.data.optString("课程名称"), color = c.tertiary)
                }
            }
            if (items.isEmpty()) item { Text("本日没有安排待办", Modifier.padding(16.dp)) }
            for (hour in slots) {
                val entries = if (view == "时间轴") hours[hour].orEmpty() else items
                if (view == "时间轴") item(key = "hour-$hour") {
                    Row(Modifier.fillMaxWidth().height(if (entries.isEmpty()) 54.dp else 28.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(if (hour < 0) "全天" else LocalTime.of(hour,0).toString(), color = c.onSurfaceVariant, fontSize = 13.sp)
                        HorizontalDivider(Modifier.padding(start = 12.dp))
                    }
                }
                items(entries, key = { "${it.index}:${it.doc.itemId}" }) { entry ->
                    val row = entry.doc
                    var delta by remember { mutableFloatStateOf(0f) }
                    val initial = entry.slot?.start ?: runCatching { LocalDateTime.parse(row.optString("start")) }.getOrElse {
                        date.atTime(runCatching { LocalTime.parse(row.optString("time")) }.getOrDefault(LocalTime.of(9,0)))
                    }
                    val target = if (view == "时间轴") initial.plusMinutes((delta/32).toLong() * 30) else initial.plusDays((delta/40).toLong())
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).background(c.surface, RoundedCornerShape(12.dp))
                        .pointerInput(entry, date, view) {
                            detectDragGesturesAfterLongPress(onDragCancel = { delta = 0f }, onDragEnd = {
                                val offset = if (view == "时间轴") Duration.ofMinutes((delta / 32).toLong() * 30)
                                    else Duration.ofDays((delta / 40).toLong())
                                if (entry.slots.isNotEmpty()) adjustment = entry.move(offset)
                                else {
                                    val moved = initial.plus(offset)
                                    val end = runCatching { LocalDateTime.parse(row.optString("end")).plus(offset) }.getOrNull()
                                    update(row.edited("date" to moved.toLocalDate().toString(),"start" to moved.toString(),
                                        "time" to moved.toLocalTime().toString(), "end" to end?.toString()))
                                    choose(moved.toLocalDate())
                                }
                                delta = 0f
                            }) { change, movement -> change.consume(); delta += movement.y / density }
                        }.clickable { edit(row) }.padding(14.dp)) {
                        val label = when {
                            delta != 0f -> target.toString().replace('T',' ')
                            entry.slots.isNotEmpty() -> {
                                val period = entry.slot ?: requireNotNull(row.studyPeriod())
                                "${initial.toLocalTime()}–${period.end.toLocalTime()}"
                            }
                            row.has("start") || row.has("time") -> initial.toLocalTime().toString()
                            else -> "全天"
                        }
                        Text(label,color = c.primary)
                        Text("　" + row.itemTitle,Modifier.weight(1f))
                        if (entry.slots.isNotEmpty()) TextButton({ adjustment = entry.move(Duration.ZERO) }) {
                            Text(if (entry.index < 0) "主时段" else "本机第 ${entry.index + 2} 段")
                        }
                    }
                }
            }
        }
    }
}
