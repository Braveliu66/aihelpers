package cn.youpu.campus

import android.app.TimePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlanDate(label: String, day: LocalDate?, enabled: Boolean = true, set: (LocalDate) -> Unit) {
    var pick by remember { mutableStateOf(false) }
    OutlinedButton({ pick = true },enabled=enabled) { Text("$label · ${day ?: "未设"}") }
    if (pick) {
        val state = rememberDatePickerState(initialSelectedDateMillis =
            (day ?: LocalDate.now(beijing)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { pick = false },confirmButton = {
            TextButton({
                state.selectedDateMillis?.let { set(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                pick = false
            },enabled = state.selectedDateMillis != null) { Text("选用") }
        },dismissButton = { TextButton({ pick = false }) { Text("取消") } }) { DatePicker(state) }
    }
}

@Composable
internal fun AgentPlanDraft(journal: JournalSession, items: List<PlanItem>, back: () -> Unit, valid: () -> Boolean = { true }) {
    AgentPlanDraft(journal,items,emptyList(),back,valid=valid)
}

@Composable
private fun PlanTime(label: String, time: LocalTime, enabled: Boolean, change: (LocalTime) -> Unit) {
    val context = LocalContext.current
    TextButton({
        TimePickerDialog(context,{ _,h,m -> change(LocalTime.of(h,m)) },time.hour,time.minute,true).show()
    },enabled=enabled) { Text("$label · $time") }
}

@Composable
internal fun PlanTimes(row: PlanItem, extras: List<StudyWindow>, enabled: Boolean,
                       split: Boolean, change: (PlanItem) -> Unit) {
    PlanDate("安排在",row.day,enabled) { change(row.copy(day=it)) }
    val slots = row.extraSlots ?: extras
    if (row.start == null || row.end == null || !split) {
        for (slot in slots) AgentCaption("保留分段 · ${slot.start.toLocalDate()} ${slot.start.toLocalTime()}–${slot.end.toLocalTime()}")
    }
    if (row.start == null || row.end == null) return
    Row {
        PlanTime("开始",row.start,enabled) { change(row.copy(start=it)) }
        PlanTime("结束",row.end,enabled) { change(row.copy(end=it)) }
    }
    if (!split) return
    slots.forEachIndexed { i,slot ->
        fun update(next: StudyWindow) = change(row.copy(extraSlots=slots.toMutableList().apply { set(i,next) }))
        Row(verticalAlignment=Alignment.CenterVertically) {
            PlanDate("第 ${i+2} 段",slot.start.toLocalDate(),enabled) {
                update(StudyWindow(it.atTime(slot.start.toLocalTime()),it.atTime(slot.end.toLocalTime())))
            }
            TextButton({ change(row.copy(extraSlots=slots.filterIndexed { j,_ -> j != i })) },enabled=enabled) {
                Text("移除")
            }
        }
        Row {
            PlanTime("开始",slot.start.toLocalTime(),enabled) { update(slot.copy(start=slot.start.toLocalDate().atTime(it))) }
            PlanTime("结束",slot.end.toLocalTime(),enabled) { update(slot.copy(end=slot.end.toLocalDate().atTime(it))) }
        }
    }
    TextButton({
        val after = slots.lastOrNull()?.end ?: row.day.atTime(row.end)
        val start = after.plusMinutes(10)
        val next = if (start.toLocalDate() == start.plusMinutes(25).toLocalDate()) start
            else start.toLocalDate().plusDays(1).atTime(8,0)
        change(row.copy(extraSlots=slots+StudyWindow(next,next.plusMinutes(25))))
    },enabled=enabled) { Text("添加时段") }
}

internal fun PlanSlot?.label(): String {
    if (this == null) return ""
    val from = start?.substringAfter('T',"")?.ifBlank { null } ?: time ?: return ""
    val until = end?.substringAfter('T',"")?.takeIf { it.isNotBlank() }
    return " " + from + (until?.let { "–$it" } ?: "")
}

internal fun AgentGoal.stageLabel() = listOfNotNull(title,start?.let { "$it 起" },end?.let { "$it 止" },
    standard.takeIf { it.isNotBlank() }).joinToString(" · ")

@Composable
internal fun AgentPlanDraft(journal: JournalSession, items: List<PlanItem>, stages: List<PlanStage>,
                            back: () -> Unit, onApplied: (String) -> Unit = {},
                            accepts: (List<PlanItem>) -> Boolean = { true },
                            beforeApply: suspend () -> Boolean = { true }, valid: () -> Boolean = { true },
                            study: StudyDraft? = null, manual: Boolean = false,
                            reviewStudy: suspend (List<PlanItem>) -> Map<String,String> = { emptyMap() }) {
    if (study != null) {
        StudyDraftPage(journal,study,back,onApplied,accepts,beforeApply,valid,reviewStudy)
        return
    }
    val today = localToday(beijing)
    val rows = remember(journal) {
        (if (items.isEmpty() && stages.isEmpty()) listOf(PlanItem("",today)) else items).toMutableStateList()
    }
    val operation = remember(journal) { UUID.randomUUID().toString() }
    val version = remember(journal) { journal.version }
    val day = remember(journal) { today }
    var skip by remember { mutableStateOf(emptySet<Int>()) }
    var skipStages by remember { mutableStateOf(emptySet<String>()) }
    var snapshot by remember(journal) { mutableStateOf<StudyDraftSource?>(null) }
    var done by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(journal) {
        journal.attempt {
            val data = journal.read { studyDraftSource() }
            val originals = data.docs.associateBy { it.getString("id") }
            rows.forEachIndexed { index,item ->
                if (item.existing != null && item.source == null)
                    rows[index] = item.copy(source=originals[item.existing.id]?.toString())
            }
            snapshot = data
        }
    }
    fun exit() { if (!journal.writing) back() }
    AgentPage(if (stages.isEmpty()) "待办草案" else "阶段与待办草案",::exit) {
        if (done) {
            Text("已应用，可在「目标与规划 → 调整记录」撤销。")
            Button(::exit) { Text("完成") }
            return@AgentPage
        }
        if (checking) {
            LinearProgressIndicator()
            Text("正在核对最新安排…")
            return@AgentPage
        }
        AgentCaption("只提交勾选项。改期会保留原有目标关联，可另选关联目标。")
        val selectedStages = stages.filterNot { it.after.id in skipStages }
        val goals = (stages.map { it.after } + snapshot?.goals.orEmpty()).distinctBy { it.id }
        for ((before,after) in stages) {
            AgentGroup {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(after.id !in skipStages,{
                        skipStages = if (it) skipStages - after.id else skipStages + after.id
                    },enabled = !journal.writing)
                    Text((if (before == null) "新增阶段" else "调整阶段") + " · " +
                        goals.find { it.id == after.parentId }?.title.orEmpty())
                }
                before?.let { AgentCaption("原阶段 · ${it.stageLabel()}") }
                Text(after.stageLabel())
            }
        }
        val docs = remember(snapshot) { snapshot?.docs.orEmpty().associateBy { it.getString("id") } }
        rows.forEachIndexed { index, row ->
            val selected = index !in skip
            val slot = row.existing?.let { docs[it.id] }?.planSlot().label()
            AgentGroup {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(selected,{ skip = if (it) skip - index else skip + index },enabled = !journal.writing)
                    Text(row.existing?.let { "原待办 · ${it.date}$slot  ${it.title}" } ?: "新增待办")
                }
                if (selected) {
                    OutlinedTextField(row.title,{ rows[index] = row.copy(title=it) },Modifier.fillMaxWidth(),
                        enabled = !journal.writing,label = { Text("待办内容") })
                    val extras = snapshot?.extras?.get(row.existing?.id).orEmpty()
                    PlanTimes(row,extras,!journal.writing,row.extraSlots != null) { rows[index] = it }
                    if (row.start == null && slot.isNotBlank()) AgentCaption("保留原时段$slot")
                    if (row.day < today && row.extraSlots == null)
                        Text("请改到今天或以后",color = MaterialTheme.colorScheme.error)
                    if (goals.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (goal in goals) {
                            val linked = goal.id in row.goals
                            FilterChip(linked,{
                                val next = if (linked) row.goals - goal.id else row.goals + goal.id
                                rows[index] = row.copy(goalId=null,extraGoals=next)
                            },{ Text(goal.title) },enabled = !journal.writing)
                        }
                    }
                } else Text(row.title)
            }
        }
        OutlinedButton({ rows.add(PlanItem("",today)) },enabled = !journal.writing) { Text("再加一条") }
        val chosen = rows.filterIndexed { i, _ -> i !in skip }
        var issue by remember(snapshot,chosen,selectedStages,today) { mutableStateOf<String?>("") }
        LaunchedEffect(snapshot,chosen,selectedStages,today) {
            val (existing,all,extras) = snapshot ?: return@LaunchedEffect
            issue = withContext(Dispatchers.Default) { planIssue(chosen,selectedStages,existing,all,today,extras) }
        }
        fun current() = valid() && journal.version == version && day == LocalDate.now(beijing)
        val fresh = current()
        val allowed = issue == null && accepts(chosen)
        if (!fresh) Text("来源发生变化，请重新生成草案。",color = MaterialTheme.colorScheme.error)
        else if (!allowed) Text(issue ?: "时段与已有安排冲突，请重新选择。")
        Button({
            checking = true
            scope.launch {
                try {
                    journal.attempt {
                        if (!current() || !beforeApply() || !current()) {
                            journal.error = "最新安排与草案不一致或暂时无法核实，请重新生成。"
                            return@attempt
                        }
                        val proposed = feedbackProposal(items,skip,manual)
                        journal.write({ applyPlan(operation,chosen,{ current() && accepts(chosen) },selectedStages,
                            expectedExtras=snapshot!!.extras,proposed=proposed,proposedCount=items.size) }) { applied ->
                            if (applied) {
                                done = true
                                onApplied(operation)
                            } else journal.error = "此草案已处理，请查看调整记录。"
                        }
                    }
                } finally { checking = false }
            }
        },modifier = Modifier.fillMaxWidth(),enabled = allowed && fresh && !journal.writing) {
            Text("确认应用 · ${chosen.size + selectedStages.size} 条")
        }
    }
}
