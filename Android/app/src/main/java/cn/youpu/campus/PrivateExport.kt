package cn.youpu.campus

import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class ExportKind(val label: String) {
    REVIEW("每日复盘"), TASK("待办"), GOAL("目标"), MEMORY("奶蛙记忆"), CHAT("AI 对话"),
    GROWTH("成长档案"), LIBRARY("资料库"), SKILL("技能"), WORK("委托"), LONG_MEMORY("长期记忆"), FOCUS("专注"), USAGE("模型用量")
}

// 选择页只列复盘日期。写入前按日期、原记录和版本再次核对，不读取其他日期的正文。
internal data class OriginalFile(val name: String, val hash: String)
internal sealed class ExportItem(val kind: ExportKind, val id: String, val label: String) {
    data class Review(val day: LocalDate, val key: String, val revision: Long) :
        ExportItem(ExportKind.REVIEW, key, day.toString())
    data class Task(val task: LocalTask, val details: String = "", val files: List<OriginalFile> = emptyList()) :
        ExportItem(ExportKind.TASK, task.id, "${task.date} · ${task.title}")
    data class Goal(val goal: AgentGoal) :
        ExportItem(ExportKind.GOAL, goal.id, goal.title)
    data class Memory(val item: LibraryItem) :
        ExportItem(ExportKind.MEMORY, item.id, item.current.title) {
        init { require(item.memory) }
    }
    data class Growth(val record: GrowthRecord) : ExportItem(ExportKind.GROWTH,record.id,record.title)
    data class Document(val doc: KnowledgeItem) : ExportItem(ExportKind.LIBRARY,doc.id,doc.title)
    data class Note(val type: ExportKind, val key: String, val title: String, val body: String) :
        ExportItem(type,key,title)
    data class Chat(val thread: ChatThread) :
        ExportItem(ExportKind.CHAT, thread.id, "${thread.title} · ${thread.turns.size} 轮")
}

private fun StringBuilder.field(name: String, value: String) {
    if (value.isNotEmpty()) appendLine("【$name】").appendLine(value).appendLine()
}

private fun reviewText(day: LocalDate, entry: Entry) = buildString {
    appendLine("日期　$day")
    entry.mood?.let { appendLine("心情　" + listOf("很差","低落","一般","不错","很好")[it-1]) }
    if (entry.feelings.isNotEmpty()) appendLine("感受　" + entry.feelings.joinToString("、"))
    appendLine()
    field("今日收获",entry.win)
    field("遇到的困难",entry.obstacle)
    field("明天第一件事",entry.next)
    entry.focus?.let { appendLine("专注　${it.ms / 60000} 分 ${it.ms / 1000 % 60} 秒 · ${it.count} 个番茄") }
    entry.done?.let { appendLine("完成待办　$it 项") }
    entry.titles.values.forEach { appendLine("  • $it") }
}

internal fun taskExportDetails(doc: org.json.JSONObject) = buildString {
    if (doc.optBoolean("abandoned")) appendLine("状态　已放弃")
    else if (doc.optBoolean("paused")) appendLine("状态　已暂停")
    field("描述与清单", doc.optString("notes"))
    field("截止时间", doc.optString("deadline"))
    field("重复", doc.optString("repeat"))
    doc.optJSONArray("history")?.let { history ->
        for (i in 0 until history.length()) {
            val event = history.getJSONObject(i)
            appendLine(event.getString("date") + if (event.optBoolean("skip")) "　跳过" else "　已打卡")
        }
    }
}.trimEnd()

private fun ExportItem.text(read: (LocalDate) -> SavedEntry?) = when (this) {
    is ExportItem.Growth -> record.summary() + "\n" + record.proof
    is ExportItem.Document -> listOf(doc.title,doc.url,doc.tags,doc.note,doc.fileName).filter(String::isNotBlank).joinToString("\n\n")
    is ExportItem.Note -> title + "\n\n" + body
    is ExportItem.Review -> {
        val saved = checkNotNull(read(day))
        check(saved.id == key && saved.rev == revision)
        reviewText(day,saved.entry)
    }
    is ExportItem.Task -> buildString {
        appendLine(task.title)
        appendLine("计划日期　${task.date}")
        val completed = task.finished?.takeIf { it > 0 }?.let {
            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss XXX"))
        }
        appendLine(when {
            completed != null -> "完成时间　$completed"
            task.finished != null -> "已完成（原记录未保存完成时间）"
            else -> "未完成"
        })
        if (details.isNotBlank()) appendLine(details)
    }
    is ExportItem.Goal -> buildString {
        appendLine(goal.title)
        val priority = listOf("优先","普通","稍后")[goal.priority-1]
        appendLine("${if (goal.stage) "阶段" else "目标"} · ${goal.status} · $priority")
        goal.start?.let { appendLine("开始　$it") }
        goal.end?.let { appendLine("截止　$it") }
        if (goal.minutes > 0) appendLine("已投入　${goal.minutes} 分钟")
        field("完成标准",goal.standard)
        field("结果",goal.result)
    }
    is ExportItem.Memory -> buildString {
        val step = item.current
        appendLine(step.title)
        appendLine("来源　${step.source} · " + if (step.goalId.isEmpty()) "通用" else "限定目标")
        appendLine()
        appendLine(step.body)
    }
    is ExportItem.Chat -> buildString {
        appendLine(thread.title)
        thread.turns.forEachIndexed { i, turn ->
            appendLine()
            appendLine("第 ${i+1} 轮")
            field("我",turn.question)
            field("奶蛙",turn.answer.text)
        }
    }
}

// 只输出阅读字段，禁止序列化整条数据库记录、模型配置或对话元数据。
internal fun privateText(selected: List<ExportItem>, read: (LocalDate) -> SavedEntry?) = buildString {
    require(selected.isNotEmpty())
    require(selected.distinctBy { it.kind to it.id }.size == selected.size)
    appendLine("问小懂 · 个人资料").appendLine("共 ${selected.size} 条")
    for ((kind, items) in selected.groupBy { it.kind }) {
        appendLine().appendLine("════════════════════")
        appendLine("${kind.label}　·　${items.size} 条")
        items.forEachIndexed { index, item ->
            appendLine().appendLine("──── ${index+1} / ${items.size} ────")
            appendLine(item.text(read))
        }
    }
}

internal fun savePrivateText(text: String, valid: () -> Boolean, open: () -> OutputStream) {
    check(valid())
    open().bufferedWriter(Charsets.UTF_8).use {
        check(valid())
        it.write(text)
    }
}
