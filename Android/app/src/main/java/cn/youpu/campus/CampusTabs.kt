package cn.youpu.campus

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.platform.LocalDensity
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art

@Composable
fun Glyph(id: Int, label: String? = null, tint: Color = MaterialTheme.colorScheme.primary, size: Int = 20) {
    Icon(painterResource(id), label, Modifier.size(size.dp), tint)
}

private val round = RoundedCornerShape(20.dp)
private const val school = "哈尔滨工业大学（威海）"

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, round)
        .padding(horizontal = 14.dp, vertical = 8.dp), content = content)
}

@Composable
fun CampusTabs(model: CampusModel, guest: Boolean, leaveGuest: () -> Unit) {
    val owner = if (guest || model.preview) GUEST else model.reader ?: GUEST
    val appearance = remember(owner,model.preview) { AccountAppearanceStore(model.getApplication(),owner) }
    LaunchedEffect(appearance) { appearance.load() }
    CompositionLocalProvider(LocalAccountAppearance provides appearance.profile, LocalPublisher provides appearance) {
        CampusContent(model,guest,owner,appearance,leaveGuest)
    }
}

@Composable
private fun CampusContent(model: CampusModel, guest: Boolean, owner: String, appearance: AccountAppearanceStore,
                          leaveGuest: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val journal = remember(owner) { model.journal(owner) }
    val updates = remember { AppUpdates(context.applicationContext) }
    ObserveAppUpdates(updates,BuildConfig.STUDENT_API && !guest && !model.preview && model.account != null)
    JournalErrors(journal)
    LaunchedEffect(owner,journal) { FocusStore.get(context).select(owner,journal) }
    var toolQuery by rememberSaveable(owner) { mutableStateOf("") }
    var tab by rememberSaveable(owner) { mutableIntStateOf(if (model.preview) 1 else 0) }
    var schedule by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var site by rememberSaveable(owner) { mutableStateOf("") }
    var followUp by remember(journal) { mutableStateOf<AdviceChat?>(null) }
    val reader = model.reader?.takeUnless { guest }
    val homePrefs = remember(owner) { context.getSharedPreferences("home-layout", android.content.Context.MODE_PRIVATE) }
    val homeKey = when { guest -> GUEST; model.preview -> previewOwner; else -> owner }
    var home by remember(homeKey) {
        val raw = homePrefs.getString(homeKey, null)
        mutableStateOf(if (homePrefs.getBoolean("events:$homeKey",false)) decodeHome(raw) else upgradeHome(raw))
    }
    val placement = remember(homeKey, home) { HomePlacement(home) }
    LaunchedEffect(homeKey) {
        if (!homePrefs.getBoolean("events:$homeKey",false)) homePrefs.edit()
            .putString(homeKey,encodeHome(home)).putBoolean("events:$homeKey",true).apply()
    }
    var initialArticle by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var initialMessage by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    val live = model.live?.takeUnless { guest }
    ObserveTaskSync(journal, live)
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
        if (guest && target==GUEST && id=="test") {
            site="messages"
            initialMessage="test"
        } else if (target == reader && live != null) {
            dialog = ""
            schedule = false
            initialMessage = id.takeUnless { it=="test" }
            site = if (id=="test") "message-settings" else "messages"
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
    val scroll = listOf(rememberScrollState(), rememberScrollState(), rememberScrollState(), rememberScrollState())
    val academic = !guest && !model.preview && model.academic
    val week = model.weeks.find { it.number == model.currentWeek }
    val status = when {
        !academic -> "登录教务账号查看课表"
        model.busy && model.scheduleMessage == null -> model.collecting?.let { "正在同步$it…" } ?: "正在核对本学期课表…"
        model.error != null -> model.error.orEmpty()
        else -> model.scheduleMessage ?: "课表尚未加载"
    }
    fun openSchedule() {
        if (guest && BuildConfig.STUDENT_API) return leaveGuest()
        if (week != null) schedule = true else dialog = "课程表"
    }
    fun openFunction(destination: String) {
        val name = destination.substringBefore(':')
        if (site in listOf("messages","message-settings","important")) site = ""
        initialArticle = destination.substringAfter(':', "").takeIf { it.isNotBlank() }
        initialMessage = null
        dialog = ""
        if (guest && BuildConfig.STUDENT_API && name in listOf("考试安排", "空闲教室", "查成绩", "教务个人数据", "校园资讯", "校招信息")) return leaveGuest()
        toolUrl(name)?.let { url ->
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "未找到可打开链接的应用", Toast.LENGTH_SHORT).show()
            } catch (_: SecurityException) {
                Toast.makeText(context, "系统限制了打开此链接", Toast.LENGTH_SHORT).show()
            }
            return
        }
        when (name) {
            "课程表" -> openSchedule()
            "数据统计" -> site = "statistics"
            "重要事情" -> site = "important"
            "首页卡片" -> site = "home-edit"
            "消息通知", "消息中心" -> { site=""; tab=2 }
            "外观与主题" -> site = "appearance"
            "桌面组件" -> site = "widgets"
            "组织认证" -> if (model.academic && owner != GUEST) site = "organization"
            "问题反馈" -> site = "feedback"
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
            "奶蛙工作台" -> site = "assistant-hub"
            "联合规划" -> site = "assistant-review"
            "目标与规划" -> site = "goals"
            "复习试排" -> site = "study"
            "管理关注" -> site = "insights"
            "模型与 API" -> site = "assistant-settings"
            "记忆管理" -> site = "assistant-memory"
            "闲置集市" -> if (reader == null || model.preview) dialog = name else site = "market"
            "好物分享" -> if (reader == null) dialog = "好物分享" else site = "shares"
            "经验分享" -> if (reader == null || model.preview) dialog = name else site = "experiences"
            "临时组队" -> if (reader == null || model.preview) dialog = "本校学生专享" else site = "teams"
            "任务委托" -> if (reader == null || model.preview) dialog = "本校学生专享" else site = "errands"
            "同频交友" -> site = "friendship"
            "活动日历" -> site = "events"
            "每日复盘" -> site = "review"
            "个人知识库", "个人资料库" -> site = "library"
            "待办清单" -> site = "tasks"
            "番茄专注" -> context.startActivity(android.content.Intent(context, FocusActivity::class.java))
            "AI 日报" -> if (daily == null) dialog = "登录后查看" else site = "daily"
            "校园资讯", "校招信息" -> if (guest || model.preview) dialog = "本校学生专享" else {
                model.campusDenied = false
                site = if (name == "校园资讯") "today" else "employment"
            }
            else -> dialog = name
        }
    }
    ObserveCampusWidgets(model,journal) { site=""; schedule=false; dialog=""; openFunction(it) }
    ObserveMessages(model, journal, site)
    ObserveUsage(journal.owner, if (schedule) "课程表" else site.ifEmpty { listOf("首页", "功能", "消息", "我的")[tab] })
    val route = when {
        schedule && week != null -> "schedule"
        dialog == "个人资料明文导出" -> "export"
        else -> site
    }
    // 只在当前账号授权期间共享读取结果，切换页面不重建订阅或重复请求。
    val local = rememberHomeJournal(journal,placement.cards)
    val gradesHidden = context.getSharedPreferences("school-display",0).getBoolean(owner,false)
    val events = rememberEvents(model,journal,site=="events",
        site.isEmpty() && tab==0 && !schedule && placement.cards.any { it.id=="ai" },initialArticle,gradesHidden)
    val records = remember(journal,academic,gradesHidden,model.academics.homeRevision,model.academicRevision) {
        HomeRecords(model.academics,owner,academic,gradesHidden)
    }
    val (important,insights) = key(journal,academic,gradesHidden,insightPermissions.intValue,model.campusDenied,model.academics.cleared) {
        rememberImportant(model,journal,records,site == "important" || placement.cards.any { it.id == "important" }) to
            rememberHomeInsights(model,journal,records)
    }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
        colors.surfaceContainerHigh,colors.background,colors.background))).mintEnter(route)) {
        if (site=="appearance") {
            AppearancePage(owner) { site="" }
            return@Box
        }
        if (site=="widgets") {
            WidgetGallery(owner) { site="" }
            return@Box
        }
        if (site=="events") {
            key(events) { EventScreen(events,initialArticle,{ initialArticle = null; site = "" },::openFunction) }
            return@Box
        }
        if (site == "important") {
            key(owner) { ImportantScreen(important,{ site = "" },::openFunction) }
            return@Box
        }
        if (site == "home-edit") {
            key(homeKey) {
                HomeEditor(home, cancel = { site = "" }) {
                    homePrefs.edit().putString(homeKey, encodeHome(it)).apply()
                    home = it
                    site = ""
                }
            }
            return@Box
        }
        if (site == "library") {
            key(homeKey) { LibraryScreen(homeKey, reader != null && !model.preview && !guest) { site = "" } }
            return@Box
        }
        if (site == "statistics") {
            key(owner) { StatisticsScreen(model, journal) { site = "" } }
            return@Box
        }
        if (site == "organization" && model.academic && owner != GUEST) {
            key(owner) { OrganizationScreen(model.getApplication(), owner) { site = "" } }
            return@Box
        }
        if (site == "feedback") {
            key(owner) {
                FeedbackScreen(model, owner, login = {
                    site = ""
                    if (model.preview) model.leavePreview() else leaveGuest()
                }) { site = "" }
            }
            return@Box
        }
        if (site == "messages" || site == "message-settings") {
            key(owner, site, initialMessage) {
                MessageScreen(model, journal, initialSettings = site == "message-settings", initialId = initialMessage,
                    close = { initialMessage = null; site = "" }, open = ::openFunction)
            }
            return@Box
        }
        if (site.startsWith("school/") && reader != null) {
            key(reader, site) {
                AcademicScreen(model, reader, site.substringAfter('/'), { site = "" }) {
                    site = ""
                    openSchedule()
                }
            }
            return@Box
        }
        if (site == "study") {
            key(owner) { StudyPlanningScreen(journal) { site = "" } }
            return@Box
        }
        if (site == "goals" || site == "insights") {
            key(owner,site) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding()) {
                    if (site == "goals") AgentPlanScreen(journal,{ site = "" },workbench={ openFunction("奶蛙工作台") })
                    else AgentInsightSettings(model,journal) { site = "" }
                }
            }
            return@Box
        }
        if (site == "advice") {
            val chat = followUp
            if (chat == null || !chat.valid() || chat.fact.expires?.isAfter(homeClock().atZone(beijing).toInstant()) == false) {
                LaunchedEffect(chat) {
                    followUp = null
                    site = ""
                    Toast.makeText(context,"建议已更新，请重新查看",Toast.LENGTH_SHORT).show()
                }
            } else key(chat) {
                val session = remember { model.assistant(journal) }
                DisposableEffect(chat) {
                    onDispose {
                        session.stop()
                        followUp = null
                    }
                }
                AssistantScreen(model,journal,session,"",chat) { site = "" }
            }
            return@Box
        }
        if (site in setOf("assistant","assistant-settings","assistant-memory","assistant-hub","assistant-review")) {
            key(owner, site) {
                val start = when (site) {
                    "assistant-settings" -> "settings"
                    "assistant-memory" -> "library"
                    "assistant-hub" -> "hub"
                    "assistant-review" -> "review"
                    else -> ""
                }
                AssistantScreen(model, journal, remember { model.assistant(journal) }, start, navigate=::openFunction) { site = "" }
            }
            return@Box
        }
        if (site == "teams" && reader != null && !model.preview) {
            key(reader) { TeamsScreen(model.getApplication(), reader, live, journal, initialArticle) { initialArticle = null; site = "" } }
            return@Box
        }
        if (site == "errands" && reader != null && !model.preview) {
            key(reader) { ErrandsScreen(model.getApplication(), reader) { site = "" } }
            return@Box
        }
        if (site == "friendship") {
            key(owner) { FriendshipScreen(friend, journal, initialArticle) { initialArticle=null; site = "" } }
            return@Box
        }
        if (site == "review") {
            key(owner) { JournalScreen(journal) { site = "" } }
            return@Box
        }
        if (site == "tasks") {
            key(owner) { TaskScreen(journal, model.takeIf { academic }) { site = "" } }
            return@Box
        }
        if (site == "market" && reader != null && !model.preview) {
            key(reader) { MarketScreen(model, initialArticle) { site = "" } }
            return@Box
        }
        if (site == "experiences" && reader != null && !model.preview) {
            key(reader) { ExperienceScreen(model.getApplication(), reader, live, initialPost = initialArticle) { initialArticle = null; site = "" } }
            return@Box
        }
        if (site == "shares" && reader != null) {
            key(reader) { ShareScreen(model, reader, initialPost = initialArticle) { initialArticle = null; site = "" } }
            return@Box
        }
        if (site == "daily" && daily != null) {
            key(reader) { DailyScreen(daily) { site = "" } }
            return@Box
        }
        if (site.isNotEmpty() && site != "daily" && site != "market" && !guest) {
            if (model.campusDenied) {
                LaunchedEffect(Unit) { site = ""; dialog = "本校学生专享" }
                return@Box
            }
            key(model.reader, site) { FeedScreen(model, site, initialArticle = initialArticle) { initialArticle = null; site = "" } }
            return@Box
        }
        if (schedule && week != null) {
            ScheduleScreen(model) { schedule = false }
            return@Box
        }
        if (dialog == "个人资料明文导出") {
            key(journal) {
                if (journal.canExport) PrivateExportScreen(journal) { dialog = "" }
                else LaunchedEffect(Unit) { dialog = "" }
            }
            return@Box
        }
        BackHandler(tab != 0 || guest) { if (tab == 0) leaveGuest() else tab = 0 }
        if (tab == 2) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    MessageScreen(model,journal,false,root=true,close={ tab=0 },open=::openFunction)
                }
                Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom=10.dp),contentAlignment=Alignment.Center) {
                    MintNavigation(tab,messageUnread(owner)) { tab=it }
                }
            }
            return@Box
        }
        val arranging = tab == 0 && placement.editing
        BackHandler(arranging) { placement.cancel() }
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            val state = scroll[tab]
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val topGap = when (tab) { 0 -> 96.dp; 1 -> 68.dp; else -> 78.dp }
            Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                Column(Modifier.fillMaxSize().mintEnter(tab).verticalScroll(state)
                    .padding(horizontal = 18.dp).padding(top = topGap + 42.dp * (fontScale - 1f),
                        bottom = 106.dp * fontScale), verticalArrangement = Arrangement.spacedBy(if (tab == 1) 9.dp else 13.dp)) {
                    if (model.busy && !model.restoring) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (tab == 0 && !arranging && !guest && !model.preview) updates.prompt?.let { release ->
                        ServiceNoticeCard("问小懂 " + release.version + " 已发布","新版本可用，点击查看更新内容",
                            "当前版本 " + BuildConfig.VERSION_NAME,{ updates.dialog=true },updates::dismissVersion)
                    }
                    if (tab==0 && live!=null && !arranging) {
                        ServiceNoticeBanner(model.getApplication(),journal.owner) { id ->
                            initialMessage=id
                            site="messages"
                        }
                    }
                    if (guest && BuildConfig.STUDENT_API) {
                        FilledTonalButton(onClick = leaveGuest, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) {
                            Text("教务处登录 · 无需注册")
                        }
                    }
                    if (academic && (tab != 0 || !model.localAcademics || model.collecting != null)) SyncStatus(model)
                    if (!guest && model.error != null) Panel {
                        Text(model.error.orEmpty(), color = colors.error)
                        if (!model.busy) TextButton({ if (academic) model.advance() else model.refresh() }) { Text("重试") }
                    }
                    when (tab) {
                        0 -> HomeCards(placement,state,model,journal,week,status,daily,important,insights,local,records,events,::openFunction) { note ->
                            val session = model.assistant(journal)
                            val report = insights.report ?: return@HomeCards
                            if (session.busy && session.ready) {
                                Toast.makeText(context,"奶蛙正在处理其他请求，请稍后追问",Toast.LENGTH_SHORT).show()
                                return@HomeCards
                            }
                            val permission = insightPermissions.intValue
                            val access = session.accessRevision
                            val cleared = model.academics.cleared
                            val denied = model.campusDenied
                            val day = java.time.LocalDate.now(beijing)
                            followUp = AdviceChat(note.fact,report.adviceFor(note)) {
                                model.reader == owner && model.account?.canUse(owner,java.time.Instant.now().epochSecond) == true &&
                                    permission == insightPermissions.intValue && day == java.time.LocalDate.now(beijing) &&
                                    cleared == model.academics.cleared && denied == model.campusDenied &&
                                    access == session.accessRevision &&
                                    insights.report?.notes?.any { it.fact.key == note.fact.key } == true &&
                                    report.academic == model.academicRevision && report.journal == journal.version &&
                                    (note.fact.source !in listOf(CampusSource.GRADES,CampusSource.GPA) ||
                                        !context.getSharedPreferences("school-display",0).getBoolean(owner,false))
                            }
                            site = "advice"
                        }
                        1 -> CampusTools(homePrefs, homeKey, week, toolQuery, { toolQuery = it }, ::openFunction)
                        else -> MyPage(model, guest, appearance, updates, ::openSchedule) {
                            openFunction(if (it == "消息通知") "通知设置" else it)
                        }
                    }
                }
                if (arranging) HomePlacementTitle(placement) else CampusTitle(tab, state, week, journal.owner, ::openFunction)
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)) {
                if (arranging) HomePlacementActions(placement) {
                    homePrefs.edit().putString(homeKey, encodeHome(placement.cards)).apply()
                    home = placement.cards
                    placement.cancel()
                } else MintNavigation(tab,messageUnread(owner)) { tab = it }
            }
        }
    }
    if (dialog.isEmpty() || dialog == "个人资料明文导出") return
    if (dialog in listOf("应用设置", "隐私与安全", "数据与同步")) {
        CampusSettings(dialog, model, journal, academic, guest, { dialog = "" }, ::openFunction)
        return
    }
    val offerLogin = dialog == "本校学生专享" || dialog == "教务登录" || (dialog == "课程表" && !academic)
    val exiting = dialog == "退出登录" || dialog == "返回登录"
    AlertDialog(onDismissRequest = { dialog = "" }, title = { Text(dialog) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (dialog) {
                    "闲置集市" -> Text("请先登录问小懂或教务账号。未绑定教务的账号也可以在同城购买。")
                    "好物分享" -> Text("好物分享仅限本校同学，请使用已关联学校的问小懂账号登录。")
                    "经验分享" -> Text("经验分享仅限本校同学，请使用已核验学校身份的账号登录。")
                    "登录后查看" -> Text("登录问小懂后即可查看 AI 日报。")
                    "本校学生专享" -> Text("仅限本校学生查看，请先关联教务身份。可使用哈工大（威海）教务账号或已绑定的问小懂账号登录。")
                    "课程表" -> {
                        Text(status)
                        if (academic && !model.busy) TextButton({ dialog = ""; model.refreshSchedule() }) { Text("同步课表") }
                    }
                    "退出登录", "返回登录" -> Text(if (academic) "退出会清除登录凭据。课表等教务资料将加密保留，仅同一教务账号重新登录后可查看。"
                        else "确定返回登录页吗？")
                    "教务登录" -> Text("请先使用教务账号登录，再查看教务数据。")
                    else -> Text("此功能暂未开放。")
                }
            }
        },
        confirmButton = {
            TextButton({
                dialog = if (offerLogin) {
                    if (guest || model.preview) "返回登录" else "退出登录"
                } else ""
                if (exiting) when {
                    guest -> leaveGuest()
                    model.preview -> model.leavePreview()
                    else -> model.logout()
                }
            }) { Text(if (exiting) "确认退出" else if (offerLogin) "切换到教务登录" else "知道了") }
        },
        dismissButton = { if (exiting || offerLogin) TextButton({ dialog = "" }) { Text("取消") } })
}

@Composable
private fun CampusTitle(tab: Int, scroll: ScrollState, week: Week?, owner: String, show: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    val threshold = with(LocalDensity.current) { 20.dp.roundToPx() }
    val compact by remember(scroll, threshold) { derivedStateOf { scroll.value > threshold } }
    val collapse by animateFloatAsState(if (compact) 1f else 0f, label = "收起页标题")
    // 标题覆盖滚动内容时占据命中区域，避免点击穿透到待办或其他卡片。
    Row(Modifier.fillMaxWidth().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
        .background(Brush.verticalGradient(listOf(c.background,c.background.copy(alpha=.92f))))
        .padding(horizontal = 17.dp, vertical = (11f - collapse * 6).dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (tab == 0 && collapse < 1f) {
                val date = localToday(beijing)
                Text(date.format(DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)) +
                    (week?.let { " · 第${it.number}周" } ?: ""),
                    Modifier.height((23 * (1 - collapse) * LocalDensity.current.fontScale).dp),
                    fontSize = 13.sp, lineHeight = 19.sp, color = c.onSurfaceVariant)
            }
            Text(listOf("今天", "功能","消息", "我的")[tab], fontSize = (31 - collapse * 11).sp,
                lineHeight = (41 - collapse * 14).sp, fontWeight = FontWeight.Bold)
        }
        if (tab == 0) MintIcon(Art.mint_sliders_horizontal, "编辑首页") { show("首页卡片") }
        if (tab == 3) MintIcon(Art.mint_settings, "应用设置") { show("应用设置") }
        else {
            val unread = messageUnread(owner)
            BadgedBox(badge = { if (unread > 0) Badge { Text(if (unread > 99) "99+" else unread.toString()) } }) {
                MintIcon(Art.mint_bell, "消息中心") { show("消息中心") }
            }
        }
    }
}

@Composable
private fun MyPage(model: CampusModel, guest: Boolean, appearance: AccountAppearanceStore, updates: AppUpdates,
                   schedule: () -> Unit, show: (String) -> Unit) {
    val account = model.account
    val academic = !guest && !model.preview && model.academic
    val c = MaterialTheme.colorScheme
    val fallback = if (model.preview) "威海校区学生" else if (academic) "教务账号" else account?.username ?: "体验访客"
    val profile = appearance.profile
    val scope = rememberCoroutineScope()
    var editing by remember(appearance) { mutableStateOf(false) }
    val temporary = guest || model.preview
    val remote = appearance.remote
    LaunchedEffect(appearance,appearance.ready) { if (appearance.ready) appearance.refresh() }
    if (editing) key(appearance) {
        AccountAppearanceEditor(remote?.editor ?: profile,if (temporary) fallback else "校园同学",temporary,
            { editing = false },appearance::save)
    }
    Row(Modifier.fillMaxWidth().background(c.surface, round).mintPress()
        .clickable(enabled = appearance.ready || appearance.failed,onClickLabel = "编辑头像和昵称") {
            when {
                appearance.failed -> scope.launch { appearance.load() }
                temporary -> editing = true
                appearance.offline || remote == null -> scope.launch {
                    appearance.refresh()
                    editing = !appearance.offline && appearance.remote != null
                }
                else -> editing = true
            }
        }.padding(18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        AccountAvatar(profile,fallback,58)
        Column(Modifier.weight(1f)) {
            Text(profile.nickname.ifBlank { fallback }, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (model.preview) "$school · 仅公开信息" else if (model.authenticated) "$school · 教务已认证" else if (guest) "尚未登录" else "问小懂账号",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val status = when {
                appearance.failed -> "资料读取失败，点击重试"
                appearance.offline -> "公开资料未同步，点击重试"
                remote?.status == "pending" -> "审核中，暂时展示上次通过的资料"
                remote?.status == "rejected" -> "已退回 · " + remote.reason.ifBlank { "请修改后重提" }
                remote != null && remote.version == null && profile != AccountAppearance() -> "本机资料尚未公开，点此确认同步"
                else -> ""
            }
            if (status.isNotEmpty()) Text(status,color = c.primary,fontSize = 13.sp)
        }
        Text(if (appearance.failed) "重试" else "编辑",color = c.primary,fontSize = 14.sp)
    }
    val groups = listOf(
        buildList {
            add("教务个人数据" to Art.mint_graduation_cap)
            if (academic) add("组织认证" to Art.mint_badge_check)
            add("首页卡片" to Art.mint_panels_top_left)
            add("外观与主题" to Art.mint_sliders_horizontal)
            add("桌面组件" to Art.mint_layout_grid)
        },
        listOf("我的 AI 伙伴" to Art.mint_sparkles, "模型与 API" to Art.ic_box, "记忆管理" to Art.mint_bookmark,
            "目标与规划" to Art.mint_target, "管理关注" to Art.mint_heart),
        listOf("数据与同步" to Art.mint_cloud, "消息通知" to Art.mint_bell, "隐私与安全" to Art.mint_shield_check,
            "问题反馈" to Art.mint_messages_square)
    )
    for (group in groups) {
        Panel {
            group.forEachIndexed { index, (name, icon) ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                Row(Modifier.fillMaxWidth().mintPress().clickable { show(name) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val tone = c.primary
                    Box(Modifier.background(tone.copy(alpha = .12f), RoundedCornerShape(9.dp)).padding(6.dp)) {
                        Glyph(icon, tint = tone, size = 18)
                    }
                    Text(name, Modifier.weight(1f).padding(start = 10.dp), fontSize = 15.sp)
                    if (name == "我的 AI 伙伴") Text("奶蛙", fontSize = 14.sp, color = c.onSurfaceVariant)
                    Glyph(Art.mint_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 16)
                }
            }
        }
    }
    Text("使用自己的 API，费用以模型服务商账单为准", style = MaterialTheme.typography.bodySmall,
        color = c.onSurfaceVariant)
    if (account != null) {
        Text(model.lastCheck?.let { "上次验证　$it" } ?: "尚未核实账号信息")
        OutlinedButton(model::refresh, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) { Text("刷新账号信息") }
    }
    if (academic) OutlinedButton(schedule, Modifier.fillMaxWidth()) { Text("查看课表") }
    if (BuildConfig.STUDENT_API && !model.preview) Panel { AppUpdateRow(updates) }
    val exit = if (guest) "返回登录" else "退出登录"
    TextButton({ show(exit) }, enabled = academic || !model.busy, modifier = Modifier.fillMaxWidth()) {
        Text(exit, color = MaterialTheme.colorScheme.error)
    }
    CommunityFooter()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CampusSettings(title: String, model: CampusModel, journal: JournalSession, academic: Boolean,
                           guest: Boolean, dismiss: () -> Unit, open: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = c.background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)
            .padding(bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(dismiss) { Text("完成") }
            }
            when (title) {
                "应用设置" -> {
                    AgentGroup {
                        for (item in listOf("外观与主题", "桌面组件", "首页卡片", "通知设置", "数据与同步", "隐私与安全", "模型与 API", "问题反馈")) {
                            Row(Modifier.fillMaxWidth().mintPress().clickable { open(item) }.heightIn(min = 46.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(item, Modifier.weight(1f))
                                Glyph(Art.mint_chevron_right, tint = c.onSurfaceVariant, size = 17)
                            }
                        }
                    }
                    AgentCaption("外观与动效跟随系统设置")
                }
                "数据与同步" -> {
                    AgentGroup { CacheSettings(model.getApplication()) }
                    AgentGroup {
                        if (journal.canExport) TextButton({ open("个人资料明文导出") }) {
                            Text("个人资料明文导出")
                        } else AgentCaption("登录后可导出本机保存的个人资料。")
                    }
                }
                else -> {
                    AgentGroup {
                        Text("账号与凭据", style = MaterialTheme.typography.titleMedium)
                        AgentCaption(when {
                            guest -> "体验模式不读取教务资料。"
                            academic -> "问小懂手机登录有效期为一年。教务账号和密码在手机加密保存，教务验证失效仅暂停教务功能。退出登录会清除本机登录资料。"
                            else -> "问小懂手机登录有效期为一年。"
                        })
                    }
                    AgentGroup {
                        Text("奶蛙助手", style = MaterialTheme.typography.titleMedium)
                        AgentCaption("在模型设置中管理资料发送授权。")
                        TextButton({ open("模型与 API") }) { Text("模型与 API") }
                    }
                }
            }
        }
    }
}
