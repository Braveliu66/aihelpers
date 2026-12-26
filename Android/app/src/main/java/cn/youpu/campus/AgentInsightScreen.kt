package cn.youpu.campus

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    fun update(change: (InsightState)->Unit) {
        if (saving || owner != model.reader) return
        saving = true
        scope.launch {
            try { journal.attempt {
                state = insightState(context,owner,change)
                cancelInsightNotice(context,owner)
            } } finally { saving = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) update { it.data.put("alert",true) }
        else Toast.makeText(context,"系统通知未开启，建议仍在首页可见。",Toast.LENGTH_SHORT).show()
    }
    BackHandler { if (!saving) back() }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
        .verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(back,enabled = !saving) { Text("返回") }
            Text("主动分析与关注",style = MaterialTheme.typography.titleLarge)
        }
        if (owner == GUEST || model.reader != owner) {
            Text("登录后可按类别开启主动分析，访客不保存关注记录。")
            return@Column
        }
        LaunchedEffect(owner) { journal.attempt { state = insightState(context,owner) } }
        val current = state ?: return@Column
        Text("开启后，首页会读取本机已有资料和问小懂的公开信息更新，结合获准的目标与待办给建议。不会刷新学校或自动改计划。后台模型需另行授权并设置预算。")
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
        Text("关闭分类会同时清除该类已关注项目。仅关注单项时，在查询结果点「帮我盯着」。",style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("明确影响计划时发系统提醒",Modifier.weight(1f))
            Switch(current.data.optBoolean("alert", true),{ value ->
                if (value && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else update { it.data.put("alert",value) }
            }, enabled = !saving)
        }
        Text("专注和免打扰时仅在首页展示。通知不包含私人内容。",style = MaterialTheme.typography.bodySmall)
        Text("单项关注 · ${current.watches.size}",style = MaterialTheme.typography.titleMedium)
        for (item in current.watches) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${item.source.label} · ${item.title}",Modifier.weight(1f))
            TextButton({ update { it.toggle(item) } },enabled = !saving) { Text("取消关注") }
        }
        current.data.optString("warnings").takeIf { it.isNotBlank() }?.let { Text(it) }
    }
}

private suspend fun notifyRisk(context: Context, journal: JournalSession, report: InsightReport) {
    val owner = journal.owner
    val note = report.notes.firstOrNull { it.risk }
    if (note == null) {
        cancelInsightNotice(context, owner)
        return
    }
    val state = insightState(context, owner)
    if (state.revision != report.state.revision || state.ignored(note.fact.key)) return
    val view = journal.focus.view.value
    val manager = context.getSystemService(NotificationManager::class.java)
    val quiet = !state.data.optBoolean("alert", true) || view == null || view.owner != owner ||
        (view.timer.status == Status.RUN && view.timer.phase == Phase.FOCUS) ||
        manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL ||
        manager.getNotificationChannel("plan-risk")?.importance == NotificationManager.IMPORTANCE_NONE ||
        state.data.optBoolean("notified-${note.fact.key}")
    postMessage(context.applicationContext as Application, owner, AppMessage(
        "risk-${note.fact.key}", "ai", "一项安排有变化", "可能影响你的计划，请打开目标与规划核对。",
        "目标与规划", important = true), quiet = quiet)
}

@Composable
internal fun AgentInsightHome(model: CampusModel, journal: JournalSession, chat: ()->Unit,
                              schedule: ()->Unit, manage: ()->Unit, compact: Boolean = false, hidden: Boolean = false) {
    val context = LocalContext.current
    val owner = journal.owner
    val today = localToday(beijing)
    val scope = rememberCoroutineScope()
    var report by remember(journal) { mutableStateOf<InsightReport?>(null) }
    var failed by remember(journal) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf<Pair<InsightReport,List<PlanItem>>?>(null) }
    val guest = owner == GUEST
    val cache = remember(journal,today,retry) { InsightFeedCache() }
    LaunchedEffect(journal) {
        if (!guest) adviceReady.collect { id ->
            if (id != owner || model.reader != owner) return@collect
            val fresh = report ?: return@collect
            journal.attempt {
                val state = insightState(context,owner)
                if (report === fresh && state.candidate()?.key == fresh.notes.firstOrNull()?.fact?.key)
                    report = fresh.copy(state=state)
            }
        }
    }
    LaunchedEffect(journal,journal.version,model.academicRevision,model.weeks,today,retry) {
        if (guest) return@LaunchedEffect
        failed = false
        report = null
        try {
            val fresh = refreshInsights(model,journal,cache)
            if (model.reader == owner) {
                report = fresh
                notifyRisk(context,journal,fresh)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    if (hidden) return
    val current = report?.takeIf { owner == model.reader && model.account?.canUse(owner,Instant.now().epochSecond) == true }
    val note = current?.notes?.firstOrNull()
    if (compact) {
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha=.8f), RoundedCornerShape(20.dp))
            .padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("奶蛙助手", fontWeight = FontWeight.Bold)
            Text(note?.fact?.title ?: if (failed) "建议暂时不可用" else "今天想做点什么？", maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (note != null) Text(note.reason, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(chat) { Text("聊一聊") }
                if (!guest) TextButton(manage) { Text("管理关注") }
            }
        }
        return
    }
    val uri = LocalUriHandler.current
    var expanded by remember(note?.fact?.key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha=.8f),RoundedCornerShape(20.dp))
        .padding(14.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.frog),null,Modifier.size(40.dp))
            Spacer(Modifier.width(8.dp))
            Text("奶蛙 · AI 建议",Modifier.weight(1f),fontWeight = FontWeight.Bold)
            if (!guest) TextButton(manage) { Text("管理关注") }
        }
        if (note != null) {
            val fact = note.fact
            Text(if (note.rank >= 60) "重要事项 · ${fact.title}" else fact.title,
                style = MaterialTheme.typography.titleMedium,color = MaterialTheme.colorScheme.primary)
            Text(note.reason)
            Text(fact.detail)
            Text(listOf(fact.source.label,fact.checked).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
            val advice = current.state.data.optString("advice")
            if (advice.isNotBlank()) Text("模型建议 · $advice")
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (note.plan.isNotEmpty()) Button({ draft = current to note.plan }) { Text("核对调整草案") }
                else if (fact.source != CampusSource.TASKS)
                    TextButton({ draft = current to listOf(PlanItem("核对${fact.title}",today)) }) { Text("加入待办") }
                if (fact.link.isNotEmpty()) TextButton({
                    runCatching { uri.openUri(fact.link) }.onFailure {
                        Toast.makeText(context,"无法打开原文",Toast.LENGTH_SHORT).show()
                    }
                }) { Text("查看原文") }
                TextButton({ scope.launch { journal.attempt {
                    insightState(context,owner) { it.dismiss(fact.key) }
                    cancelInsightNotice(context,owner)
                    retry++
                } } }) { Text("忽略此条") }
            }
            if (current.notes.size > 1) TextButton({ expanded = !expanded }) {
                Text(if (expanded) "收起" else "还有 ${current.notes.size-1} 条相关事项")
            }
            if (expanded) current.notes.drop(1).forEach {
                Text("${it.fact.title} · ${it.reason}\n${it.fact.detail}")
                if (it.plan.isNotEmpty()) TextButton({ draft = current to it.plan }) { Text("核对调整草案") }
            }
        } else {
            val lessons = model.weeks.firstOrNull { it.number == model.currentWeek }?.onDate(today)
            Text(when {
                failed -> "建议暂时不可用，请稍后重试。"
                lessons == null -> "课表核实后，可以在这里查看当天安排。"
                lessons.isEmpty() -> "今天课表上没有课程。"
                else -> "今天共 ${lessons.size} 次课，出发前记得核对上课地点。"
            })
        }
        if (!current?.warnings.isNullOrEmpty()) Text("有来源待核实，可在管理关注查看。",style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(chat) { Text("聊一聊") }
            FilledTonalButton(schedule) { Text("查看安排") }
            if (!guest && (failed || current?.state?.enabled?.isNotEmpty() == true ||
                current?.state?.watches?.isNotEmpty() == true)) TextButton({ retry++ }) { Text("重新核对") }
        }
    }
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
}
