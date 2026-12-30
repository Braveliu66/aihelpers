package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

@Composable
internal fun AgentHub(model: CampusModel, s: AssistantSession, journal: JournalSession, request: Assignment?, consumed: () -> Unit,
    navigate: (String) -> Unit, back: () -> Unit, page: (String) -> Unit,
    library: (LibraryRequest) -> Unit, lookup: (CampusSource) -> Unit) {
    AgentPage("奶蛙工作台",back) {
        if (s.guest) AgentCaption("体验模式 · 退出后清除本次内容")
        AgentDesk(model,journal,s,request,consumed,page,navigate)
        AgentGroup {
            HubEntry("目标与规划",R.drawable.mint_target) { page("goals") }
            HubEntry("拟定计划",R.drawable.mint_calendar_days) { page("planner") }
            HubEntry("复习试排",R.drawable.mint_calendar_days) { page("study") }
            HubEntry("记学习进度",R.drawable.mint_list_checks) { page("progress") }
            if (!s.guest) HubEntry("主动分析与关注",R.drawable.mint_bell) { page("insights") }
        }
        Text("了解我的奶蛙",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        AgentGroup {
            HubEntry("成长档案",R.drawable.mint_bookmark,"荣誉、项目与实习") { page("growth") }
            HubEntry("让奶蛙了解我",R.drawable.mint_bookmark) { page("memory") }
            HubEntry("我的记忆",R.drawable.mint_bookmark) { library(LibraryRequest("memory")) }
            HubEntry("技能库",R.drawable.mint_sparkles) { library(LibraryRequest()) }
            HubEntry("查找对话",R.drawable.mint_search) { library(LibraryRequest("history")) }
        }
        Text("使用记录与设置",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
        AgentGroup {
            HubEntry("模型与 API",R.drawable.mint_settings) { page("settings") }
            HubEntry("模型与费用",R.drawable.mint_chart_column) { page("costs") }
            AgentWorkSettings()
        }
        Text("本机查询",fontWeight = FontWeight.SemiBold,fontSize = 18.sp)
        AgentCaption("不调用模型。缺少缓存时，部分查询需要连接问小懂。")
        AgentGroup {
            ToolRegistry.sources.forEach { source ->
                HubEntry(source.label,detail = ToolRegistry.describe(source)) { lookup(source) }
            }
        }
    }
}

@Composable
private fun HubEntry(title: String, icon: Int? = null, detail: String = "", open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).mintPress().clickable(onClick = open).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Box(Modifier.size(34.dp).background(colors.primaryContainer,RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center) { Glyph(icon,size = 18) }
        Column(Modifier.weight(1f)) {
            Text(title,fontWeight = FontWeight.Medium)
            if (detail.isNotEmpty()) AgentCaption(detail)
        }
        Glyph(R.drawable.mint_chevron_right,tint = colors.onSurfaceVariant,size = 16)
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
        (revision < 0 || (model.academicRevision == revision && s.lookupCurrent(model))) && version == journal.version
    fun exit() { if (!s.busy) { s.proposal = null; s.clearChoices(); back() } }
    if (proposal != null) {
        AgentPlanDraft(journal,proposal,::exit) { valid() && s.proposalCurrent }
        return
    }
    var text by remember { mutableStateOf(initial) }
    var goal by remember { mutableStateOf<AgentGoal?>(null) }
    var goals by remember { mutableStateOf(emptyList<AgentGoal>()) }
    var links by remember { mutableStateOf(emptyList<LocalTask>()) }
    var include by remember { mutableStateOf(false) }
    val api = s.policy.deep ?: s.config
    LaunchedEffect(journal) { journal.attempt {
        goals = journal.read { agentGoals().filter { it.status == "进行中" } }
        goal = goals.find { it.id == s.goalId }
    } }
    LaunchedEffect(goal,include) {
        links = emptyList()
        val current = goal
        if (include && current != null) journal.attempt {
            links = journal.read { goalTasks(current.id).filter { it.finished == null }.take(20) }
        }
    }
    AgentPage("拟定计划",::exit) {
        AgentCaption("自己编辑待办，或请模型拆成几步。应用前逐条确认。")
        OutlinedTextField(text,{ text=it; s.chosenSkills=emptySet() },Modifier.fillMaxWidth(),label={ Text("想完成的事与参考资料") },minLines=3,enabled=!s.busy)
        if (goals.isNotEmpty()) {
            Text("关联目标 · 可选",fontWeight=FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                goals.forEach { g ->
                    FilterChip(g == goal,{
                        s.clearChoices()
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
        val context = s.contextFor(text,goal?.id.orEmpty(),planning=true,localOnly=api==null)
        AgentChoices(s,context,api != null)
        FilledTonalButton({ s.proposal = listOf(PlanItem(text.lineSequence().first().take(100),today,goalId=goal?.id)) },
            Modifier.fillMaxWidth(),enabled=ready) { Text("本机编辑草案") }
        if (!valid()) Text("资料或日期已变化，请返回重新核对。",color=MaterialTheme.colorScheme.error)
        if (api != null) {
            AgentGroup {
                Text("发送预览",fontWeight=FontWeight.Bold)
                AgentCaption("${api.endpoint}\n${api.model} · 仅本次，可能计费。不带历史、不开启搜索。")
                if (material.isNotBlank()) Text(context.augment(material))
            }
            Button({ if (valid()) s.plan(material,goal?.id,text) },Modifier.fillMaxWidth(),enabled=ready) {
                Text(if (s.busy) "正在生成…" else "确认发送并生成草案")
            }
        } else Text("配置聊天或规划模型后可以生成草案。")
        if (s.error.isNotEmpty()) Text(s.error,color=MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(16.dp))
    }
}
