package cn.youpu.campus

internal data class SkillConflict(val base: String, val local: String, val incoming: String)

internal class SkillUpdate(
    val base: String, val local: String, val incoming: String, val summary: String,
    val choices: List<SkillConflict>, private val merge: (Set<Int>) -> LibraryStep
) {
    val conflicts get() = choices.isNotEmpty()
    val merged get() = resolve(emptySet())
    val preferIncoming get() = resolve(choices.indices.toSet())
    fun resolve(useIncoming: Set<Int>) = merge(useIncoming)
}

// 奇数位置对应原文行，偶数位置对应行间插入。编辑距离使相邻两行的不同修改可以分别选择。
private fun align(base: List<String>, text: List<String>): List<List<String>> {
    val slots = List(2*base.size+1) { mutableListOf<String>() }
    val cost = Array(base.size+1) { IntArray(text.size+1) }
    for (i in base.indices.reversed()) cost[i][text.size] = base.size-i
    for (j in text.indices.reversed()) cost[base.size][j] = text.size-j
    for (i in base.indices.reversed()) for (j in text.indices.reversed()) {
        val same = cost[i+1][j+1]
        cost[i][j] = if (base[i] == text[j]) same else 1+minOf(same,cost[i+1][j],cost[i][j+1])
    }
    var i = 0
    var j = 0
    while (i < base.size || j < text.size) {
        when {
            i < base.size && j < text.size && (base[i] == text[j] || cost[i][j] == cost[i+1][j+1]+1) -> {
                slots[2*i+1].add(text[j++])
                i++
            }
            j < text.size && cost[i][j] == cost[i][j+1]+1 -> slots[2*i].add(text[j++])
            else -> i++
        }
    }
    return slots
}

internal fun skillUpdate(item: LibraryItem, incoming: LibraryStep): SkillUpdate? {
    val current = item.current
    val old = current.origin ?: return null
    val next = incoming.origin ?: return null
    if (item.memory || item.locked || old.source.isBlank() || old.name != next.name || old.source != next.source) return null
    val base = old.body.lines()
    val local = current.body.lines()
    val external = incoming.body.lines()
    // 限制大文件的对齐开销。差异过大时整段展示，仍须显式解决冲突。
    val block = (base.size+1L)*(local.size+external.size+2L) > 500_000L
    val original = if (block) listOf(base) else List(2*base.size+1) { index ->
        if (index%2 == 0) emptyList() else listOf(base[index/2])
    }
    val mine = if (block) listOf(local) else align(base,local)
    val theirs = if (block) listOf(external) else align(base,external)
    val choices = mutableListOf<SkillConflict>()
    val conflicts = mutableMapOf<Int,Int>()
    var added = 0
    var removed = 0
    var changed = 0
    val combined = original.mapIndexed { index,before ->
        val own = mine[index]
        val updated = theirs[index]
        if (updated != before) {
            added += (updated.size-before.size).coerceAtLeast(0)
            removed += (before.size-updated.size).coerceAtLeast(0)
            changed += before.zip(updated).count { it.first != it.second }
        }
        when {
            own == before -> updated
            updated == before || own == updated -> own
            else -> {
                conflicts[index] = choices.size
                choices += SkillConflict(before.joinToString("\n"),own.joinToString("\n"),updated.joinToString("\n"))
                own
            }
        }
    }
    val summary = "新版新增 $added 行，删除 $removed 行，修改 $changed 行。" +
        (if (choices.isEmpty()) "已保留可合并的本机修改。" else "有 "+choices.size+" 处冲突待选择。") +
        (if (current.pendingTools != incoming.pendingTools) "工具或运行条件有变化，请重新核对。" else "")
    return SkillUpdate(old.body,current.body,incoming.body,summary,choices) { useIncoming ->
        val body = combined.flatMapIndexed { index,lines ->
            if (conflicts[index] in useIncoming) theirs[index] else lines
        }.joinToString("\n")
        current.copy(body=body,mode=item.mode,origin=next,pendingTools=incoming.pendingTools)
    }
}
