package cn.youpu.campus

// 本人核对的当前累计成果，与待办勾选和计时分别记录。
internal data class StudyProgress(val done: Int? = null, val total: Int? = null, val note: String = "") {
    fun label() = listOfNotNull(done?.let { "$it/$total" },note.takeIf { it.isNotBlank() }).joinToString(" · ")
}

internal data class ProgressDraft(val done: String = "", val total: String = "", val note: String = "") {
    fun value(): StudyProgress? {
        if (done.isBlank() && total.isBlank()) return StudyProgress(note=note.trim())
        val count = done.trim().toIntOrNull() ?: return null
        val target = total.trim().toIntOrNull() ?: return null
        if (target <= 0 || count !in 0..target) return null
        return StudyProgress(count,target,note.trim())
    }

    fun applyTo(old: StudyProgress) = copy(
        done=done.ifBlank { old.done?.toString().orEmpty() },
        total=total.ifBlank { old.total?.toString().orEmpty() },
        note=note.ifBlank { old.note })
}

private val reportCount = Regex("""(-?\d+)\s*[/／]\s*(-?\d+)""")
private val reportVerb = Regex("""(?:做了|做完了?|完成了?|刷了|写了|读了|进度(?:是|为|到|改成|改为)?)[\s:：]*$""")
private val reportNote = Regex("""^(?:补记|纠正|更正|记录|记|修改)?(?:学习|待办|任务)?进度(?:[\s:：，,]+(.*))?$""")

internal fun parseProgressReport(text: String): ProgressDraft? {
    val message = text.trim()
    val note = reportNote.matchEntire(message)
    reportCount.find(message)?.let { count ->
        val before = message.take(count.range.first)
        val after = message.drop(count.range.last+1).trimStart()
        if (note != null || reportVerb.containsMatchIn(before) ||
            (before.isBlank() || before.endsWith("改成") || before.endsWith("改为")) &&
                (after.startsWith("题") || after.startsWith("道题"))) {
            return ProgressDraft(count.groupValues[1],count.groupValues[2])
        }
    }
    return note?.let { ProgressDraft(note=it.groupValues[1].trim()) }
}

// 每条专注按待办 ID 分配整分钟，暂停间隔不参与分配，余秒保留在未分配项。
internal fun FocusRecord.unassignedMs(minutes: Map<String,Int>): Long? {
    if (minutes.values.any { it <= 0 }) return null
    return (ms - minutes.values.sumOf { it * 60_000L }).takeIf { it >= 0 }
}
