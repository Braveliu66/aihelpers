package cn.youpu.campus

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate

@Composable
internal fun AgentWatchButton(journal: JournalSession, source: CampusSource, title: String, watchId: String = "") {
    if (journal.owner == GUEST || source !in ToolRegistry.sources || title.isBlank()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember(title,source,watchId) { mutableStateOf(false) }
    var watch by remember(title,source,watchId) { mutableStateOf(false) }
    TextButton({ confirm = true }) { Text(if (watch) "已关注" else "帮我盯着") }
    if (confirm) {
        val item = InsightWatch(source,watchId,title)
        var state by remember { mutableStateOf<InsightState?>(null) }
        LaunchedEffect(journal,item) { journal.attempt { state = insightState(context,journal.owner) } }
        val followed = state?.watches?.contains(item) == true
        AlertDialog(onDismissRequest = { confirm = false },title = { Text(if (followed) "停止单项关注？" else "帮我盯着") },
            text = { Text("$title\n将按${if (watchId.isBlank()) "同名项目" else "这条记录"}匹配，首页更新时结合已授权的信息给建议。单项关注独立于分类开关，取消不影响已有分类授权。") },
            confirmButton = { TextButton({
                confirm = false
                scope.launch { journal.attempt {
                    val saved = insightState(context,journal.owner) { current ->
                        if (current.watches.contains(item) == followed) current.toggle(item)
                    }
                    watch = item in saved.watches
                    cancelInsightNotice(context,journal.owner)
                    cancelCompanionCheck(context,journal.owner)
                } }
            },enabled = state != null) { Text(if (followed) "取消关注" else "确认关注") } },
            dismissButton = { TextButton({ confirm = false }) { Text("返回") } })
    }
}

@Composable
internal fun AgentInsightSettings(model: CampusModel, journal: JournalSession, back: () -> Unit) {
    val context = LocalContext.current
    val owner = journal.owner
    val scope = rememberCoroutineScope()
    var state by remember(owner) { mutableStateOf<InsightState?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun update(recheck: Boolean = false, change: (InsightState)->Unit) {
        if (saving || owner != model.reader) return
        saving = true
        scope.launch {
            try { journal.attempt {
                val saved = insightState(context,owner,change)
                state = saved
                cancelInsightNotice(context,owner)
                if (recheck && saved.notify && CampusSource.TASKS in saved.enabled)
                    scheduleCompanionCheck(context,owner,saved.intervention.busyUntil,replace=true)
                else cancelCompanionCheck(context,owner)
            } } finally { saving = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) update { it.setStrong(true) }
        else Toast.makeText(context,"系统通知未开启，建议仍在首页可见。",Toast.LENGTH_SHORT).show()
    }
    AgentPage("主动分析与关注",{ if (!saving) back() }) {
        if (owner == GUEST || model.reader != owner) {
            Text("登录后可按类别开启主动分析，访客不保存关注记录。")
            return@AgentPage
        }
        LaunchedEffect(owner) { journal.attempt { state = insightState(context,owner) } }
        val current = state ?: return@AgentPage
        Text("陪伴模式",style = MaterialTheme.typography.titleMedium)
        AgentGroup {
            for (strong in listOf(false,true)) {
                val selected = current.notify == strong
                Row(Modifier.fillMaxWidth().selectable(selected,enabled = !saving,role = Role.RadioButton) {
                    if (!selected) {
                        if (strong && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else update { it.setStrong(strong) }
                    }
                }.padding(vertical=8.dp),verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected,null,enabled = !saving)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(if (strong) "强提醒" else "弱陪伴",fontWeight = FontWeight.SemiBold)
                        AgentCaption(if (strong) "仅明确影响计划时发通知。专注、上课和免打扰期间推迟，结束后重新核对。"
                            else "仅在应用内显示建议，不发主动通知。")
                    }
                }
            }
            if (current.notify) {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (!manager.areNotificationsEnabled() || !MessagePrefs(model.getApplication<Application>(),owner).enabled("ai") ||
                    manager.getNotificationChannel("message-ai")?.importance == NotificationManager.IMPORTANCE_NONE)
                    AgentCaption("助手通知已关闭，暂时只在应用内显示。请检查消息设置和系统通知权限。")
                if (CampusSource.TASKS !in current.enabled) AgentCaption("开启「目标、进度与待办」后才能核对计划风险。")
            }
            AgentCaption("不改变已设的提醒、数据授权和后台模型设置。上课时段依据已设置的课程作息。")
        }
        key(owner) { InterventionSettings(current,saving) { update(recheck=true,change=it) } }
        Text("主动分析来源",style=MaterialTheme.typography.titleMedium)
        AgentCaption("首页会根据本机资料、问小懂公开更新和已授权的目标与待办给建议。不会刷新学校或自动改计划。后台模型需另行授权并设置预算。")
        AgentGroup {
            for (source in ToolRegistry.sources) {
                val checked = source in current.enabled
                val needsSchool = source in setOf(CampusSource.EXAMS,CampusSource.SCHEDULE,CampusSource.GRADES,CampusSource.GPA,CampusSource.ROOMS)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when (source) {
                        CampusSource.TASKS -> "目标、进度与待办"
                        CampusSource.SCHEDULE -> "本周课表"
                        else -> source.label
                    },Modifier.weight(1f))
                    Switch(checked,{ value -> update { it.allow(source,value) } },
                        enabled = !saving && (checked || !needsSchool || model.academic))
                }
            }
        }
        AgentCaption("关闭分类会同时清除该类已关注项目。仅关注单项时，在查询结果点「帮我盯着」。")
        Text("单项关注 · ${current.watches.size}",style = MaterialTheme.typography.titleMedium)
        for (item in current.watches) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${item.source.label} · ${item.title}",Modifier.weight(1f))
            TextButton({ update { it.toggle(item) } },enabled = !saving) { Text("取消关注") }
        }
        current.data.optString("warnings").takeIf { it.isNotBlank() }?.let { Text(it) }
    }
}

internal class HomeInsights {
    var report by mutableStateOf<InsightReport?>(null)
    var review by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
}

@Composable
internal fun rememberHomeInsights(model: CampusModel, journal: JournalSession, records: HomeRecords): HomeInsights {
    val context = LocalContext.current
    val owner = journal.owner
    val today = localToday(beijing)
    val home = remember(journal,today) { HomeInsights() }
    val retry = home.retry
    val guest = owner == GUEST
    val cache = remember(journal,today,retry) { InsightFeedCache() }
    LaunchedEffect(home,journal.version,model.academicRevision,model.weeks,retry,insightPermissions.intValue) {
        home.review = null
        if (!guest && model.reader == owner) journal.attempt {
            home.review = reviewGoalProgress(context,owner)
        }
    }
    LaunchedEffect(home) {
        if (!guest) adviceReady.collect { id ->
            if (id != owner || model.reader != owner) return@collect
            val fresh = home.report ?: return@collect
            journal.attempt {
                val state = insightState(context,owner)
                if (home.report === fresh && state.candidate()?.key == fresh.notes.firstOrNull()?.fact?.key)
                    home.report = fresh.copy(state=state)
            }
        }
    }
    LaunchedEffect(home,owner) {
        if (!guest) AgentCoordinator.changes.collect { id ->
            if (id != owner || model.reader != owner) return@collect
            val old = home.report ?: return@collect
            journal.attempt {
                val state = insightState(context,owner)
                val fresh = journal.read { AgentTaskStore(this).list() }
                    .filterNot { model.campusDenied && it.kind.source != CampusSource.TASKS }
                    .mapNotNull { it.homeNote(state,Instant.now()) }
                if (old === home.report && old.state.revision == state.revision) {
                    val kept = old.notes.filterNot { it.fact.id.startsWith("delegation/") }
                    home.report = old.copy(notes=(kept + fresh).sortedByDescending { it.rank })
                }
            }
        }
    }
    LaunchedEffect(home,journal.version,records,model.weeks,model.live?.revision("campus"),retry) {
        if (guest) return@LaunchedEffect
        home.failed = false
        try {
            val fresh = refreshInsights(model,journal,cache,records) { local ->
                val old = home.report
                val remote = old?.notes.orEmpty().filter { it.fact.source in setOf(CampusSource.NOTICES,
                    CampusSource.LECTURES,CampusSource.JOBS,CampusSource.DAILY) && it.fact.expires?.isAfter(Instant.now()) != false }
                val merged = local.copy(notes = (local.notes + remote).sortedByDescending { it.rank },
                    warnings = old?.warnings ?: local.warnings)
                if (merged.state.candidate()?.key != merged.notes.firstOrNull()?.fact?.key)
                    merged.state.data.remove("advice")
                if (model.reader == owner && !merged.sameCard(old)) home.report = merged
            }
            if (model.reader == owner) {
                if (!fresh.sameCard(home.report)) home.report = fresh
                postCompanionRisk(context,owner,fresh.notes,fresh.state.revision)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { home.failed = true }
    }
    return home
}

@Composable
internal fun AdviceDetails(note: InsightNote, advice: String, close: ()->Unit, open: (String)->Unit,
                           plan: ()->Unit, original: (String)->Unit, ask: ()->Unit) {
    val fact = note.fact
    AlertDialog(onDismissRequest = close, title = { Text(fact.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(fact.detail)
                Text("奶蛙建议",color = MaterialTheme.colorScheme.primary,fontWeight = FontWeight.Bold)
                Text(note.reason)
                if (advice.isNotBlank()) Text(advice)
                AgentCaption(listOf(fact.source.label,fact.checked).filter { it.isNotBlank() }.joinToString(" · "))
                fact.destination()?.let { target ->
                    TextButton({ close(); open(target) }) {
                        Text("查看" + if (target == "联合规划" || target == "奶蛙工作台") target else fact.source.label)
                    }
                }
                if (fact.link.isNotEmpty()) TextButton({ original(fact.link) }) { Text("查看原文") }
                if (fact.source == CampusSource.EXAMS)
                    TextButton({ close(); open("复习试排") }) { Text("安排复习") }
                if (note.plan.isNotEmpty()) TextButton({ close(); plan() }) { Text("核对调整草案") }
            }
        },
        confirmButton = {
            Button({ close(); ask() }) { Text("继续追问") }
        },
        dismissButton = { TextButton(close) { Text("关闭") } })
}

@Composable
internal fun AgentInsightHome(model: CampusModel, journal: JournalSession, home: HomeInsights,
                              current: InsightReport?, note: InsightNote?, open: (String)->Unit,
                              compact: Boolean, hero: Boolean, ask: (InsightNote)->Unit) {
    val context = LocalContext.current
    val owner = journal.owner
    val guest = owner == GUEST
    val today = localToday(beijing)
    val scope = rememberCoroutineScope()
    val chat = { open("聊一聊") }
    val workbench = { open("奶蛙工作台") }
    val manage = { open("管理关注") }
    val schedule = { open("课程表") }
    val focus by journal.focus.view.collectAsStateWithLifecycle()
    val scene = when {
        focus?.let { it.owner == owner && it.canSee && it.timer.running && it.timer.phase == Phase.FOCUS } == true ->
            CompanionScene.Focus
        note != null -> CompanionScene.Advice
        else -> CompanionScene.Idle
    }
    @Composable fun ReviewLink() {
        if (note != null) return
        if (owner != model.reader || model.account?.canUse(owner,Instant.now().epochSecond) != true) return
        home.review?.let { summary ->
            Text(summary,Modifier.fillMaxWidth().clickable(onClickLabel = "查看联合规划") { open("联合规划") }
                .padding(vertical=8.dp),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.primary)
        }
    }
    var draft by remember(home) { mutableStateOf<Pair<InsightReport,List<PlanItem>>?>(null) }
    val now = homeClock().atZone(beijing).toInstant()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    val panel = Modifier.fillMaxWidth().clip(shape)
        .then(if (hero) Modifier else Modifier.background(Brush.horizontalGradient(
            listOf(colors.surface,colors.surface,colors.primaryContainer.copy(alpha = .62f)))))
    val retryable = !guest && (home.failed || current?.state?.enabled?.isNotEmpty() == true ||
        current?.state?.watches?.isNotEmpty() == true)
    draft?.let { (from,items) ->
        Dialog(onDismissRequest = { if (!journal.writing) draft = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            AgentPlanDraft(journal,items,{ draft = null }) {
                model.reader == owner && from.academic == model.academicRevision &&
                    model.account?.canUse(owner,Instant.now().epochSecond) == true &&
                    from.journal == journal.version && today == LocalDate.now(beijing) &&
                    from.notes.none { n -> n.fact.expires?.let { it <= Instant.now() } == true }
            }
        }
    }
    if (note == null || current == null) {
        var options by remember { mutableStateOf(false) }
        Column(Modifier.mintPress().then(panel).clickable(onClickLabel = "和奶蛙聊天",onClick = chat)
            .padding(horizontal = if (compact) 12.dp else 16.dp,vertical = 11.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),verticalAlignment = Alignment.CenterVertically) {
                if (!compact) {
                    FrogEntry(journal, 44.dp, scene = scene, onOpen = workbench)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    if (compact) FrogEntry(journal, 40.dp, scene = scene, onOpen = workbench)
                    Text("问问奶蛙",fontWeight = FontWeight.SemiBold,fontSize = 16.sp,lineHeight = 22.sp)
                    Text("AI 对话  ›",color = colors.primary,fontSize = 13.sp,lineHeight = 18.sp)
                }
                if (!guest) Box {
                    IconButton({ options = true }) { Glyph(R.drawable.mint_ellipsis,"管理关注与安排",colors.onSurfaceVariant) }
                    DropdownMenu(options,{ options = false }) {
                        DropdownMenuItem(text = { Text("管理关注") },onClick = { options = false; manage() })
                        DropdownMenuItem(text = { Text("复习试排") },onClick = { options = false; open("复习试排") })
                        if (!compact) DropdownMenuItem(text = { Text("查看安排") },onClick = { options = false; schedule() })
                        if (retryable) DropdownMenuItem(text = { Text("重新核对") },onClick = { options = false; home.retry++ })
                    }
                }
                if (!compact) Box(Modifier.size(34.dp).background(colors.surface,CircleShape),contentAlignment = Alignment.Center) {
                    Glyph(R.drawable.mint_sparkles,size = 18)
                }
            }
            ReviewLink()
        }
        return
    }
    val fact = note.fact
    @Composable fun PlanLink() {
        val target = fact.destination()
        if (target == "联合规划" || target == "奶蛙工作台") TextButton({ open(target) }) { Text(target) }
    }
    val exams = current.notes.filter { it.fact.source == CampusSource.EXAMS &&
        it.fact.occupied.firstOrNull()?.first?.let { time -> time > now.toEpochMilli() } == true }
    @Composable fun StudyLink() {
        if (exams.isNotEmpty()) TextButton({ open("复习试排") }) {
            Text("安排复习 · " + exams.size + " 场考试")
        }
    }
    fun ignore() {
        scope.launch { journal.attempt {
            insightState(context,owner) { it.dismiss(fact.key) }
            cancelInsightNotice(context,owner)
            cancelCompanionCheck(context,owner)
            home.report = null
            home.retry++
        } }
    }
    var details by remember(current.notes) { mutableStateOf<InsightNote?>(null) }
    val advice = current.adviceFor(note)
    val uri = LocalUriHandler.current
    fun original(link: String) {
        runCatching { uri.openUri(link) }.onFailure {
            Toast.makeText(context,"无法打开原文",Toast.LENGTH_SHORT).show()
        }
    }
    details?.takeIf { it.fact.expires?.isAfter(now) != false }?.let { selected ->
        AdviceDetails(selected, if (selected == note) advice else "", { details = null },open,
            { draft = current to selected.plan },::original) { ask(selected) }
    }
    val suggestion = panel.clickable(onClickLabel = "查看建议详情") { details = note }
    if (compact) {
        Column(suggestion.padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FrogEntry(journal, 40.dp, scene = scene, onOpen = workbench)
            Text("奶蛙建议",fontWeight = FontWeight.SemiBold)
            Text(note.fact.title,maxLines = 2,overflow = TextOverflow.Ellipsis,color = colors.primary)
            Text(note.reason,maxLines = 3,overflow = TextOverflow.Ellipsis,fontSize = 13.sp)
            Button(chat) { Text("AI 对话") }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                StudyLink()
                PlanLink()
                TextButton(manage) { Text("管理关注") }
                TextButton(::ignore) { Text("忽略此条") }
            }
            ReviewLink()
        }
        return
    }
    var expanded by remember(note.fact.key) { mutableStateOf(false) }
    Column(suggestion.padding(16.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FrogEntry(journal, 44.dp, scene = scene, onOpen = workbench)
            Spacer(Modifier.width(8.dp))
            Text("奶蛙建议",Modifier.weight(1f),fontWeight = FontWeight.SemiBold)
            Button(chat) { Text("AI 对话") }
        }
        Text(fact.title,
            style = MaterialTheme.typography.titleMedium,color = MaterialTheme.colorScheme.primary)
        Text(note.reason)
        Text(fact.detail)
        Text(listOf(fact.source.label,fact.checked).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall)
        if (advice.isNotBlank()) Text("模型建议 · $advice")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            StudyLink()
            PlanLink()
            if (note.plan.isNotEmpty()) Button({ draft = current to note.plan }) { Text("核对调整草案") }
            else if (fact.source != CampusSource.TASKS)
                TextButton({ draft = current to listOf(PlanItem("核对${fact.title}",today)) }) { Text("加入待办") }
            if (fact.link.isNotEmpty()) TextButton({ original(fact.link) }) { Text("查看原文") }
            TextButton(::ignore) { Text("忽略此条") }
        }
        ReviewLink()
        val others = current.notes.filter { it != note && it.fact.expires?.isAfter(now) != false }
        if (others.isNotEmpty()) TextButton({ expanded = !expanded }) {
            Text(if (expanded) "收起" else "还有 ${others.size} 条相关事项")
        }
        if (expanded) others.forEach {
            Text("${it.fact.title} · ${it.reason}\n${it.fact.detail}",Modifier.clickable { details = it })
            if (it.plan.isNotEmpty()) TextButton({ draft = current to it.plan }) { Text("核对调整草案") }
        }
        if (current.warnings.isNotEmpty()) AgentCaption("有来源待核实，可在管理关注查看。")
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!guest) TextButton(manage) { Text("管理关注") }
            FilledTonalButton(schedule) { Text("查看安排") }
            if (retryable) TextButton({ home.retry++ }) { Text("重新核对") }
        }
    }
}
