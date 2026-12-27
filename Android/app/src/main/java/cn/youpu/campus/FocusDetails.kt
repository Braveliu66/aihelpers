package cn.youpu.campus

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.*
import kotlin.math.roundToInt

internal fun durationText(ms: Long): String {
    val m = ms / 60000
    return when {
        m >= 60 -> "${m / 60} 小时 ${m % 60} 分"
        m > 0 -> "$m 分钟"
        ms > 0 -> "${(ms / 1000).coerceAtLeast(1)} 秒"
        else -> "0 分钟"
    }
}

internal fun allocationDuration(ms: Long): String {
    val seconds = ms / 1000 % 60
    return durationText(ms) + if (ms >= 60000 && seconds > 0) " $seconds 秒" else ""
}

@Composable
private fun NumberSetting(title: String, value: Int, max: Int, unit: String, change: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        IconButton({ change(value - 1) }, enabled = value > 1, modifier = Modifier.mintPress().semantics { contentDescription = "减少$title" }) { Text("−", fontSize = 22.sp) }
        Text("$value $unit", fontWeight = FontWeight.Bold)
        IconButton({ change(value + 1) }, enabled = value < max, modifier = Modifier.mintPress().semantics { contentDescription = "增加$title" }) { Text("＋", fontSize = 20.sp) }
    }
    Slider(value.toFloat(), { change(it.roundToInt()) }, valueRange = 1f..max.toFloat(),
        modifier = Modifier.fillMaxWidth().height(35.dp).semantics { contentDescription = title })
}

@Composable
internal fun FocusSettings(initial: FocusPrefs, notify: Boolean, exact: Boolean, permissions: () -> Unit, save: (FocusPrefs) -> Unit) {
    var p by remember { mutableStateOf(initial) }
    Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp).mintEnter("专注设置")) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard("运行模式") {
                StudySegments(Mode.entries.map { it.title }, p.mode.title) { title ->
                    p = p.copy(mode = Mode.entries.first { it.title == title })
                }
                StatHint(when (p.mode) {
                    Mode.SINGLE -> "专注后自动休息，休息结束后停止。"
                    Mode.MANUAL -> "每段结束后，等你手动开始下一段。"
                    Mode.GROUP -> "自动交替专注与休息，长休息结束后停止。"
                })
            }
            StatCard("时长与目标") {
                NumberSetting("专注", p.focus, 180, "分钟") { p = p.copy(focus = it) }
                NumberSetting("短休息", p.short, 60, "分钟") { p = p.copy(short = it) }
                NumberSetting("长休息", p.long, 120, "分钟") { p = p.copy(long = it) }
                NumberSetting("长休息间隔", p.every, 12, "轮") { p = p.copy(every = it) }
                NumberSetting("每日目标", p.goal, 24, "个") { p = p.copy(goal = it) }
                StatHint("修改时长从下一阶段生效。")
            }
            StatCard("到点提醒") {
                StudySegments(Alert.entries.map { it.title }, p.alert.title) { title ->
                    p = p.copy(alert = Alert.entries.first { it.title == title })
                }
                StatHint("提醒遵循系统通知渠道和免打扰设置。")
                if (!notify || !exact) TextButton(permissions) { Text(if (!notify) "允许发送通知 ›" else "开启准时提醒 ›") }
                HorizontalDivider(thickness = .5.dp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("专注时保持屏幕常亮", Modifier.weight(1f))
                    Switch(p.awake, { p = p.copy(awake = it) })
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        Button({ save(p) }, Modifier.padding(vertical = 8.dp).fillMaxWidth().heightIn(min = 52.dp).mintPress()) {
            Text("保存设置")
        }
    }
}

@Composable
internal fun FocusStats(records: List<FocusRecord>, journal: JournalSession?, edit: (FocusRecord) -> Unit,
    remove: (Long) -> Unit) {
    val c = MaterialTheme.colorScheme
    val zone = ZoneId.systemDefault()
    val today = localToday(zone)
    val days = remember(records, zone) { totals(records, zone) }
    var epoch by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val selected = LocalDate.ofEpochDay(epoch)
    val month = YearMonth.from(selected)
    var delete by remember { mutableStateOf<Long?>(null) }
    val recent = (6 downTo 0).map { today.minusDays(it.toLong()) }
    val peak = recent.maxOf { days[it]?.ms ?: 0L }.coerceAtLeast(1L)
    val streak = generateSequence(if (days[today] != null) today else today.minusDays(1)) { it.minusDays(1) }
        .takeWhile { days[it] != null }.count()
    val items = remember(records, selected, zone) {
        val start = selected.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = selected.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        records.filter { r -> r.end in start until end || r.spans.any { it.start < end && it.start + it.ms > start } }
    }
    LazyColumn(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 16.dp).mintEnter("专注统计"),
        verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Column(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(22.dp)).padding(18.dp)) {
                Text("累计专注    ·    连续 $streak 天", color = c.primary, fontWeight = FontWeight.SemiBold)
                Text(durationText(records.sumOf { it.ms }), fontSize = 31.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
                Text("最近七天", fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.Bottom) {
                    recent.forEach { date ->
                        val ms = days[date]?.ms ?: 0
                        Column(Modifier.weight(1f).mintPress().clickable { epoch = date.toEpochDay() }
                            .semantics { contentDescription = "$date 专注" + durationText(ms) },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (ms == 0L) "–" else "${ms / 60000}分", fontSize = 11.sp)
                            val height by animateDpAsState((4 + 65f * ms / peak).dp)
                            Box(Modifier.width(18.dp).height(height).background(c.primary.copy(
                                alpha = if (ms == 0L) .14f else if (selected == date) 1f else .6f), CircleShape))
                            Text(if (date == today) "今天" else "${date.dayOfMonth}", fontSize = 12.sp,
                                color = if (selected == date) c.primary else c.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(22.dp)).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ epoch = selected.minusMonths(1).toEpochDay() }) { Text("上月") }
                    Text("${month.year} 年 ${month.monthValue} 月", Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontWeight = FontWeight.Bold)
                    TextButton({ epoch = minOf(today, selected.plusMonths(1)).toEpochDay() },
                        enabled = month < YearMonth.from(today)) { Text("下月") }
                }
                Row {
                    "一二三四五六日".forEach { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(it.toString(), color = c.onSurfaceVariant, fontSize = 12.sp)
                    } }
                }
                val offset = month.atDay(1).dayOfWeek.value - 1
                repeat((offset + month.lengthOfMonth() + 6) / 7) { week ->
                    Row {
                        repeat(7) { i ->
                            val d = week * 7 + i - offset + 1
                            Box(Modifier.weight(1f).padding(2.dp).heightIn(min = 36.dp), contentAlignment = Alignment.Center) {
                                if (d in 1..month.lengthOfMonth()) {
                                    val date = month.atDay(d)
                                    val ms = days[date]?.ms ?: 0L
                                    val shape = RoundedCornerShape(10.dp)
                                    val tint = if (ms == 0L) c.surfaceVariant else c.primary.copy(alpha = .14f + .28f * (ms / 7200000f).coerceAtMost(1f))
                                    Box(Modifier.fillMaxWidth().heightIn(min = 36.dp).mintPress().clip(shape).background(tint)
                                        .then(if (date == selected) Modifier.border(2.dp, c.primary, shape) else Modifier)
                                        .clickable(enabled = date <= today) { epoch = date.toEpochDay() }
                                        .semantics { contentDescription = "$date 专注" + durationText(ms) }, contentAlignment = Alignment.Center) {
                                        Text("$d", color = if (date > today) c.onSurface.copy(alpha = .4f) else c.onSurface, fontSize = 14.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            val total = days[selected] ?: DayTotal()
            Text("${selected.monthValue} 月 ${selected.dayOfMonth} 日    ·    ${durationText(total.ms)}    ·    ${total.count} 个番茄",
                fontWeight = FontWeight.Bold)
            if (items.isEmpty()) Text("这一天还没有专注记录", Modifier.padding(vertical = 16.dp), color = c.onSurfaceVariant)
        }
        items(items, key = { it.id }) { record ->
            val start = record.spans.first().start
            val cross = Instant.ofEpochMilli(start).atZone(zone).toLocalDate() != Instant.ofEpochMilli(record.end).atZone(zone).toLocalDate()
            Row(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(18.dp)).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(timeText(start) + " — " + timeText(record.end) + if (cross) " · 跨日" else "")
                    Text("全程 " + durationText(record.ms) + if (record.complete) " · 已完成" else " · 提前结束",
                        fontSize = 14.sp, color = c.onSurfaceVariant)
                    if (journal != null) {
                        val left by produceState<Long?>(null,journal,journal.version,record) {
                            journal.attempt { value = record.unassignedMs(journal.read { focusMinutes(record.id) }) }
                        }
                        TextButton({ edit(record) },enabled=!journal.writing) {
                            Text("补记或纠正" + (left?.let { " · 未分配 " + allocationDuration(it) } ?: ""))
                        }
                    }
                }
                TextButton({ delete = record.id },enabled=journal?.writing != true) { Text("删除", color = c.error) }
            }
        }
        if (records.isNotEmpty()) item { TextButton({ delete = 0 },enabled=journal?.writing != true) { Text("清空本人历史", color = c.error) } }
    }
    delete?.let { id ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text(if (id == 0L) "清空本人全部专注记录？" else "删除本次专注？") },
            text = { Text("删除后无法恢复，统计和时间分配会同步更新。单独记录的待办进度会保留。") },
            confirmButton = { TextButton({ remove(id); delete = null }) { Text("确认删除", color = c.error) } },
            dismissButton = { TextButton({ delete = null }) { Text("取消") } })
    }
}
