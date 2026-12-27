package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID

private val priorities = listOf("优先","普通","稍后")

@Composable
internal fun AgentPlanScreen(journal: JournalSession, back: () -> Unit, initialTitle: String = "",
                             workbench: (() -> Unit)? = null) {
    fun fresh(title: String = "", parent: String? = null, stage: Boolean = false) =
        AgentGoal(UUID.randomUUID().toString(),title,parent,stage)
    var goals by remember(journal) { mutableStateOf<List<AgentGoal>?>(null) }
    var linked by remember(journal) { mutableStateOf<Map<String,List<LocalTask>>>(emptyMap()) }
    var edit by remember(journal) { mutableStateOf(initialTitle.takeIf { it.isNotBlank() }?.let { fresh(it) }) }
    var connect by remember(journal) { mutableStateOf<AgentGoal?>(null) }
    var history by remember { mutableStateOf(false) }
    var study by remember(journal) { mutableStateOf(false) }
    var review by remember(journal) { mutableStateOf(false) }
    var draft by remember(journal) { mutableStateOf<List<PlanItem>?>(null) }
    val today = localToday(beijing)
    LaunchedEffect(journal,journal.version) {
        journal.attempt {
            val (items, tasks) = journal.read {
                val all = agentGoals()
                all to all.associate { it.id to goalTasks(it.id) }
            }
            linked = tasks
            goals = items
        }
    }
    edit?.let { goal ->
        GoalEditor(journal,goal,goals?.find { it.id == goal.id },{ edit = null })
        return
    }
    draft?.let {
        AgentPlanDraft(journal,it,emptyList(),{ draft = null },manual=true)
        return
    }
    connect?.let {
        GoalLinks(journal,it,linked[it.id].orEmpty()) { connect = null }
        return
    }
    if (study) {
        StudyPlanningScreen(journal) { study = false }
        return
    }
    if (review) {
        RollingReviewScreen(journal) { review = false }
        return
    }
    if (history) {
        PlanHistory(journal) { history = false }
        return
    }
    AgentPage("目标与规划",back) {
        Button({ study = true },Modifier.fillMaxWidth()) { Text("复习试排") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ edit = fresh() },Modifier.mintPress()) { Text("新建目标") }
            FilledTonalButton({ history = true },Modifier.mintPress()) { Text("调整记录") }
        }
        OutlinedButton({ review = true },Modifier.fillMaxWidth()) { Text("阶段路线 · 今日安排与每周复盘") }
        if (workbench != null) TextButton(workbench) { Text("奶蛙工作台 · 接续委托") }
        if (journal.owner == GUEST) AgentCaption("体验模式 · 退出后清除本次记录")
        if (goals == null) LinearProgressIndicator()
        if (goals?.isEmpty() == true) AgentCaption("从一个目标开始，例如六级听力或实习申请。可以拆成子目标和阶段，关联已有待办。")
        val all = goals.orEmpty()
        for (goal in all) {
            val tasks = linked[goal.id].orEmpty()
            val parent = all.find { it.id == goal.parentId }
            AgentGroup {
                if (parent != null) Text(parent.title + if (goal.stage) " · 阶段" else " · 子目标",
                    color = MaterialTheme.colorScheme.primary)
                Text(goal.title,fontWeight = FontWeight.Bold,fontSize = 19.sp)
                Text("${priorities[goal.priority-1]} · ${goal.status}  " +
                    listOfNotNull(goal.start?.let { "$it 起" },goal.end?.let { "$it 止" }).joinToString(" "))
                if (goal.standard.isNotBlank()) Text("衡量标准 · ${goal.standard}")
                if (goal.result.isNotBlank()) Text("结果 · ${goal.result}")
                if (goal.minutes > 0) AgentCaption("投入 · ${goal.minutes} 分钟")
                if (!goal.stage) {
                    val stages = all.filter { it.parentId == goal.id && it.stage }
                    if (stages.isNotEmpty()) Text("已完成阶段 · ${stages.count { it.status == "已完成" }} / ${stages.size}")
                }
                if (tasks.isNotEmpty()) {
                    val finished = tasks.count { it.finished != null }
                    AgentCaption("关联待办 · 已完成 $finished / ${tasks.size}")
                    LinearProgressIndicator(progress = { finished.toFloat() / tasks.size },modifier = Modifier.fillMaxWidth())
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton({ edit = goal }) { Text("编辑") }
                    TextButton({ connect = goal }) { Text("关联待办") }
                    TextButton({ draft = listOf(PlanItem("",today,goalId=goal.id)) }) { Text("新增待办") }
                    if (!goal.stage) {
                        TextButton({ edit = fresh(parent=goal.id) }) { Text("加子目标") }
                        TextButton({ edit = fresh(parent=goal.id,stage=true) }) { Text("加阶段") }
                    }
                }
                val active = tasks.filter { it.finished == null }
                if (active.isNotEmpty()) OutlinedButton({
                    draft = active.map { PlanItem(it.title,maxOf(today,it.date),it) }
                }) { Text("调整未完成待办 · ${active.size} 条") }
            }
        }
    }
}

@Composable
private fun GoalEditor(journal: JournalSession, initial: AgentGoal, old: AgentGoal?, back: () -> Unit) {
    var value by remember(initial) { mutableStateOf(initial) }
    var minutes by remember(initial) { mutableStateOf(initial.minutes.takeIf { it > 0 }?.toString().orEmpty()) }
    val kind = when { value.stage -> "阶段"; value.parentId != null -> "子目标"; else -> "目标" }
    AgentPage((if (old == null) "新建" else "编辑") + kind,back) {
        OutlinedTextField(value.title,{ value = value.copy(title=it) },Modifier.fillMaxWidth(),label = { Text("${kind}名称") })
        OutlinedTextField(value.standard,{ value = value.copy(standard=it) },Modifier.fillMaxWidth(),label = { Text("衡量标准") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            priorities.forEachIndexed { index, name ->
                FilterChip(value.priority == index + 1,{ value = value.copy(priority=index+1) },{ Text(name) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (name in listOf("进行中","暂停","已完成"))
                FilterChip(value.status == name,{ value = value.copy(status=name) },{ Text(name) })
        }
        Row {
            PlanDate("开始",value.start) { value = value.copy(start=it) }
            if (value.start != null) TextButton({ value = value.copy(start=null) }) { Text("清除") }
        }
        Row {
            PlanDate("结束",value.end) { value = value.copy(end=it) }
            if (value.end != null) TextButton({ value = value.copy(end=null) }) { Text("清除") }
        }
        if (value.start != null && value.end?.isBefore(value.start) == true)
            Text("结束日期不能早于开始日期",color = MaterialTheme.colorScheme.error)
        OutlinedTextField(value.result,{ value = value.copy(result=it) },Modifier.fillMaxWidth(),label = { Text("实际结果 · 留空表示未测") })
        OutlinedTextField(minutes,{
            if (it.isEmpty() || (it.all(Char::isDigit) && it.toIntOrNull() != null)) {
                minutes = it
                value = value.copy(minutes=it.toIntOrNull() ?: 0)
            }
        },Modifier.fillMaxWidth(),label = { Text("累计投入分钟 · 手动记录") },singleLine = true)
        Button({
            val target = value.copy(title=value.title.trim())
            journal.write({ saveGoal(old,target) }) { back() }
        },enabled = value.valid() && !journal.writing) { Text("确认保存") }
    }
}

@Composable
private fun GoalLinks(journal: JournalSession, goal: AgentGoal, current: List<LocalTask>, back: () -> Unit) {
    val today = localToday(beijing)
    var tasks by remember { mutableStateOf<List<LocalTask>?>(null) }
    LaunchedEffect(journal,journal.version,today) {
        journal.attempt {
            tasks = journal.read { (today(today) + upcoming(today) + finishedTasks()).distinctBy { it.id } }
        }
    }
    AgentPage("关联待办",back) {
        Text(goal.title,fontWeight = FontWeight.Bold)
        AgentCaption("同一待办可以关联多个目标，完成状态共用。勾选后立即保存。")
        if (tasks?.isEmpty() == true) Text("还没有待办，可返回目标页新增。")
        val ids = current.map { it.id }.toSet()
        for (task in tasks.orEmpty().sortedByDescending { it.id in ids }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(task.id in ids,{ on -> journal.write({ linkTask(goal,task,on) }) },enabled = !journal.writing)
                Text("${task.date} · ${task.title}" + if (task.finished != null) "（已完成）" else "")
            }
        }
    }
}

@Composable
private fun PlanHistory(journal: JournalSession, back: () -> Unit) {
    var records by remember(journal) { mutableStateOf<List<PlanReceipt>?>(null) }
    var undo by remember(journal) { mutableStateOf<Pair<PlanReceipt,PlanReceipt>?>(null) }
    val scope = rememberCoroutineScope()
    fun preview(receipt: PlanReceipt, id: String? = null) {
        scope.launch {
            journal.attempt {
                val available = journal.read { previewUndo(receipt,id) }
                if (available == null) journal.error = "记录有后续修改、依赖或时段冲突，已保留现状。"
                else undo = receipt to available
            }
        }
    }
    val formatter = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(beijing) }
    LaunchedEffect(journal,journal.version) {
        journal.attempt { records = journal.read { planReceipts() } }
    }
    AgentPage("调整记录",back) {
        AgentCaption("最近 30 天的调整可逐项撤销。涉及阶段时需整批核对，后续手改会保留。")
        if (records?.isEmpty() == true) Text("暂时没有调整记录。")
        for (receipt in records.orEmpty()) {
            AgentGroup {
                Text(formatter.format(Instant.ofEpochMilli(receipt.time)),fontWeight = FontWeight.Bold)
                for ((before,after) in receipt.stages) {
                    Text((before?.let { "阶段 · ${it.stageLabel()} → " } ?: "新增阶段 · ") + after.stageLabel())
                }
                for (change in receipt.changes) {
                    val old = change.before?.let { "${it.date}${change.beforeSlot.label()} ${it.title} → " } ?: "新增 · "
                    Text(old + "${change.after.date}${change.afterSlot.label()} ${change.after.title}")
                    if (change.beforeExtras.isNotEmpty() || change.afterExtras.isNotEmpty()) {
                        fun times(slots: List<StudyWindow>) = slots.joinToString("、") {
                            "${it.start.toLocalDate()} ${it.start.toLocalTime()}–${it.end.toLocalTime()}"
                        }.ifEmpty { "无" }
                        AgentCaption("本机分段 · ${times(change.beforeExtras)} → ${times(change.afterExtras)}")
                    }
                    if (receipt.stages.isEmpty() && receipt.changes.size > 1)
                        TextButton({ preview(receipt,change.after.id) },enabled = !journal.writing) { Text("仅撤销此项") }
                }
                TextButton({ preview(receipt) },enabled = !journal.writing) {
                    Text(if (receipt.stages.isNotEmpty()) "撤销此批次" else "查看可撤销项")
                }
            }
        }
    }
    undo?.let { (receipt,approved) ->
        AlertDialog(onDismissRequest = { undo = null },title = { Text("撤销 ${approved.changes.size+approved.stages.size} 条调整？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                for (stage in approved.stages) Text("阶段 · ${stage.after.title}")
                for (change in approved.changes) Text(change.after.title + (change.before?.let {
                    " → ${it.date}${change.beforeSlot.label()}"
                } ?: " → 移入回收站"))
                if (approved.stages.isNotEmpty()) Text("原阶段恢复，新增阶段移除。")
                if (approved.changes.size < receipt.changes.size)
                    Text("其余 ${receipt.changes.size - approved.changes.size} 项保持不变。")
            } },
            confirmButton = { TextButton({
                undo = null
                journal.write({ undoPlan(receipt,approved) })
            }) { Text("撤销") } },
            dismissButton = { TextButton({ undo = null }) { Text("取消") } })
    }
}
