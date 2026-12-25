package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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
internal fun TaskPanel(session: JournalSession, day: LocalDate, more: () -> Unit) {
    var rows by remember(session) { mutableStateOf<List<LocalTask>?>(null) }
    var editing by remember(session) { mutableStateOf<LocalTask?>(null) }
    LaunchedEffect(session,session.version,day) {
        session.attempt { rows = session.read { today(day, 6) } }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("今日待办  ›", Modifier.weight(1f).clickable(onClick = more).padding(vertical = 12.dp),
            fontWeight = FontWeight.Bold)
        IconButton({ editing = LocalTask("", "", day) }) { Glyph(R.drawable.ic_plus, "新增待办") }
    }
    rows?.let { tasks ->
        if (tasks.isEmpty()) Text("暂无待办，点右上角 ＋ 添加", Modifier.padding(bottom = 12.dp),fontSize = 14.sp)
        tasks.take(5).forEach { task -> key(task.id) { TaskRow(session, task) { editing = task } } }
        if (tasks.size > 5) TextButton(more) { Text("查看全部待办") }
    } ?: LinearProgressIndicator()
    editing?.let { TaskEditor(session,it) { editing = null } }
}

@Composable
private fun TaskRow(session: JournalSession, task: LocalTask, archived: Boolean = false,
                    showDate: Boolean = false, edit: () -> Unit) {
    val done = task.finished != null
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
        if (!archived) Checkbox(done, { value -> session.write({ checkTask(task,value) }) },enabled = !session.writing)
        Column(Modifier.weight(1f).clickable(enabled = !archived, onClick = edit).padding(vertical = 8.dp)) {
            Text(task.title, textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None)
            task.deadline?.let {
                val label = Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                Text("截止 $label",fontSize=12.sp,color=if (!done && it < System.currentTimeMillis())
                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (showDate) Text("计划于 ${task.date}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (archived) TextButton({ session.write({ trashTask(task,false) }) }) { Text("恢复") }
    }
}

@Composable
private fun TaskEditor(session: JournalSession, task: LocalTask, close: () -> Unit) {
    var title by remember { mutableStateOf(task.title) }
    val create = task.id.isEmpty()
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    var deadline by remember { mutableStateOf(task.deadline?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }) }
    AlertDialog(onDismissRequest = close, title = { Text(if (create) "新增待办" else "编辑待办") },
        text = { Column {
            OutlinedTextField(title,{ title = it.take(100) },singleLine = true,label = { Text("待办内容") })
            Text(if (session.owner == GUEST) "仅本次体验保留" else "计划于 ${task.date} · 仅存本机",fontSize = 13.sp)
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton({
                    val current = deadline ?: task.date.atTime(18,0)
                    android.app.DatePickerDialog(context,{ _,year,month,day ->
                        android.app.TimePickerDialog(context,{ _,hour,minute ->
                            deadline = LocalDate.of(year,month+1,day).atTime(LocalTime.of(hour,minute))
                        },current.hour,current.minute,true).show()
                    },current.year,current.monthValue-1,current.dayOfMonth).show()
                }) { Text(deadline?.format(DateTimeFormatter.ofPattern("截止 yyyy-MM-dd HH:mm")) ?: "设置截止时间（可选）") }
                if (deadline != null) TextButton({ deadline = null }) { Text("清除") }
            }
            if (!create) TextButton({ session.write({ trashTask(task,true) }) { close() } }) { Text("移入回收站") }
        } },
        confirmButton = { TextButton({
            val due = deadline?.atZone(zone)?.toInstant()?.toEpochMilli()
            session.write({ if (create) add(title,task.date,deadline=due) else rename(task,title,due) }) { close() }
        }, enabled = title.isNotBlank() && !session.writing) { Text(if (create) "添加" else "保存") } },
        dismissButton = { TextButton(close) { Text("取消") } })
}

@Composable
internal fun TaskScreen(session: JournalSession, close: () -> Unit) {
    BackHandler { close() }
    val day = localToday()
    var tab by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<LocalTask?>(null) }
    var rows by remember(tab,day) { mutableStateOf<List<LocalTask>?>(null) }
    LaunchedEffect(tab,day,session.version) {
        session.attempt { rows = session.read {
            when (tab) {
                0 -> today(day)
                1 -> upcoming(day)
                2 -> finishedTasks()
                else -> { purge(); removedTasks() }
            }
        } }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Box(Modifier.rotate(180f)) { Glyph(R.drawable.ic_chevron_right,"返回") } }
                Text("待办清单", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                IconButton({ editing = LocalTask("", "", day) }) { Glyph(R.drawable.ic_plus,"新增待办") }
            }
            Row {
                listOf("今天","未来","已完成","回收站").forEachIndexed { i, name ->
                    FilterChip(tab == i,{ tab = i },{ Text(name) },Modifier.padding(end = 6.dp))
                }
            }
            if (tab == 3) Text("删除后保留 30 天",color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (rows?.isEmpty() == true) Text("这里还没有待办",Modifier.padding(18.dp))
            key(tab) {
                LazyColumn {
                    items(rows.orEmpty(),key = { it.id }) { task ->
                        TaskRow(session,task,tab == 3,true) { editing = task }
                    }
                }
            }
        }
    }
    editing?.let { TaskEditor(session,it) { editing = null } }
}
