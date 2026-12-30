package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SchoolChallenge(model: CampusModel) {
    var code by remember { mutableStateOf("") }
    BackHandler { model.leaveSchool() }
    val title = when (model.stage) {
        "queued" -> "教务排队中 · 第 ${model.queuePosition} 位"
        "login" -> loginProgress(model.loginStep)
        "portal", "schedule_failed", "ready" -> "学校门户已登录，正在进入问小懂"
        "choose" -> "选择验证方式"
        "selected" -> "核对用户名"
        "code" -> "填写验证码"
        "failed" -> "登录未完成"
        "opening" -> "正在进入学校门户"
        else -> "正在验证教务身份"
    }
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(12.dp))
    if (model.hint.isNotBlank()) {
        Text("校方用户名", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(model.hint, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))
    }
    val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp).mintPress()
    when {
        model.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
        model.error != null -> {
            Text(model.error.orEmpty(), color = MaterialTheme.colorScheme.error)
            if (model.stage != "failed") TextButton({ model.advance() }) { Text("重新检查状态") }
        }
        model.stage == "choose" -> {
            Text("选择后先核对校方回显的用户名，再获取验证码。")
            Spacer(Modifier.height(20.dp))
            Button({ model.advance("sms") }, wide) { Text("短信验证码") }
            Spacer(Modifier.height(12.dp))
            OutlinedButton({ model.advance("app") }, wide) { Text("哈工大 App 验证码") }
        }
        model.stage == "selected" -> Button({ model.advance("send") }, wide) { Text("获取验证码") }
        model.stage == "code" -> {
            if (model.codeRejected) {
                Text("校方提示验证码错误，请核对最新验证码。",color = MaterialTheme.colorScheme.error)
                TextButton({ code = ""; model.advance("send") }) { Text("倒计时结束后重新获取") }
            }
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
                label = { Text("6 位验证码") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            Spacer(Modifier.height(16.dp))
            Button({ model.advance("submit", code); code = "" }, wide, enabled = code.length == 6) { Text("验证并登录") }
        }
    }
    Spacer(Modifier.height(16.dp))
    TextButton(model::leaveSchool, wide) {
        Text(if (model.academic) "稍后验证" else if (model.busy) "取消登录" else "返回登录")
    }
}

private val weekdays = "一二三四五六日"

@Composable
fun ScheduleScreen(model: CampusModel, back: () -> Unit) {
    val weeks = model.weeks
    if (weeks.isEmpty()) return
    val current = weeks.indexOfFirst { it.number == model.currentWeek }.coerceAtLeast(0)
    // 同学期内由 HorizontalPager 的周次键保持位置，换学期才回到当前周。
    val pager = key(weeks.first().term) { rememberPagerState(initialPage = current) { weeks.size } }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val page = pager.currentPage.coerceIn(weeks.indices)
    val week = weeks[page]
    var picking by remember { mutableStateOf(false) }
    var selectedSlot by remember(week.term,week.number) { mutableStateOf<Pair<Int,Int>?>(null) }
    val details = selectedSlot?.let { week.at(it.first,it.second) }.orEmpty()
    val context = LocalContext.current
    val owner = model.reader
    val times = remember(owner) { (1..6).associateWith { slot -> owner?.let { classTimes(context, it, slot) } } }
    val now by produceState(LocalDateTime.now(ZoneId.of("Asia/Shanghai"))) {
        while (true) {
            delay((60 - value.second) * 1000L)
            value = LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
        }
    }
    val today = weeks[current].onDate(now.toLocalDate())
    val day = if (today != null) now.dayOfWeek.value else 0
    val next = nextCourseSlot(today, times, now.toLocalTime())
    val currentPeriod = if (today != null) currentSlotProgress(times, now.toLocalTime()) else null
    val large = LocalDensity.current.fontScale >= 1.25f
    var agenda by rememberSaveable(large) { mutableStateOf(large) }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
        MintTopBar("课表", back) {
            if (current != page) TextButton({ scope.launch { pager.scrollToPage(current) } }) {
                Text(if (today == null) "回默认周" else "回本周")
            }
            MintIcon(if (agenda) R.drawable.mint_grid_on else R.drawable.mint_list_checks,
                if (agenda) "切换到周课表" else "切换到课程列表") { agenda = !agenda }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
            SyncStatus(model)
            model.error?.let { Text(it, color = colors.error) }
            if (model.busy && !model.restoring) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 44.dp).mintPress().clickable { picking = true },
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("第 ${week.number} 周", fontWeight = FontWeight.Bold, fontSize = 21.sp)
                    Glyph(R.drawable.mint_chevron_down, "选择教学周", size = 17)
                    val label = roomWeekTitle(week.number, week.dates)
                    if (week.range != null && !large) Text(label.substringBefore(" · "), Modifier.padding(start = 8.dp),
                        color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 17.sp)
                }
                Row(Modifier.clip(CircleShape).background(colors.surface.copy(alpha = .9f))) {
                    for (step in listOf(-1, 1)) {
                        val enabled = page + step in weeks.indices
                        IconButton({ scope.launch { pager.animateScrollToPage(page + step) } },
                            Modifier.size(44.dp).mintPress(), enabled = enabled) {
                            Glyph(if (step < 0) R.drawable.mint_chevron_left else R.drawable.mint_chevron_right,
                                if (step < 0) "上一周" else "下一周",
                                colors.onSurface.copy(alpha = if (enabled) 1f else .25f), 18)
                        }
                    }
                }
            }
            if (!agenda) Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("节次", Modifier.width(36.dp), textAlign = TextAlign.Center, color = colors.onSurfaceVariant, fontSize = 12.sp)
                weekdays.forEachIndexed { i, label ->
                    val selected = page == current && i + 1 == day
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("周$label", color = if (selected) colors.primary else colors.onSurfaceVariant, fontSize = 12.sp)
                        week.dates.getOrNull(i)?.let { date ->
                            Box(Modifier.size(30.dp).background(if (selected) colors.primary else Color.Transparent, CircleShape),
                                contentAlignment = Alignment.Center) {
                                Text(date.substringAfter('/').removePrefix("0"), fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp, color = if (selected) colors.onPrimary else colors.onSurface)
                            }
                        }
                    }
                }
            }
            HorizontalPager(pager, Modifier.weight(1f), key = { weeks[it].number }) { index ->
                val selected = weeks[index]
                val todayColumn = if (index == current) day else 0
                if (agenda) WeekAgenda(selected, todayColumn, times, currentPeriod, next) { selectedSlot = it }
                else BoxWithConstraints(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)).background(colors.surface)) {
                    val rowHeight = (maxHeight / 6).coerceAtLeast(82.dp * LocalDensity.current.fontScale)
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        for (slot in 1..6) {
                            HorizontalDivider(color = colors.onSurface.copy(alpha = .06f))
                            Row(Modifier.fillMaxWidth().height(rowHeight - 1.dp)) {
                                Column(Modifier.width(36.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center) {
                                    Text("$slot", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    val time = times[slot]
                                    Text(if (time != null) "${time.first}\n${time.second}" else "${slot * 2 - 1}–${slot * 2}节",
                                        fontSize = 10.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant)
                                }
                                for (d in 1..7) {
                                    val active = todayColumn == d
                                    val lessons = selected.at(d, slot)
                                    Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 1.5.dp)
                                        .background(if (active) colors.primaryContainer else Color.Transparent)
                                        .padding(vertical = 2.dp)) {
                                        if (lessons.isNotEmpty()) CourseTile(lessons, active && next == slot) { selectedSlot = d to slot }
                                        if (active && currentPeriod != null && currentPeriod.first == slot) {
                                            val ink = if (lessons.isNotEmpty() && next == slot) colors.onPrimary else colors.primary
                                            Canvas(Modifier.fillMaxSize()) {
                                                val y = (size.height - 6.dp.toPx()) * currentPeriod.second + 3.dp.toPx()
                                                drawCircle(ink, 2.5.dp.toPx(), Offset(3.dp.toPx(), y))
                                                drawLine(ink.copy(alpha = .6f), Offset(3.dp.toPx(), y), Offset(size.width, y), 1.dp.toPx())
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (selected.lessons.isEmpty()) Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(16.dp),
                        color = colors.primaryContainer) { Text("本周无课程安排", Modifier.padding(16.dp)) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("共 ${week.lessons.size} 次课 · 教务核实 ${week.checked}", Modifier.weight(1f),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                TextButton(model::refreshSchedule, enabled = !model.busy) { Text("刷新") }
            }
        }
    }
    if (picking) AcademicSheet("选择教学周", { picking = false }) {
        Text("${week.term} · 威海", color = colors.onSurfaceVariant)
        weeks.indices.chunked(3).forEach { group ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                group.forEach { i ->
                    val item = weeks[i]
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .background(if (i == page) colors.primary else colors.onSurface.copy(alpha = .06f))
                        .mintPress().clickable { picking = false; scope.launch { pager.scrollToPage(i) } }
                        .padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("第${item.number}周", fontWeight = FontWeight.Bold, color = if (i == page) colors.onPrimary else colors.onSurface)
                        item.range?.let { Text(it, fontSize = 11.sp, color = if (i == page) colors.onPrimary else colors.onSurfaceVariant) }
                    }
                }
                repeat(3 - group.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    if (details.isNotEmpty()) {
        val entry = details.first()
        val time = times[entry.slot]?.let { " · ${it.first}–${it.second}" }.orEmpty()
        AcademicSheet("${week.dates.getOrNull(entry.day - 1).orEmpty()} 周${weekdays[entry.day - 1]}", { selectedSlot = null }) {
            Text("第${entry.slot * 2 - 1}–${entry.slot * 2}节$time", color = colors.onSurfaceVariant)
            details.forEach { lesson ->
                val (bg, tint) = academicTone(lesson.name.hashCode())
                Text(lesson.name, Modifier.fillMaxWidth().background(bg, RoundedCornerShape(16.dp)).padding(16.dp),
                    color = tint, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                LessonInfo(R.drawable.mint_map_pin, lesson.room.ifBlank { "地点未提供" })
                LessonInfo(R.drawable.mint_user_round, lesson.teacher.ifBlank { "教师未提供" })
            }
        }
    }
}

@Composable
private fun WeekAgenda(
    week: Week, today: Int, times: Map<Int, Pair<LocalTime, LocalTime>?>, current: Pair<Int, Float>?,
    next: Int?, select: (Pair<Int, Int>) -> Unit
) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (week.lessons.isEmpty()) Text("本周无课程安排", color = c.onSurfaceVariant)
        for (day in 1..7) {
            val slots = week.lessons.filter { it.day == day }.groupBy { it.slot }.toSortedMap()
            if (slots.isEmpty()) continue
            val date = week.dates.getOrNull(day - 1).orEmpty()
            Text("周${weekdays[day - 1]}   $date" + if (today == day) "  ·  今天" else "",
                Modifier.padding(top = 6.dp), fontWeight = FontWeight.Bold,
                color = if (today == day) c.primary else c.onSurfaceVariant)
            for ((slot, lessons) in slots) {
                val progress = current?.takeIf { today == day && slot == it.first }?.second
                val focused = today == day && (slot == next || progress != null)
                val time = times[slot]?.let { "${it.first} – ${it.second}" } ?: "第${slot * 2 - 1}–${slot * 2}节"
                Surface({ select(day to slot) }, Modifier.fillMaxWidth().mintPress(), shape = RoundedCornerShape(18.dp),
                    color = if (focused) c.primaryContainer else c.surface) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(time + when { progress != null -> "  ·  上课中"; focused -> "  ·  下一节"; else -> "" },
                            color = if (focused) c.primary else c.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                        lessons.forEach { lesson ->
                            Text(lesson.name, style = MaterialTheme.typography.titleMedium)
                            if (lesson.room.isNotBlank()) LessonInfo(R.drawable.mint_map_pin, lesson.room)
                        }
                        if (progress != null) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun LessonInfo(icon: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text)
    }
}

@Composable
private fun CourseTile(lessons: List<Lesson>, active: Boolean, show: () -> Unit) {
    val lesson = lessons.first()
    val c = MaterialTheme.colorScheme
    val (bg, tint) = if (active) c.primary to c.onPrimary else academicTone(lesson.name.hashCode())
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(bg).mintPress()
        .clickable(onClick = show).padding(horizontal = 1.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(lesson.name, Modifier.padding(horizontal = 1.dp), color = tint, fontWeight = FontWeight.Bold,
            fontSize = 13.sp, lineHeight = 16.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
        val extra = if (lessons.size > 1) "共${lessons.size}门" else lesson.room
        if (extra.isNotEmpty()) Text(extra, Modifier.padding(top = 4.dp), color = tint, fontSize = 10.sp, lineHeight = 12.sp,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun SyncStatus(model: CampusModel) {
    model.collecting?.let { label ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("正在同步 · $label", Modifier.weight(1f))
            TextButton(model::leaveSchool) { Text("停止同步") }
        }
    }
    model.collectionNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (model.weeks.isNotEmpty()) model.scheduleMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}
