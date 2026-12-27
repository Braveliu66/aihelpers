package cn.youpu.campus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@Composable
internal fun PlanFeedbackPanel(journal: JournalSession, report: ReviewReport, enabled: Boolean) {
    if (!report.enabled) return
    if (!report.settings.optBoolean("execution")) {
        AgentCaption("执行跟踪已关闭。不会记录采纳、分析执行或按反馈偏好试排。可在「时间与授权」开启。")
        return
    }
    val today = localToday()
    val version = journal.version
    val revision = insightPermissions.intValue
    val library = journal.library
    val book = library.memory
    val scope = rememberCoroutineScope()
    var data by remember(journal,version,revision,today) { mutableStateOf<PlanFeedbackReport?>(null) }
    var limit by remember(journal) { mutableIntStateOf(3) }
    var saving by remember(journal) { mutableStateOf(false) }
    fun current() = journal.version == version && revision == insightPermissions.intValue &&
        !journal.writing && (journal.canExport || library.temporary)
    LaunchedEffect(journal,report,version,revision,today,book.policy.enabled) {
        journal.attempt {
            if (library.items == null) library.load()
            val snapshot = journal.read { planFeedback(today,library.memory.policy.enabled) }
            if (current()) data = snapshot
        }
    }
    val snapshot = data ?: return
    val editable = enabled && current() && !saving
    AgentGroup {
        Text("近 30 天 · 计划反馈",fontWeight=FontWeight.Bold)
        AgentCaption("勾选和题量只说明执行情况。效果由你评价，没记录时保留未知。关闭执行跟踪会清除这些反馈。")
        if (snapshot.records.isEmpty()) AgentCaption("开启后还没有新的计划选择。")
        for (row in snapshot.records.take(limit)) {
            HorizontalDivider()
            val date = Instant.ofEpochMilli(row.time).atZone(ZoneId.systemDefault()).toLocalDateTime()
            Text("${date.toLocalDate()} ${date.toLocalTime().truncatedTo(ChronoUnit.MINUTES)} · ${row.choice}")
            if (row.items.isNotEmpty()) AgentCaption(row.items.joinToString("、",limit=3) { it.title })
            Text("执行 · ${row.execution()}　效果 · ${row.effect.label}")
            if (row.choice != "已撤销") {
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    for (effect in PlanEffect.entries) FilterChip(row.effect == effect,{
                        journal.write({ updatePlanFeedback(row,effect=effect) })
                    },{ Text(if (effect == PlanEffect.UNKNOWN) "未评价" else effect.label) },enabled=editable)
                }
                TextButton({ journal.write({ updatePlanFeedback(row,excluded=!row.excluded) }) },enabled=editable) {
                    Text(if (row.excluded) "已排除 · 恢复用于偏好建议" else "不从这次记录学习")
                }
            }
        }
        if (snapshot.records.size > limit) TextButton({ limit += 10 }) { Text("查看更多反馈") }
        if (library.error.isNotEmpty()) AgentCaption(library.error)
        if (!book.policy.enabled) {
            AgentCaption("长期记忆已关闭。要保存并使用偏好，可在助手中开启「让奶蛙了解我」。")
        } else {
            for (idea in snapshot.ideas.filter(book::canSuggestMorning)) {
                HorizontalDivider()
                Text("「${idea.goal.title}」优先排在上午？",fontWeight=FontWeight.Bold)
                AgentCaption("${idea.days.joinToString("、")}，你把晚间建议改到上午，并在当天上午勾选完成。")
                AgentCaption("仅此目标，优先在 06:00–12:00 试排，仍遵守可用时段。有效至 ${idea.until}。")
                AgentCaption("确认后独立保存到本机记忆，可在记忆页暂停、纠正或遗忘。排除反馈或关闭跟踪不会删除已确认的记忆。")
                if (library.temporary) AgentCaption("访客偏好仅本次会话有效。")
                if (book.policy.model) AgentCaption("你已允许将相关记忆摘要提供给当前模型。")
                Button({
                    saving = true
                    scope.launch {
                        try {
                            journal.attempt {
                                val latest = journal.read { planFeedback(today,library.memory.policy.enabled) }
                                if (!current() || idea !in latest.ideas || library.memory != book)
                                    throw JournalConflict()
                                val ok = library.changeMemory {
                                    if (it != book || !current()) throw JournalConflict()
                                    it.confirmMorning(idea,today)
                                }
                                if (!ok) journal.error = library.error
                            }
                        } finally { saving = false }
                    }
                },enabled=editable && !library.busy) { Text("确认并记住上午偏好") }
            }
            val preferred = book.planMorningGoals(today)
            for (suggestion in report.suggestions.filter { it.goal.id in preferred }) {
                val until = book.entries.first { it.goalId == suggestion.goal.id && it.isMorningPreference() }.until
                AgentCaption("「${suggestion.goal.title}」已确认上午优先" + (until?.let { "，有效至 $it" } ?: "") +
                    "。可在「让奶蛙了解我」中管理。")
            }
        }
    }
}
