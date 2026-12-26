package cn.youpu.campus

import androidx.activity.compose.BackHandler
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import androidx.compose.ui.platform.LocalContext
import java.time.ZoneId

@Composable
internal fun localToday(zone: ZoneId = ZoneId.systemDefault()): LocalDate {
    var today by remember(zone) { mutableStateOf(LocalDate.now(zone)) }
    LaunchedEffect(zone) {
        while (true) {
            today = LocalDate.now(zone)
            val midnight = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            delay((midnight - System.currentTimeMillis()).coerceAtLeast(1L))
        }
    }
    return today
}

@Composable
private fun AddTaskButton(add: () -> Unit) {
    IconButton(add, Modifier.size(42.dp).mintPress()) {
        Box(Modifier.size(31.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center) {
            Glyph(R.drawable.mint_plus, "新增待办", size = 21)
        }
    }
}

@Composable
internal fun TaskPanel(session: JournalSession, day: LocalDate, more: () -> Unit): Unit = key(session) {
    var rows by remember { mutableStateOf<List<LocalTask>?>(null) }
    var count by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<LocalTask?>(null) }
    var completed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(session.version, day) {
        session.attempt {
            val (total, preview) = session.read {
                val pending = pendingCount(day)
                pending to if (pending == 0) emptyList() else today(day, minOf(3, pending))
            }
            count = total
            // 写入成功后再播放勾选和收拢，离开页面不会取消存储操作。
            if (completed != null && android.animation.ValueAnimator.areAnimatorsEnabled()) delay(440)
            rows = preview
        }
        completed = null
    }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).mintPress().clickable(onClick = more).heightIn(min = 42.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("今日待办", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                if (rows != null) Box(Modifier.background(c.primaryContainer, CircleShape)
                    .sizeIn(minWidth = 20.dp, minHeight = 20.dp).padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center) {
                    Text("$count", color = c.primary, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                Glyph(R.drawable.mint_chevron_right, tint = c.onSurfaceVariant, size = 14)
            }
            AddTaskButton { editing = LocalTask("", "", day) }
        }
        if (rows?.isEmpty() == true) Text("今天没有未完成的待办", Modifier.fillMaxWidth()
            .clickable(onClick = more).padding(vertical = 13.dp), color = c.onSurfaceVariant, fontSize = 14.sp)
        rows.orEmpty().forEachIndexed { i, task ->
            key(task.id) {
                val done = completed == task.id
                AnimatedVisibility(!done, enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically(tween(210, 210)) + fadeOut(tween(180, 210))) {
                    Column {
                        if (i > 0) TaskDivider()
                        TaskRow(session, task, day, preview = true, done = done, enabled = completed == null,
                            checked = { completed = task.id }) { editing = task }
                    }
                }
            }
        }
    }
    editing?.let { TaskEditor(session, it, day) { editing = null } }
}

@Composable
private fun TaskDivider() {
    HorizontalDivider(Modifier.padding(start = 33.dp), thickness = .5.dp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f))
}

@Composable
private fun TaskCheck(title: String, done: Boolean, enabled: Boolean, toggle: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    val fill by animateFloatAsState(if (done) 1f else 0f, tween(175))
    val stroke = if (isSystemInDarkTheme()) Color(0xFFB3BEC0) else Color(0xFFAFBBBE)
    Box(Modifier.width(33.dp).heightIn(min = 46.dp).mintPress()
        .toggleable(done, enabled = enabled, role = Role.Checkbox, onValueChange = toggle)
        .semantics { contentDescription = (if (done) "恢复" else "完成") + title }, contentAlignment = Alignment.CenterStart) {
        Canvas(Modifier.size(21.dp)) {
            val radius = size.minDimension / 2
            drawCircle(lerp(stroke, c.primary, fill), radius - .8.dp.toPx(), style = Stroke(1.6.dp.toPx()))
            if (fill > 0f) {
                drawCircle(c.primary, radius * fill)
                val a = Offset(.46f * radius, radius)
                val b = Offset(.86f * radius, 1.39f * radius)
                val d = Offset(1.55f * radius, .64f * radius)
                val w = 1.9.dp.toPx()
                drawLine(c.onPrimary, a, a + (b - a) * (fill * 3).coerceAtMost(1f), w, StrokeCap.Round)
                if (fill > .33f) drawLine(c.onPrimary, b, b + (d - b) * ((fill - .33f) / .67f), w, StrokeCap.Round)
            }
        }
    }
}

internal fun taskDeadlineLabel(time: LocalDateTime, today: LocalDate): String {
    val format = when {
        time.toLocalDate() == today -> "HH:mm"
        time.year == today.year -> "M/d HH:mm"
        else -> "yyyy/M/d HH:mm"
    }
    return time.format(DateTimeFormatter.ofPattern(format, java.util.Locale.ROOT))
}

@Composable
private fun TaskRow(session: JournalSession, task: LocalTask, today: LocalDate, archived: Boolean = false,
                    preview: Boolean = false, done: Boolean = task.finished != null, enabled: Boolean = true,
                    checked: () -> Unit = {}, edit: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (!archived) TaskCheck(task.title, done, enabled && !session.writing) { value ->
            session.write({ checkTask(task, value) }) { checked() }
        }
        Row(Modifier.weight(1f).heightIn(min = 46.dp).clickable(enabled = enabled && !archived, onClick = edit)
            .padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(task.title, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp,
                maxLines = if (preview) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                color = if (done) c.onSurfaceVariant else c.onSurface,
                textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None)
            task.deadline?.let { due ->
                val time = Instant.ofEpochMilli(due).atZone(ZoneId.systemDefault()).toLocalDateTime()
                val label = taskDeadlineLabel(time, today)
                val threshold = due - 3 * 3_600_000L
                val soon by produceState(threshold <= System.currentTimeMillis(), threshold) {
                    value = threshold <= System.currentTimeMillis()
                    if (!value) {
                        delay(threshold - System.currentTimeMillis())
                        value = true
                    }
                }
                val orange = if (isSystemInDarkTheme()) Color(0xFFFFA44C) else Color(0xFFC44A00)
                Text(label, Modifier.padding(start = 8.dp).clearAndSetSemantics { contentDescription = "截止 $label" },
                    fontSize = 12.sp, color = if (soon && !done && !archived) orange else c.onSurfaceVariant)
            }
        }
        if (archived) TextButton({ session.write({ trashTask(task, false) }) }, enabled = !session.writing) { Text("恢复") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskEditor(session: JournalSession, task: LocalTask, today: LocalDate,
                       created: (LocalDate) -> Unit = {}, close: () -> Unit) {
    var title by remember { mutableStateOf(task.title) }
    var date by remember { mutableStateOf(task.date) }
    val create = task.id.isEmpty()
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    var deadline by remember { mutableStateOf(task.deadline?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }) }
    val focus = remember { FocusRequester() }
    val valid = title.isNotBlank() && !session.writing
    fun save() {
        if (!valid) return
        val due = deadline?.atZone(zone)?.toInstant()?.toEpochMilli()
        val plan = date
        val text = title
        session.write({ if (create) add(text, plan, deadline = due) else rename(task, text, due) }) {
            if (create) created(plan)
            close()
        }
    }
    fun chooseDay(initial: LocalDate, pick: (LocalDate) -> Unit) {
        DatePickerDialog(context, { _, year, month, day -> pick(LocalDate.of(year, month + 1, day)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (create) "新增待办" else "编辑待办", Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text(if (session.owner == GUEST) "仅本次体验保留" else "仅存本机", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            TextField(title, { title = it.take(100) }, Modifier.fillMaxWidth().focusRequester(focus)
                .semantics { contentDescription = "待办内容" },
                singleLine = true, placeholder = { Text("准备做什么？") }, shape = RoundedCornerShape(15.dp),
                colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent, focusedContainerColor = MaterialTheme.colorScheme.background,
                    unfocusedContainerColor = MaterialTheme.colorScheme.background),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }))
            LaunchedEffect(Unit) { focus.requestFocus() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("计划日期", Modifier.weight(1f))
                val label = if (date == today) "今天" else date.toString()
                if (create) TextButton({ chooseDay(date) { date = it } }) { Text(label) }
                else Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text("截止时间")
                val initial = deadline ?: date.atTime(18, 0)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (deadline != null) TextButton({ chooseDay(initial.toLocalDate()) { due ->
                        deadline = due.atTime(initial.toLocalTime())
                    } }) { Text(if (initial.toLocalDate() == today) "今天" else initial.toLocalDate().toString()) }
                    TextButton({
                        TimePickerDialog(context, { _, hour, minute ->
                            deadline = initial.toLocalDate().atTime(hour, minute)
                        }, initial.hour, initial.minute, true).show()
                    }) { Text(deadline?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "可选") }
                    if (deadline != null) TextButton({ deadline = null }) { Text("清除") }
                }
            }
            Button(::save, Modifier.fillMaxWidth().heightIn(min = 50.dp).mintPress(), enabled = valid) {
                Text(if (!create) "保存" else if (date == today) "添加到今天" else "添加待办")
            }
            if (!create) TextButton({ session.write({ trashTask(task, true) }) { close() } },
                Modifier.align(Alignment.CenterHorizontally), enabled = !session.writing) {
                Text("移入回收站", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun TaskScreen(session: JournalSession, close: () -> Unit) {
    BackHandler { close() }
    val day = localToday()
    val tabs = listOf("今天", "未来", "已完成", "回收站")
    var tab by rememberSaveable { mutableStateOf(tabs.first()) }
    var editing by remember { mutableStateOf<LocalTask?>(null) }
    var rows by remember(tab, day) { mutableStateOf<List<LocalTask>?>(null) }
    LaunchedEffect(tab, day, session.version) {
        session.attempt { rows = session.read {
            when (tab) {
                "今天" -> today(day)
                "未来" -> upcoming(day)
                "已完成" -> finishedTasks()
                else -> { purge(); removedTasks() }
            }
        } }
    }
    val c = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = c.background) {
        Column(Modifier.safeDrawingPadding()) {
            MintTopBar("待办清单", close) {
                AddTaskButton { editing = LocalTask("", "", if (tab == "未来") day.plusDays(1) else day) }
            }
            Box(Modifier.padding(horizontal = 16.dp)) { StudySegments(tabs, tab) { tab = it } }
            key(tab) {
                LazyColumn(Modifier.fillMaxSize().mintEnter(tab), contentPadding = PaddingValues(16.dp)) {
                    if (tab == "回收站") item { Text("删除后保留 30 天", color = c.onSurfaceVariant, fontSize = 13.sp) }
                    if (rows?.isEmpty() == true) item {
                        Text("暂无待办", Modifier.padding(vertical = 24.dp), color = c.onSurfaceVariant)
                    }
                    rows.orEmpty().groupBy { task ->
                        when (tab) {
                            "已完成" -> Instant.ofEpochMilli(task.finished!!).atZone(ZoneId.systemDefault()).toLocalDate()
                            else -> task.date
                        }
                    }.forEach { (date, tasks) ->
                        item(key = "day-$date") {
                            val label = when {
                                date == day -> "今天"
                                date == day.plusDays(1) -> "明天"
                                date.year == day.year -> "${date.monthValue} 月 ${date.dayOfMonth} 日"
                                else -> date.toString()
                            }
                            Text(label + if (date < day && tab == "今天") " · 未完成" else "",
                                Modifier.padding(start = 4.dp, top = 12.dp, bottom = 8.dp), fontWeight = FontWeight.Bold)
                        }
                        itemsIndexed(tasks, key = { _, task -> task.id }) { i, task ->
                            val top = if (i == 0) 19.dp else 0.dp
                            val bottom = if (i == tasks.lastIndex) 19.dp else 0.dp
                            Column(Modifier.animateItem().background(c.surface, RoundedCornerShape(top, top, bottom, bottom))
                                .padding(horizontal = 16.dp, vertical = 3.dp)) {
                                if (i > 0) TaskDivider()
                                TaskRow(session, task, day, archived = tab == "回收站") { editing = task }
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { task ->
        TaskEditor(session, task, day, created = { tab = if (it > day) "未来" else "今天" }) { editing = null }
    }
}
