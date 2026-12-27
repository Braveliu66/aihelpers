package cn.youpu.campus

internal data class LibraryEdit(val previous: LibraryItem?, val draft: LibraryStep, val memory: Boolean)

internal fun LibraryRequest.libraryDraft(): LibraryEdit {
    val title = text.trim().lineSequence().first().take(20)
    val source = if (basis.isBlank()) "对话建议" else "奶蛙学习方法卡"
    return LibraryEdit(null,LibraryStep(title,suggestedSteps.ifBlank { text },source,goalId,basis=basis),tab=="memory")
}

internal data class SkillCandidate(
    val step: LibraryStep, val previous: LibraryItem? = null, val update: SkillUpdate? = null,
    val problem: String = "", val selected: Boolean = problem.isEmpty(), val choices: Map<Int,Boolean> = emptyMap()
) {
    val ready get() = problem.isEmpty() && (update == null || update.choices.indices.all { it in choices })
    fun resolve(index: Int, useIncoming: Boolean): SkillCandidate {
        val changes = choices + (index to useIncoming)
        val merged = requireNotNull(update).resolve(changes.filterValues { it }.keys)
        return copy(step=merged,choices=changes)
    }
}

internal fun skillCandidates(files: List<LibraryStep>, items: List<LibraryItem>, goal: String): List<SkillCandidate> {
    fun identity(step: LibraryStep) = step.origin?.let { it.source to it.name }
    val counts = files.groupingBy(::identity).eachCount()
    val installed = items.filterNot { it.memory }.groupBy { identity(it.current) }
    return files.map { file ->
        val key = identity(file)
        val matches = if (key == null || key.first.isBlank()) emptyList() else installed[key].orEmpty()
        val previous = matches.singleOrNull()
        val problem = when {
            key == null -> "未识别技能来源"
            counts[key] != 1 -> "本次有多个同名同来源文件，请仅保留一份"
            matches.size > 1 -> "本机有多个同名来源，请先确认保留哪一份"
            previous?.locked == true -> "版本已锁定，请先解锁再更新"
            else -> ""
        }
        val update = if (previous == null || problem.isNotEmpty()) null else skillUpdate(previous,file)
        SkillCandidate(update?.merged ?: file.copy(goalId=goal),previous,update,problem)
    }
}
