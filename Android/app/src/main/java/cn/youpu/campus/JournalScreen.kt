package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun JournalScreen(session: JournalSession, close: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        JournalContent(session, close)
    }
}

@Composable
private fun JournalContent(session: JournalSession, close: () -> Unit) {
    val today = localToday()
    var epoch by rememberSaveable { mutableLongStateOf(session.draft?.day?.toEpochDay() ?: today.toEpochDay()) }
    val day = LocalDate.ofEpochDay(epoch)
    val draft = session.draft?.takeIf { it.day == day }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var history by remember { mutableStateOf(false) }
    var trash by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(day,retry) { if (draft == null) session.edit(day) }
    fun leave(action: () -> Unit) {
        if (session.writing) return
        if (draft?.dirty == true) pending = action else action()
    }
    fun exit() = leave { session.draft = null; close() }
    fun select(date: LocalDate) {
        history = false
        if (date != day) leave { epoch = date.toEpochDay() }
    }
    fun save(after: () -> Unit = {}) {
        if (draft == null) return
        val content = draft.content
        session.write({ save(day,draft.saved,content) }) {
            session.entryChanged(day,draft.saved,it)
            session.draft = Draft(day,it,content)
            after()
        }
    }
    BackHandler { exit() }
    Column(Modifier.safeDrawingPadding().imePadding(),horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 620.dp).fillMaxWidth()) {
            MintTopBar("每日复盘", ::exit) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    MintIcon(R.drawable.mint_ellipsis, "更多操作") { if (!session.writing) menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem({ Text("历史日历") }, { menu = false; history = true })
                        DropdownMenuItem({ Text("回收站") }, { menu = false; trash = true })
                        if (draft?.saved != null) DropdownMenuItem(
                            { Text("删除这篇复盘", color = MaterialTheme.colorScheme.error) },
                            { menu = false; delete = true })
                    }
                }
            }
        }
        if (draft == null) {
            TextButton({ retry++ }) { Text("重新读取本日记录") }
        } else key(day) {
            val e = draft.content
            val change: (Entry) -> Unit = { if (!session.writing) session.draft = draft.copy(content = it) }
            Column(Modifier.weight(1f).widthIn(max = 620.dp).fillMaxWidth().mintEnter(day)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                JournalDate(day, today, ::select) { history = true }
                if (session.owner == GUEST) Text("体验模式 · 退出体验或重启后清除",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                JournalCard {
                    Field("今日收获", "有什么想记住的小事？", e.win, minLines = 5) { change(e.copy(win = it)) }
                    JournalFold("遇到的困难", e.obstacle.isNotBlank()) {
                        Field("遇到的困难", "哪里卡住了？", e.obstacle) { change(e.copy(obstacle = it)) }
                    }
                    JournalFold("明天第一件事", e.next.isNotBlank()) {
                        Field("明天第一件事", "从一件小事开始", e.next, minLines = 1) { change(e.copy(next = it)) }
                        Tomorrow(session, day, today, e.next)
                    }
                }
                JournalCard {
                    JournalFold("心情", e.mood != null || e.feelings.isNotEmpty(), divider = false) { Mood(e, change) }
                    JournalFold(if (day == today) "今日足迹" else "当日足迹",
                        e.focus != null || e.done != null || e.titles.isNotEmpty()) {
                        Footprints(session, day, e, change)
                    }
                }
            }
            Button({ save() }, enabled = !session.writing && draft.dirty && e.hasContent(),
                modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 16.dp,vertical = 8.dp)
                    .heightIn(min = 48.dp).mintPress()) {
                Text(when {
                    session.writing -> "正在保存…"
                    draft.saved != null && !draft.dirty -> if (session.owner == GUEST) "已暂存" else "已保存到本机"
                    else -> "保存复盘"
                })
            }
        }
    }
    if (history) JournalCalendar(session,day,today,::select) { history = false }
    if (trash) JournalBin(session,{ date ->
        trash = false
        if (date == day) {
            if (draft?.dirty != true) session.edit(day)
        } else select(date)
    }, { trash = false }, if (draft?.dirty == true) day else null)
    pending?.let { action ->
        AlertDialog(onDismissRequest = { pending = null },title = { Text("复盘还没保存") },
            text = { Text("离开前要保存这次修改吗？") },
            confirmButton = { TextButton({ pending = null; save(action) },
                enabled = draft?.content?.hasContent() == true) { Text("保存并离开") } },
            dismissButton = { Row {
                TextButton({ pending = null }) { Text("继续编辑") }
                TextButton({ pending = null; session.draft = null; action() }) { Text("放弃") }
            } })
    }
    if (delete && draft?.saved != null) AlertDialog(onDismissRequest = { delete = false },
        title = { Text("移入回收站？") },text = { Text("保留 30 天，未保存的修改会丢失。已添加的待办不受影响。") },
        confirmButton = { TextButton({ delete = false
            session.write({ trashEntry(draft.saved) }) {
                session.entryChanged(day,draft.saved,null)
                session.draft = Draft(day,null,Entry())
            }
        }) { Text("删除") } }, dismissButton = { TextButton({ delete = false }) { Text("取消") } })
}

@Composable
private fun JournalCard(body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(22.dp))
        .animateContentSize().padding(horizontal = 18.dp, vertical = 8.dp), content = body)
}

@Composable
private fun JournalFold(title: String, filled: Boolean, divider: Boolean = true, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf(filled) }
    val angle by animateFloatAsState(if (open) 90f else 0f)
    if (divider) HorizontalDivider(thickness = .5.dp, color = c.onSurface.copy(alpha = .1f))
    Row(Modifier.fillMaxWidth().heightIn(min = 49.dp).mintPress().clickable { open = !open }
        .semantics { stateDescription = if (open) "已展开" else "已收起" }, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (filled && !open) Text("已记录", fontSize = 13.sp, color = c.primary)
        Box(Modifier.rotate(angle)) { Glyph(R.drawable.mint_chevron_right, tint = c.onSurfaceVariant, size = 16) }
    }
    if (open) content()
}

@Composable
private fun Field(label: String, hint: String, text: String, minLines: Int = 2, change: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    val single = minLines == 1
    BasicTextField(text, { change(it.take(if (single) 100 else 10000)) },
        Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics { contentDescription = label },
        singleLine = single, minLines = minLines, maxLines = if (single) 1 else 10,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface, fontSize = 17.sp, lineHeight = 27.sp),
        cursorBrush = SolidColor(c.primary), decorationBox = { input ->
            Box {
                if (text.isEmpty()) Text(hint, color = c.onSurfaceVariant, fontSize = 17.sp, lineHeight = 27.sp)
                input()
            }
        })
}

@Composable
private fun Mood(e: Entry, change: (Entry) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        listOf("很差","低落","一般","不错","很好").forEachIndexed { i, label ->
            val selected = e.mood == i + 1
            val tint by animateColorAsState(if (selected) c.primaryContainer else Color.Transparent)
            Column(Modifier.weight(1f).mintPress().clip(RoundedCornerShape(14.dp))
                .background(tint).toggleable(selected) { change(e.copy(mood = if (it) i + 1 else null)) }
                .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(listOf("😞","🙁","😐","🙂","😄")[i], fontSize = 26.sp)
                Text(label, fontSize = 13.sp, color = if (selected) c.primary else c.onSurfaceVariant)
            }
        }
    }
    FlowRow(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (name in listOf("平静","专注","满足","兴奋","焦虑","疲惫","烦躁","低落")) {
            val picked = name in e.feelings
            Text(name, Modifier.mintPress().clip(RoundedCornerShape(22.dp))
                .background(if (picked) c.primaryContainer else c.background)
                .toggleable(picked) { change(e.copy(feelings = if (it) e.feelings + name else e.feelings - name)) }
                .padding(horizontal = 16.dp, vertical = 9.dp),
                color = if (picked) c.primary else c.onSurfaceVariant, fontSize = 14.sp)
        }
    }
}

@Composable
private fun JournalDate(day: LocalDate, today: LocalDate, select: (LocalDate) -> Unit, history: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).mintPress().clickable(onClickLabel = "历史日历", onClick = history)) {
            Text(day.format(DateTimeFormatter.ofPattern("yyyy 年  EEEE", Locale.CHINA)),
                color = c.onSurfaceVariant, fontSize = 13.sp)
            Text("${day.monthValue} 月 ${day.dayOfMonth} 日", fontSize = 25.sp, fontWeight = FontWeight.Bold)
        }
        if (day != today) TextButton({ select(today) }) { Text("今天") }
        Row(Modifier.background(c.onSurface.copy(alpha = .06f), RoundedCornerShape(24.dp))) {
            IconButton({ select(day.minusDays(1)) }, Modifier.size(42.dp).mintPress()) {
                Icon(painterResource(R.drawable.mint_chevron_right), "前一天", Modifier.size(18.dp).rotate(180f))
            }
            IconButton({ select(day.plusDays(1)) }, Modifier.size(42.dp).mintPress(), enabled = day < today) {
                Icon(painterResource(R.drawable.mint_chevron_right), "后一天", Modifier.size(18.dp))
            }
        }
    }
}
