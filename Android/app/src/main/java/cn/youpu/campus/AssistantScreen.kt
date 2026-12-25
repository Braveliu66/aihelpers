package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.Instant
import java.util.UUID

private val bubble = RoundedCornerShape(18.dp)

@Composable
internal fun AssistantScreen(
    model: CampusModel, journal: JournalSession, s: AssistantSession, settingsFirst: Boolean, back: () -> Unit
) {
    var page by remember { mutableStateOf(if (settingsFirst) "settings" else "") }
    var library by remember { mutableStateOf(LibraryRequest()) }
    var title by remember { mutableStateOf("") }
    var selectedTool by remember { mutableStateOf<CampusSource?>(null) }
    var planText by remember { mutableStateOf("") }
    var planRevision by remember { mutableIntStateOf(-1) }
    var previous by remember { mutableStateOf("") }
    fun open(next: String) {
        if (next == "planner") s.proposal = null
        if (next == "library") s.material = ""
        previous = page
        page = next
    }
    fun close() { page = if (previous == "hub") "hub" else ""; previous = "" }
    fun openLibrary(request: LibraryRequest) { library = request; open("library") }
    val colors = MaterialTheme.colorScheme
    BackHandler { if (page.isEmpty() || settingsFirst && page == "settings") back() else page = "" }
    Box(Modifier.fillMaxSize().background(colors.surface)
        .safeDrawingPadding().imePadding(),contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 660.dp).fillMaxSize()) {
            when {
                !s.ready -> Column(Modifier.align(Alignment.Center).padding(22.dp)) {
                    if (s.busy) CircularProgressIndicator() else {
                        Text(s.error)
                        TextButton(s::load) { Text("重新读取") }
                        TextButton(back) { Text("返回") }
                    }
                }
                page == "settings" -> AssistantSettings(s,{ open("costs") }) { if (settingsFirst) back() else close() }
                page == "costs" -> AgentCosts(s) { if (previous == "settings") { previous = ""; page = "settings" } else close() }
                page == "hub" -> AgentHub(s,{ page = "" },{ next ->
                    if (next == "planner") { planText = s.input; planRevision = -1 }
                    if (next == "goals") title = ""
                    open(next)
                },::openLibrary) { selectedTool = it; page = "" }
                page == "goals" -> AgentPlanScreen(journal,::close,title)
                page == "insights" -> AgentInsightSettings(model,journal,::close)
                page == "planner" -> AgentPlanner(model,journal,s,planText,planRevision,::close)
                page == "library" -> {
                    var goals by remember { mutableStateOf<Map<String,String>?>(null) }
                    LaunchedEffect(journal,journal.version) {
                        journal.attempt { goals = journal.read { agentGoals().associate { it.id to it.title } } }
                    }
                    goals?.let { names ->
                        AgentLibraryPage(s.library,s.chats,names,library,::close,{ text ->
                            s.material = text
                            if (s.input.isBlank()) s.input = "按选中的方法继续"
                            page = ""
                        },{ selectedTool = it; page = "" },{ s.select(it); page = "" },journal)
                    } ?: TextButton(::close) { Text("返回 · 正在读取目标") }
                }
                page == "history" -> ChatHistory(s) { page = "" }
                else -> key(s.current.id) {
                    Conversation(model,journal,s,back,::open,::openLibrary,
                        { title = it; open("goals") },
                        { text,rev -> planText = text; planRevision = rev; open("planner") },
                        selectedTool,{ selectedTool = null })
                }
            }
        }
    }
}

@Composable
private fun ChatHistory(s: AssistantSession, back: () -> Unit) {
    var remove by remember { mutableStateOf<ChatThread?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(back) { Text("返回") }
            Text("我的对话",fontSize = 21.sp,fontWeight = FontWeight.Bold)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({ s.select(ChatThread(false)); back() },enabled = !s.busy) { Text("＋ 新对话") }
            OutlinedButton({ s.select(ChatThread(true)); back() },enabled = !s.busy) { Text("＋ 独立对话") }
        }
        Text("独立对话每次单独选资料。写入全局待办前会预览。",Modifier.padding(vertical = 12.dp),fontSize = 14.sp)
        if (s.error.isNotBlank()) Text(s.error,color = MaterialTheme.colorScheme.error)
        if (s.chats.isEmpty()) Text("完成一次模型问答后，会在这里留下记录。")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.chats,key = { it.id }) { item ->
                Surface(shape = bubble,color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable(enabled = !s.busy) { s.select(item); back() }) {
                            Text(item.title,maxLines = 2,fontWeight = FontWeight.SemiBold)
                            Text((if (item.isolated) "独立" else "普通") + " · ${item.turns.size} 轮",fontSize = 13.sp)
                        }
                        TextButton({ remove = item },enabled = !s.busy) { Text("删除") }
                    }
                }
            }
        }
    }
    remove?.let { thread ->
        ConfirmAction("删除本机对话？","对话不可恢复。已经加入的待办仍会保留。","删除",{ remove = null }) {
            s.remove(thread)
            remove = null
        }
    }
}

@Composable
private fun ConfirmAction(title: String, detail: String, label: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,title = { Text(title) },
        text = { Text(detail,Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(confirm) { Text(label) } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
private fun Conversation(model: CampusModel, journal: JournalSession, s: AssistantSession, back: () -> Unit,
    page: (String) -> Unit, library: (LibraryRequest) -> Unit, goal: (String) -> Unit,
    plan: (String,Int) -> Unit, requested: CampusSource?, handled: () -> Unit) {
    val thread = s.current
    val busy = s.busy || journal.writing
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf(requested) }
    var toolOnly by remember { mutableStateOf(requested != null) }
    LaunchedEffect(requested) { if (requested != null) handled() }
    var export by remember { mutableStateOf<AddTask?>(null) }
    var schedule by remember { mutableStateOf<CampusItem?>(null) }
    var web by remember { mutableStateOf(false) }
    var searchPreview by remember { mutableStateOf("") }
    var selected by remember(s.local) { mutableStateOf<CampusItem?>(null) }
    var attachPreview by remember { mutableStateOf(false) }
    var privatePreview by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val local = s.local
    val config = s.config
    val operation = remember(s.input,local) { UUID.randomUUID() }

    fun source(value: CampusSource) {
        toolOnly = false
        if (value in availableSources && (thread.isolated || value !in s.allowed)) query = value
        else s.lookup(model,value)
    }
    fun send() {
        val question = s.input.trim()
        if (question.isEmpty() || busy) return
        if (web) { searchPreview = question; return }
        if (selected != null || s.material.isNotBlank()) {
            if (config == null) page("settings") else attachPreview = true
            return
        }
        val request = libraryRequest(question)
        val target = goalTitle(question)
        if (request != null || target != null) {
            if (thread.isolated) {
                s.error = "请在普通对话中管理目标、记忆与技能。"
                return
            }
            s.input = ""
            if (request != null) library(request) else goal(target.orEmpty())
            return
        }
        when (val action = parseCampusCommand(question,LocalDate.now(beijing))) {
            is CampusSource -> source(action)
            is AddTask -> if (thread.isolated) export = action else s.add(action,operation)
            null -> when {
                needsPlan(question) && !thread.isolated -> plan(question,-1)
                config == null -> page("settings")
                Regex("成绩|考试|课表|待办|绩点|学分绩|教室").containsMatchIn(question) -> privatePreview = true
                else -> s.send(question,false)
            }
        }
    }
    LaunchedEffect(thread.turns.size,local,s.pending,s.error) {
        val n = thread.turns.size + (if (local != null) 1 else 0) + (if (s.pending.isNotEmpty()) 1 else 0)
        if (n > 0) list.scrollToItem(n - 1)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ChatHeader(s,busy,back,page)
        if (thread.isolated) Text("仅用本对话与单独选择的资料",fontSize = 13.sp,color = colors.primary)
        if (thread.turns.isEmpty() && local == null && s.pending.isEmpty()) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center,horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.frog),null,Modifier.size(60.dp))
                Spacer(Modifier.height(14.dp))
                Text("今天想聊点什么？",fontSize = 23.sp,fontWeight = FontWeight.SemiBold)
                if (config == null) TextButton({ page("settings") }) { Text("连接自己的模型") }
            }
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth(),state = list,verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            items(thread.turns) { turn ->
                ChatBubble(turn.question,true)
                Spacer(Modifier.height(8.dp))
                ChatBubble(turn.answer.text,false)
                if (turn.search || turn.service != config?.endpoint) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    val info = buildList {
                        if (turn.search) add(if (turn.answer.sources.isEmpty()) "未取得完整来源，请核实" else "联网 · 请核对原文")
                        if (turn.service != config?.endpoint) add("来自其他配置，不会随下一条发送")
                    }
                    Text(info.joinToString("  ·  "),color = colors.onSurfaceVariant,fontSize = 12.sp)
                }
                turn.answer.sources.forEachIndexed { i, url -> SourceLink("来源 ${i + 1}",url) }
                if (!thread.isolated && !turn.search && turn == thread.turns.last()) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ library(LibraryRequest("memory",turn.answer.text)) },enabled = !busy) { Text("保存为学习方法") }
                        TextButton({ library(LibraryRequest("skills",turn.answer.text)) },enabled = !busy) { Text("整理为技能") }
                    }
                }
            }
            if (local != null) item {
                Surface(shape = bubble,color = colors.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(15.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(local.heading,fontWeight = FontWeight.Bold)
                        if (local.undo != null) TextButton({ s.undo(local.undo) },enabled = !busy) { Text("撤销新增") }
                        for (row in local.rows) {
                            HorizontalDivider()
                            SelectionContainer { Text(row.title,fontWeight = FontWeight.Medium) }
                            if (row.details.isNotEmpty()) SelectionContainer { Text(row.details,fontSize = 15.sp) }
                            if (row.link.isNotEmpty()) SourceLink("原文",row.link)
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                if (!thread.isolated && local.attachable && s.source != null) {
                                    TextButton({
                                        plan(listOf(s.lookupText.takeIf(::needsPlan) ?: "帮我安排复习或后续行动",row.title,row.details)
                                            .joinToString("\n"),s.lookupRevision)
                                    },enabled = !busy) { Text(if (needsPlan(s.lookupText)) "继续规划" else "拟个计划") }
                                    if (!s.guest) AgentWatchButton(journal,s.source!!,row.title,row.watchId)
                                }
                                if (local.attachable && s.source != null) TextButton({
                                    schedule = row
                                },enabled = !busy && s.input.isBlank()) { Text("加入待办") }
                                if (config != null && local.attachable) TextButton({
                                    selected = row
                                    web = false
                                },enabled = !busy) { Text("只问这一条") }
                            }
                        }
                    }
                }
            }
            if (s.pending.isNotEmpty()) item {
                ChatBubble(s.pending,true)
                Text(if (s.compacting) "正在压缩上下文…" else "正在等待模型回复…",Modifier.padding(8.dp),color = colors.primary)
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (s.error.isNotBlank()) Text(s.error,color = colors.error,fontSize = 14.sp)
        if (selected != null) TextButton({ selected = null }) { Text("一次性资料 · ${selected!!.title.take(16)}   ×") }
        if (s.material.isNotBlank()) TextButton({ s.material = "" },enabled = !busy) { Text("已选技能或记忆 · 发送前核对  ×") }
        ChatComposer(s,busy,web,selected != null || s.material.isNotEmpty(),{ web = !web },{ page("settings") },::send)
    }
    schedule?.let { row ->
        ChooseTaskDay(row.title,{ schedule = null }) { action ->
            schedule = null
            if (thread.isolated) export = action else s.add(action,operation)
        }
    }
    query?.let { value ->
        ConfirmAction("本次查询${value.label}？","仅在当前页面展示，不自动发送给模型，也不存入对话历史。","允许一次",{ query = null }) {
            query = null
            s.lookup(model,value,true,if (toolOnly) "" else s.input)
        }
    }
    export?.let { task ->
        ConfirmAction("带出独立对话？","${task.day} · ${task.title}\n仅此条写入全局待办，可在首页和待办清单看到。","加入待办",{ export = null }) {
            export = null
            s.add(task,operation)
        }
    }
    if (searchPreview.isNotBlank()) ConfirmAction("只发送这一条公开问题",
        "DeepSeek 可能将检索词交给搜索服务，并按用量计费。请删除姓名、成绩等私人信息，不附加历史记录。\n\n$searchPreview",
        "联网一次",{ searchPreview = "" }) {
        s.send(searchPreview,true)
        searchPreview = ""
        web = false
    }
    val row = selected
    if (privatePreview && config != null) ConfirmAction("作为普通问题发送？",
        "暂未匹配本机工具，不会查询校园资料。普通问答会带同地址的对话上下文并保存历史，可能计费。\n${config.endpoint}\n${s.input}",
        "发送",{ privatePreview = false }) { privatePreview = false; s.send(s.input.trim(),false) }
    if ((row != null || s.material.isNotBlank()) && attachPreview && config != null) {
        val material = listOfNotNull(s.material.takeIf { it.isNotBlank() },row?.let { it.title + "\n" + it.details }).joinToString("\n")
        ConfirmAction("仅本次发给模型？","${config.endpoint}\n${config.model} · 可能计费，不附历史，不启用搜索。\n\n$material\n\n${s.input}",
            "发送本次",{ attachPreview = false }) {
            s.send(s.input.trim(),false,material)
            selected = null
            attachPreview = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChooseTaskDay(title: String, dismiss: () -> Unit, add: (AddTask) -> Unit) {
    val today = LocalDate.now(beijing)
    val state = rememberDatePickerState(initialSelectedDateMillis = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    val selected = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    DatePickerDialog(onDismissRequest = dismiss,confirmButton = {
        TextButton({ selected?.let { add(AddTask(title,it)) } },enabled = selected != null && selected >= today) { Text("加入待办") }
    },dismissButton = { TextButton(dismiss) { Text("取消") } }) {
        DatePicker(state,title = { Text("选择待办日期 · " + title,Modifier.padding(18.dp),maxLines = 2) })
    }
}

@Composable
private fun ChatBubble(value: String, mine: Boolean) {
    val colors = MaterialTheme.colorScheme
    if (mine) Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.End) {
        Surface(Modifier.widthIn(max = 440.dp),shape = bubble,color = colors.surfaceContainer) {
            SelectionContainer { Text(value,Modifier.padding(horizontal = 16.dp,vertical = 10.dp),lineHeight = 24.sp) }
        }
    } else SelectionContainer { Text(value,Modifier.padding(horizontal = 4.dp,vertical = 6.dp),lineHeight = 25.sp) }
}

@Composable
private fun SourceLink(label: String, link: String) {
    val uri = LocalUriHandler.current
    var failed by remember(link) { mutableStateOf(false) }
    TextButton({ failed = runCatching { uri.openUri(link) }.isFailure }) {
        Text(if (failed) "未能打开链接" else "$label · ${java.net.URI(link).host} ↗",maxLines = 1)
    }
}
