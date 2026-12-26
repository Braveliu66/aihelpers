package cn.youpu.campus

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val journal = remember(owner) { model.journal(owner) }
    JournalErrors(journal)
    LaunchedEffect(owner) { FocusStore.get(context).select(owner) }
    var tab by rememberSaveable { mutableIntStateOf(if (model.preview) 1 else 0) }
    var schedule by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var site by rememberSaveable { mutableStateOf("") }
    val reader = model.reader?.takeUnless { guest }
    val homePrefs = remember(owner) { context.getSharedPreferences("home-layout", android.content.Context.MODE_PRIVATE) }
    val homeKey = when { guest -> GUEST; model.preview -> previewOwner; else -> owner }
    var home by remember(homeKey) { mutableStateOf(decodeHome(homePrefs.getString(homeKey, null))) }
    var initialArticle by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var initialMessage by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    val live = model.live?.takeUnless { guest }
    val friend = live?.let {
        ObserveLiveConnection(it)
        MarketNotices(model, it.owner, site == "market")
        if (model.academic) ObserveAcademicUpdates(model, it.owner)
        rememberFriendship(it.owner, it)
    }
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val messageLink = activity?.messageLink
    LaunchedEffect(messageLink?.value, reader) {
        val (target, id) = messageLink?.value ?: return@LaunchedEffect
        messageLink.value = null
        if (target == reader && live != null) {
            dialog = ""
            schedule = false
            initialMessage = id
            site = "messages"
        }
    }
    val marketLink = activity?.marketLink
    LaunchedEffect(marketLink?.value, reader) {
        val target = marketLink?.value ?: return@LaunchedEffect
        marketLink.value = null
        if (target == live?.owner) {
            initialArticle = null
            dialog = ""
            schedule = false
            site = "market"
        }
    }
    val friendLink = activity?.friendLink
    LaunchedEffect(friendLink?.value,reader) {
        if (friendLink?.value == true && friend != null) {
            friendLink.value = false
            dialog = ""
            schedule = false
            site = "friendship"
        }
    }
    LaunchedEffect(friend?.notice) {
        val label = friend?.notice ?: return@LaunchedEffect
        android.widget.Toast.makeText(context,"同频交友 · $label",android.widget.Toast.LENGTH_SHORT).show()
        friend.notice = null
    }
    val link = activity?.dailyLink
    val daily = reader?.let {
        val device = remember(it) { DailyDevice(model.getApplication(), it) }
        rememberDaily(device, site == "daily", tab == 0 && site.isEmpty() && !schedule, live)
    }
    LaunchedEffect(daily, site) {
        if (daily != null) daily.alerts = daily.device.enabled
    }
    LaunchedEffect(link?.value, reader) {
        if (link?.value == true && reader != null) {
            link.value = false
            dialog = ""
            schedule = false
            site = "daily"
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
        if (guest && BuildConfig.STUDENT_API) return leaveGuest()
        if (week != null) schedule = true else dialog = "课程表"
    }
    fun openFunction(destination: String) {
        val name = destination.substringBefore(':')
        if (site == "messages" || site == "message-settings") site = ""
        initialArticle = destination.substringAfter(':', "").takeIf { it.isNotBlank() }
        initialMessage = null
        dialog = ""
        if (guest && BuildConfig.STUDENT_API && name in listOf("考试安排", "空闲教室", "查成绩", "教务个人数据", "校园资讯", "校招信息")) return leaveGuest()
        when (name) {
            "课程表" -> openSchedule()
            "数据统计" -> site = "statistics"
            "首页卡片" -> site = "home-edit"
            "消息通知", "消息中心" -> site = "messages"
            "通知设置" -> site = "message-settings"
            "考试安排", "空闲教室", "查成绩", "教务个人数据" -> {
                if (reader == null || model.preview) dialog = "教务登录"
                else site = "school/" + when (name) {
                    "考试安排" -> "exams"
                    "空闲教室" -> "rooms"
                    "查成绩" -> "scores"
                    else -> "hub"
                }
            }
            "聊一聊", "我的 AI 伙伴" -> site = "assistant"
            "目标与规划" -> site = "goals"
            "管理关注" -> site = "insights"
            "模型与 API" -> site = "assistant-settings"
            "闲置集市" -> if (reader == null || model.preview) dialog = name else site = "market"
            "好物分享" -> if (reader == null) dialog = "好物分享" else site = "shares"
            "经验分享" -> if (reader == null || model.preview) dialog = name else site = "experiences"
            "同频交友" -> site = "friendship"
            "每日复盘" -> site = "review"
            "待办清单" -> site = "tasks"
            "番茄专注" -> context.startActivity(android.content.Intent(context, FocusActivity::class.java))
            "AI 日报" -> if (daily == null) dialog = "登录后查看" else site = "daily"
            "校园知识库" -> try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://hitwh.space/"))
                    .addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "未找到可打开链接的应用", Toast.LENGTH_SHORT).show()
            }
            "校园资讯", "校招信息" -> if (guest || model.preview) dialog = "本校学生专享" else {
                model.campusDenied = false
                site = if (name == "校园资讯") "today" else "employment"
            }
            else -> dialog = name
        }
    }
    ObserveMessages(model, journal, site)
    ObserveUsage(journal.owner, if (schedule) "课程表" else site.ifEmpty { listOf("首页", "功能", "我的")[tab] })
    if (site == "home-edit") {
        key(homeKey) {
            HomeEditor(home, cancel = { site = "" }) {
                homePrefs.edit().putString(homeKey, encodeHome(it)).apply()
                home = it
                site = ""
            }
        }
        return
    }
    if (site == "statistics") {
        key(owner) { StatisticsScreen(model, journal) { site = "" } }
        return
    }
    if (site == "messages" || site == "message-settings") {
        key(owner, site, initialMessage) {
            MessageScreen(model, journal, initialSettings = site == "message-settings", initialId = initialMessage,
                close = { initialMessage = null; site = "" }, open = ::openFunction)
        }
        return
    }
    if (site.startsWith("school/") && reader != null) {
        key(reader, site) {
            AcademicScreen(model, reader, site.substringAfter('/'), { site = "" }) {
                site = ""
                openSchedule()
            }
        }
        return
    }
    if (site == "goals" || site == "insights") {
        key(owner,site) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding().imePadding()) {
                if (site == "goals") AgentPlanScreen(journal,{ site = "" })
                else AgentInsightSettings(model,journal) { site = "" }
            }
        }
        return
    }
    if (site == "assistant" || site == "assistant-settings") {
        key(owner) {
            AssistantScreen(model, journal, remember { model.assistant(journal) }, site == "assistant-settings") { site = "" }
        }
        return
    }
    if (site == "friendship") {
        key(owner) { FriendshipScreen(friend, model, journal) { site = "" } }
        return
    }
    if (site == "review") {
        key(owner) { JournalScreen(journal) { site = "" } }
        return
    }
    if (site == "tasks") {
        key(owner) { TaskScreen(journal) { site = "" } }
        return
    }
    if (site == "market" && reader != null && !model.preview) {
        key(reader) { MarketScreen(model, initialArticle) { site = "" } }
        return
    }
    if (site == "experiences" && reader != null && !model.preview) {
        key(reader) { ExperienceScreen(model.getApplication(), reader, live, initialPost = initialArticle) { initialArticle = null; site = "" } }
        return
    }
    if (site == "shares" && reader != null) {
        key(reader) { ShareScreen(model, reader, initialPost = initialArticle) { initialArticle = null; site = "" } }
        return
    }
    if (site == "daily" && daily != null) {
        key(reader) { DailyScreen(daily) { site = "" } }
        return
    }
    if (site.isNotEmpty() && site != "daily" && site != "market" && !guest) {
        if (model.campusDenied) {
            LaunchedEffect(Unit) { site = ""; dialog = "本校学生专享" }
            return
        }
        key(model.reader, site) { FeedScreen(model, site, initialArticle = initialArticle) { initialArticle = null; site = "" } }
        return
    }
    if (schedule && week != null) {
        ScheduleScreen(model) { schedule = false }
        return
    }
    if (dialog == "个人资料明文导出") {
        key(journal) {
            if (journal.canExport) PrivateExportScreen(journal) { dialog = "" }
            else LaunchedEffect(Unit) { dialog = "" }
        }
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
                if (tab == 0) TextButton({ openFunction("首页卡片") }) {
                    Glyph(Art.ic_layout_grid, size = 16)
                    Text(" 编辑")
                }
                val action = listOf("消息通知", "搜索功能", "应用设置")[tab]
                IconButton({ openFunction(action) }, Modifier.background(colors.surface.copy(alpha = .8f), CircleShape)) {
                    val unread = if (tab == 0) messageUnread(journal.owner) else 0
                    BadgedBox(badge = { if (unread > 0) Badge { Text(if (unread > 99) "99+" else unread.toString()) } }) {
                        Glyph(listOf(Art.ic_bell, Art.ic_search, Art.ic_settings)[tab], action, colors.onSurface)
                    }
                }
            }
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (guest && BuildConfig.STUDENT_API) {
                FilledTonalButton(onClick = leaveGuest, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("教务处登录 · 无需注册")
                }
            }
            if (academic) SyncStatus(model)
            if (!guest && model.error != null) Panel {
                Text(model.error.orEmpty(), color = colors.error)
                if (!model.busy) TextButton({ if (academic) model.advance() else model.refresh() }) { Text("重试") }
            }
            when (tab) {
                0 -> HomeCards(home, model, journal, week, status, daily, ::openFunction)
                1 -> Functions(week, ::openSchedule, ::openFunction)
                else -> MyPage(model, guest, ::openSchedule, { friend?.revokeAccess() }) {
                    openFunction(if (it == "消息通知") "通知设置" else it)
                }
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
                    "闲置集市" -> Text("请先登录问小懂或教务账号。未绑定教务的账号也可以在同城购买。")
                    "好物分享" -> Text("好物分享仅限本校同学，请使用已关联学校的问小懂账号登录。")
                    "经验分享" -> Text("经验分享仅限本校同学，请使用已核验学校身份的账号登录。")
                    "登录后查看" -> Text("登录问小懂后即可查看 AI 日报。")
                    "本校学生专享" -> Text("仅限本校学生查看，请先关联教务身份。可使用哈工大（威海）教务账号或已绑定的问小懂账号登录。")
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
                    "退出登录", "返回登录" -> Text(if (academic) "退出会清除登录凭据。课表等教务资料将加密保留，仅同一教务账号重新登录后可查看。"
                        else "确定返回登录页吗？")
                    "教务登录" -> Text("请先使用教务账号登录，再查看教务数据。")
                    "应用设置", "隐私与安全", "数据与同步" -> {
                        if (dialog == "数据与同步") {
                            CacheSettings(model.getApplication())
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            if (journal.canExport) OutlinedButton({ dialog = "个人资料明文导出" }) {
                                Text("个人资料明文导出")
                            } else Text("登录后可导出本机保存的个人资料。")
                        }
                        Text(if (academic)
                            "问小懂手机登录有效期为一年。教务账号和密码在手机加密保存，教务验证失效仅暂停教务功能。退出登录会清除本机登录资料。"
                            else if (guest) "体验模式不读取教务资料。" else "问小懂手机登录有效期为一年。")
                    }
                    else -> Text("此功能暂未开放。")
                }
            }
        },
        confirmButton = {
            TextButton({
                dialog = if (dialog == "本校学生专享") {
                    if (guest || model.preview) "返回登录" else "退出登录"
                } else ""
                if (exiting) when {
                    guest -> leaveGuest()
                    model.preview -> model.leavePreview()
                    else -> model.logout()
                }
            }) { Text(if (exiting) "确认退出" else if (dialog == "本校学生专享") "切换到教务登录" else "知道了") }
        },
        dismissButton = { if (exiting || dialog == "本校学生专享") TextButton({ dialog = "" }) { Text("取消") } })
}

internal val tools = listOf(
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
            Text(week?.let { "第 ${it.number} 周 · 个人资料与同步管理" } ?: "个人资料、学习进度与同步管理", fontSize = 14.sp)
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
private fun MyPage(model: CampusModel, guest: Boolean, schedule: () -> Unit, revoked: () -> Unit, show: (String) -> Unit) {
    val account = model.account
    val academic = !guest && !model.preview && model.academic
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.background(MaterialTheme.colorScheme.primaryContainer, CircleShape).padding(14.dp)) {
            Glyph(Art.ic_user_round, size = 27)
        }
        Column {
            Text(if (model.preview) "威海校区学生" else if (academic) "教务账号" else account?.username ?: "体验访客", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(if (model.preview) "$school · 仅公开信息" else if (academic) school else if (guest) "尚未登录" else "问小懂账号",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Column(Modifier.fillMaxWidth().background(springYellow(), round).padding(16.dp)) {
        Text("✦ AI 用量", fontWeight = FontWeight.Bold)
        Text("使用自己的 API，费用以模型服务商账单为准", fontSize = 14.sp)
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
    if (account != null && !guest && !model.preview) VerifyFriendIdentity(model,revoked)
    if (academic) OutlinedButton(schedule, Modifier.fillMaxWidth()) { Text("查看课表") }
    val exit = if (guest) "返回登录" else "退出登录"
    TextButton({ show(exit) }, enabled = academic || !model.busy, modifier = Modifier.fillMaxWidth()) {
        Text(exit, color = MaterialTheme.colorScheme.error)
    }
}
