package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal val JournalSession.canRecordProgress get() = owner == GUEST || canExport

@Composable
internal fun TaskProgress(session: JournalSession, doc: JSONObject) {
    var editing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<StudyProgress?>(null) }
    if (!session.canRecordProgress) return
    LaunchedEffect(session,session.version,doc.itemId) {
        session.attempt { progress = session.read { studyProgress(listOf(doc))[doc.itemId] } }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(progress?.label() ?: "可选填数量或文字",Modifier.weight(1f),maxLines=2)
        TextButton({ editing = true },enabled=!session.writing) {
            Text(if (progress == null) "记学习进度" else "纠正进度")
        }
    }
    if (editing) StudyProgressDialog(session,task=doc.itemId,close={ editing = false })
}

@Composable
private fun Quantity(value: String, title: String, modifier: Modifier, change: (String) -> Unit) {
    OutlinedTextField(value,change,modifier,singleLine=true,label={ Text(title) },
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
}

private data class ProgressRow(val progress: ProgressDraft, val minutes: String = "")

@Composable
internal fun StudyProgressDialog(session: JournalSession, task: String? = null, focus: FocusRecord? = null,
    report: ProgressDraft = ProgressDraft(), close: () -> Unit, saved: () -> Unit = {}) {
    val version = remember(focus) { session.focus.view.value?.version }
    fun valid(): Boolean {
        if (!session.canRecordProgress) return false
        if (focus == null) return true
        val state = session.focus.view.value ?: return false
        return state.canSee && state.owner == session.owner && state.journal?.get() === session && state.version == version
    }
    var snapshot by remember { mutableStateOf<ProgressSnapshot?>(null) }
    var rows by remember { mutableStateOf(emptyMap<String,ProgressRow>()) }
    fun ProgressSnapshot.row(id: String) = ProgressRow(report.applyTo(current[id] ?: StudyProgress()),
        minutes[id]?.toString().orEmpty())
    LaunchedEffect(session,task,focus) {
        if (valid()) session.attempt {
            val initial = session.read { progressSnapshot(task,focus) }
            rows = (task?.let { setOf(it) } ?: initial.minutes.keys)
                .filter { it in initial.tasks }.associateWith { initial.row(it) }
            snapshot = initial
        }
    }
    val old = snapshot
    val minutes = old?.reserved.orEmpty() + rows.filterValues { it.minutes.isNotBlank() }
        .mapValues { it.value.minutes.trim().toIntOrNull() ?: -1 }
    val remaining = focus?.unassignedMs(minutes)
    val values = rows.mapNotNull { (id,row) -> row.progress.value()?.let { id to it } }.toMap()
    val changed = old != null && (minutes != old.minutes || values.any { (id,value) ->
        value != (old.current[id] ?: StudyProgress())
    })
    val invalid = when {
        !valid() -> "账号或专注记录已变化，请重新打开。"
        old == null -> "正在读取待办…"
        old.tasks.isEmpty() -> "没有可记录的待办，请先创建并保存事项。"
        focus != null && remaining == null -> "请填正整数分钟，合计不能超过本次实际专注时长。"
        rows.size != values.size -> "数量请成对填写，总量须大于零，已做数量应在零和总量之间。"
        else -> ""
    }
    AlertDialog(onDismissRequest={ if (!session.writing) close() },
        title={ Text(if (focus == null) "核对学习进度" else "本次专注 · " + allocationDuration(focus.ms)) },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(if (session.owner == GUEST) "体验期间临时记录，退出后清除。"
                    else "仅保存在当前账号的这台设备上，不发送给模型。")
                Text("填当前累计进度，保存后替换原值。不会自动勾选完成。")
                if (old != null) {
                    if (old.reserved.isNotEmpty()) Text("另有 ${old.reserved.values.sum()} 分钟属于回收站中的待办，恢复后可调整。")
                    if (task == null && old.tasks.isNotEmpty()) {
                        val choices = old.tasks.values.filter { it.itemId !in rows }.sortedBy { !taskActive(it) }
                        if (choices.isNotEmpty()) TaskMenu(when {
                            focus != null -> "＋ 分配给待办"
                            rows.isEmpty() -> "选择待办"
                            else -> "换一个待办"
                        },choices.map { doc ->
                            val id = doc.itemId
                            (doc.itemTitle + " · " + doc.optString("date") + if (doc.optBoolean("done")) " · 已完成" else "") to {
                                rows = if (focus == null) mapOf(id to old.row(id)) else rows + (id to old.row(id))
                            }
                        })
                    }
                    for ((id,row) in rows) key(id) {
                        HorizontalDivider()
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(old.tasks.getValue(id).itemTitle,Modifier.weight(1f),fontWeight=FontWeight.Bold)
                            if (focus != null) TextButton({ rows = rows - id }) { Text("移除分配") }
                        }
                        old.current[id]?.let { Text("原进度 · " + it.label()) }
                        fun change(next: ProgressDraft) { rows = rows + (id to row.copy(progress=next)) }
                        val input = row.progress
                        if (focus != null) Quantity(row.minutes,"本次分钟数，可留空",Modifier.fillMaxWidth()) {
                            rows = rows + (id to row.copy(minutes=it))
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Quantity(input.done,"已做",Modifier.weight(1f)) { change(input.copy(done=it)) }
                            Quantity(input.total,"总量",Modifier.weight(1f)) { change(input.copy(total=it)) }
                        }
                        OutlinedTextField(input.note,{ change(input.copy(note=it)) },Modifier.fillMaxWidth(),
                            label={ Text("文字进度（选填）") },maxLines=4)
                        if (id in old.current && values[id] == StudyProgress()) Text("保存后将清除此项进度。")
                    }
                }
                if (remaining != null) Text("未分配 · " + allocationDuration(remaining))
                if (invalid.isNotBlank()) Text(invalid,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            TextButton({
                if (old != null) session.write({ saveStudyProgress(old,values,minutes,::valid) }) {
                    saved()
                    close()
                }
            },enabled=changed && invalid.isEmpty() && !session.writing) { Text("确认保存") }
        },dismissButton={ TextButton(close,enabled=!session.writing) { Text(if (focus == null) "取消" else "跳过") } })
}
