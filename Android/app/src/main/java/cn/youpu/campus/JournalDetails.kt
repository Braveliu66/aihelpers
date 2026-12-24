package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.*

private fun DayTotal.summary() = "专注 ${durationText(ms)} · $count 个番茄"

@Composable
private fun Choice(title: String, checked: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = toggle),verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked,null,Modifier.padding(end = 10.dp,top = 10.dp,bottom = 10.dp))
        Text(title, fontSize = 14.sp)
    }
}

@Composable
internal fun Footprints(session: JournalSession, day: LocalDate, entry: Entry, change: (Entry) -> Unit) {
    val p = session.permissions
    var settings by remember { mutableStateOf(false) }
    var expand by remember { mutableStateOf(false) }
    JournalCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (day == LocalDate.now()) "今日足迹" else "当日足迹",Modifier.weight(1f),
                fontWeight = FontWeight.Bold,fontSize = 17.sp)
            TextButton({ settings = true },enabled = session.permissionReady) { Text("数据授权") }
        }
        Text(if (p.focus || p.tasks) "勾选后才会随日记保存，原记录变化不影响快照。"
             else "可授权查看专注和已完成待办，也可直接写复盘。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,fontSize = 13.sp)
        if (entry.focus != null) Choice(entry.focus.summary(),true) { change(entry.copy(focus = null)) }
        else if (p.focus) {
            val view by session.focus.view.collectAsStateWithLifecycle()
            val zone = ZoneId.systemDefault()
            var total by remember(zone) { mutableStateOf<DayTotal?>(null) }
            LaunchedEffect(view?.version,view?.owner,view?.canSee,zone) {
                if (view?.owner == session.owner && view?.canSee == true) session.attempt {
                    total = session.focus.total(session.owner,day,zone)
                }
            }
            total?.let { value -> Choice(value.summary(),false) { change(entry.copy(focus = value)) } }
        }

        if (entry.done != null) Choice("完成 ${entry.done} 项待办",true) { change(entry.copy(done = null)) }
        else if (p.tasks) {
            var count by remember { mutableStateOf<Int?>(null) }
            LaunchedEffect(session.version) { session.attempt { count = session.read { count(day) } } }
            count?.let { n -> Choice("完成 $n 项待办",false) { change(entry.copy(done = n)) } }
        }
        entry.titles.forEach { (id,title) ->
            Choice(title,true) { change(entry.copy(titles = entry.titles-id)) }
        }
        if (p.tasks) {
            TextButton({ expand = !expand }) { Text(if (expand) "收起待办" else "选择具体待办") }
            if (expand) {
                var tasks by remember { mutableStateOf<List<LocalTask>?>(null) }
                LaunchedEffect(session.version) { session.attempt { tasks = session.read { completed(day) } } }
                tasks?.let { list ->
                    if (list.isEmpty()) Text("当天没有完成记录",fontSize = 13.sp)
                    list.filterNot { it.id in entry.titles }.forEach { task ->
                        Choice(task.title,false) { change(entry.toggle(task)) }
                    }
                }
            }
        }
    }
    if (settings) {
        var selected by remember { mutableStateOf(p) }
        AlertDialog(onDismissRequest = { settings = false },title = { Text("允许复盘读取") },
            text = { Column {
                Text("仅在本机回顾使用，随时可以关闭。已单独保存到日记的内容可在日记中移除。")
                Choice("专注时长和完整番茄数",selected.focus) { selected = selected.copy(focus = !selected.focus) }
                Choice("完成数量和已完成待办标题",selected.tasks) { selected = selected.copy(tasks = !selected.tasks) }
            } },confirmButton = { TextButton({ session.authorize(selected); settings = false; expand = false },
                enabled = !session.writing) { Text("确定") } },
            dismissButton = { TextButton({ settings = false }) { Text("取消") } })
    }
}

@Composable
internal fun Tomorrow(session: JournalSession, day: LocalDate, today: LocalDate, next: String) {
    val date = tomorrowFor(day,today)
    var confirming by remember { mutableStateOf(false) }
    var linked by remember { mutableStateOf<Boolean?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(session.version) {
        session.attempt { linked = session.read { linked(day) }; loaded = true }
    }
    if (linked == true) Text("已加入 ${day.plusDays(1)} 待办 · 在待办清单中修改",fontSize = 14.sp)
    else if (linked == false) Text("这项待办已删除，可在待办清单的回收站中恢复。",fontSize = 14.sp)
    else if (date != null) {
        TextButton({ confirming = true },enabled = loaded && next.isNotBlank() && !session.writing) {
            Text(if (date == today) "＋ 加入今日待办" else "＋ 加入明日待办")
        }
        if (confirming) AlertDialog(onDismissRequest = { confirming = false },title = { Text("加入 $date 的待办？") },
            text = { Text("「${next.trim()}」\n\n只添加这一项，不会保存复盘。") },
            confirmButton = { TextButton({ confirming = false
                session.write({ add(next,date,day) })
            }) { Text("确认添加") } },dismissButton = { TextButton({ confirming = false }) { Text("取消") } })
    }
}

@Composable
internal fun JournalCalendar(session: JournalSession, day: LocalDate, today: LocalDate,
                             select: (LocalDate) -> Unit, close: () -> Unit) {
    var month by remember { mutableStateOf(YearMonth.from(day)) }
    var dates by remember(month) { mutableStateOf(emptySet<LocalDate>()) }
    LaunchedEffect(month,session.version) {
        session.attempt { dates = session.read { months(month) } }
    }
    val c = MaterialTheme.colorScheme
    AlertDialog(onDismissRequest = close, title = { Text("复盘日历") },text = { Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ month = month.minusMonths(1) }) { Text("上月") }
            Box(Modifier.weight(1f),contentAlignment = Alignment.Center) { Text("${month.year} 年 ${month.monthValue} 月") }
            TextButton({ month = month.plusMonths(1) }, enabled = month < YearMonth.from(today)) { Text("下月") }
        }
        Row { "一二三四五六日".forEach { Box(Modifier.weight(1f),contentAlignment = Alignment.Center) { Text("$it") } } }
        val offset = month.atDay(1).dayOfWeek.value-1
        repeat((offset+month.lengthOfMonth()+6)/7) { row ->
            Row {
                repeat(7) { col ->
                    val n = row*7+col-offset+1
                    Box(Modifier.weight(1f).aspectRatio(1f)) {
                        if (n in 1..month.lengthOfMonth()) {
                            val date = month.atDay(n)
                            Box(Modifier.fillMaxSize().padding(1.dp).clip(CircleShape)
                                .background(if (date in dates) c.secondaryContainer else Color.Transparent)
                                .then(if (date == day) Modifier.border(1.dp,c.primary,CircleShape) else Modifier)
                                .clickable(enabled = date <= today) { select(date) },contentAlignment = Alignment.Center) {
                                Text("$n",fontSize = 13.sp,color = if (date > today) c.onSurface.copy(alpha = .35f) else c.onSurface)
                            }
                        }
                    }
                }
            }
        }
        Text("底色表示已写复盘 · 可补写过去的日期",fontSize = 12.sp)
    } },confirmButton = { TextButton({ select(today) }) { Text("回到今天") } },
        dismissButton = { TextButton(close) { Text("关闭") } })
}

@Composable
internal fun JournalBin(session: JournalSession, restored: (LocalDate) -> Unit, close: () -> Unit, dirty: LocalDate?) {
    var items by remember { mutableStateOf(emptyList<RemovedEntry>()) }
    LaunchedEffect(session.version) {
        session.attempt { items = session.read { purge(); removedEntries() } }
    }
    AlertDialog(onDismissRequest = close,title = { Text("复盘回收站") },text = { Column {
        Text("删除后保留 30 天。恢复不会覆盖已有复盘。")
        if (items.isEmpty()) Text("暂无已删除的复盘",Modifier.padding(vertical = 16.dp))
        LazyColumn(Modifier.heightIn(max = 320.dp)) {
            items(items,key = { it.id }) { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(item.date.toString(),Modifier.weight(1f))
                    TextButton({ session.write({ restore(item) }) { restored(item.date) } },
                        enabled = dirty != item.date && !session.writing) { Text("恢复") }
                }
            }
        }
    } },confirmButton = { TextButton(close) { Text("关闭") } })
}
