package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.UUID

@Composable
internal fun StudyDraftPage(journal: JournalSession, study: StudyDraft, back: () -> Unit,
                            onApplied: (String) -> Unit, accepts: (List<PlanItem>) -> Boolean,
                            beforeApply: suspend () -> Boolean, valid: () -> Boolean,
                            reviewStudy: suspend (List<PlanItem>) -> Map<String,String>) {
    val scope = rememberCoroutineScope()
    val today = localToday(beijing)
    var draft by remember(journal,study) { mutableStateOf(study) }
    var checked by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var handled by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf<StudyDraft?>(null) }
    val authorized = valid()
    val busy = checking || journal.writing
    val items = draft.items
    val version = journal.version
    var preview by remember(version,today,refresh,items,authorized) {
        mutableStateOf<Pair<StudyDraftSource,Map<String,String>>?>(null)
    }
    var issues by remember(preview,draft) { mutableStateOf<Map<String,String>?>(null) }
    suspend fun alreadyHandled(proposal: StudyDraft): Boolean {
        if (proposal.selected.isEmpty()) return false
        handled = journal.read { handledStudyOperation(proposal.operation()) }
        return handled
    }
    LaunchedEffect(version,today,refresh,items,authorized) {
        if (done || !authorized) return@LaunchedEffect
        journal.attempt {
            if (!checked && alreadyHandled(draft)) return@attempt
            val data = journal.read { studyDraftSource() }
            if (!checked) {
                val originals = data.docs.associateBy { it.getString("id") }
                draft = draft.copy(expectedExtras=draft.expectedExtras ?: data.extras,items=items.map { row ->
                    val id = row.existing!!.id
                    row.copy(source=row.source ?: originals[id]?.toString(),
                        extraSlots=row.extraSlots ?: data.extras[id])
                })
                checked = true
                if (draft.items != items) return@attempt
            }
            if (valid()) preview = data to reviewStudy(items)
        }
    }
    LaunchedEffect(preview,draft) {
        val (data,external) = preview ?: return@LaunchedEffect
        val proposal = draft
        issues = withContext(Dispatchers.Default) { proposal.issues(data.docs,data.extras,data.goals,today,external) }
    }
    fun exit() { if (!journal.writing) back() }
    AgentPage("复习试排",::exit) {
        if (handled) {
            Text("这批勾选已经处理过，本次没有重复写入。可到「目标与规划 → 调整记录」核对。")
            Button(::exit) { Text("返回") }
            return@AgentPage
        }
        if (done) {
            Text("已应用勾选的 ${draft.chosen.size} 条待办，可在「目标与规划 → 调整记录」撤销。")
            Button(::exit) { Text("完成") }
            return@AgentPage
        }
        if (!authorized) {
            Text("账号或授权已变化，请返回重新核对。")
            return@AgentPage
        }
        AgentCaption("逐项勾选后才会应用。同一待办的各段一起保存，只有首段随原待办按已有设置同步。")
        if (draft.key.isNotEmpty()) Text("方案 · ${draft.name}")
        if (draft.trimmed) AgentCaption("部分待办已完成、移除或过期，请核对剩余安排。")
        val conflicts = issues.orEmpty()
        val editable = checked && !busy
        items.forEachIndexed { index,row ->
            val task = row.existing!!
            val id = task.id
            val selected = id in draft.selected
            AgentGroup {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(selected,{ include ->
                        draft = draft.copy(selected=if (include) draft.selected + id else draft.selected - id)
                    },enabled=editable && id !in draft.changed)
                    Text(task.title)
                }
                val original = preview?.first?.docs?.find { it.getString("id") == id }
                if (original != null) {
                    AgentCaption("原安排 · ${original.optString("date")}${original.planSlot().label()}")
                    for (slot in preview?.first?.extras?.get(id).orEmpty())
                        AgentCaption("${slot.start.toLocalDate()} ${slot.start.toLocalTime()}–${slot.end.toLocalTime()}")
                }
                conflicts[id]?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                if (id in draft.changed) TextButton({
                    draft = draft.copy(changed=draft.changed - id)
                },enabled=editable && original != null) { Text("已核对原安排，重新选择") }
                PlanTimes(row,draft.expectedExtras?.get(id).orEmpty(),editable,true) { next ->
                    draft = draft.copy(items=items.toMutableList().apply { set(index,next) })
                }
            }
        }
        val chosen = draft.chosen
        val blocked = draft.selected.intersect(conflicts.keys)
        if (checking || issues == null) LinearProgressIndicator()
        if (blocked.isNotEmpty()) {
            Text("已勾选的 ${blocked.size} 条安排需要调整，尚未写入。",color=MaterialTheme.colorScheme.error)
            if (blocked.size < chosen.size) OutlinedButton({
                draft = draft.copy(selected=draft.selected - blocked)
            },enabled=editable) { Text("只保留其余 ${chosen.size-blocked.size} 条勾选") }
        }
        TextButton({ refresh++ },enabled=!busy) { Text("重新核对安排") }
        Button({
            val proposal = draft
            checking = true
            scope.launch {
                try {
                    journal.attempt {
                        if (alreadyHandled(proposal)) return@attempt
                        val operation = proposal.operation()
                        val checkedVersion = journal.version
                        if (!valid() || !beforeApply() || !valid()) {
                            journal.error = "无法核实当前安排，请重新核对。"
                            return@attempt
                        }
                        val external = reviewStudy(proposal.items)
                        val data = journal.read { studyDraftSource() }
                        val latest = withContext(Dispatchers.Default) {
                            proposal.issues(data.docs,data.extras,data.goals,today,external)
                        }
                        fun current() = journal.version == checkedVersion && valid() &&
                            today == LocalDate.now(beijing) && accepts(chosen)
                        if (!current() || proposal.selected.any { it in latest }) {
                            preview = data to external
                            issues = latest
                            journal.error = "安排有变化，本次未应用。请核对已勾选的待办。"
                            return@attempt
                        }
                        journal.write({
                            atomic {
                                val applied = applyPlan(operation,chosen,::current,expectedExtras=proposal.expectedExtras,
                                    proposed=study.items.filter { it.existing?.id in proposal.selected },
                                    proposedCount=study.items.size,origins=study.origins.takeIf { study.key.isNotEmpty() })
                                if (applied) adoptStudyDraft(proposal.key,proposal.selected)
                                applied
                            }
                        }) { applied ->
                            if (applied) {
                                done = true
                                onApplied(operation)
                            } else journal.error = "此草案已处理，请查看调整记录。"
                        }
                    }
                } finally { checking = false }
            }
        },Modifier.fillMaxWidth(),enabled=editable && issues != null && chosen.isNotEmpty() &&
            blocked.isEmpty() && accepts(chosen)) { Text("确认应用 · ${chosen.size} 条") }
        if (journal.canExport && journal.owner != previewOwner && draft.permission >= 0) {
            DraftStorage(journal,draft,study,editable && issues != null,valid,back) { next ->
                draft = next
                saved = next
            }
            if (saved == draft) AgentCaption("已加密保存在本机 · ${draft.name}")
        }
    }
}

@Composable
private fun DraftStorage(journal: JournalSession, draft: StudyDraft, initial: StudyDraft, enabled: Boolean, valid: () -> Boolean,
                         exit: () -> Unit, saved: (StudyDraft) -> Unit) {
    var name by remember { mutableStateOf("") }
    fun save(key: String, title: String) {
        val next = draft.forStorage(key,title)
        journal.write({
            atomic {
                if (!valid() || !journal.canExport) throw JournalConflict()
                val duplicate = planningRecords(STUDY_DRAFTS).any { (id,row) -> id != key && row.getString("name") == title }
                if (duplicate) return@atomic "已有同名方案，请换个名称。"
                val record = next.record(if (trackingPlans()) initial.proposalOrigins() else emptyMap())
                val docs = taskDocs().associateBy { it.getString("id") }
                if (record.liveRows(System.currentTimeMillis(),docs).size != next.items.size)
                    return@atomic "存在已失效的时段或待办，请先重新核对。"
                putPlanning(key,record)
                if (!valid() || !journal.canExport) throw JournalConflict()
                null
            }
        }) { error ->
            if (error != null) journal.error = error
            else { name = ""; saved(next) }
        }
    }
    val ready = enabled && draft.items.all { it.start != null && it.end != null && it.source != null }
    AgentGroup {
        Text("留到下次核对")
        AgentCaption("点保存后，本机才会加密保留方案名、任务关联、时段和勾选。开启执行跟踪时还会保留原建议开始时间与时段指纹，关闭跟踪即清除。失效或撤权后清理。保存当前草案会替换上一份。")
        OutlinedButton({ save(CURRENT_STUDY,"当前草案") },enabled=ready) { Text("保存当前草案") }
        OutlinedTextField(name,{ name = it },Modifier.fillMaxWidth(),enabled=enabled,
            label={ Text("备选名称") },singleLine=true)
        OutlinedButton({ save(STUDY_DRAFTS+UUID.randomUUID(),name.trim()) },enabled=ready && name.isNotBlank()) {
            Text("另存为备选")
        }
        if (draft.key.isNotEmpty()) TextButton({
            journal.write({ clearPlanning(draft.key) }) { exit() }
        },enabled=enabled) { Text("删除本机方案「${draft.name}」") }
    }
}
