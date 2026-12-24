package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun JournalScreen(session: JournalSession, close: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(primary = Color(0xFFFFBC99),onPrimary = Color(0xFF492317),
        surface = Color(0xFF322A32),background = Color(0xFF211D26),onSurface = Color(0xFFFFF0E5),
        secondaryContainer = Color(0xFF694637),onSecondaryContainer = Color(0xFFFFEDDD))
    else lightColorScheme(primary = Color(0xFFA2462B),onPrimary = Color.White,
        surface = Color(0xFFFFFEFB),background = Color(0xFFFAF4EE),onSurface = Color(0xFF412C2A),
        onSurfaceVariant = Color(0xFF795E57),secondaryContainer = Color(0xFFFFDFCC),
        onSecondaryContainer = Color(0xFF6A2A14),outline = Color(0xFFB3988B))
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            JournalContent(session,close)
        }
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
            session.draft = Draft(day,it,content)
            after()
        }
    }
    BackHandler { exit() }
    Column(Modifier.safeDrawingPadding().imePadding(),horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(::exit) { Box(Modifier.rotate(180f)) { Glyph(R.drawable.ic_chevron_right,"返回") } }
            Text("每日复盘",Modifier.weight(1f),fontWeight = FontWeight.Bold,fontSize = 21.sp)
            TextButton({ history = true },enabled = !session.writing) { Text("历史日历") }
            TextButton({ trash = true },enabled = !session.writing) { Text("回收站") }
        }
        if (draft == null) {
            TextButton({ retry++ }) { Text("重新读取本日记录") }
        } else key(day) {
            val e = draft.content
            val change: (Entry) -> Unit = { if (!session.writing) session.draft = draft.copy(content = it) }
            Column(Modifier.weight(1f).widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp,vertical = 6.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Sunset(day,today,::select)
                if (session.owner == GUEST) Text("体验模式 · 退出体验或重启后清除",fontSize = 13.sp)
                Footprints(session,day,e,change)
                JournalCard {
                    Text("这一天，感觉怎么样？",fontSize = 17.sp,fontWeight = FontWeight.Bold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf("很差","低落","一般","不错","很好").forEachIndexed { i,label ->
                            val selected = e.mood == i+1
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                .clickable { change(e.copy(mood = if (selected) null else i+1)) }.padding(vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(listOf("😞","🙁","😐","🙂","😄")[i], fontSize = 26.sp)
                                Text(label,fontSize = 13.sp)
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (name in listOf("平静","专注","满足","兴奋","焦虑","疲惫","烦躁","低落")) {
                            val picked = name in e.feelings
                            FilterChip(picked,{ change(e.copy(feelings = if (picked) e.feelings-name else e.feelings+name)) },
                                { Text(name) })
                        }
                    }
                }
                JournalCard {
                    Text("留几句话",fontWeight = FontWeight.Bold,fontSize = 17.sp)
                    Field("今日收获","有什么想记住的小事？",e.win) { change(e.copy(win = it)) }
                    Field("遇到的困难","哪里卡住了？",e.obstacle) { change(e.copy(obstacle = it)) }
                    Field("明天第一件事","从一件小事开始",e.next, true) { change(e.copy(next = it)) }
                    Tomorrow(session,day,today,e.next)
                }
                if (draft.saved != null) TextButton({ delete = true },enabled = !session.writing) {
                    Text("删除这篇复盘",color = MaterialTheme.colorScheme.error)
                }
            }
            Button({ save() }, enabled = !session.writing && draft.dirty && e.hasContent(),
                modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = 16.dp,vertical = 8.dp)
                    .heightIn(min = 48.dp)) {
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
            session.write({ trashEntry(draft.saved) }) { session.draft = Draft(day,null,Entry()) }
        }) { Text("删除") } }, dismissButton = { TextButton({ delete = false }) { Text("取消") } })
}

@Composable
internal fun JournalCard(body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,RoundedCornerShape(22.dp))
        .animateContentSize().padding(16.dp),verticalArrangement = Arrangement.spacedBy(6.dp),content = body)
}

@Composable
private fun ColumnScope.Field(label: String, hint: String, text: String, single: Boolean = false,
                              change: (String) -> Unit) {
    OutlinedTextField(text,{ change(if (single) it.take(100) else it.take(10000)) },Modifier.fillMaxWidth(),
        label = { Text(label) },placeholder = { Text(hint) },singleLine = single,
        minLines = if (single) 1 else 2, maxLines = if (single) 1 else 8, shape = RoundedCornerShape(16.dp))
}

@Composable
private fun Sunset(day: LocalDate, today: LocalDate, select: (LocalDate) -> Unit) {
    val dark = isSystemInDarkTheme()
    val ink = if (dark) Color.White else Color(0xFF532F37)
    val gradient = if (dark) listOf(Color(0xFF463B66),Color(0xFF9B5657))
        else listOf(Color(0xFFFFE7CF),Color(0xFFF9AC86))
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Brush.linearGradient(gradient))) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val sun = Offset(w*.79f,h*.56f)
            drawCircle(Color(0x38FFF9DB),h*.38f,sun)
            drawCircle(Color(0xFFFFF2B8),h*.26f,sun)
            fun ridge(y: Float, color: Color) {
                drawPath(Path().apply {
                    moveTo(0f,h)
                    cubicTo(w*.35f,h*.9f,w*.43f,h*y,w*.68f,h*.78f)
                    quadraticTo(w*.81f,h*(1.5f-y),w,h*y)
                    lineTo(w,h)
                    close()
                },color)
            }
            ridge(.52f,Color(0x88CB7369))
            ridge(.75f,Color(0xAA895571))
        }
        Column(Modifier.padding(start = 18.dp,top = 14.dp,bottom = 22.dp)) {
            Text(day.format(DateTimeFormatter.ofPattern("M 月 d 日  EEEE",Locale.CHINA)),color = ink,
                fontSize = 22.sp,fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹ 前一天",Modifier.clickable { select(day.minusDays(1)) }.padding(vertical = 12.dp),color = ink)
                if (day != today) {
                    Text("今天",Modifier.clickable { select(today) }.padding(12.dp),color = ink)
                    Text("后一天 ›",Modifier.clickable { select(day.plusDays(1)) }.padding(vertical = 12.dp),color = ink)
                }
            }
        }
    }
}
