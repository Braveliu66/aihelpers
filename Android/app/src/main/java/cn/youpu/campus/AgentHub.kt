package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

@Composable
internal fun AgentHub(s: AssistantSession, back: () -> Unit, page: (String) -> Unit,
    library: (LibraryRequest) -> Unit, lookup: (CampusSource) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton(back) { Text("返回") }
            Text("我的 AI 伙伴",fontSize=21.sp,fontWeight=FontWeight.Bold)
        }
        Surface(shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("从一个目标开始",fontSize=19.sp,fontWeight=FontWeight.Bold)
                    Text("整理学习方法，分几步安排待办。",fontSize=14.sp)
                    Spacer(Modifier.height(8.dp))
                    Button({ page("goals") }) { Text("目标与规划") }
                }
                Image(painterResource(R.drawable.frog),null,Modifier.size(72.dp))
            }
        }
        if (s.guest) Text("体验模式 · 退出后清除本次内容",color=MaterialTheme.colorScheme.primary)
        fun open(name: String) {
            when(name) {
                "技能库" -> library(LibraryRequest())
                "我的记忆" -> library(LibraryRequest("memory"))
                "查找对话" -> library(LibraryRequest("history"))
                "拟定计划" -> page("planner")
                "管理关注" -> page("insights")
                "模型与费用" -> page("costs")
                else -> page("settings")
            }
        }
        for (pair in listOf(listOf("技能库","我的记忆"),listOf("查找对话","拟定计划"),
                listOf("模型与费用","模型与 API"))) {
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                pair.forEach { label -> OutlinedButton({ open(label) },Modifier.weight(1f)) { Text(label) } }
            }
        }
        if (!s.guest) FilledTonalButton({ open("管理关注") },Modifier.fillMaxWidth()) { Text("主动分析与关注") }
        Text("本机查询",fontWeight=FontWeight.Bold,fontSize=18.sp)
        Text("不调用模型。缺少缓存时，部分查询需要连接问小懂。",fontSize=13.sp)
        ToolRegistry.sources.forEach { source ->
            OutlinedCard(onClick={ lookup(source) },modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(source.label,fontWeight=FontWeight.SemiBold)
                    Text(ToolRegistry.describe(source),fontSize=13.sp)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
internal fun AgentPlanner(model: CampusModel, journal: JournalSession, s: AssistantSession,
    initial: String, revision: Int, back: () -> Unit) {
    val today = localToday(beijing)
    val date = remember { if (revision < 0) today else s.lookupTime }
    val proposal = s.proposal
    val version = remember { journal.version }
    fun valid() = (s.guest || journal.owner == model.reader) && date == LocalDate.now(beijing) &&
        (revision < 0 || model.academicRevision == revision) && version == journal.version
    fun exit() { if (!s.busy) { s.proposal = null; back() } }
    BackHandler { exit() }
    if (proposal != null) {
        AgentPlanDraft(journal,proposal,::exit,::valid)
        return
    }
    var text by remember { mutableStateOf(initial) }
    var goal by remember { mutableStateOf<AgentGoal?>(null) }
    var goals by remember { mutableStateOf(emptyList<AgentGoal>()) }
    var links by remember { mutableStateOf(emptyList<LocalTask>()) }
    var include by remember { mutableStateOf(false) }
    val api = s.policy.deep ?: s.config
    LaunchedEffect(journal) { journal.attempt { goals = journal.read { agentGoals().filter { it.status == "进行中" } } } }
    LaunchedEffect(goal,include) {
        links = emptyList()
        val current = goal
        if (include && current != null) journal.attempt {
            links = journal.read { goalTasks(current.id).filter { it.finished == null }.take(20) }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton(::exit,enabled=!s.busy) { Text("返回") }
            Text("拟定计划",fontWeight=FontWeight.Bold,fontSize=21.sp)
        }
        Text("可以直接编辑待办，或请模型拆成几步。应用前逐条确认。")
        OutlinedTextField(text,{ text=it },Modifier.fillMaxWidth(),label={ Text("想完成的事与参考资料") },minLines=3,enabled=!s.busy)
        if (goals.isNotEmpty()) {
            Text("关联目标 · 可选",fontWeight=FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                goals.forEach { g ->
                    FilterChip(g == goal,{
                        goal = if (goal == g) null else g
                        include = false
                        links = emptyList()
                    },{ Text(g.title) },enabled=!s.busy)
                }
            }
            if (goal != null) Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(include,{ include = it },enabled=!s.busy)
                Text("本次读取关联未完成待办并附在预览中")
            }
        }
        val material = listOfNotNull(text.trim(),goal?.let { "目标：${it.title}  ${it.standard}" },
            links.takeIf { include && it.isNotEmpty() }?.joinToString("\n",prefix="已有待办（避免重复）\n") { "${it.date} ${it.title}" }).joinToString("\n")
        val ready = valid() && !s.busy && text.isNotBlank()
        OutlinedButton({ s.proposal = listOf(PlanItem(text.lineSequence().first().take(100),today,goalId=goal?.id)) },
            Modifier.fillMaxWidth(),enabled=ready) { Text("本机编辑草案") }
        if (!valid()) Text("资料或日期已变化，请返回重新核对。",color=MaterialTheme.colorScheme.error)
        if (api != null) {
            Text("发送预览",fontWeight=FontWeight.Bold)
            Text("${api.endpoint}\n${api.model} · 仅本次，可能计费。不带历史、不开启搜索。")
            Surface(color=MaterialTheme.colorScheme.surfaceContainer,shape=MaterialTheme.shapes.large) {
                Text(material,Modifier.fillMaxWidth().padding(14.dp))
            }
            Button({ if (valid()) s.plan(material,goal?.id) },Modifier.fillMaxWidth(),enabled=ready) {
                Text(if (s.busy) "正在生成…" else "确认发送并生成草案")
            }
        } else Text("配置聊天或规划模型后可以生成草案。")
        if (s.error.isNotEmpty()) Text(s.error,color=MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(16.dp))
    }
}
