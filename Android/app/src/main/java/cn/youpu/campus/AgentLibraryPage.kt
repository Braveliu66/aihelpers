package cn.youpu.campus

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.util.UUID

internal data class LibraryEdit(val previous: LibraryItem?, val draft: LibraryStep, val memory: Boolean)
private val tabs = mapOf("skills" to "技能库", "memory" to "我的记忆", "history" to "查找对话")

private suspend fun ContentResolver.readSkill(uri: Uri) = withContext(Dispatchers.IO) {
    val buffer = ByteArrayOutputStream()
    requireNotNull(openInputStream(uri)).use { input ->
        val bytes = ByteArray(4096)
        while (true) {
            val count = input.read(bytes)
            if (count < 0) break
            require(buffer.size()+count <= 65536)
            buffer.write(bytes,0,count)
        }
    }
    importSkill(buffer.toByteArray().decodeToString(throwOnInvalidSequence=true))
}

@Composable
internal fun AgentLibraryPage(
    library: AgentLibrary, chats: List<ChatThread>, goals: Map<String,String>, request: LibraryRequest,
    back: () -> Unit, onUse: (String) -> Unit, onLookup: (CampusSource) -> Unit, onHistory: (ChatThread) -> Unit,
    journal: JournalSession
) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    var tab by remember { mutableStateOf(request.tab) }
    var goal by remember { mutableStateOf(request.goalId) }
    var search by remember { mutableStateOf(if (tab == "history") request.text else request.find) }
    var editing by remember { mutableStateOf<LibraryEdit?>(null) }
    var selected by remember { mutableStateOf<LibraryItem?>(null) }
    var message by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf<LibraryItem?>(null) }
    var deleting by remember { mutableStateOf<LibraryItem?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                editing = LibraryEdit(null,resolver.readSkill(uri),false)
                message = ""
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "未导入。请选择 64 KB 以内的 UTF-8 SKILL.md，需有规范的 name、description 和正文。仅支持文本技能。" }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val entry = exporting
        exporting = null
        if (uri != null && entry != null && library.items?.contains(entry) == true) scope.launch {
            val step = entry.current
            val content = listOf(step.title,step.body,"来源 · " + step.source,"范围 · " + scopeName(goals,step.goalId)).joinToString("\n")
            try {
                withContext(Dispatchers.IO) { requireNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(content.toByteArray()) } }
                message = "已将这条记忆导出为明文。"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "写入失败，请重新选择保存位置。" }
        }
    }

    LaunchedEffect(request) {
        if (!library.load()) return@LaunchedEffect
        val match = library.items?.singleOrNull { !it.memory && it.current.title == request.find }
        if (tab != "history" && request.text.isNotBlank()) {
            val title = request.text.trim().lineSequence().first().take(20)
            editing = LibraryEdit(null,LibraryStep(title,request.text,"对话建议",goal),tab=="memory")
        } else if (match != null) {
            if (request.change.isNotBlank()) editing = LibraryEdit(match,match.current.copy(body=request.change),false)
            else selected = match
        }
    }
    fun close() {
        when {
            editing != null -> editing = null
            selected != null -> selected = null
            else -> back()
        }
    }
    BackHandler { close() }
    fun replace(old: LibraryItem?, next: LibraryItem?) {
        scope.launch {
            if (library.replace(old,next)) {
                editing = null
                selected = null
                deleting = null
                search = ""
                message = if (next == null) "已删除。" else "已保存到本机。"
                if (next != null) goal = next.current.goalId
            }
        }
    }
    fun use(item: LibraryItem, action: () -> Unit) {
        if (!item.usable(goal) || goal.isNotEmpty() && goal !in goals) return
        scope.launch { if (library.replace(item,item.copy(used=System.currentTimeMillis()))) action() }
    }

    val edit = editing
    val chosen = selected
    val list = library.items
    Column(Modifier.fillMaxSize().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton({ close() }) { Text("返回") }
            Text(when {
                edit?.memory == true -> "确认记忆"
                edit != null -> "预览与编辑技能"
                chosen != null -> "查看与使用"
                else -> "奶蛙对我的了解"
            },fontWeight=FontWeight.Bold,fontSize=21.sp)
        }
        if (library.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (library.error.isNotBlank()) Text(library.error,color=MaterialTheme.colorScheme.error)
        if (list == null) return@Column
        if (edit != null) {
            LibraryEditor(edit,goals,library.busy) { step ->
                val next = edit.previous?.edit(step) ?: LibraryItem(UUID.randomUUID().toString(),edit.memory,listOf(step))
                replace(edit.previous,next)
            }
            return@Column
        }
        if (message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.primary,fontSize=14.sp)
        if (chosen != null) {
            LibraryDetail(chosen,goals,goal,library.busy,
                onGoal={ goal=it },
                onEdit={ editing=LibraryEdit(chosen,it,chosen.memory) },
                onSwitch={ replace(chosen,chosen.copy(enabled=!chosen.enabled)) },
                onDelete={ deleting=chosen },
                onExport={ exporting=chosen; export.launch("奶蛙记忆.txt") },
                onUse={ text -> use(chosen) { onUse(text) } },
                onLookup={ source -> use(chosen) { onLookup(source) } })
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                tabs.forEach { (key,name) ->
                    FilterChip(tab==key,{ tab=key; search=""; message="" },{ Text(name) })
                }
            }
            if (tab=="history") {
                HistorySearch(chats,search,{ search=it },onHistory)
            } else {
                val memory = tab=="memory"
                if (library.temporary) Text("体验模式仅在本次保留。",fontSize=13.sp)
                GoalChoices(goals,goal,"全部目标") { goal=it }
                if (memory && goal in goals) {
                    var progress by remember(goal) { mutableStateOf("") }
                    LaunchedEffect(goal,journal.version) {
                        journal.attempt {
                            progress = journal.read {
                                val tasks = goalTasks(goal)
                                val next = tasks.firstOrNull { it.finished == null }
                                if (tasks.isEmpty()) "暂无关联待办"
                                else "已完成 ${tasks.count { it.finished != null }}/${tasks.size}" +
                                    (next?.let { " · 下一项 ${it.date}  ${it.title}" } ?: "")
                            }
                        }
                    }
                    Text(progress,maxLines=2,color=MaterialTheme.colorScheme.primary)
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Button({
                        editing=LibraryEdit(null,LibraryStep("","","手动创建",goal),memory)
                    }) { Text(if (memory) "＋ 新增记忆" else "＋ 描述一个技能") }
                    if (!memory) OutlinedButton({ picker.launch(arrayOf("*/*")) }) { Text("导入 SKILL.md") }
                }
                OutlinedTextField(search,{ search=it },Modifier.fillMaxWidth(),label={ Text("搜索标题或内容") },singleLine=true)
                val matches = list.filter { item ->
                    val step = item.current
                    item.memory==memory && (goal.isEmpty() || step.goalId.isEmpty() || step.goalId==goal) &&
                        (step.title.contains(search,true) || step.body.contains(search,true))
                }
                if (matches.isEmpty()) Text(if (memory) "还没有匹配的记忆。可以在聊天中说「记住：听力先盲听」。" else "没有匹配的技能。")
                key(tab,goal,search) {
                    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=18.dp)) {
                        items(matches,key={ it.id }) { item ->
                            Surface(Modifier.fillMaxWidth().clickable { selected=item; message="" },
                                color=MaterialTheme.colorScheme.surfaceContainerLow,shape=RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                    Text(item.current.title,fontWeight=FontWeight.SemiBold,maxLines=2)
                                    Text(item.current.body,maxLines=2,fontSize=14.sp)
                                    Text(listOf(item.current.source,scopeName(goals,item.current.goalId),
                                        if (!item.enabled) "已停用" else if (memory) "已确认" else "v"+item.steps.size).joinToString(" · "),
                                        color=MaterialTheme.colorScheme.primary,fontSize=13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { item ->
        AlertDialog(onDismissRequest={ deleting=null },title={ Text("删除「"+item.current.title+"」？") },
            text={ Text("删除后无法恢复。原始对话和已导出的副本不会一起删除。"+library.error) },
            confirmButton={ TextButton({ replace(item,null) },enabled=!library.busy) { Text("删除") } },
            dismissButton={ TextButton({ deleting=null }) { Text("取消") } })
    }
}

internal fun scopeName(goals: Map<String,String>, id: String) = if (id.isEmpty()) "通用" else goals[id] ?: "原目标已失效"

@Composable
internal fun GoalChoices(goals: Map<String,String>, goal: String, emptyLabel: String, choose: (String) -> Unit) {
    if (goals.isEmpty() && goal.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        FilterChip(goal.isEmpty(),{ choose("") },{ Text(emptyLabel) })
        goals.forEach { (id,name) -> FilterChip(goal==id,{ choose(id) },{ Text(name) }) }
    }
}

@Composable
private fun HistorySearch(chats: List<ChatThread>, search: String, change: (String) -> Unit, open: (ChatThread) -> Unit) {
    OutlinedTextField(search,change,Modifier.fillMaxWidth(),label={ Text("输入历史对话关键词") },singleLine=true)
    Text("仅在本机搜索普通问答，排除独立对话、联网及一次性资料。",fontSize=14.sp)
    val found by produceState<List<Pair<ChatThread,Exchange>>?>(null,chats,search) {
        value=null
        value=withContext(Dispatchers.Default) { historyMatches(chats,search) }
    }
    if (found?.isEmpty() == true && search.isNotBlank()) Text("未找到匹配的原文。")
    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        items(found.orEmpty()) { (thread,turn) ->
            OutlinedCard(onClick={ open(thread) },modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(thread.title+" ›",fontWeight=FontWeight.Bold,maxLines=1)
                    Text(turn.question,maxLines=2)
                    Text(turn.answer.text,maxLines=4,fontSize=14.sp)
                }
            }
        }
    }
}
