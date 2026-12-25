package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@Composable
internal fun PlanPage(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(back) { Text("返回") }
            Text(title,fontSize = 21.sp,fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlanDate(label: String, day: LocalDate?, set: (LocalDate) -> Unit) {
    var pick by remember { mutableStateOf(false) }
    OutlinedButton({ pick = true }) { Text("$label · ${day ?: "未设"}") }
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
    val today = localToday(beijing)
    val rows = remember(journal) { (items.ifEmpty { listOf(PlanItem("",today)) }).toMutableStateList() }
    val operation = remember(journal) { UUID.randomUUID().toString() }
    var skip by remember { mutableStateOf(emptySet<Int>()) }
    var goals by remember(journal) { mutableStateOf<List<AgentGoal>?>(null) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(journal,journal.version) {
        journal.attempt { goals = journal.read { agentGoals() } }
    }
    fun exit() { if (!journal.writing) back() }
    PlanPage("待办草案",::exit) {
        if (done) {
            Text("已应用，可在「目标与规划 → 调整记录」撤销。")
            Button(::exit) { Text("完成") }
            return@PlanPage
        }
        Text("只提交勾选项。改期会保留原有目标关联，可另选关联目标。")
        rows.forEachIndexed { index, row ->
            val selected = index !in skip
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(selected,{ skip = if (it) skip - index else skip + index },enabled = !journal.writing)
                        Text(row.existing?.let { "原待办 · ${it.date}  ${it.title}" } ?: "新增待办")
                    }
                    if (selected) {
                        OutlinedTextField(row.title,{ rows[index] = row.copy(title=it) },Modifier.fillMaxWidth(),
                            enabled = !journal.writing,label = { Text("待办内容") })
                        PlanDate("安排在",row.day) { rows[index] = row.copy(day=it) }
                        if (row.day < today) Text("请改到今天或以后",color = MaterialTheme.colorScheme.error)
                        if (!goals.isNullOrEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (goal in goals.orEmpty()) {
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
        }
        OutlinedButton({ rows.add(PlanItem("",today)) },enabled = !journal.writing) { Text("再加一条") }
        val chosen = rows.filterIndexed { i, _ -> i !in skip }
        val ready = validPlan(chosen,today)
        val fresh = valid()
        if (!fresh) Text("来源发生变化，请重新生成草案。",color = MaterialTheme.colorScheme.error)
        else if (chosen.isNotEmpty() && !ready) Text("请核对标题、日期和重复项，已完成待办不能改期。")
        Button({
            journal.write({ applyPlan(operation,chosen,valid) }) { applied ->
                if (applied) done = true else journal.error = "此草案已处理，请查看调整记录。"
            }
        },modifier = Modifier.fillMaxWidth(),enabled = ready && fresh && goals != null && !journal.writing) {
            Text("确认应用 · ${chosen.size} 条")
        }
    }
}
