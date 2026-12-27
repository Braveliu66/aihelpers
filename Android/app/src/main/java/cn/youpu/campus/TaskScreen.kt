package cn.youpu.campus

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
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import org.json.JSONObject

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
internal fun TaskPanel(session: JournalSession, model: CampusModel, day: LocalDate, wide: Boolean, preview: Pair<Int, List<LocalTask>>?,
                       more: () -> Unit): Unit = key(session) {
    var rows by remember { mutableStateOf(preview?.second) }
    val count = preview?.first ?: 0
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var docs by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var completed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(preview) {
        // 写入成功后再播放勾选和收拢，离开页面不会取消存储操作。
        if (completed != null && android.animation.ValueAnimator.areAnimatorsEnabled()) delay(440)
        rows = preview?.second
        completed = null
    }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).mintPress().clickable(onClick = more).heightIn(min = 42.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("接下来", fontSize = if (wide) 18.sp else 15.sp, fontWeight = FontWeight.Bold)
                if (rows != null) Box(Modifier.background(c.primaryContainer, CircleShape)
                    .sizeIn(minWidth = 20.dp, minHeight = 20.dp).padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center) {
                    Text("$count", color = c.primary, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                if (wide) Glyph(R.drawable.mint_chevron_right, tint = c.onSurfaceVariant, size = 14)
            }
            AddTaskButton { creating = true }
        }
        if (rows?.isEmpty() == true) Text("暂时没有可做事项", Modifier.fillMaxWidth()
            .clickable(onClick = more).padding(vertical = 13.dp), color = c.onSurfaceVariant, fontSize = 14.sp)
        rows.orEmpty().take(if (wide) 3 else 1).forEachIndexed { i, task ->
            key(task.id) {
                val done = completed == task.id
                AnimatedVisibility(!done, enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically(tween(210, 210)) + fadeOut(tween(180, 210))) {
                    Column {
                        if (i > 0) TaskDivider()
                        TaskRow(session, task, day, wide, done, enabled = completed == null,
                            checked = { completed = task.id }) { editing = task.id }
                    }
                }
            }
        }
    }
    if (creating) TaskEditor(session, day) { creating = false }
    LaunchedEffect(editing) {
        if (editing == null) docs = emptyList() else session.attempt { docs = session.read { taskDocs() } }
    }
    docs.find { it.itemId == editing }?.let { original ->
        val academic = model.takeIf {
            session.owner != GUEST && it.reader == session.owner && it.academic && !it.preview
        }
        TaskDetailView(session, academic, original, docs, { editing = null }) { changes ->
            session.write({
                val current = taskDocs().associateBy { it.itemId }
                if (changes.any { change ->
                    !taskSame(current[change.itemId],docs.find { it.itemId == change.itemId })
                }) throw JournalConflict()
                saveDocs(changes)
            }) { editing = null }
        }
    }
}

@Composable
private fun TaskDivider() {
    HorizontalDivider(Modifier.padding(start = 33.dp), thickness = .5.dp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f))
}

@Composable
internal fun TaskCheck(title: String, done: Boolean, enabled: Boolean,
                       action: String = if (done) "恢复" else "完成", toggle: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    val fill by animateFloatAsState(if (done) 1f else 0f, tween(175))
    val stroke = if (isSystemInDarkTheme()) Color(0xFFB3BEC0) else Color(0xFFAFBBBE)
    Box(Modifier.width(33.dp).heightIn(min = 46.dp).mintPress()
        .toggleable(done, enabled = enabled, role = Role.Checkbox, onValueChange = toggle)
        .semantics { contentDescription = action + title }, contentAlignment = Alignment.CenterStart) {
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
private fun TaskRow(session: JournalSession, task: LocalTask, today: LocalDate, wide: Boolean,
                    done: Boolean, enabled: Boolean,
                    checked: () -> Unit = {}, edit: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TaskCheck(task.title, done, enabled && !session.writing) { value ->
            session.write({ checkTask(task, value) }) { checked() }
        }
        Row(Modifier.weight(1f).heightIn(min = 46.dp).clickable(enabled = enabled, onClick = edit)
            .padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(task.title, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp,
                maxLines = if (wide) 1 else 2, overflow = TextOverflow.Ellipsis,
                color = if (done) c.onSurfaceVariant else c.onSurface,
                textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None)
            if (wide) task.deadline?.let { due ->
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
                    fontSize = 12.sp, color = if (soon && !done) orange else c.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskEditor(session: JournalSession, today: LocalDate, close: () -> Unit) {
    var title by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(today) }
    val context = LocalContext.current
    var deadline by remember { mutableStateOf<LocalDateTime?>(null) }
    val focus = remember { FocusRequester() }
    val valid = title.isNotBlank() && !session.writing
    fun save() {
        if (!valid) return
        val due = deadline
        val plan = date
        val text = title
        session.write({
            val folders = taskDocs().filter { it.isFolder && !it.inBin }
            val item = quickTask(text, folders, today=today)
            if (item.itemTitle.isBlank()) item.put("title",text.trim())
            if (plan != today) item.put("date",plan.toString())
            if (due != null) item.put("deadline",due.toString())
            saveDocs(listOf(item))
        }) { close() }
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
                Text("新增待办", Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                if (session.owner == GUEST) Text("仅本次体验保留", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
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
                TextButton({ chooseDay(date) { date = it } }) { Text(label) }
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
                Text("添加待办")
            }
        }
    }
}

@Composable
internal fun TaskScreen(session: JournalSession, model: CampusModel?, close: () -> Unit) {
    key(session) { TaskWorkspace(session, model, close) }
}
