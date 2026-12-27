package cn.youpu.campus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.*

@Composable
internal fun RollingReviewScreen(journal: JournalSession, back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val guest = journal.owner == GUEST || journal.owner == previewOwner
    val scope = rememberCoroutineScope()
    val today = localToday()
    val permissions = insightPermissions.intValue
    var refresh by remember { mutableIntStateOf(0) }
    var settingsOpen by remember { mutableStateOf(false) }
    var planning by remember { mutableStateOf(false) }
    if (planning) {
        StudyPlanningScreen(journal) { planning = false }
        return
    }
    var selected by remember(journal,today,permissions) { mutableStateOf<GoalSuggestion?>(null) }
    var weekly by remember(journal,today,permissions) { mutableStateOf<StudyDraft?>(null) }
    var favored by remember(journal,today,permissions) { mutableStateOf<String?>(null) }
    var report by remember(journal,today,permissions,refresh,favored) { mutableStateOf<ReviewReport?>(null) }
    var version by remember { mutableIntStateOf(-1) }
    val chosen = selected
    LaunchedEffect(today,permissions,journal.version,refresh,chosen != null,weekly,favored,journal.library.memory) {
        if (chosen == null && weekly == null) journal.attempt {
            val start = journal.version
            val loaded = journal.review(context,favored)
            if (journal.version == start) { report = loaded; version = start }
        }
    }
    val loaded = report
    weekly?.let { draft ->
        ReviewStudyDraft(journal,draft,valid={ permissions == insightPermissions.intValue &&
            (guest || journal.canExport) && today == LocalDate.now() }) { weekly = null; refresh++ }
        return
    }
    if (chosen != null && loaded != null) {
        val route = chosen.route
        val revision = remember { permissions }
        AgentPlanDraft(journal,route.allocation.items,route.proposed.map { PlanStage(null,it) },
            back = { selected = null; refresh++ },
            onApplied = { journal.accepted(context,chosen,it) },
            accepts = { items -> items.all { row ->
                if (row.start == null || row.end == null) row.existing == null
                else {
                    val start = row.day.atTime(row.start)
                    val end = row.day.atTime(row.end)
                    start >= LocalDateTime.now() && route.free.any { start >= it.start && end <= it.end } &&
                        loaded.bindings[row.existing?.id]?.let { end <= it.start } != false &&
                        (route.stages + chosen.goal).filter { it.id in row.goals || it.id == chosen.goal.id }.all {
                            (it.start == null || row.day >= it.start) && (it.end == null || row.day <= it.end)
                        }
                }
            } },
            beforeApply = { guest || companionSchedule(context,journal.owner,loaded.settings.optBoolean("weeks")) == loaded.facts },
            valid = { revision == insightPermissions.intValue && (guest || journal.canExport) && version == journal.version })
        return
    }
    LaunchedEffect(permissions,today) { if (loaded == null) selected = null }
    AgentPage("路线与复盘",back) {
        if (loaded == null) {
            LinearProgressIndicator()
            TextButton({ refresh++ }) { Text("重新读取") }
            return@AgentPage
        }
        if (!loaded.enabled) {
            AgentGroup {
                Text("允许根据目标、进度与待办生成建议？",fontWeight=FontWeight.Bold)
                AgentCaption("开启后也会在首页提供主动建议。可在管理关注中随时关闭。日记、专注与外部模型另行授权。")
                Button({ scope.launch { journal.attempt {
                    insightState(context,journal.owner) { it.allow(CampusSource.TASKS,true) }
                    refresh++
                } } }) { Text("允许分析目标、进度与待办") }
            }
            return@AgentPage
        }
        val settings = loaded.settings
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("目标与时间",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            TextButton({ refresh++ }) { Text("重新核对") }
            TextButton({ settingsOpen = !settingsOpen }) { Text(if (settingsOpen) "收起设置" else "时间与授权") }
        }
        if (settingsOpen) ReviewOptions(settings,!journal.writing && version == journal.version,guest) { key,value ->
            journal.write({ updateReviewSettings(key,value) }) { report = null }
        }
        AgentCaption("每天 ${settings.optInt("from",18)}:00–${settings.optInt("until",21)}:00 · 默认 ${settings.optInt("minutes",45)} 分钟 · 间隔 ${settings.optInt("rest",15)} 分钟。")
        val lessons = loaded.facts.filter { it.source == CampusSource.SCHEDULE }
        val exams = loaded.facts.count { it.source == CampusSource.EXAMS }
        AgentCaption("已避开本机已知时段（课程 ${lessons.sumOf { it.occupied.size }} 节、考试 $exams 场）和已有定时任务。未授权、未同步或没有作息的时段需自行核对。")
        if (loaded.suggestions.isEmpty()) AgentCaption("没有进行中的长期目标，也能直接安排普通待办。")
        OutlinedButton({ planning = true }) { Text("复习试排") }
        val enabled = version == journal.version && !journal.writing
        loaded.unified?.let { plan ->
            WeeklyPlanCard(plan,settings,favored,enabled,
                open={ weekly = plan.draft },
                keep={ journal.write({ keepWeeklyPlan(plan) }) {
                    if (!guest) scope.launch { journal.attempt { recheckCompanionRisks(context,journal.owner) } }
                } },
                favor={ id -> journal.write({ recordPlanDecision(plan.key,"换方案") }) { favored = id } },
                locks={ ids -> journal.write({ updateReviewSettings("locks",JSONArray(ids)) }) })
            Text("未来四周 · 阶段与后续安排",style=MaterialTheme.typography.titleLarge)
            AgentCaption("阶段起步建议只用剩余空档。确认后会重新核对，不会重复安排本周待办。")
        }
        for (suggestion in loaded.suggestions) {
            RouteCard(suggestion,today,enabled,
                { selected = suggestion }, { journal.write({ rememberChoice(suggestion,null) }) })
        }
        PlanFeedbackPanel(journal,loaded,enabled)
        WeekReview(journal,loaded)
    }
}

@Composable
private fun ReviewOptions(settings: JSONObject, enabled: Boolean, guest: Boolean, change: (String,Any) -> Unit) {
    AgentGroup {
        Text("每天可安排的时段",fontWeight=FontWeight.Bold)
        val from = settings.optInt("from",18)
        val until = settings.optInt("until",21)
        for ((key,title,hour) in listOf(Triple("from","开始",from),Triple("until","结束",until))) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(title,Modifier.weight(1f))
                TextButton({ change(key,hour-1) },enabled=enabled && hour > (if (key == "from") 0 else from+1)) { Text("−") }
                Text("$hour:00")
                TextButton({ change(key,hour+1) },enabled=enabled && hour < (if (key == "from") until-1 else 23)) { Text("＋") }
            }
        }
        Text("未填写耗时时，建议每次")
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for (n in listOf(15,25,45,60,90)) FilterChip(settings.optInt("minutes",45)==n,
                { change("minutes",n) },{ Text("$n 分钟") },enabled=enabled)
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("允许本周待办分段",Modifier.weight(1f))
            Switch(settings.optBoolean("split",true),{ change("split",it) },enabled=enabled)
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("间隔",Modifier.weight(1f))
            for (n in listOf(0,10,15)) FilterChip(settings.optInt("rest",15)==n,
                { change("rest",n) },{ Text("$n 分钟") },enabled=enabled)
        }
        if (settings.lockedStudyIds().isNotEmpty()) TextButton({ change("locks",JSONArray()) },enabled=enabled) {
            Text("解除全部 ${settings.lockedStudyIds().size} 项试排锁定")
        }
        HorizontalDivider()
        Text("仅供本机分析",fontWeight=FontWeight.Bold)
        AgentCaption("每项独立授权。关闭执行跟踪会清除每日基线、采纳统计和计划反馈。独立确认的偏好会保留，关闭时停止用于试排。")
        for ((key,label) in listOf("weeks" to "扩展至未来四周课表（需已授权本周）",
            "execution" to "执行跟踪和每日计划基线","focus" to "专注时长",
            "structured" to "复盘中的完成数量","text" to "日记正文（收获和困难）","mood" to "心情评分")) {
            if (guest && key == "weeks") continue
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(label,Modifier.weight(1f))
                Switch(settings.optBoolean(key),{ change(key,it) },enabled=enabled)
            }
        }
    }
}

@Composable
private fun WeeklyPlanCard(plan: UnifiedPlan, settings: JSONObject, favored: String?, enabled: Boolean,
    open: () -> Unit, keep: () -> Unit, favor: (String?) -> Unit, locks: (Set<String>) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val locked = settings.lockedStudyIds()
    val candidates = plan.tradeoffs.filter { it.demand > 0 }
    fun duration(minutes: Int) = if (minutes > 0 && minutes % 60 == 0) "${minutes / 60} 小时" else "$minutes 分钟"
    AgentGroup {
        Text("本周 · 联合试排",style=MaterialTheme.typography.titleLarge)
        Text("待排 ${duration(plan.demandMinutes)} · 可用 ${duration(plan.capacityMinutes)}")
        if (plan.netGapMinutes > 0) Text("净缺 ${duration(plan.netGapMinutes)}",color=MaterialTheme.colorScheme.error)
        if (plan.missingMinutes > plan.netGapMinutes)
            Text("计入截止、间隔、锁定和分段限制后，共 ${plan.missingMinutes} 分钟未排入。")
        AgentCaption("计算今天至周日的空档，含本周计划或截止的普通待办及逾期项。扣除已有可用分段，重叠占用只算一次。先看截止，再按目标和待办优先级分配。")
        if (!settings.optBoolean("execution")) AgentCaption("执行跟踪已关闭，未使用题量进度和已确认的时段偏好。")
        for ((goal,demand,missing) in plan.tradeoffs) {
            val rank = when (goal.priority) { 1 -> "优先"; 2 -> "普通"; else -> "稍后" }
            Text("${goal.title} · " + if (goal.id == favored) "本次优先" else rank,fontWeight=FontWeight.Bold)
            AgentCaption("待排 $demand 分钟 · 可排 ${demand-missing} 分钟" +
                if (missing > 0) " · 暂缓 $missing 分钟" else "")
        }
        if (plan.missingMinutes > 0) AgentCaption("暂缓部分会留下进度缺口。可以调换侧重，或在时间与授权中调整可用时间和分段。")
        for (message in plan.messages) AgentCaption(message)
        if (candidates.size > 1) {
            Text("换方案 · 只改变本次侧重")
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(favored == null,{ favor(null) },{ Text("按原优先级") },enabled=enabled && favored != null)
                for ((goal) in candidates) FilterChip(favored == goal.id,{ favor(goal.id) },
                    { Text("先排${goal.title}") },enabled=enabled && favored != goal.id)
            }
        }
        if (plan.tasks.isNotEmpty()) {
            TextButton({ expanded = !expanded }) { Text(if (expanded) "收起锁定选项" else "锁定原安排") }
            if (expanded) for ((id,title) in plan.tasks) Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(id in locked,{ locks(if (it) locked + id else locked - id) },enabled=enabled)
                Text(title)
            }
        }
        if (plan.items.isNotEmpty()) Button(open,enabled=enabled,modifier=Modifier.fillMaxWidth()) {
            Text("逐项核对时段 · ${plan.items.size} 项")
        }
        if (plan.rejected) AgentCaption("已维持原计划，相同依据不再提醒。")
        else if (plan.demandMinutes > 0) TextButton(keep,enabled=enabled) { Text("维持原计划") }
    }
}

@Composable
private fun RouteCard(item: GoalSuggestion, today: LocalDate, enabled: Boolean, open: () -> Unit, reject: () -> Unit) {
    val route = item.route
    val items = route.allocation.items
    AgentGroup {
        Text(item.goal.title,style=MaterialTheme.typography.titleMedium)
        AgentCaption("结果 · ${item.goal.result.ifBlank { "未测" }}　已记录投入 · ${item.goal.minutes} 分钟")
        if (route.proposed.isNotEmpty()) Text("建议阶段 · 尚未写入",fontWeight=FontWeight.Bold)
        for (stage in route.stages) Text("· ${stage.stageLabel()}　${stage.status}")
        if (item.goal.end != null && item.goal.end < today) Text("目标已到期。可先补做、延后结束日或保留现状。")
        if (item.history.isNotBlank()) AgentCaption(item.history)
        if (item.rejected) AgentCaption("已搁置，不再用同一依据提醒。")
        for (reason in route.reasons) Text(reason)
        if (item.reason.isNotBlank()) AgentCaption(item.reason)
        if (route.blocked > 0) Text("${route.blocked} 项有前置条件或属于重复事项，请在待办详情单独核对。")
        if (route.allocation.missing.isNotEmpty()) {
            val free = route.free.sumOf { it.minutes }
            val shortage = (route.demand-free).coerceAtLeast(0)
            Text("待排 ${route.demand} 分钟 · 可用 $free 分钟" +
                if (shortage > 0) " · 缺 $shortage 分钟" else " · 连续时段或截止时间受限",color=MaterialTheme.colorScheme.error)
            Text("暂未排入 · "+route.allocation.missing.joinToString("、") { it.title })
            AgentCaption("可拆短任务或延后非紧急阶段。放弃会留下进度缺口。")
        }
        if (items.isNotEmpty()) {
            Text("建议安排",fontWeight=FontWeight.Bold)
            items.groupBy { java.time.temporal.ChronoUnit.DAYS.between(today,it.day)/7+1 }.forEach { (week,group) ->
                AgentCaption("第 $week 周 · ${group.sumOf { Duration.between(it.start,it.end).toMinutes() }} 分钟")
                for (task in group) Text("${if (task.day==today) "今天" else task.day}  ${task.start}–${task.end}  ${task.title}")
            }
        }
        if (items.isNotEmpty() || route.proposed.isNotEmpty()) {
            Row {
                Button(open,enabled=enabled) { Text(if (item.rejected) "重新查看草案" else "逐项核对") }
                if (!item.rejected) TextButton(reject,enabled=enabled) { Text("先不调整") }
            }
        } else if (route.allocation.missing.isEmpty()) AgentCaption("当前没有需要重排的事项。")
    }
}

@Composable
private fun WeekReview(journal: JournalSession, report: ReviewReport) {
    val week = report.days.take(7)
    val today = week.firstOrNull() ?: return
    AgentGroup {
        Row(verticalAlignment=Alignment.CenterVertically) {
            FrogEntry(journal,52.dp,scene=when {
                today.hint.startsWith("今天可以先休息") -> CompanionScene.Rest
                (today.completed ?: 0) > 0 -> CompanionScene.Celebrate
                else -> CompanionScene.Advice
            })
            Text("今日核对与近七天复盘",fontWeight=FontWeight.Bold)
        }
        if (today.completed == null && today.focus == null && !report.settings.optBoolean("structured"))
            AgentCaption("在「时间与授权」选择要核对的记录。缺少记录不代表没有学习。")
        if (today.completed != null) {
            val recent = week.sumOf { it.completed ?: 0 }
            val previous = report.days.drop(7).sumOf { it.completed ?: 0 }
            Text("近七天完成 $recent 项 · 前七天 $previous 项")
            if (report.remaining.isNotEmpty()) {
                AgentCaption("当前未完成的题量 · 按最近一次手填进度核对")
                for (line in report.remaining) Text(line)
            }
        }
        if (today.focus != null) Text("近七天专注 ${week.sumOf { it.focus ?: 0 }} 分钟 · 不自动归给某个目标")
        for (day in week) {
            val facts = listOfNotNull(day.planned?.let { "按计划 ${day.asPlanned}/$it" },day.completed?.let { "完成 $it" },
                day.recorded?.let { "复盘快照 $it" },day.focus?.let { "专注 $it 分钟" })
            if (facts.isNotEmpty()) Text("${day.date}　${facts.joinToString(" · ")}")
        }
        week.firstOrNull { it.hint.isNotBlank() }?.let { Text("${it.date}  ${it.hint}") }
        AgentCaption("首次计划按当天首次统计保存。完成数包括临时事项，复盘快照单列，不重复相加。")
    }
}
