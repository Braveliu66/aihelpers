package cn.youpu.campus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AgentChoices(s: AssistantSession, context: AgentContext, model: Boolean) {
    if (context.options.isEmpty() && !context.review) return
    AgentCaption(if (model) "勾选内容随本次问题发送给当前模型。方法仅作参考，不授予工具权限。"
        else "仅本机查看 · 可选用下面的方法，不会自动修改计划。")
    if (context.review) Text("有已到期或待核实的偏好，请在「让奶蛙了解我」核对。")
    for (item in context.options) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(item.active,{ on ->
                s.omitted = if (on) s.omitted-item.id else s.omitted+item.id
                if (item.skill) s.chosenSkills = if (on) s.chosenSkills+item.id else s.chosenSkills-item.id
            },enabled=!s.busy)
            Column {
                Text(item.label,fontWeight=FontWeight.Medium)
                AgentCaption((if (item.skill) "技能" else "记忆")+" · "+item.reason)
            }
        }
        if (item.active && item.skill) Text(item.text.substringAfter("\n"),style=MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun ChatAgentChoices(s: AssistantSession, journal: JournalSession,
    library: (LibraryRequest) -> Unit, memory: () -> Unit) {
    var show by remember { mutableStateOf(false) }
    var goals by remember { mutableStateOf(emptyMap<String,String>()) }
    LaunchedEffect(journal,journal.version) {
        journal.attempt {
            goals = journal.read { agentGoals().filter { it.status == "进行中" }.associate { it.id to it.title } }
            if (s.goalId !in goals) s.useGoal("")
        }
    }
    val local = s.config == null
    val scope = s.goalId.takeIf { !s.current.isolated && it in goals }
    val chats = s.chats
    val book = s.library.memory
    val items = s.library.items
    var dismissed by remember(scope,chats) { mutableStateOf(false) }
    if (!dismissed && scope != null && items != null && book.policy.enabled) {
        key(scope,chats,book,items) {
            val card by produceState<LibraryRequest?>(null) {
                value = withContext(Dispatchers.Default) {
                    AgentWork.run { methodSuggestion(book,chats,items,scope) }
                }
            }
            card?.let { request ->
                if (!s.busy && !s.library.busy && s.input.isBlank()) Row(verticalAlignment=Alignment.CenterVertically) {
                    TextButton({ library(request) },Modifier.weight(1f)) { Text("多次反馈有效 · 核对「${request.text}」方法卡") }
                    TextButton({ dismissed=true }) { Text("暂不") }
                }
            }
        }
    }
    val context = remember(s.input,s.goalId,s.library.memory,s.library.items,s.library.busy,s.omitted,s.chosenSkills,local) {
        if (s.input.isBlank() || !s.personalize(s.input)) AgentContext() else s.contextFor(s.input,localOnly=local)
    }
    val label = when {
        s.contextNotice.isNotBlank() && s.input.isBlank() -> s.contextNotice
        context.review -> "有偏好待核对"
        context.used.isNotEmpty() -> (if (local) "本机参考" else "本次将附带") + " · ${context.used.size} 项"
        context.options.isNotEmpty() -> "可选方法 · ${context.options.size} 项"
        goals.isNotEmpty() -> "当前范围 · " + (goals[s.goalId] ?: "未关联目标")
        else -> ""
    }
    if (label.isNotEmpty()) TextButton({
        if (s.contextNotice.isNotBlank() && s.input.isBlank()) memory() else show = true
    },modifier=Modifier.fillMaxWidth()) { Text("$label  ›",maxLines=1) }
    if (show) AlertDialog(onDismissRequest={ show=false },title={ Text("本次参考") },
        text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if (goals.isNotEmpty()) {
                AgentCaption("选择当前学习目标后，只匹配对应范围。切换目标会另开普通对话，保留输入。")
                GoalChoices(goals,s.goalId,"不关联目标") { s.useGoal(it) }
            }
            AgentChoices(s,context,!local)
            if (context.options.isEmpty()) AgentCaption("当前没有合适的记忆或方法。")
            TextButton({ show=false; memory() }) { Text("让奶蛙了解我") }
            TextButton({ show=false; library(LibraryRequest(goalId=s.goalId)) }) { Text("打开技能库") }
        } },confirmButton={ TextButton({ show=false }) { Text("完成") } })
}

@Composable
internal fun AgentReferences(s: AssistantSession, turn: Exchange,
    library: (LibraryRequest)->Unit, memory: ()->Unit) {
    var expanded by remember(turn) { mutableStateOf(false) }
    val refs = s.library.memory.entries.filter { it.id in turn.references }
    val methods = s.library.items.orEmpty().filter { it.id in turn.references && !it.memory }
    TextButton({ expanded = !expanded }) { Text(if (expanded) "收起本次依据" else "本次依据 · ${turn.references.size} 项") }
    if (expanded) {
        for (ref in refs) TextButton(memory) {
            Text("记忆 · "+ref.refs.map { it.source.label }.distinct().joinToString("、").ifBlank { "本人确认" }+
                " · "+s.library.memory.status(ref)+"  ›")
        }
        for (item in methods) TextButton({ library(LibraryRequest(goalId=turn.goalId,find=item.current.title)) }) {
            Text("技能 · ${item.current.title}  ›")
        }
        if (refs.size + methods.size < turn.references.size) AgentCaption("部分依据已删除。")
        AgentCaption("这条答复仅在本机回看，下次按当前授权重新选择。")
    }
}
