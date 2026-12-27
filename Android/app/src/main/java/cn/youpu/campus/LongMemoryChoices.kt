package cn.youpu.campus

internal fun MemoryPolicy.withSource(source: MemorySource, history: Boolean, allow: Boolean): MemoryPolicy {
    val current = if (history) this.history else ongoing
    val next = if (allow) current + source else current - source
    return if (history) copy(history=next) else copy(ongoing=next)
}

internal data class MemoryOriginal(val label: String, val refs: Set<MemoryRef>)

// 原文的删除单位是整篇日记（含心情）或一轮问答。同一来源可同时支持多条记忆。
internal fun memoryOriginals(refs: List<MemoryRef>, locate: (MemoryRef) -> String?): List<MemoryOriginal> {
    val found = refs.distinct().filter { it.source != MemorySource.IMPORT }
        .mapNotNull { ref -> locate(ref)?.let { ref to it } }
    return found.groupBy { (ref,_) ->
        if (ref.source == MemorySource.CHAT) "chat/${ref.id}" else "journal/${ref.date}"
    }.values.map { group ->
        val (ref,location) = group.first()
        val label = if (ref.source == MemorySource.CHAT) "$location · 删除这一轮问答"
            else "${ref.date} · 整篇日记和心情"
        MemoryOriginal(label,group.map { it.first }.toSet())
    }
}
