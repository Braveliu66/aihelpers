package cn.youpu.campus

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.launch
import java.time.Instant

private fun studyKey(id: String) = "assignment-steps/$id/"
internal fun JournalStore.clearAssignmentStudy(id: String) = clearPlanning(studyKey(id))

private data class AssignmentSource(val goals: Map<String,List<AgentGoal>>, val saved: AssignmentSteps?)

internal fun AgentTask.canStudy(now: Instant = Instant.now()) = kind in setOf(Assignment.STUDY,Assignment.MATERIAL) &&
    status in setOf(WorkStatus.WAITING,WorkStatus.DECIDE) && problem.isBlank() && until > now

private fun JournalStore.assignmentSource(task: AgentTask): AssignmentSource? {
    if (!task.canStudy() || task !in AgentTaskStore(this).list()) return null
    val current = taskDocs().filter { taskActive(it) && !it.optBoolean("paused") }.associateBy { it.itemId }
    val links = linksFor()
    val goals = agentGoals().associateBy { it.id }
    val active = task.matches.filter { match ->
        current[match.id]?.optString("title") == match.title &&
            (match.expires == 0L || match.expires > Instant.now().epochSecond)
    }.associate { match ->
        match.id to links[match.id].orEmpty().mapNotNull { id ->
            goals.activeLineage(id).firstOrNull { !it.stage }
        }.distinctBy { it.id }
    }
    return AssignmentSource(active,planning(studyKey(task.id))?.let(::decodeAssignmentSteps))
}

@Composable
internal fun AssignmentStudy(task: AgentTask, live: List<TaskFinding>, s: AssistantSession,
    journal: JournalSession, page: (String) -> Unit, navigate: (String) -> Unit) {
    if (!task.canStudy()) return
    val revision = insightPermissions.intValue
    var source by remember(journal,task,revision) { mutableStateOf<AssignmentSource?>(null) }
    fun valid() = revision == insightPermissions.intValue && (s.guest || journal.canExport) && task.canStudy()
    LaunchedEffect(journal,task,revision,journal.version) {
        journal.attempt {
            val loaded = journal.read { assignmentSource(task) }
            if (valid()) source = loaded
        }
    }
    val data = source ?: return
    val targets = live.filter { it.id in data.goals }
    val saved = data.saved
    var target by remember(journal,task.id,targets) {
        mutableStateOf(if (saved == null) targets.firstOrNull() else targets.find { it.id == saved.target })
    }
    val material = task.kind == Assignment.MATERIAL
    Text(if (material) "资料准备" else "学习辅导",fontWeight=FontWeight.SemiBold)
    if (targets.isNotEmpty()) LibraryTabs(mapOf("" to "本次委托") + targets.associate { it.id to it.title },
        target?.id.orEmpty()) { id ->
        target = targets.find { it.id == id }
    }
    val scopes = data.goals[target?.id].orEmpty()
    var goal by remember(target,scopes) {
        mutableStateOf(scopes.find { it.id == saved?.goal && target?.id == saved.target } ?: scopes.firstOrNull())
    }
    if (scopes.size > 1) LibraryTabs(scopes.associate { it.id to it.title },goal?.id.orEmpty()) { id ->
        goal = scopes.first { it.id == id }
    }
    AgentCaption(listOfNotNull(target?.title ?: "本次委托",goal?.title ?: "仅通用方法").joinToString(" · "))
    val items = s.library.items.orEmpty()
    val goalId = goal?.id.orEmpty()
    val query = listOf(task.keyword,target?.title.orEmpty(),if (material) "资料整理" else "课程复习").joinToString(" ")
    val previous = saved?.takeIf { it.target == target?.id.orEmpty() && it.goal == goalId }
    var all by remember(task.id,target,goalId) { mutableStateOf(previous != null) }
    val methods = remember(items,query,goalId,all) { assignmentMethods(items,goalId,query,all) }
    var selected by remember(task.id,target,goalId) { mutableStateOf(previous?.method) }
    val method = methods.find { it.id == selected } ?: methods.firstOrNull()
    TextButton({ all = !all }) { Text(if (all) "只看建议方法" else "从可用技能中选择") }
    if (method != null) {
        if (methods.size > 1) LibraryTabs(methods.associate { it.id to it.current.title },method.id) { selected = it }
        val steps = remember(method) { method.current.practiceSteps() }
        val start = remember(task.id,target,goalId,method) {
            assignmentSteps(task.id,target?.id.orEmpty(),target?.version.orEmpty(),goalId,method)
        }
        var limit by remember(start) { mutableIntStateOf(12) }
        val active = saved?.takeIf { it.matches(start) }
        val ready = !journal.writing && !s.library.busy && valid()
        fun save(next: AssignmentSteps) {
            journal.write({ atomic {
                if (!valid() || assignmentSource(task) != data || method !in s.library.items.orEmpty())
                    throw JournalConflict()
                putPlanning(studyKey(task.id),next.encode())
            } }) { source = data.copy(saved=next) }
        }
        Text("可参考 · ${method.current.title} · ${method.mode.label}")
        AgentCaption("仅在本机勾选文字步骤，不执行技能中的工具，也不会自动完成待办。")
        if (active == null) {
            steps.take(limit).forEachIndexed { index,line -> Text("${index+1}. $line") }
            Button({ save(start) },enabled=ready) {
                Text(if (saved == null) "生成本机清单" else "用这份方法替换原清单")
            }
        } else {
            AgentCaption("已完成 ${active.done.size}/${steps.size} 步 · 下次可继续")
            steps.take(limit).forEachIndexed { i,line ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(i in active.done,{ save(active.toggle(i)) },enabled=ready)
                    Text(line)
                }
            }
        }
        if (limit < steps.size) TextButton({ limit += 12 }) { Text("查看更多步骤 · 共 ${steps.size} 步") }
    } else AgentCaption("没有匹配的可用方法，可在技能库核对适用目标与启用状态。")
    if (!s.guest) key(target?.id,goalId) { AssignmentMaterials(task,journal,::valid) }
    TextButton({ navigate("个人知识库") }) { Text("查看个人知识库") }
    TextButton({ page("study") }) { Text("试排学习时间") }
}

@Composable
private fun AssignmentMaterials(task: AgentTask, journal: JournalSession, valid: () -> Boolean) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var query by remember(journal,task.id) { mutableStateOf(task.keyword) }
    var hits by remember(journal,task,query) { mutableStateOf<List<KnowledgeItem>?>(null) }
    var busy by remember { mutableStateOf(false) }
    LibrarySearch(query,"输入资料关键词") { query = it.take(60) }
    AgentCaption("仅本次检索本机知识库的标题、标签、笔记和文件索引。不上传，也不保存搜索结果。")
    OutlinedButton({
        val requested = query
        busy = true
        scope.launch {
            try {
                journal.attempt {
                    if (!valid() || journal.read { assignmentSource(task) } == null) throw JournalConflict()
                    val found = AgentWork.run {
                        PersonalLibrary(context,journal.owner,canSync=false).search(requested,"all",5)
                    }
                    if (valid() && requested == query) hits = found
                }
            } finally { busy = false }
        }
    },enabled=!busy && valid() && query.isNotBlank()) { Text(if (busy) "正在查找" else "允许本次本机检索") }
    if (hits?.isEmpty() == true) AgentCaption("本机未检索到匹配的资料。")
    for (item in hits.orEmpty()) {
        Text(item.title + if (item.page > 0) " · 第 ${item.page} 页" else "")
        if (item.snippet.isNotBlank()) AgentCaption(item.snippet)
    }
}
