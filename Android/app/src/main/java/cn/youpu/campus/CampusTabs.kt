package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import cn.youpu.campus.R.drawable as Art

@Composable
fun springYellow() = if (isSystemInDarkTheme()) Color(0xFF303D24) else Color(0xFFEEF2BD)

@Composable
fun Glyph(id: Int, label: String? = null, tint: Color = MaterialTheme.colorScheme.primary, size: Int = 20) {
    Icon(painterResource(id), label, Modifier.size(size.dp), tint)
}

private val round = RoundedCornerShape(20.dp)
private const val school = "哈尔滨工业大学（威海）"

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = .78f), round)
        .padding(horizontal = 14.dp, vertical = 8.dp), content = content)
}

@Composable
fun CampusTabs(model: CampusModel, guest: Boolean, leaveGuest: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val owner = if (guest || model.preview) GUEST else model.reader ?: GUEST
    LaunchedEffect(owner) { FocusStore.get(context).select(owner) }
    var tab by rememberSaveable { mutableIntStateOf(if (model.preview) 1 else 0) }
    var schedule by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var site by rememberSaveable { mutableStateOf("") }
    val reader = model.reader?.takeUnless { guest }
    val link = (androidx.activity.compose.LocalActivity.current as? MainActivity)?.dailyLink
    val daily = reader?.let {
        val device = remember(it) { DailyDevice(model.getApplication(), it) }
        rememberDaily(device, site == "daily", tab == 0 && site.isEmpty() && !schedule)
    }
    LaunchedEffect(link?.value, reader) {
        if (link?.value == true && reader != null) {
            link.value = false
            dialog = ""
            schedule = false
            site = "daily"
        }
    }
    fun openFunction(name: String) {
        dialog = ""
        when (name) {
            "闲置集市" -> if (reader == null || model.preview) dialog = name else site = "market"
            "好物分享" -> if (reader == null) dialog = "好物分享" else site = "shares"
            "番茄专注" -> context.startActivity(android.content.Intent(context, FocusActivity::class.java))
            "AI 日报" -> if (daily == null) dialog = "登录后查看" else site = "daily"
            "校园资讯", "校招信息" -> if (guest) dialog = "登录后查看" else
                site = if (name == "校园资讯") "today" else "employment"
            else -> dialog = name
        }
    }
    val scroll = listOf(rememberScrollState(), rememberScrollState(), rememberScrollState())
    val academic = !guest && !model.preview && model.academic
    val week = model.weeks.find { it.number == model.currentWeek }
    val status = when {
        !academic -> "请使用教务账号登录后查看课表"
        model.busy -> "正在核对本学期课表…"
        model.error != null -> model.error.orEmpty()
        else -> "课表尚未加载"
    }
    fun openSchedule() {
        if (week != null) schedule = true else dialog = "课程表"
    }
    if (site == "market" && reader != null && !model.preview) {
        key(reader) { MarketScreen(model) { site = "" } }
        return
    }
    if (site == "shares" && reader != null) {
        key(reader) { ShareScreen(model, reader) { site = "" } }
        return
    }
    if (site == "daily" && daily != null) {
        key(reader) { DailyScreen(daily) { site = "" } }
        return
    }
    if (site.isNotEmpty() && site != "daily" && site != "market" && !guest) {
        key(model.reader, site) { FeedScreen(model, site) { site = "" } }
        return
    }
    if (schedule && week != null) {
        ScheduleScreen(model) { schedule = false }
        return
    }
    BackHandler(tab != 0 || guest) { if (tab == 0) leaveGuest() else tab = 0 }
    val colors = MaterialTheme.colorScheme
    val green = if (isSystemInDarkTheme()) Color(0xFF28472A) else Color(0xFFB8DD96)
    val brush = if (tab == 0) Brush.linearGradient(listOf(colors.surface, springYellow(), green, colors.secondaryContainer))
        else Brush.verticalGradient(0f to springYellow(), .24f to colors.background)
    Column(Modifier.fillMaxSize().background(brush).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth().verticalScroll(scroll[tab])
            .padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(listOf("今天", "功能", "我的")[tab], Modifier.weight(1f), fontSize = 27.sp, fontWeight = FontWeight.Bold)
                if (tab == 0) TextButton({ dialog = "首页卡片" }) {
                    Glyph(Art.ic_layout_grid, size = 16)
                    Text(" 编辑")
                }
                val action = listOf("消息通知", "搜索功能", "应用设置")[tab]
                IconButton({ dialog = action }, Modifier.background(colors.surface.copy(alpha = .8f), CircleShape)) {
                    Glyph(listOf(Art.ic_bell, Art.ic_search, Art.ic_settings)[tab], action, colors.onSurface)
                }
            }
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!guest && model.error != null) Panel {
                Text(model.error.orEmpty(), color = colors.error)
                if (!model.busy) TextButton({ if (academic) model.advance() else model.refresh() }) { Text("重试") }
            }
            if (tab == 0 && daily != null) DailyCard(daily) { site = "daily" }
            when (tab) {
                0 -> Today(model.tasks, week, status, ::openSchedule) { dialog = it }
                1 -> Functions(week, ::openSchedule, ::openFunction)
                else -> MyPage(model, guest, ::openSchedule) { dialog = it }
            }
        }
        NavigationBar(containerColor = colors.surface.copy(alpha = .88f), windowInsets = WindowInsets(0),
            modifier = Modifier.widthIn(max = 640.dp)) {
            listOf("首页", "功能", "我的").forEachIndexed { index, title ->
                NavigationBarItem(tab == index, { tab = index }, icon = {
                    Glyph(listOf(Art.ic_house, Art.ic_layout_grid, Art.ic_user_round)[index],
                        tint = if (tab == index) colors.primary else colors.onSurfaceVariant, size = 22)
                }, label = { Text(title) })
            }
        }
    }
    if (dialog.isEmpty()) return
    val exiting = dialog == "退出登录" || dialog == "返回登录"
    var query by remember(dialog) { mutableStateOf("") }
    AlertDialog(onDismissRequest = { dialog = "" }, title = { Text(dialog) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (dialog) {
                    "闲置集市" -> Text("请先登录有谱或教务账号。未绑定教务的账号也可以在同城购买。")
                    "好物分享" -> Text("好物分享仅限本校同学，请使用已关联学校的有谱账号登录。")
                    "登录后查看" -> Text("登录有谱后即可查看 AI 日报、校园资讯和校招信息。")
                    "搜索功能" -> {
                        OutlinedTextField(query, { query = it }, placeholder = { Text("搜索校园功能") }, singleLine = true)
                        val results = tools.filter { it.first.contains(query.trim()) }
                        if (results.isEmpty()) Text("没有匹配的功能")
                        results.forEach { (name, _) ->
                            TextButton({
                                dialog = ""
                                if (name == "课程表") openSchedule() else openFunction(name)
                            }) { Text(name) }
                        }
                    }
                    "课程表" -> {
                        Text(status)
                        if (academic && !model.busy) TextButton({ dialog = ""; model.advance() }) { Text("重试加载课表") }
                    }
                    "退出登录", "返回登录" -> Text(if (academic) "将删除本机保存的教务账号、密码和课表。"
                        else "确定返回登录页吗？")
                    "教务个人数据" -> {
                        Text(week?.let { "$school\n${it.term} · 第${it.number}周\n教务核实 ${it.checked}" } ?: status)
                        TextButton({ dialog = ""; openSchedule() }) { Text("课程表") }
                    }
                    "应用设置", "隐私与安全", "数据与同步" -> Text(if (academic)
                        "有谱手机登录有效期为一年。教务账号和密码在手机加密保存，教务验证失效仅暂停教务功能。退出登录会清除本机登录资料。"
                        else if (guest) "体验模式不读取教务资料。" else "有谱手机登录有效期为一年。")
                    "待办清单" -> { Text("本次使用期间可在首页添加临时待办。")
                        TextButton({ dialog = ""; tab = 0 }) { Text("前往首页") } }
                    else -> Text("此功能暂未开放。")
                }
            }
        },
        confirmButton = {
            TextButton({
                dialog = ""
                if (exiting) when {
                    guest -> leaveGuest()
                    model.preview -> model.leavePreview()
                    else -> model.logout()
                }
            }) { Text(if (exiting) "确认退出" else "知道了") }
        },
        dismissButton = { if (exiting) TextButton({ dialog = "" }) { Text("取消") } })
}

@Composable
private fun Today(tasks: MutableList<Pair<String, Boolean>>, week: Week?, status: String, schedule: () -> Unit, show: (String) -> Unit) {
    val zone = ZoneId.of("Asia/Shanghai")
    var date by remember { mutableStateOf(LocalDate.now(zone)) }
    LaunchedEffect(Unit) {
        while (true) {
            date = LocalDate.now(zone)
            delay(60000)
        }
    }
    val lessons = week?.onDate(date)
    Text(date.format(DateTimeFormatter.ofPattern("M 月 d 日 E", Locale.CHINA)) +
        (week?.let { "　|　第 ${it.number} 教学周" } ?: ""), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Panel {
        var adding by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("今日待办", fontWeight = FontWeight.Bold)
            Text("   ${tasks.count { it.second }}/${tasks.size}", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton({ adding = true }) { Glyph(Art.ic_plus, "新增待办") }
        }
        if (tasks.isEmpty()) Text("暂无待办，点右上角 ＋ 添加", Modifier.padding(bottom = 12.dp), fontSize = 14.sp)
        tasks.forEachIndexed { index, (title, done) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(done, { tasks[index] = title to it })
                Text(title, textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None)
            }
        }
        if (adding) {
            var text by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest = { adding = false }, title = { Text("新增临时待办") },
                text = { Column {
                    OutlinedTextField(text, { text = it.take(100) }, singleLine = true)
                    Text("仅本次使用，退出或重启后清除。", fontSize = 13.sp)
                } },
                confirmButton = { TextButton({ tasks.add(text.trim() to false); adding = false },
                    enabled = text.isNotBlank()) { Text("添加") } },
                dismissButton = { TextButton({ adding = false }) { Text("取消") } })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
        Panel(Modifier.weight(1f).fillMaxHeight().clip(round).clickable(onClick = schedule)) {
            MiniTitle("今日课表", Art.ic_calendar_days)
            when {
                lessons == null -> Text(if (week == null) status else "日期待核实", fontSize = 14.sp)
                lessons.isEmpty() -> Text("今天没有课程")
                else -> lessons.take(2).forEach { lesson ->
                    Row(Modifier.padding(bottom = 8.dp).height(IntrinsicSize.Min)) {
                        Spacer(Modifier.fillMaxHeight().width(4.dp).background(Color(0xFF78B948), CircleShape))
                        Column(Modifier.padding(start = 7.dp)) {
                            Text(lesson.name, fontSize = 15.sp)
                            Text("第${lesson.slot * 2 - 1}–${lesson.slot * 2}节 " + lesson.room,
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Text(if (lessons != null && lessons.size > 2) "全部 ${lessons.size} 次课 ›" else "查看周课表 ›",
                Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
        }
        Panel(Modifier.weight(1f).fillMaxHeight()) {
            MiniTitle("重要事项", Art.ic_bell)
            Text("暂无已核实的提醒", fontSize = 14.sp)
        }
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("奶蛙 · AI 建议", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Image(painterResource(Art.frog), null, Modifier.size(46.dp))
        }
        Text(when {
            lessons == null -> "课表核实后，可以在这里查看当天安排。"
            lessons.isEmpty() -> "今天没有课程，可以安排自己的复习时间。"
            else -> "今天共 ${lessons.size} 次课，出发前记得核对上课地点。"
        })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ show("聊一聊") }) { Text("聊一聊") }
            FilledTonalButton(schedule) { Text("查看安排") }
        }
    }
}

@Composable
private fun MiniTitle(name: String, icon: Int) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
        Glyph(icon, size = 16)
    }
}

private val tools = listOf(
    "课程表" to Art.ic_calendar_check, "查成绩" to Art.ic_chart_no_axes_column_increasing,
    "考试安排" to Art.ic_book_marked, "空闲教室" to Art.ic_landmark,
    "番茄专注" to Art.ic_timer, "每日复盘" to Art.ic_notebook_pen,
    "个人资料库" to Art.ic_book_marked, "数据统计" to Art.ic_chart_column,
    "待办清单" to Art.ic_list_checks, "校园知识库" to Art.ic_landmark,
    "校招信息" to Art.ic_briefcase_business, "校园资讯" to Art.ic_megaphone,
    "闲置集市" to Art.ic_shopping_bag, "同频交友" to Art.ic_users_round,
    "好物分享" to Art.ic_gift, "经验分享" to Art.ic_messages_square,
    "AI 日报" to Art.ic_notebook_pen
)

private val tones = listOf(0xFF78B643, 0xFFF68C37, 0xFF498DEF, 0xFF8074EC, 0xFFF96858, 0xFFAB80EB)

@Composable
private fun Functions(week: Week?, schedule: () -> Unit, show: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(round).background(Brush.horizontalGradient(listOf(
        MaterialTheme.colorScheme.primaryContainer, springYellow()))).clickable { show("教务个人数据") }
        .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(week?.let { "教务处 · ${it.term}" } ?: "教务处", fontSize = 14.sp)
            Text("教务个人数据", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(week?.let { "第 ${it.number} 周 · 已核实课表" } ?: "查看教务登录和课表状态", fontSize = 14.sp)
        }
        Glyph(Art.ic_landmark, size = 44)
        Glyph(Art.ic_chevron_right)
    }
    for ((title, range) in listOf("教务查询" to 0..3, "学习与规划" to 4..11, "校园生活" to 12..15)) {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.background(MaterialTheme.colorScheme.surface, round).padding(horizontal = 4.dp)) {
            range.chunked(4).forEachIndexed { row, group ->
                if (row > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Row {
                    group.forEach { index ->
                        val (name, icon) = tools[index]
                        val tone = Color(tones[index % tones.size])
                        Column(Modifier.weight(1f).clip(round).clickable {
                            if (index == 0) schedule() else show(name)
                        }.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.background(Brush.linearGradient(listOf(tone.copy(alpha = .6f), tone)),
                                RoundedCornerShape(9.dp)).padding(4.dp)) {
                                Glyph(icon, tint = Color.White, size = 23)
                            }
                            Text(name, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 18.sp)
                        }
                    }
                }
            }
            if (title == "学习与规划") {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Row(Modifier.fillMaxWidth().clickable { show("AI 日报") }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Art.ic_notebook_pen)
                    Text("AI 日报", Modifier.weight(1f).padding(start = 10.dp), fontWeight = FontWeight.Bold)
                    Text("每天 08:30 更新", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Glyph(Art.ic_chevron_right)
                }
            }
        }
    }
}

@Composable
private fun MyPage(model: CampusModel, guest: Boolean, schedule: () -> Unit, show: (String) -> Unit) {
    val account = model.account
    val academic = !guest && !model.preview && model.academic
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.background(MaterialTheme.colorScheme.primaryContainer, CircleShape).padding(14.dp)) {
            Glyph(Art.ic_user_round, size = 27)
        }
        Column {
            Text(if (model.preview) "威海校区学生" else if (academic) "教务账号" else account?.username ?: "体验访客", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(if (model.preview) "$school · 仅公开信息" else if (academic) school else if (guest) "尚未登录" else "有谱账号",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Column(Modifier.fillMaxWidth().background(springYellow(), round).padding(16.dp)) {
        Text("✦ AI 用量", fontWeight = FontWeight.Bold)
        Text("暂未接入计量服务", fontSize = 14.sp)
    }
    val groups = listOf(
        listOf("教务个人数据" to Art.ic_landmark, "首页卡片" to Art.ic_layout_grid),
        listOf("我的 AI 伙伴" to Art.ic_bot, "陪伴模式" to Art.ic_heart, "模型与 API" to Art.ic_box, "记忆管理" to Art.ic_database),
        listOf("数据与同步" to Art.ic_cloud, "消息通知" to Art.ic_bell, "隐私与安全" to Art.ic_shield_check)
    )
    for (group in groups) {
        Panel {
            group.forEachIndexed { index, (name, icon) ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Row(Modifier.fillMaxWidth().clickable { show(name) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val tone = Color(tones[(index * 2) % tones.size])
                    Box(Modifier.background(tone.copy(alpha = .12f), RoundedCornerShape(9.dp)).padding(6.dp)) {
                        Glyph(icon, tint = tone, size = 18)
                    }
                    Text(name, Modifier.weight(1f).padding(start = 10.dp), fontSize = 15.sp)
                    if (name == "我的 AI 伙伴") Text("🐸 奶蛙", fontSize = 14.sp)
                    Glyph(Art.ic_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 16)
                }
            }
        }
    }
    if (account != null) {
        Text(model.lastCheck?.let { "上次验证　$it" } ?: "尚未核实账号信息")
        OutlinedButton(model::refresh, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) { Text("刷新账号信息") }
    }
    if (academic) OutlinedButton(schedule, Modifier.fillMaxWidth()) { Text("查看课表") }
    val exit = if (guest) "返回登录" else "退出登录"
    TextButton({ show(exit) }, enabled = academic || !model.busy, modifier = Modifier.fillMaxWidth()) {
        Text(exit, color = MaterialTheme.colorScheme.error)
    }
}
