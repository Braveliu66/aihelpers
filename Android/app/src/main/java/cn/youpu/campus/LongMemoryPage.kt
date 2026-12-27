package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
internal fun LongMemoryPage(s: AssistantSession, journal: JournalSession, goals: Map<String,String>, back: () -> Unit) {
    val library = s.library
    val scope = rememberCoroutineScope()
    val today = localToday(beijing)
    var importing by remember(s) { mutableStateOf(false) }
    var editing by remember(s) { mutableStateOf<MemoryEntry?>(null) }
    var forgetting by remember(s) { mutableStateOf<MemoryEntry?>(null) }
    var working by remember(s) { mutableStateOf(false) }
    var message by remember(s) { mutableStateOf("") }
    var problem by remember(s) { mutableStateOf("") }
    LaunchedEffect(library) { library.load() }
    val book = library.memory
    val policy = book.policy
    val busy = working || library.busy || s.busy || journal.writing
    if (importing && policy.enabled && MemorySource.IMPORT in policy.history) {
        MemoryImportPage(s,goals) { importing = false }
        return
    }
    fun runAction(action: suspend () -> Unit) {
        if (busy || working) return
        working = true
        message = ""
        problem = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: ModelError) { problem = e.hint }
            catch (_: Exception) { problem = "未能完成操作，请核对本机资料后重试。" }
            finally { working = false }
        }
    }
    fun update(change: (MemoryBook) -> MemoryBook) = runAction {
        if (library.changeMemory(change)) editing = null
    }
    val error = problem.ifBlank { library.error }
    AgentPage("让奶蛙了解我",{ if (!working) back() }) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        if (library.items == null) {
            if (!busy && error.isNotBlank()) TextButton({ runAction { library.load() } }) { Text("重新读取本机资料") }
            return@AgentPage
        }
        AgentGroup {
            MemorySwitch("启用长期记忆",policy.enabled,!busy) { enabled ->
                update { it.configure(MemoryPolicy(enabled=enabled)) }
            }
            AgentCaption("仅在本机整理。你明确说过的普通偏好、习惯和背景可在原目标内自动记住。敏感内容、推断和跨目标使用要由你确认。")
            if (library.temporary) AgentCaption("体验模式仅在本次保留。")
            if (policy.enabled) AgentCaption("关闭会暂停记忆并重置来源和模型授权。")
            else AgentCaption("开启后请分别选择来源。模型使用和云同步不会自动开启。")
        }
        if (policy.enabled) {
            MemoryPermissions(policy,!busy,change={ next -> update { it.configure(next) } },
                organize={ runAction { message = s.organizeMemory() } },openImport={ importing = true })
        }
        if (message.isNotBlank()) Text(message,color=MaterialTheme.colorScheme.primary)
        Text("长期记忆 · ${book.entries.size}",fontWeight=FontWeight.SemiBold)
        if (book.entries.isEmpty()) AgentCaption("还没有整理出的记忆。手动保存的内容可在「我的记忆」查看。")
        else {
            var search by remember { mutableStateOf("") }
            var limit by remember(search) { mutableIntStateOf(20) }
            LibrarySearch(search,"搜索记忆内容") { search = it }
            val matches = remember(book.entries,search) { book.entries.filter { it.text.contains(search,true) } }
            if (matches.isEmpty()) AgentCaption("没有匹配的记忆。")
            matches.take(limit).forEach { entry ->
                key(entry.id) {
                    MemoryCard(book,entry,today,goals,!busy,s::memoryLocation,
                        edit={ editing = entry },forget={ forgetting = entry },
                        pause={ update { it.pause(entry.id) } },resume={ update { it.resume(entry.id,today) } })
                }
            }
            if (matches.size > limit) TextButton({ limit += 20 }) { Text("查看更多") }
        }
    }
    editing?.let { entry ->
        MemoryEditor(entry,today,goals,!busy && entry in book.entries && book.canConfirm(entry),error,
            close={ if (!working) editing = null }) { text,goal,until,general ->
            update { it.confirm(entry.id,text,goal,until,today,general) }
        }
    }
    forgetting?.let { entry ->
        val related = book.related(entry.id)
        val originals = remember(related,s.chats,journal.version) {
            memoryOriginals(related.flatMap { it.refs },s::memoryLocation)
        }
        key(related,originals) {
            ForgetMemoryDialog(related,originals,goals,!busy && entry in related,error,
                close={ if (!working) forgetting = null }) { selected ->
                runAction {
                    message = s.forgetMemory(entry.id,selected)
                    forgetting = null
                }
            }
        }
    }
}

@Composable
private fun MemorySwitch(title: String, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value,enabled=enabled,role=Role.Switch,onValueChange=change),
        verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
        Switch(value,null,enabled=enabled)
    }
}

@Composable
private fun MemoryPermissions(policy: MemoryPolicy, enabled: Boolean, change: (MemoryPolicy) -> Unit,
                              organize: () -> Unit, openImport: () -> Unit) {
    val sources = listOf(MemorySource.CHAT,MemorySource.JOURNAL,MemorySource.MOOD)
    AgentGroup {
        Text("允许从哪里了解我",fontWeight=FontWeight.SemiBold)
        AgentCaption("历史记录需手动整理。持续更新只处理今后新增的内容。独立对话不参与。")
        AgentCaption("整理聊天时，同一目标里多次明确有效的反馈可生成方法卡建议。确认后才保存技能。")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("来源",Modifier.weight(1f))
            Text("整理历史",Modifier.weight(1f))
            Text("持续更新",Modifier.weight(1f))
        }
        sources.forEach { source ->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(source.label,Modifier.weight(1f))
                listOf(true,false).forEach { history ->
                    val title = if (history) "整理历史" else "持续更新"
                    val selected = source in (if (history) policy.history else policy.ongoing)
                    Box(Modifier.weight(1f)) {
                        Checkbox(selected,{ change(policy.withSource(source,history,it)) },
                            Modifier.semantics { contentDescription = source.label + title },enabled=enabled)
                    }
                }
            }
        }
        AgentCaption("撤销后立即停止读取和引用。失去依据的自动记忆会暂停，重新授权后需逐条恢复。独立确认的记忆保留。")
        Button(organize,Modifier.fillMaxWidth(),enabled=enabled && sources.any { it in policy.history }) {
            Text("在本机整理历史 · 免费")
        }
        HorizontalDivider()
        val external = MemorySource.IMPORT in policy.history
        MemorySwitch("允许整理外部记录",external,enabled) {
            change(policy.withSource(MemorySource.IMPORT,history=true,allow=it))
        }
        if (external) OutlinedButton(openImport,enabled=enabled) { Text("导入其他助手的记录") }
    }
    AgentGroup {
        MemorySwitch("允许发送给当前模型",policy.model,enabled) { change(policy.copy(model=it)) }
        AgentCaption("普通聊天和你发起的规划可自动把相关记忆摘要发给当前模型服务，可能计费。更换模型或服务商后授权仍有效，可随时关闭。不会开启云同步。")
    }
}

@Composable
private fun MemoryCard(book: MemoryBook, entry: MemoryEntry, today: LocalDate, goals: Map<String,String>,
                       enabled: Boolean, locate: (MemoryRef) -> String?, edit: () -> Unit, forget: () -> Unit,
                       pause: () -> Unit, resume: () -> Unit) {
    var expanded by remember(entry) { mutableStateOf(false) }
    val status = book.status(entry,today)
    AgentGroup {
        Text("${entry.kind.label} · $status",color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.SemiBold)
        Text(entry.text)
        AgentCaption(entry.memoryScope(goals) + (entry.until?.let { " · 截至 $it" } ?: "") +
            if (entry.independent) " · 独立保存" else "")
        if (entry.reason.isNotBlank()) AgentCaption(entry.reason)
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            if (book.canResume(entry,today)) TextButton(resume,enabled=enabled) {
                Text(if (status == "生效中") "恢复其他依据" else "恢复引用")
            }
            if (status == "生效中") TextButton(pause,enabled=enabled) { Text("暂停引用") }
            if (book.canConfirm(entry)) TextButton(edit,enabled=enabled) {
                Text(if (status == "生效中") "纠正" else "核对并确认")
            }
            TextButton({ expanded = !expanded }) { Text(if (expanded) "收起依据" else "查看依据") }
        }
        if (expanded) {
            HorizontalDivider()
            if (entry.refs.isEmpty()) AgentCaption("独立保存的记忆，原文已移除。")
            entry.refs.forEach { ref ->
                val location = if (ref.source == MemorySource.IMPORT) ref.date.importDateLabel()
                    else locate(ref) ?: "原文无法核实"
                val mode = if (ref.history) "历史" else "持续更新"
                AgentCaption("${ref.source.label} · $location · $mode" + if (ref.suspended) " · 已暂停" else "")
            }
            TextButton(forget,enabled=enabled) { Text("彻底忘记这件事",color=MaterialTheme.colorScheme.error) }
        }
    }
}

private fun MemoryEntry.memoryScope(goals: Map<String,String>) =
    if (!general && goalId.isEmpty()) "无目标对话" else scopeName(goals,goalId)

@Composable
private fun MemoryEditor(entry: MemoryEntry, today: LocalDate, goals: Map<String,String>, enabled: Boolean,
                         error: String, close: () -> Unit, save: (String,String,LocalDate?,Boolean) -> Unit) {
    var text by remember(entry) { mutableStateOf(entry.text) }
    var goal by remember(entry) { mutableStateOf(entry.goalId) }
    var general by remember(entry) { mutableStateOf(entry.general) }
    var until by remember(entry) { mutableStateOf(entry.until) }
    val expired = until?.isBefore(today) == true
    val validGoal = goal.isEmpty() || goal in goals
    AlertDialog(onDismissRequest=close,title={ Text("核对长期记忆") },text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if (entry.reason.isNotBlank()) Text(entry.reason,fontWeight=FontWeight.SemiBold)
            OutlinedTextField(text,{ text = it.replace('\n',' ').replace('\r',' ') },Modifier.fillMaxWidth(),enabled=enabled,
                label={ Text("记忆内容 · ${text.length}/160") },isError=text.length > 160,maxLines=6)
            Text("适用目标")
            GoalChoices(goals,goal,"无目标对话") { goal = it; general = false }
            if (goal.isEmpty()) MemorySwitch("同时允许所有目标使用",general,enabled) { general = it }
            if (!validGoal) AgentCaption("原目标已失效，请重新选择。")
            else if (general) Text("保存后，每个目标都能使用这条记忆。")
            else if (goal.isEmpty()) AgentCaption("仅在无目标对话中使用。")
            else if (goal != entry.goalId) Text("将从「${entry.memoryScope(goals)}」改为「${scopeName(goals,goal)}」使用。")
            PlanDate("有效至",until,enabled) { until = it }
            if (until != null) TextButton({ until = null },enabled=enabled) { Text("不设期限") }
            if (expired) AgentCaption("已到期，请重新选择期限或改为不设期限。")
            AgentCaption("确认后独立保存并启用。以后即使撤销来源授权或删除原文，这条记忆仍会保留。")
            if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={
        TextButton({ save(text.trim(),goal,until,general) },
            enabled=enabled && validGoal && !expired && text.isNotBlank() && text.length <= 160) {
            Text(if (general) "确认所有目标可用" else if (goal == entry.goalId) "确认记住" else "确认更改范围并记住")
        }
    },dismissButton={ TextButton(close) { Text("取消") } })
}

@Composable
private fun ForgetMemoryDialog(related: List<MemoryEntry>, originals: List<MemoryOriginal>, goals: Map<String,String>,
                               enabled: Boolean, error: String, close: () -> Unit, forget: (Set<MemoryRef>) -> Unit) {
    var selected by remember { mutableStateOf(emptySet<MemoryOriginal>()) }
    var confirming by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest=close,title={ Text(if (confirming) "确认彻底遗忘？" else "核对遗忘范围") },text={
        key(confirming) {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("清除 ${related.size} 条关联记忆和相关摘要，阻止从保留的原文再次提取这件事。此操作无法撤销。")
                related.forEach { AgentCaption("${it.memoryScope(goals)} · ${it.text}") }
                HorizontalDivider()
                if (confirming) {
                    if (selected.isEmpty()) Text("保留全部原文。")
                    else {
                        Text("同时删除以下原文",color=MaterialTheme.colorScheme.error)
                        selected.forEach { Text(it.label) }
                    }
                } else {
                    Text("默认保留原文")
                    AgentCaption("确认时会核实本机原文。不会删除外部文件。")
                    originals.forEach { original ->
                        val checked = original in selected
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(checked,enabled,Role.Checkbox) {
                            selected = if (it) selected + original else selected - original
                        },verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(checked,null,Modifier.padding(end=10.dp),enabled=enabled)
                            Text(original.label)
                        }
                    }
                }
                val refs = (if (confirming) selected else originals).flatMap { it.refs }
                if (refs.any { it.source == MemorySource.CHAT }) AgentCaption("删除问答会清空所属对话的摘要，已删问答无法恢复。")
                if (refs.any { it.source != MemorySource.CHAT }) AgentCaption("当天整篇日记和心情将一起移入回收站，保留 30 天。")
                if (error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            }
        }
    },confirmButton={
        TextButton({
            if (confirming) forget(selected.flatMap { it.refs }.toSet()) else confirming = true
        },enabled=enabled) {
            Text(when {
                !confirming -> "下一步"
                selected.isEmpty() -> "确认遗忘"
                else -> "确认遗忘并删除原文"
            })
        }
    },dismissButton={ TextButton({ if (confirming) confirming = false else close() }) {
        Text(if (confirming) "上一步" else "取消")
    } })
}
