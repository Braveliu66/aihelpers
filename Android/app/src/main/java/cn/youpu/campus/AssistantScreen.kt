package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalUriHandler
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
    model: CampusModel, journal: JournalSession, s: AssistantSession, start: String, advice: AdviceChat? = null,
    navigate: (String) -> Unit = {}, back: () -> Unit
) {
    val settingsFirst = start == "settings"
    var page by remember { mutableStateOf(start) }
    var library by remember { mutableStateOf(if (start == "library") LibraryRequest("memory") else LibraryRequest()) }
    var title by remember { mutableStateOf("") }
    var selectedTool by remember { mutableStateOf<CampusSource?>(null) }
    var planText by remember { mutableStateOf("") }
    var planRevision by remember { mutableIntStateOf(-1) }
    var previous by remember { mutableStateOf("") }
    var assignment by remember { mutableStateOf<Assignment?>(null) }
    fun open(next: String) {
        if (next == "new-assignment") {
            assignment = assignmentRequest(s.input)
            page = "hub"
            return
        }
        if (next == "planner") { s.proposal = null; s.clearChoices() }
        if (next == "library") s.material = ""
        previous = page
        page = next
    }
    fun close() {
        when {
            previous == "hub" -> page = "hub"
            page == start && previous.isEmpty() -> back()
            else -> page = ""
        }
        previous = ""
    }
    fun openLibrary(request: LibraryRequest) { library = request; open("library") }
    val colors = MaterialTheme.colorScheme
    BackHandler { if (page.isEmpty()) back() else close() }
    Box(Modifier.fillMaxSize().background(colors.background)
        .windowInsetsPadding(WindowInsets.safeDrawing),contentAlignment = Alignment.TopCenter) {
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
                page == "hub" -> AgentHub(model,s,journal,assignment,{ assignment = null },navigate,
                    { if (start == "hub") back() else page = "" },{ next ->
                    if (next == "planner") { planText = s.input; planRevision = -1 }
                    if (next == "goals") title = ""
                    open(next)
                },::openLibrary) { selectedTool = it; page = "" }
                page == "goals" -> AgentPlanScreen(journal,::close,title) { page = "hub" }
                page == "review" -> RollingReviewScreen(journal,::close)
                page == "study" -> StudyPlanningScreen(journal,::close)
                page == "progress" -> ProgressRequest(journal,s,ProgressDraft(),::close)
                page == "insights" -> AgentInsightSettings(model,journal,::close)
                page == "planner" && planRevision >= 0 && !s.lookupCurrent(model) ->
                    TextButton(::close) { Text("所选资料已失效，返回重新查询") }
                page == "planner" -> AgentPlanner(model,journal,s,planText,planRevision,::close)
                page == "library" || page == "memory" -> {
                    var goals by remember { mutableStateOf<Map<String,String>?>(null) }
                    LaunchedEffect(journal,journal.version) {
                        journal.attempt { goals = journal.read { agentGoals().associate { it.id to it.title } } }
                    }
                    goals?.let { names ->
                        if (page == "memory") LongMemoryPage(s,journal,names,::close)
                        else AgentLibraryPage(s.library,s.chats,names,library,::close,{ text ->
                            s.material = text
                            if (s.input.isBlank()) s.input = "按选中的方法继续"
                            page = ""
                        },{ selectedTool = it; page = "" },{ s.select(it); page = "" },journal,
                            limits=s.policy.limits.takeIf { s.config != null && s.config == s.policy.background }) {
                                page = "memory"
                            }
                    } ?: TextButton(::close) { Text("返回 · 正在读取目标") }
                }
                page == "history" -> ChatHistory(s) { page = "" }
                else -> key(s.current.id) {
                    Conversation(model,journal,s,back,::open,::openLibrary,
                        { title = it; open("goals") },
                        { text,rev -> planText = text; planRevision = rev; open("planner") },
                        selectedTool,{ selectedTool = null },advice)
                }
            }
        }
    }
}

@Composable
private fun ChatHistory(s: AssistantSession, back: () -> Unit) {
    var remove by remember { mutableStateOf<ChatThread?>(null) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().mintEnter("history")) {
        MintTopBar("我的对话",back)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp,vertical = 8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ s.select(ChatThread(false)); back() },enabled = !s.busy) { Text("＋ 新对话") }
                FilledTonalButton({ s.select(ChatThread(true)); back() },enabled = !s.busy) { Text("＋ 独立对话") }
            }
            Text("独立对话每次单独选资料。写入全局待办前会预览。",Modifier.padding(vertical = 12.dp),
                color = colors.onSurfaceVariant,fontSize = 14.sp)
            if (s.error.isNotBlank()) Text(s.error,color = MaterialTheme.colorScheme.error)
            if (s.chats.isEmpty()) Text("这里会保留普通问答。校园查询和一次性资料问答不存入历史。")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(s.chats,key = { it.id }) { item ->
                    Surface(onClick = { s.select(item); back() },modifier = Modifier.mintPress(),enabled = !s.busy,
                        shape = bubble,color = if (item.id == s.current.id) colors.primaryContainer else colors.surface) {
                        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                Text(item.title,maxLines = 2,fontWeight = FontWeight.SemiBold)
                                Text((if (item.isolated) "独立" else "普通") + " · ${item.turns.size} 轮",fontSize = 13.sp,color = colors.onSurfaceVariant)
                            }
                            TextButton({ remove = item },enabled = !s.busy) { Text("删除",color = colors.error) }
                        }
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
private fun ProgressRequest(journal: JournalSession, s: AssistantSession, report: ProgressDraft,
    close: () -> Unit, saved: () -> Unit = {}) {
    var once by remember { mutableStateOf(false) }
    if (!once && CampusSource.TASKS !in s.allowed) {
        ConfirmAction("本次查看待办和进度？","仅在本机选取待办、核对进度。不会发送给模型或写入聊天历史。",
            "允许一次",close) { once = true }
    } else StudyProgressDialog(journal,report=report,close=close,saved=saved)
}

@Composable
private fun Conversation(model: CampusModel, journal: JournalSession, s: AssistantSession, back: () -> Unit,
    page: (String) -> Unit, library: (LibraryRequest) -> Unit, goal: (String) -> Unit,
    plan: (String,Int) -> Unit, requested: CampusSource?, handled: () -> Unit, advice: AdviceChat?) {
    val thread = advice?.thread ?: s.current
    val busy = s.busy || journal.writing
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf<CampusSource?>(null) }
    LaunchedEffect(requested) {
        if (requested != null) {
            handled()
            if (thread.isolated || requested !in s.allowed) query = requested
            else s.lookup(model,requested,question = "")
        }
    }
    var export by remember(s.local) { mutableStateOf<AddTask?>(null) }
    var report by remember(thread.id) { mutableStateOf<ProgressDraft?>(null) }
    var schedule by remember(s.local) { mutableStateOf<CampusItem?>(null) }
    var web by remember { mutableStateOf(false) }
    var searchPreview by remember { mutableStateOf("") }
    var selected by remember(s.local) { mutableStateOf<CampusItem?>(null) }
    var attachPreview by remember(s.local) { mutableStateOf(false) }
    var attachment by remember(thread.id, s.config) { mutableStateOf("") }
    val list = rememberLazyListState()
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var follow by remember { mutableStateOf(true) }
    var replyHeight by remember(s.pending) { mutableIntStateOf(0) }
    var viewportHeight by remember { mutableIntStateOf(0) }
    val turns = advice?.turns ?: s.transientTurns
    val temporary = remember(turns) { turns.groupBy { it.position } }
    val local = if (advice == null) s.local?.takeIf { it.rows.isEmpty() || s.lookupCurrent(model) } else null
    val config = s.config
    val operation = remember(s.input,local) { UUID.randomUUID() }

    fun send() {
        val question = (advice?.input ?: s.input).trim()
        if (question.isEmpty() || busy) return
        if (attachment.isNotEmpty()) {
            attachPreview = true
            return
        }
        parseProgressReport(question)?.let { progress ->
            if (advice != null || thread.isolated || selected != null || s.material.isNotBlank()) {
                s.error = "这条进度没有发送或保存。请在普通对话或待办详情中单独记录。"
            } else {
                web = false
                s.error = ""
                report = progress
            }
            return
        }
        if (advice != null) {
            if (config == null) page("settings") else attachPreview = true
            return
        }
        if (web) { searchPreview = question; return }
        if (selected != null || s.material.isNotBlank()) {
            if (config == null) page("settings") else attachPreview = true
            return
        }
        if (!thread.isolated && assignmentRequest(question) != null) {
            page("new-assignment")
            return
        }
        if (!thread.isolated && question in setOf("我的委托","奶蛙工作台","查看委托","继续委托","继续上次的委托")) {
            s.input = ""
            page("hub")
            return
        }
        if (!thread.isolated && Regex("联合规划|多目标|这周排得下|本周时间够|每周复盘").containsMatchIn(question)) {
            s.input = ""
            page("review")
            return
        }
        if (!thread.isolated && requestsStudyPicker(question)) {
            s.input = ""
            page("study")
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
            if (request != null) library(request.copy(goalId=s.goalId)) else goal(target.orEmpty())
            return
        }
        val action = parseCampusCommand(question,LocalDate.now(beijing))
        when {
            action is AddTask -> if (thread.isolated) export = action else s.add(action,operation)
            config == null && s.learnLocally(question) -> Unit
            config == null && needsPlan(question) && !thread.isolated -> plan(question,-1)
            config == null -> page("settings")
            else -> s.send(model,question,false)
        }
    }
    val count = thread.turns.size + turns.size + (if (local != null) 1 else 0) +
        (if (s.pending.isNotEmpty()) 1 else 0)
    val replies = thread.turns.size + turns.size
    var seen by remember(thread.id) { mutableIntStateOf(replies) }
    var reaction by remember(thread.id) { mutableStateOf(CompanionScene.Idle) }
    LaunchedEffect(thread.id,replies,s.pending) {
        if (s.pending.isNotEmpty()) reaction = CompanionScene.Thinking
        else if (replies > seen) {
            seen = replies
            val live = turns.lastOrNull()?.takeIf { it.position == thread.turns.size }
            reaction = if (live?.incomplete == true) CompanionScene.Idle
                else replyScene(live?.question ?: thread.turns.lastOrNull()?.question.orEmpty())
            kotlinx.coroutines.delay(2600)
            reaction = CompanionScene.Idle
        } else reaction = CompanionScene.Idle
    }
    LaunchedEffect(s.pending) {
        if (s.pending.isNotEmpty()) follow = true
    }
    LaunchedEffect(local) {
        if (local != null && s.pending.isEmpty()) list.scrollToItem(count - 1)
    }
    LaunchedEffect(dragging,list.canScrollForward) {
        if (dragging) follow = false else if (!list.canScrollForward) follow = true
    }
    LaunchedEffect(follow,dragging,count,s.pending,local,replyHeight,viewportHeight) {
        if (!follow || dragging || count == 0 || (local != null && s.pending.isEmpty())) return@LaunchedEffect
        // 滚动本身也会改变 layoutInfo。只在内容或视口尺寸改变时请求下一次布局对齐末尾。
        list.requestScrollToItem(count)
    }
    Column(Modifier.fillMaxSize().mintEnter(thread.id),verticalArrangement = Arrangement.Bottom) {
        val frog: @Composable () -> Unit = {
            FrogEntry(journal,48.dp,scene = if (advice != null && count == 0) CompanionScene.Advice else reaction)
        }
        if (advice == null) ChatHeader(s,busy,back,page,frog)
        else {
            MintTopBar("继续追问",back,frog) {}
            Surface(shape = bubble,color = colors.primaryContainer,modifier = Modifier.padding(horizontal = 14.dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = 116.dp).verticalScroll(rememberScrollState()).padding(12.dp)) {
                    Text("仅本次对话 · 返回后清除",fontSize = 12.sp,color = colors.primary)
                    Text(advice.context,fontSize = 14.sp,lineHeight = 20.sp)
                }
            }
        }
        if (advice == null && thread.isolated) Text("仅用本对话与单独选择的资料",Modifier.align(Alignment.CenterHorizontally),
            fontSize = 13.sp,color = colors.primary)
        if (count == 0) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center,horizontalAlignment = Alignment.CenterHorizontally) {
                if (advice == null) FrogEntry(journal,86.dp,scene = CompanionScene.Idle)
                Text(if (advice == null) "今天想聊点什么？" else "想了解哪些细节？",fontSize = 23.sp,fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                if (config == null) FilledTonalButton({ page("settings") },Modifier.mintPress()) { Text("连接自己的模型") }
                else Text(config.model,color = colors.onSurfaceVariant,fontSize = 14.sp,maxLines = 1)
                if (advice == null && config != null && s.input.isBlank() && !busy) {
                    Spacer(Modifier.height(14.dp))
                    for (question in listOf("今天有哪些课程？","帮我安排本周复习计划","总结这份资料的重点")) {
                        SuggestionChip({ s.input=question }, { Text(question) })
                    }
                }
            }
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewportHeight = it.height },
            state = list,verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 16.dp,vertical = 12.dp)) {
            for (position in 0..thread.turns.size) {
                temporary[position]?.let { turns ->
                    items(turns) { turn ->
                        LiveAnswer(turn)
                        if (!thread.isolated && !turn.incomplete && needsPlan(turn.question)) {
                            TextButton({ plan(turn.question + "\n" + turn.text,-1) },enabled = !busy) { Text("拟定可编辑计划") }
                        }
                    }
                }
                val turn = thread.turns.getOrNull(position) ?: continue
                item {
                    UserBubble(turn.question)
                    Spacer(Modifier.height(8.dp))
                    AssistantReply(turn.answer.text)
                    if (!thread.isolated && !turn.forgotten && turn.references.isNotEmpty())
                        AgentReferences(s,turn,library) { page("memory") }
                    if (turn.search || turn.service != config?.endpoint) Row(Modifier.horizontalScroll(rememberScrollState())) {
                        val info = buildList {
                            if (turn.search) add(if (turn.answer.sources.isEmpty()) "未取得完整来源，请核实" else "联网 · 请核对原文")
                            if (turn.service == "本机") add("仅本机 · 未调用模型")
                            else if (turn.service != config?.endpoint) add("来自其他配置，不会随下一条发送")
                        }
                        Text(info.joinToString("  ·  "),color = colors.onSurfaceVariant,fontSize = 12.sp)
                    }
                    turn.answer.sources.forEachIndexed { i, url -> SourceLink("来源 ${i + 1}",url) }
                    if (!thread.isolated && !turn.search && !turn.forgotten && turn.service != "本机" && position == thread.turns.lastIndex) {
                        ReplyActions(turn,busy,library,plan)
                    }
                }
            }
            if (local != null) item {
                Surface(shape = bubble,color = colors.surface) {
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
                Column(Modifier.onSizeChanged { replyHeight = it.height }) {
                    UserBubble(s.pending)
                    Spacer(Modifier.height(8.dp))
                    if (s.partial.isNotEmpty()) AssistantReply(s.partial,streaming = true)
                    else Text(when {
                        s.compacting -> "正在压缩上下文…"
                        s.stage.isNotBlank() -> s.stage
                        else -> "正在等待模型回复…"
                    },Modifier.padding(8.dp),color = colors.primary)
                }
            }
            item { Spacer(Modifier.height(1.dp)) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (s.error.isNotBlank()) Text(s.error,Modifier.padding(horizontal = 16.dp).heightIn(max = 64.dp)
            .verticalScroll(rememberScrollState()),color = colors.error,fontSize = 14.sp)
        if (selected != null) TextButton({ selected = null }) { Text("一次性资料 · ${selected!!.title.take(16)}   ×") }
        if (advice == null && s.material.isNotBlank()) TextButton({ s.material = "" },enabled = !busy) { Text("已选技能或记忆 · 发送前核对  ×") }
        if (attachment.isNotEmpty()) TextButton({ attachment = ""; attachPreview=false },enabled = !busy) {
            Text("文本附件 · ${attachment.length} 字 · 发送前核对  ×")
        }
        if (advice == null && !thread.isolated && selected == null && !web && s.material.isEmpty() && !busy && attachment.isEmpty()) {
            ChatAgentChoices(s,journal,library) { page("memory") }
        }
        key(thread.id) {
            ChatComposer(s,busy,web,advice != null || selected != null || s.material.isNotEmpty() || attachment.isNotEmpty(),
                { web = !web },{ page("settings") },::send,advice) { attachment=it; web=false }
        }
    }
    report?.let { draft ->
        ProgressRequest(journal,s,draft,{ report = null }) { s.progressSaved() }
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
            s.lookup(model,value,true,"")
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
        s.send(model,searchPreview,true)
        searchPreview = ""
        web = false
    }
    val row = selected
    if (config != null) s.permission?.let { source ->
        AlertDialog(onDismissRequest = { s.authorize(null) },title = {
            Text(if (advice != null) "允许本次读取${source.label}？" else "允许模型使用${source.label}？")
        },
            text = {
                Text(if (advice != null) "只读取本题所需的资料，发送前会展示具体内容供你确认。" else "仅发送与问题相关的资料。\n${ToolRegistry.describe(source)}\n\n接收模型 · ${config.model}\n${config.endpoint}\n\n" +
                    "同一问题可按需补查本类资料，最多 4 次问答请求，分次计费。本次问答不存入历史。" +
                    if (thread.isolated || s.guest) "仅允许本次使用。" else "选择今后允许，切换模型或服务地址后仍可使用该类资料。可在「模型与 API」撤销。",
                    Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton({ s.authorize(false) }) { Text("仅允许一次") } },
            dismissButton = {
                TextButton({ s.authorize(null) }) { Text("拒绝") }
                if (!thread.isolated && !s.guest) TextButton({ s.authorize(true) }) { Text("今后允许此类") }
            })
    }
    if (advice != null && config != null) {
        val target = "${config.model} · ${config.endpoint}\n按请求计费，每题最多 4 次。补查资料会先请你核对。\n\n"
        if (attachPreview) {
            val question = advice.input.trim()
            ConfirmAction("发送本次追问？",target + advice.prompt(question),"确认发送",{ attachPreview = false }) {
                attachPreview = false
                s.send(model,question,false,advice = advice)
            }
        }
        if (advice.preview.isNotEmpty()) ConfirmAction("把新增资料发给模型？",target + advice.preview,
            "确认发送",{ advice.confirm(false) }) { advice.confirm(true) }
    } else if ((row != null || s.material.isNotBlank() || attachment.isNotEmpty()) && attachPreview && config != null) {
        val material = listOfNotNull(attachment.takeIf { it.isNotEmpty() },s.material.takeIf { it.isNotBlank() },
            row?.let { it.title + "\n" + it.details }).joinToString("\n")
        ConfirmAction("仅本次发给模型？","${config.endpoint}\n${config.model} · 可能计费，不附历史，不启用搜索。\n\n$material\n\n${s.input}",
            "发送本次",{ attachPreview = false }) {
            s.send(model,s.input.trim(),false,material,row=row)
            attachment = ""
            selected = null
            attachPreview = false
        }
    }
}

@Composable
private fun ReplyActions(turn: Exchange, busy: Boolean, library: (LibraryRequest) -> Unit, plan: (String,Int) -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.background(MaterialTheme.colorScheme.surface,bubble).horizontalScroll(rememberScrollState())) {
        if (needsPlan(turn.question)) IconButton({ plan(turn.question + "\n" + turn.answer.text,-1) },
            Modifier.mintPress(),enabled = !busy) {
            Glyph(R.drawable.mint_list_checks,"拟定可编辑计划",tint,19)
        }
        IconButton({ library(LibraryRequest("skills",turn.answer.text,turn.goalId,basis="本人从这次学习问答选取，保存前请核对有效步骤")) },Modifier.mintPress(),enabled = !busy) {
            Glyph(R.drawable.mint_bookmark,"保存为学习方法",tint,18)
        }
        IconButton({ library(LibraryRequest("skills",turn.answer.text,turn.goalId)) },Modifier.mintPress(),enabled = !busy) {
            Glyph(R.drawable.mint_sparkles,"整理为技能",tint,19)
        }
    }
}

@Composable
private fun LiveAnswer(turn: LiveTurn) {
    var expanded by remember(turn) { mutableStateOf(false) }
    UserBubble(turn.question)
    Spacer(Modifier.height(8.dp))
    if (turn.text.isNotBlank()) AssistantReply(turn.text,turn.chart)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (turn.incomplete) "未完成 · 不存入历史" else "不存入历史",
            color = MaterialTheme.colorScheme.onSurfaceVariant,fontSize = 12.sp)
        if (turn.detail.isNotBlank()) TextButton({ expanded = !expanded }) {
            Text(if (expanded) "收起来源" else "查看来源")
        }
    }
    if (expanded) Text(turn.detail,color = MaterialTheme.colorScheme.onSurfaceVariant,fontSize = 13.sp)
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
private fun UserBubble(value: String) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(Modifier.widthIn(max = maxWidth * .82f),shape = RoundedCornerShape(20.dp,20.dp,6.dp,20.dp),
            color = colors.primaryContainer,contentColor = colors.onPrimaryContainer) {
            SelectionContainer { Text(value,Modifier.padding(horizontal = 15.dp,vertical = 9.dp),lineHeight = 24.sp) }
        }
    }
}

@Composable
private fun SourceLink(label: String, link: String) {
    val uri = LocalUriHandler.current
    var failed by remember(link) { mutableStateOf(false) }
    TextButton({ failed = runCatching { uri.openUri(link) }.isFailure }) {
        Text(if (failed) "未能打开链接" else "$label · ${java.net.URI(link).host} ↗",maxLines = 1)
    }
}
