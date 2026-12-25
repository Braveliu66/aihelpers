package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun SchoolChallenge(model: CampusModel) {
    var code by remember { mutableStateOf("") }
    BackHandler { model.leaveSchool() }
    val title = when (model.stage) {
        "queued" -> "教务排队中 · 第 ${model.queuePosition} 位"
        "login" -> loginProgress(model.loginStep)
        "portal" -> "已进入门户，正在核对教务身份"
        "choose" -> "选择验证方式"
        "selected" -> "核对用户名"
        "code" -> "填写验证码"
        "failed" -> "登录未完成"
        "opening" -> "正在进入新教务系统"
        "ready" -> "正在读取个人课表"
        else -> "正在验证教务身份"
    }
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(12.dp))
    if (model.hint.isNotBlank()) {
        Text("校方用户名", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(model.hint, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))
    }
    val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp)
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

private val shades = listOf(0xFFCCE9D9,0xFFDDE8FD,0xFFFBE3C8,0xFFE6DFF9,0xFFF7DDE3,0xFFCDEBED)
private val weekdays = listOf("一","二","三","四","五","六","日")

@Composable
fun ScheduleScreen(model: CampusModel, back: () -> Unit) {
    val weeks = model.weeks
    val current = weeks.indexOfFirst { it.number == model.currentWeek }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = current) { weeks.size }
    LaunchedEffect(weeks.size, model.currentWeek) { pager.scrollToPage(current) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val week = weeks[pager.currentPage.coerceIn(weeks.indices)]
    var picking by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<List<Lesson>>(emptyList()) }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("个人课表", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            TextButton(model::refreshSchedule, enabled = !model.busy) { Text("刷新") }
            TextButton(back) { Text("返回", color = colors.onSurfaceVariant) }
        }
        SyncStatus(model)
        model.error?.let { Text(it, color = colors.error) }
        Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF205747)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(week.term + "  ·  威海", color = Color(0xFFC0E4D4), fontSize = 12.sp)
                    Text("第${week.number}周", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    week.range?.let { Text(it, color = Color.White, fontSize = 14.sp) }
                }
                TextButton({ scope.launch { pager.scrollToPage(current) } }) {
                    Text(if (current == pager.currentPage) "本周" else "回本周", color = Color.White)
                }
                FilledTonalButton(onClick = { picking = true }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                    Text("选周 ▾")
                }
            }
        }
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        model.error?.let { Text(it, color = colors.error, fontSize = 12.sp) }
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("节", Modifier.width(24.dp), textAlign = TextAlign.Center, color = colors.onSurfaceVariant, fontSize = 12.sp)
            weekdays.forEachIndexed { i, day ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(day, fontWeight = FontWeight.Bold, color = colors.primary)
                    week.dates.getOrNull(i)?.let { Text(it, fontSize = 11.sp, lineHeight = 14.sp,
                        maxLines = 1, color = colors.onSurfaceVariant) }
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(1f), key = { weeks[it].number }) { page ->
            val selected = weeks[page]
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val rowHeight = (maxHeight/6).coerceAtLeast(80.dp)
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (slot in 1..6) Row(Modifier.fillMaxWidth().height(rowHeight)) {
                        Column(Modifier.width(24.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceAround) {
                            for (period in (2*slot-1)..(2*slot)) Text("$period", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        }
                        for (day in 1..7) {
                            val lessons = selected.at(day,slot)
                            val first = lessons.firstOrNull()
                            val color = if (first == null) colors.surface else
                                Color(shades[Math.floorMod(first.name.hashCode(),shades.size)])
                            Surface(Modifier.weight(1f).fillMaxHeight().padding(1.5.dp)
                                .clickable(enabled = first != null) { details = lessons },
                                shape = RoundedCornerShape(8.dp), color = color) {
                                if (first != null) Column(Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center) {
                                    Text(first.name, color = Color(0xFF1C3B35), fontWeight = FontWeight.Bold, fontSize = 11.sp,
                                        lineHeight = 13.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    val extra = if (lessons.size > 1) "共${lessons.size}门" else first.room
                                    if (extra.isNotEmpty()) Text(extra, color = Color(0xFF35554E), fontSize = 10.sp, lineHeight = 12.sp,
                                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                if (selected.lessons.isEmpty()) Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(16.dp),
                    color = colors.primaryContainer) { Text("本周无课程安排", Modifier.padding(16.dp)) }
            }
        }
        Text("共 ${week.lessons.size} 次课    ·    教务核实 ${week.checked}", Modifier.fillMaxWidth().padding(vertical = 9.dp),
            textAlign = TextAlign.Center, fontSize = 12.sp, color = colors.onSurfaceVariant)
    }
    if (picking) AlertDialog(onDismissRequest = { picking = false }, title = { Text("选择教学周") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                weeks.indices.chunked(2).forEach { group ->
                    Row(Modifier.fillMaxWidth()) {
                        for (i in group) TextButton(onClick = {
                            picking = false
                            scope.launch { pager.scrollToPage(i) }
                        }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("第${weeks[i].number}周", fontWeight = if (i == pager.currentPage) FontWeight.Bold else FontWeight.Normal)
                                weeks[i].range?.let { Text(it, fontSize = 12.sp, color = colors.onSurfaceVariant) }
                            }
                        }
                        repeat(2-group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }, confirmButton = { TextButton({ picking = false }) { Text("关闭") } })
    if (details.isNotEmpty()) {
        val entry = details.first()
        AlertDialog(onDismissRequest = { details = emptyList() },
            title = { Text("${week.dates.getOrNull(entry.day-1).orEmpty()} 周${weekdays[entry.day-1]} · 第${entry.slot*2-1}–${entry.slot*2}节",fontSize = 19.sp) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    details.forEach { lesson ->
                        Text(lesson.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(lesson.teacher.ifBlank { "教师未提供" })
                        Text(lesson.room.ifBlank { "地点未提供" })
                    }
                }
            },confirmButton = { TextButton({ details = emptyList() }) { Text("关闭") } })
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
}
