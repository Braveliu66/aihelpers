package cn.youpu.campus

import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.*

private suspend fun JournalSession.studyFacts(context: Context): List<InsightFact> =
    if (owner == GUEST || owner == previewOwner) emptyList() else
        companionSchedule(context,owner,read { planning(REVIEW_SETTINGS)?.optBoolean("weeks") == true })

@Composable
internal fun ReviewStudyDraft(journal: JournalSession, selected: StudyDraft, valid: () -> Boolean, back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    AgentPlanDraft(journal,selected.items,emptyList(),back=back,study=selected,valid=valid,
        onApplied={ scope.launch { journal.attempt { recheckCompanionRisks(context,journal.owner) } } },
        reviewStudy = { rows ->
            val facts = journal.studyFacts(context)
            val now = LocalDateTime.now()
            val exams = studyExams(facts,now)
            val blocked = studyIssues(rows,facts.lessonWindows(),exams,selected.deadlines,now,
                selected.expectedExtras.orEmpty())
            blocked + journal.read {
                val examsByTask = studyBindings(taskDocs(),exams,selected.permission,System.currentTimeMillis())
                selected.constraints(rows,examsByTask,agentGoals(),now,linksFor(),
                    planning(REVIEW_SETTINGS)?.lockedStudyIds().orEmpty())
            }
        })
}

@Composable
internal fun StudyPlanningScreen(journal: JournalSession, back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val guest = journal.owner == GUEST || journal.owner == previewOwner
    val scope = rememberCoroutineScope()
    val revision = insightPermissions.intValue
    val today = localToday()
    var reload by remember { mutableIntStateOf(0) }
    var enabled by remember(journal,revision) { mutableStateOf<Boolean?>(null) }
    var data by remember(journal,revision,today) { mutableStateOf<StudyPlanningData?>(null) }
    var draft by remember(journal,revision,today) { mutableStateOf<StudyDraft?>(null) }
    var version by remember { mutableIntStateOf(-1) }
    fun valid() = revision == insightPermissions.intValue && (guest || journal.canExport) &&
        today == LocalDate.now()
    LaunchedEffect(journal,revision,journal.version,today,reload,draft != null) {
        if (draft != null) return@LaunchedEffect
        journal.attempt {
            val start = journal.version
            val state = if (guest) null else insightState(context,journal.owner)
            enabled = guest || (journal.canExport && state != null && CampusSource.TASKS in state.enabled)
            if (enabled == true) {
                val facts = journal.studyFacts(context)
                val loaded = journal.read { studyData(facts,state?.revision ?: -1L) }
                if (valid() && journal.version == start) {
                    data = loaded
                    version = start
                }
            }
        }
    }
    val selected = draft
    if (selected != null) {
        ReviewStudyDraft(journal,selected,::valid) { draft = null; reload++ }
        return
    }
    AgentPage("复习试排",back) {
        if (enabled == false) {
            AgentGroup {
                Text("使用本机待办安排复习",fontWeight=FontWeight.Bold)
                AgentCaption("开启后允许分析目标、进度和待办，并在首页提供建议。课表和考试按「管理关注」已有授权读取，不会自动改日程。")
                Button({ scope.launch { journal.attempt {
                    insightState(context,journal.owner) { it.allow(CampusSource.TASKS,true) }
                } } },enabled=journal.canExport) { Text("允许分析目标、进度与待办") }
            }
            return@AgentPage
        }
        val current = data
        if (current == null) {
            LinearProgressIndicator()
            TextButton({ reload++ }) { Text("重新读取") }
            return@AgentPage
        }
        if (current.drafts.isNotEmpty()) AgentGroup {
            Text("接着上次安排",fontWeight=FontWeight.SemiBold)
            for (saved in current.drafts) OutlinedButton({ draft = saved }) {
                Text(saved.name + " · " + saved.items.size + " 项")
            }
        }
        StudyPicker(journal,current,today,version == journal.version && valid() && !journal.writing,
            open = { draft = it }, bind = { id,exam ->
                journal.write({
                    if (!valid()) throw JournalConflict()
                    bindExam(id,exam,current.permission)
                })
            })
    }
}

@Composable
private fun StudyClock(label: String, time: LocalTime, set: (LocalTime) -> Unit) {
    val context = LocalContext.current
    OutlinedButton({
        TimePickerDialog(context,{ _,hour,minute -> set(LocalTime.of(hour,minute)) },
            time.hour,time.minute,true).show()
    }) { Text("$label · $time") }
}

@Composable
private fun StudyPicker(journal: JournalSession, data: StudyPlanningData, today: LocalDate, enabled: Boolean,
                        open: (StudyDraft) -> Unit, bind: (String,StudyExam?) -> Unit) {
    val scope = rememberCoroutineScope()
    val now = remember(today) { LocalDateTime.now() }
    var day by remember(today) { mutableStateOf(if (now.hour >= 21) today.plusDays(1) else today) }
    var start by remember(today) { mutableStateOf(LocalTime.of(when (now.hour) {
        in 14..20 -> now.hour+1
        else -> 14
    },0)) }
    var end by remember(today) { mutableStateOf(start.plusHours(2)) }
    var days by remember { mutableIntStateOf(1) }
    var split by remember { mutableStateOf(true) }
    var rest by remember { mutableIntStateOf(15) }
    val picks = remember { mutableStateMapOf<String,String>() }
    val locked = remember { mutableStateMapOf<String,Boolean>() }
    val intensive = remember { mutableStateMapOf<String,Boolean>() }
    var filter by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember(data) { mutableStateOf<StudyProposal?>(null) }
    val chosen = data.tasks.filter { it.itemId !in data.locks && picks.containsKey(it.itemId) }
    val ready = chosen.isNotEmpty() && chosen.all { picks[it.itemId]?.toIntOrNull() in 1..10080 &&
        (it.itemId !in data.bindings || data.bindings[it.itemId] != null) } &&
        day >= today && day.plusDays(days-1L) <= today.plusDays(27) && end > start &&
        day.plusDays(days-1L).atTime(end) > now
    val running = enabled && !busy
    val exams = data.exams
    val top = MaterialTheme.typography.titleMedium
    if (exams.isNotEmpty()) AgentGroup {
        Text("近期考试 · ${exams.size} 场",style=top)
        AgentCaption("按本机已核实的开考时间倒排。点科目查看待办，首次关联需本人确认。")
        for (exam in exams) {
            val linked = data.tasks.filter { data.bindings[it.itemId] == exam }
            val count = linked.count { it.studyPeriods(data.extras).any { slot -> slot.start > now && slot.end <= exam.start } }
            val candidates = data.tasks.count { exam.matches(it) && it.itemId !in data.bindings }
            Text("${exam.title} · ${exam.start.toLocalDate()} ${exam.start.toLocalTime()}",fontWeight=FontWeight.SemiBold)
            AgentCaption("已有安排 $count 项 · 待排 ${linked.size-count} 项 · 可核对 $candidates 项")
            Row {
                TextButton({ filter = if (filter == exam.title) "" else exam.title }) {
                    Text(if (filter == exam.title) "查看全部" else "查看本科目")
                }
                if (linked.isEmpty() && candidates == 0)
                    TextButton({ adding = exam.title+"复习" }) { Text("补充待办") }
            }
        }
    }
    AgentGroup {
        Text("可用时间",style=top)
        PlanDate("从",day) { day = it; result = null }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            StudyClock("开始",start) { start = it; result = null }
            StudyClock("结束",end) { end = it; result = null }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for (n in listOf(1,3,7,14)) FilterChip(days == n,{ days = n; result = null },
                label={ Text(if (n == 1) "仅当天" else "$n 天") })
        }
        if (end <= start || day < today || day.plusDays(days-1L) > today.plusDays(27) || day.plusDays(days-1L).atTime(end) <= now)
            Text("请选择未来四周内尚未结束的日间时段。",color=MaterialTheme.colorScheme.error)
        Row(verticalAlignment=Alignment.CenterVertically) {
            Switch(split,{ split = it; result = null })
            Text("  允许分段")
            TextButton({ rest = when(rest) { 10 -> 15; 15 -> 0; else -> 10 }; result = null }) {
                Text("间隔 $rest 分钟")
            }
        }
        AgentCaption("避开已知课考和待办。当前读取 ${data.facts.count { it.source == CampusSource.SCHEDULE }} 条课程、${exams.size} 场考试。未授权、未同步和缺时刻的安排请自行核对。")
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("复用待办 · 已选 ${chosen.size}",Modifier.weight(1f),style=top)
        TextButton({ adding = "" },enabled=running) { Text("新增待办") }
    }
    if (data.tasks.isEmpty()) AgentCaption("暂无可试排的普通待办。可以先添加一项，无需创建长期目标。重复和暂停事项请在待办详情处理。")
    if (data.tasks.size > 5 || filter.isNotBlank()) LibrarySearch(filter,"搜索标题或科目") { filter = it }
    if (adding != null) {
        val title = adding.orEmpty().trim()
        val duplicate = data.tasks.any { it.optString("title").trim() == title }
        AlertDialog(onDismissRequest={ adding = null },title={ Text("新增普通待办") },
            text={ Column {
                OutlinedTextField(adding.orEmpty(),{ adding = it.take(150) },label={ Text("名称") })
                AgentCaption(if (duplicate) "已有同名待办，请先核对。" else "保存到 $day，按原待办设置同步。不会自动排入时段。")
            } },confirmButton={ TextButton({
                journal.write({ add(title,day) }) { adding = null; filter = "" }
            },enabled=running && title.isNotBlank() && !duplicate && day >= today) { Text("保存待办") } },
            dismissButton={ TextButton({ adding = null }) { Text("取消") } })
    }
    for (doc in data.tasks) {
        val id = doc.itemId
        val linked = data.bindings[id]
        if (filter.isNotBlank() && listOf(doc.optString("title"),doc.optString("course"),linked?.title.orEmpty())
                .none { it.contains(filter.trim(),ignoreCase=true) }) continue
        StudyTaskChoice(data,doc,picks[id]?.takeUnless { id in data.locks },locked[id] == true,intensive[id] == true,
            running && id !in data.locks,
            { if (it == null) picks.remove(id) else picks[id] = it; result = null },
            { locked[id] = it; result = null },{ intensive[id] = it; result = null },{ bind(id,it) })
    }
    val proposal = result
    if (proposal != null) AgentGroup {
        Text("可调整 ${proposal.items.size} 项 · 未排入 ${proposal.missingMinutes} 分钟",style=top)
        proposal.messages.forEach { AgentCaption(it) }
        if (proposal.items.isNotEmpty()) Button({
            val limits = proposal.items.mapNotNull { row ->
                val id = row.existing!!.id
                data.bindings[id]?.let { id to it.epoch }
            }.toMap()
            open(StudyDraft(proposal.items,deadlines=limits,permission=data.permission,expectedExtras=data.extras,
                examKeys=limits.keys.associateWith { data.bindings[it]!!.key }))
        },enabled=running) { Text("核对调整草案") }
    }
    Button({
        val needs = chosen.map { doc ->
            val id = doc.itemId
            val exam = data.bindings[id]
            val goal = data.goal(doc)
            val limit = listOfNotNull(exam?.start,goal?.end?.plusDays(1)?.atStartOfDay()).minOrNull()
            StudyNeed(id,picks.getValue(id).toInt(),limit,locked[id] == true,
                exam?.key ?: doc.optString("course"),(goal?.let { 3-it.priority } ?: 0) + if (intensive[id] == true) 3 else 0,
                earliest=goal?.start?.atStartOfDay())
        }
        val windows = List(days) { i -> StudyWindow(day.plusDays(i.toLong()).atTime(start),day.plusDays(i.toLong()).atTime(end)) }
        busy = true
        scope.launch {
            try {
                result = withContext(Dispatchers.Default) {
                    planStudy(data.docs,needs,windows,data.facts.lessonWindows(),data.extras,LocalDateTime.now(),split,rest)
                }
            } finally { busy = false }
        }
    },modifier=Modifier.fillMaxWidth(),enabled=ready && running) { Text(if (busy) "正在核对空档…" else "试排 · 不修改待办") }
}

@Composable
private fun StudyTaskChoice(data: StudyPlanningData, doc: JSONObject, value: String?, fixed: Boolean, intensive: Boolean,
                            enabled: Boolean, change: (String?) -> Unit, lock: (Boolean) -> Unit,
                            strengthen: (Boolean) -> Unit, bind: (StudyExam?) -> Unit) {
    val id = doc.itemId
    val exam = data.bindings[id]
    val slots = doc.studyPeriods(data.extras)
    var expand by remember(id) { mutableStateOf(false) }
    AgentGroup {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(value != null,{ change(if (it) data.minutes(doc).toString() else null) },enabled=enabled)
            Text(doc.getString("title"),Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
        }
        data.goal(doc)?.let { AgentCaption("目标 · ${it.title}　${it.standard}") }
        if (id in data.locks) AgentCaption("已锁定原安排。可到「路线与复盘」解除锁定。")
        data.progress[id]?.let { AgentCaption("当前进度 · ${it.label()}") }
        slots.forEach { AgentCaption("已有 · ${it.start.toLocalDate()} ${it.start.toLocalTime()}–${it.end.toLocalTime()}") }
        if (value != null) {
            OutlinedTextField(value,{ change(it.filter(Char::isDigit).take(5)) },Modifier.fillMaxWidth(),
                label={ Text("预计还需（分钟）") },singleLine=true,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                isError=value.toIntOrNull() !in 1..10080)
            val total = doc.optInt("minutes").takeIf { it > 0 } ?: 45
            AgentCaption(when {
                value == "0" -> "如已做完，请取消勾选并在待办中确认完成。需要继续时可填入分钟数。"
                data.progress[id]?.total != null -> "按整项 $total 分钟和剩余题量估算，可修改。试排时先抵扣已有时段。"
                else -> "可直接修改。试排时先抵扣已有时段，只补排缺口。"
            })
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(intensive,{ strengthen(!intensive) },label={ Text(if (intensive) "重点强化" else "基础复习") })
                if (slots.isNotEmpty()) FilterChip(fixed,{ lock(!fixed) },label={ Text(if (fixed) "已锁定" else "锁定时段") })
            }
            if (id in data.bindings) {
                if (exam == null) Text("暂时无法核实已关联考试。请更新考试缓存后再试，或解除关联。",color=MaterialTheme.colorScheme.error)
                else Text("已关联 · ${exam.title} ${exam.start.toLocalDate()} ${exam.start.toLocalTime()}")
                TextButton({ bind(null) },enabled=enabled) { Text("解除本机关联") }
            } else if (data.exams.isNotEmpty()) {
                val matches = data.exams.filter { it.matches(doc) }
                for (candidate in if (expand) data.exams else matches) {
                    TextButton({ bind(candidate) },enabled=enabled) {
                        Text("关联 ${candidate.title} · ${candidate.start.toLocalDate()} ${candidate.start.toLocalTime()} · ${candidate.detail}")
                    }
                }
                if (matches.size < data.exams.size) TextButton({ expand = !expand }) {
                    Text(if (expand) "收起其他场次" else "选择其他考试")
                }
                AgentCaption("关联后按开考时间限制试排。只保存在本机，不修改固定截止时间。")
            }
        }
    }
}
