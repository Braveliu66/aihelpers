package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.format.DateTimeFormatter

private val checkedTime = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(beijing)

internal fun gapText(minutes: Int) = if (minutes >= 60 && minutes % 60 == 0) "${minutes / 60} 小时" else "$minutes 分钟"

internal fun AgentTask.homeNote(state: InsightState, now: Instant): InsightNote? {
    if (!unread || !permitted(state.enabled) || !canShowMatches(false) || until <= now || problem.isNotBlank()) return null
    val first = matches.firstOrNull { !it.mismatch && it.version !in seen && (it.expires == 0L || it.expires > now.epochSecond) } ?: return null
    val fact = InsightFact(kind.source,"delegation/$id",kind.title+"有新进展",
        if (kind.source == CampusSource.TASKS) first.title else "请在工作台核对校园信息。",
        revision=first.version,expires=if (first.expires > 0) minOf(until,Instant.ofEpochSecond(first.expires)) else until)
    return if (state.ignored(fact.key)) null else InsightNote(fact,"打开奶蛙工作台核实依据和后续安排。",61)
}

@Composable
internal fun AgentDesk(model: CampusModel, journal: JournalSession, s: AssistantSession, request: Assignment?, consumed: () -> Unit,
                       page: (String) -> Unit, navigate: (String) -> Unit) {
    val context = LocalContext.current
    val owner = journal.owner
    val scope = rememberCoroutineScope()
    var tasks by remember { mutableStateOf(emptyList<AgentTask>()) }
    var enabled by remember { mutableStateOf(emptySet<CampusSource>()) }
    var editing by remember { mutableStateOf(request != null) }
    var category by remember { mutableStateOf(request ?: if (s.guest) Assignment.BRIEF else Assignment.CONTEST) }
    var filter by remember { mutableStateOf(if (request == null) "" else assignmentKeyword(s.input)) }
    var plans by remember { mutableStateOf(request != null && s.input.contains("冲突")) }
    var days by remember { mutableStateOf("30") }
    var audience by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf("") }
    var saved by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var confirmCost by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }

    suspend fun load() {
        val access = insightState(context,owner)
        enabled = if (s.guest) setOf(CampusSource.TASKS) else access.enabled.toSet()
        tasks = journal.read {
            if (s.guest) AgentCoordinator.checkGuest(this)
            AgentTaskStore(this).list()
        }
        if (CampusSource.TASKS in enabled) {
            val plan = journal.review(context).unified?.takeUnless { it.rejected }
            pending = when {
                plan == null -> ""
                plan.netGapMinutes > 0 -> "本周还差 ${gapText(plan.netGapMinutes)}，查看取舍"
                plan.missingMinutes > 0 -> "有任务受截止时间或空档限制"
                plan.items.isNotEmpty() -> "${plan.items.size} 项调整等你确认"
                else -> ""
            }
            saved = journal.read { savedStudyDrafts(taskDocs(),access.revision).size }
        } else {
            pending = ""
            saved = 0
        }
        val ledger = s.ledger.snapshot()
        confirmCost = ledger.optString("pending") == s.policy.version || ledger.optString("blocked") == s.policy.version
    }
    fun refresh() {
        if (checking) return
        checking = true
        scope.launch {
            try {
                journal.attempt {
                    if (!s.guest) AgentCoordinator.refresh(context,owner)
                    load()
                }
            } finally { checking = false }
        }
    }
    fun replace(old: AgentTask, next: AgentTask?) {
        journal.write({ AgentTaskStore(this).replace(old,next) }) {
            info = if (!it) "记录有更新，已重新读取。" else ""
            if (it && next?.status == WorkStatus.CREATED && next.kind.source != CampusSource.TASKS) refresh()
        }
    }
    LaunchedEffect(journal,journal.version,insightPermissions.intValue) { journal.attempt { load() } }
    LaunchedEffect(journal) {
        AgentCoordinator.changes.collect { if (it == owner) journal.attempt { load() } }
    }
    val denied = model.campusDenied || model.account?.canUse(owner,Instant.now().epochSecond) != true
    val update = tasks.firstOrNull { it.unread && it.permitted(enabled) && it.canShowMatches(denied) }
    AgentGroup {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            FrogEntry(journal,52.dp,scene=when {
                checking -> CompanionScene.Thinking
                pending.isNotEmpty() || update != null -> CompanionScene.Advice
                else -> CompanionScene.Idle
            })
            Column(Modifier.weight(1f)) {
                Text("今天的建议",fontWeight=FontWeight.SemiBold)
                AgentCaption(pending.ifBlank { update?.let {
                    it.kind.title+"有新进展，请核对"
                } ?: "有新情况再提醒你。点奶蛙可以换装。" })
            }
        }
        TextButton({ page("review") }) { Text("联合规划 · 本周安排与复盘") }
        if (saved > 0) TextButton({ page("study") }) { Text("等你决定 · 继续核对 $saved 份复习草案") }
        if (confirmCost) TextButton({ page("costs") }) { Text("模型用量待核实 · 查看记录") }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("正在处理",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
        if (tasks.any { !it.ended }) TextButton(::refresh,enabled=!checking) { Text(if (checking) "核对中" else "立即核对") }
        TextButton({ editing = !editing; if (!editing) consumed() }) { Text(if (editing) "收起" else "新建委托") }
    }
    if (editing) AgentGroup {
        Text("持续跟进",fontWeight=FontWeight.SemiBold)
        Assignment.entries.chunked(3).forEach { row ->
            LibraryTabs(row.associate { it.name to it.title },category.name) { category = Assignment.valueOf(it) }
        }
        LibrarySearch(filter,"筛选关键词（可选）") { filter = it.take(60) }
        val public = category.source != CampusSource.TASKS
        if (category == Assignment.CONTEST) {
            AgentCaption("报名对象仅在本机核对，随委托保存。")
            LibraryTabs(mapOf("" to "不填写","本科生" to "本科生","研究生" to "研究生"),audience) { audience=it }
        }
        if (public) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(plans,{ plans=it })
                Text("核对与待办时段的冲突")
            }
        }
        LibraryTabs(mapOf("7" to "7 天","30" to "30 天","90" to "90 天"),days) { days=it }
        AgentCaption(if (public) "从${category.source.label}最近一页筛选，关键词仅在手机使用。资格与截止请核对原文，不代报名。"
            else "仅核对已授权的未完成待办，不读取附件或自动改变计划。")
        AgentCaption("本机免费检查，应用内展示。到期暂停，可随时取消。")
        val allowed = category.source in enabled && (!public || !plans || CampusSource.TASKS in enabled)
        when {
            !allowed && s.guest -> AgentCaption("体验模式可以试用本次会话内的学习、资料和简报。校园来源需要登录。")
            !allowed -> TextButton({ page("insights") }) { Text("先授权" + category.source.label + if (plans && public) "和待办" else "") }
            else -> Button({
                val task = AgentTask.create(category,filter,plans,Instant.now(),days.toLong())
                    .copy(audience=if (category == Assignment.CONTEST) audience else "")
                journal.write({ AgentTaskStore(this).create(task) }) { actual ->
                    if (request != null) s.input = ""
                    consumed()
                    audience = ""
                    editing = false
                    info = if (actual.id != task.id) "已有相同委托，已复用原记录。" else ""
                    refresh()
                }
            },enabled=!journal.writing) { Text("确认跟进") }
        }
    }
    if (info.isNotEmpty()) AgentCaption(info)
    journal.error?.let { AgentCaption(it) }
    if (tasks.isEmpty() && !editing) AgentCaption(if (s.guest) "可以试用学习跟进和每日简报，退出体验后清除。"
        else "可以说「帮我持续关注数学竞赛」，我会先给你一张可编辑的委托卡。")
    for (task in tasks) key(task.id) {
        AssignmentCard(task,enabled,task.canShowMatches(denied),s,journal,page,navigate) { replace(task,it) }
    }
}

@Composable
private fun AssignmentCard(task: AgentTask, enabled: Set<CampusSource>, showMatches: Boolean, s: AssistantSession, journal: JournalSession,
                           page: (String) -> Unit, navigate: (String) -> Unit, change: (AgentTask?) -> Unit) {
    var expanded by remember { mutableStateOf(task.unread) }
    var more by remember(task.version) { mutableStateOf(false) }
    val now = Instant.now()
    val allowed = task.permitted(enabled)
    val expired = task.until <= now
    AgentGroup {
        Text(task.kind.title + task.keyword.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
            fontWeight=FontWeight.SemiBold)
        AgentCaption(when {
            task.ended -> task.status.text
            !allowed -> "等待来源授权"
            expired -> "已到期"
            else -> task.status.text + " · " + checkedTime.format(task.until) + " 到期"
        })
        if (task.problem.isNotBlank()) AgentCaption(task.problem)
        if (expanded && allowed && !task.ended) {
            AgentCaption(task.sources.joinToString("、") { it.label }+" · 本机处理 · 费用 0 元")
            if (task.audience.isNotEmpty()) AgentCaption("报名对象 · "+task.audience)
            if (task.checked > 0) AgentCaption("上次核实 "+checkedTime.format(Instant.ofEpochSecond(task.checked)))
            if (task.kind.source != CampusSource.TASKS) AgentCaption("最近一页 → 筛选 → 核实报名条件" +
                if (task.comparePlans) " → 检查时段冲突" else "")
            val live = if (showMatches) task.matches.filter { it.expires == 0L || it.expires > now.epochSecond } else emptyList()
            if (!showMatches && task.checked > 0) AgentCaption("需联网重新核对校园访问权限后才能查看结果。")
            else if (live.isEmpty() && task.checked > 0 && task.problem.isBlank()) AgentCaption("本次范围内暂无有效匹配。")
            for (item in if (more) live else live.take(3)) {
                Text(item.title)
                AgentCaption(item.detail)
                if (task.kind.source != CampusSource.TASKS) TextButton({
                    navigate((if (task.kind == Assignment.JOB) "校招信息:" else "校园资讯:")+item.id)
                }) { Text("核对原文") }
            }
            if (live.size > 3) TextButton({ more = !more }) {
                Text(if (more) "收起列表" else "查看全部 ${live.size} 项")
            }
            AssignmentStudy(task,live,s,journal,page,navigate)
            if (task.kind == Assignment.BRIEF || task.comparePlans) TextButton({ page("review") }) { Text("查看联合规划") }
            if (showMatches && task.unread) TextButton({ change(task.acknowledge()) }) { Text("已阅，继续跟进") }
            if (task.comparePlans) TextButton({ change(task.withoutPlanCheck()) }) { Text("只取消冲突检查") }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            if (task.ended) {
                TextButton({ change(null) }) { Text("移除记录") }
            } else {
                TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "查看进度") }
                if (!allowed) TextButton({ page("insights") }) { Text("查看授权") }
                else if (task.status == WorkStatus.PAUSED || expired)
                    TextButton({ change(task.resume(now)) }) { Text(if (expired) "续 30 天" else "继续") }
                else TextButton({ change(task.pause()) }) { Text("暂停") }
                TextButton({ change(task.cancel()) }) { Text("取消") }
                if (expanded) TextButton({ change(task.copy(status=WorkStatus.COMPLETE,version=task.version+1)) }) { Text("完成") }
            }
        }
    }
}
