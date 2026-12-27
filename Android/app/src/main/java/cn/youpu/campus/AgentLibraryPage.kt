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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.util.UUID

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
    importSkill(buffer.toByteArray().decodeToString(throwOnInvalidSequence=true),readOwner("skill-file",uri.toString()))
}

@Composable
internal fun AgentLibraryPage(
    library: AgentLibrary, chats: List<ChatThread>, goals: Map<String,String>, request: LibraryRequest,
    back: () -> Unit, onUse: (String) -> Unit, onLookup: (CampusSource) -> Unit, onHistory: (ChatThread) -> Unit,
    journal: JournalSession, limits: AdviceLimits? = null, onMemory: () -> Unit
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
    var imports by remember { mutableStateOf<SkillBatch?>(null) }
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            reading=true
            val files = uris.mapNotNull { uri ->
                try { AgentWork.run { resolver.readSkill(uri) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
            val installed = library.items.orEmpty()
            val target = goal
            val rows = AgentWork.run { withContext(Dispatchers.Default) { skillCandidates(files,installed,target) } }
            imports=SkillBatch(rows,uris.size-files.size)
            reading=false
            message=""
        }
    }
    exporting?.let { item ->
        ConfirmPrivateExport(journal,listOf(ExportItem.Memory(item))) { result ->
            exporting = null
            message = result
        }
    }

    LaunchedEffect(request) {
        if (!library.load()) return@LaunchedEffect
        val match = library.items?.singleOrNull { !it.memory && it.current.title == request.find }
        if (tab != "history" && request.text.isNotBlank()) {
            editing = request.libraryDraft()
        } else if (match != null) {
            if (request.change.isNotBlank() && !match.locked)
                editing = LibraryEdit(match,match.current.copy(body=request.change,mode=match.mode),false)
            else {
                selected = match
                if (request.change.isNotBlank()) message="已锁定版本。需要修改时请先解锁。"
            }
        }
    }
    if (reading) {
        AgentPage("正在检查文件",back) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        return
    }
    imports?.let { batch ->
        SkillImportPage(batch,library,goals,limits,{ imports=null }) { changes ->
            scope.launch {
                if (library.replaceBatch(changes)) {
                    imports=null
                    search=""
                    goal=changes.map { it.second.current.goalId }.distinct().singleOrNull().orEmpty()
                    message="已保存 ${changes.size} 项，其中 ${changes.count { it.second.current.draft }} 项为草稿。"
                }
            }
        }
        return
    }
    fun close() {
        when {
            editing != null -> editing = null
            selected != null -> selected = null
            else -> back()
        }
    }
    BackHandler { close() }
    fun replace(old: LibraryItem?, next: LibraryItem?, stay: Boolean = false) {
        scope.launch {
            if (library.replace(old,next)) {
                editing = null
                selected = if (stay) next else null
                deleting = null
                search = ""
                message = if (next == null) "已删除。" else "已保存到本机。"
                if (next != null && !stay) goal = next.current.goalId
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
    val title = when {
        edit?.memory == true -> "确认记忆"
        edit?.draft?.basis?.isNotBlank() == true -> "学习方法卡"
        edit != null -> "预览与编辑技能"
        chosen != null -> if (chosen.memory) "记忆详情" else "技能详情"
        else -> "奶蛙资料"
    }
    Column(Modifier.fillMaxSize().mintEnter(title)) {
        MintTopBar(title,::close)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp,vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) section@{
            if (library.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (library.error.isNotBlank()) Text(library.error,color=MaterialTheme.colorScheme.error)
            if (list == null) return@section
            if (edit != null) {
                LibraryEditor(edit,goals,library.busy,limits) { step ->
                    val next = edit.previous?.edit(step) ?: LibraryItem(UUID.randomUUID().toString(),edit.memory,listOf(step))
                    replace(edit.previous,next)
                }
                return@section
            }
            if (message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.primary,fontSize=14.sp)
            if (chosen != null) {
                LibraryDetail(chosen,goals,goal,library.busy,limits,
                    onGoal={ goal=it },
                    onEdit={ editing=LibraryEdit(chosen,if (chosen.memory) it else it.copy(mode=chosen.mode),chosen.memory) },
                    onSwitch={ replace(chosen,chosen.copy(enabled=!chosen.enabled)) },
                    onDelete={ deleting=chosen },
                    onExport={
                        if (journal.canExport) exporting=chosen else message="登录后可导出本机保存的记忆。"
                    },
                    onUse={ text -> use(chosen) { onUse(text) } },
                    onLookup={ source -> use(chosen) { onLookup(source) } },
                    onChange={ replace(chosen,it,stay=true) },
                    onMethod={ editing=it })
            } else {
                LibraryTabs(tabs,tab) { tab=it; search=""; message="" }
                if (tab=="history") {
                    HistorySearch(chats,search,{ search=it },onHistory)
                } else {
                    val memory = tab=="memory"
                    if (library.temporary) AgentCaption("体验模式仅在本次保留。")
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
                        if (memory) OutlinedButton(onMemory) { Text("让奶蛙了解我") }
                        else OutlinedButton({ picker.launch(arrayOf("*/*")) }) { Text("导入 SKILL.md · 可多选") }
                    }
                    LibrarySearch(search,"搜索标题或内容") { search=it }
                    val matches = list.filter { item ->
                        val step = item.current
                        item.memory==memory && (goal.isEmpty() || step.goalId.isEmpty() || step.goalId==goal) &&
                            (step.title.contains(search,true) || step.body.contains(search,true))
                    }
                    if (matches.isEmpty()) AgentCaption(if (memory) "暂无匹配的记忆。试试对奶蛙说「记住：听力先盲听」。" else "暂无匹配的技能。")
                    key(tab,goal,search) {
                        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=18.dp)) {
                            items(matches,key={ it.id }) { item ->
                                Surface(onClick = { selected=item; message="" },modifier = Modifier.fillMaxWidth().mintPress(),
                                    color = MaterialTheme.colorScheme.surface,shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                        Text(item.current.title,fontWeight=FontWeight.SemiBold,maxLines=2)
                                        Text(item.current.body,maxLines=2,fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(listOf(item.current.source,scopeName(goals,item.current.goalId),
                                            item.statusLabel()).joinToString(" · "),
                                            color=MaterialTheme.colorScheme.primary,fontSize=13.sp)
                                    }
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
    LibrarySearch(search,"输入历史对话关键词",change)
    AgentCaption("仅在本机搜索普通问答，排除独立对话、联网及一次性资料。")
    val found by produceState<List<Pair<ChatThread,Exchange>>?>(null,chats,search) {
        value=null
        value=withContext(Dispatchers.Default) { historyMatches(chats,search) }
    }
    if (found?.isEmpty() == true && search.isNotBlank()) Text("未找到匹配的原文。")
    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        items(found.orEmpty()) { (thread,turn) ->
            Surface(onClick = { open(thread) },modifier = Modifier.fillMaxWidth().mintPress(),shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(thread.title+" ›",fontWeight=FontWeight.Bold,maxLines=1)
                    Text(turn.question,maxLines=2)
                    Text(turn.answer.text,maxLines=4,fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
