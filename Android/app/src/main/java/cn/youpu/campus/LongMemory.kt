package cn.youpu.campus

import java.time.LocalDate
import java.util.UUID

internal enum class MemorySource(val label: String) {
    CHAT("聊天"), JOURNAL("日记"), MOOD("心情"), IMPORT("导入记录")
}

internal enum class MemoryKind(val label: String) {
    PREFERENCE("偏好"), HABIT("习惯"), BACKGROUND("背景")
}

// 调用方先排除隔离对话、引用和角色扮演。原文只在本机提炼时使用，不随记忆存储。
internal data class MemoryEvidence(
    val id: String, val source: MemorySource, val text: String, val goalId: String = "",
    val date: LocalDate = LocalDate.now(), val inferred: Boolean = false, val until: LocalDate? = null
)

internal data class MemoryPolicy(
    val enabled: Boolean = false, val history: Set<MemorySource> = emptySet(),
    val ongoing: Set<MemorySource> = emptySet(), val model: Boolean = false
) {
    fun permits(source: MemorySource, historical: Boolean) =
        enabled && (historical || source != MemorySource.IMPORT) && source in (if (historical) history else ongoing)
}

internal data class MemoryRef(
    val id: String, val source: MemorySource, val date: LocalDate, val history: Boolean,
    val suspended: Boolean = false
) {
    fun sameRecord(other: MemoryRef) = id == other.id && source == other.source
}

internal data class MemoryEntry(
    val text: String, val goalId: String, val kind: MemoryKind, val refs: List<MemoryRef>,
    val until: LocalDate? = null, val reason: String = "", val paused: Boolean = false,
    val independent: Boolean = false, val confirmed: LocalDate? = null,
    val facts: Set<String> = setOf(memoryFact(text)), val id: String = UUID.randomUUID().toString(),
    val general: Boolean = false
) {
    val topic = memoryTopic(text)
    private val claim = text.memoryClaim()
    fun supportsEvidence(value: String) = value.memoryLines().any { it.memoryClaim() == claim }
    fun conflicts(other: MemoryEntry) = goalId == other.goalId && general == other.general &&
        claim != other.claim && topic == other.topic
    fun inScope(goal: String) = goal == goalId || independent && general && goalId.isEmpty()

    fun supports(next: MemoryEntry): Boolean {
        if (next.facts.single() !in facts) return false
        if ((independent || claim == next.claim) && refs.any { it.sameRecord(next.refs.single()) }) return true
        if (goalId != next.goalId || until != next.until || claim != next.claim) return false
        return independent || reason == next.reason || reason == "信息冲突" && next.reason.isEmpty()
    }
}

internal data class MemoryBook(
    val policy: MemoryPolicy = MemoryPolicy(), val entries: List<MemoryEntry> = emptyList(),
    val forgotten: Set<String> = emptySet(),
    // 仅索引实际整理过的反馈轮次。手动整理历史与持续更新互不代替。
    val historicalFeedback: Set<String> = emptySet(), val newFeedback: Set<String> = emptySet()
) {
    private fun permitted(ref: MemoryRef) = policy.permits(ref.source,ref.history)
    private fun usable(ref: MemoryRef) = !ref.suspended && permitted(ref)
    fun canConfirm(entry: MemoryEntry) = policy.enabled && (entry.independent || entry.refs.any(::permitted))

    fun status(entry: MemoryEntry, today: LocalDate = LocalDate.now()) = when {
        !policy.enabled -> "已关闭"
        !canConfirm(entry) -> "来源已停用"
        !entry.independent && entry.refs.none(::usable) -> "待恢复"
        entry.reason.isNotBlank() -> "待确认"
        entry.until != null && entry.until < today -> "已到期，待复核"
        entry.paused -> "已暂停"
        else -> "生效中"
    }

    fun canResume(entry: MemoryEntry, today: LocalDate = LocalDate.now()) =
        canConfirm(entry) && entry.reason.isEmpty() && (entry.until == null || entry.until >= today) &&
            (entry.paused || entry.refs.any { it.suspended && permitted(it) })

    // 撤权标记保存在每条依据上。再次授权或重扫原文都不能解除这个标记。
    fun configure(next: MemoryPolicy) = copy(policy=next,
        historicalFeedback=if (next.permits(MemorySource.CHAT,true)) historicalFeedback else emptySet(),
        newFeedback=if (next.permits(MemorySource.CHAT,false)) newFeedback else emptySet(),
        entries=entries.map { item ->
        item.copy(refs=item.refs.map { ref ->
            if (next.permits(ref.source,ref.history)) ref else ref.copy(suspended=true)
        })
    })

    private fun addReference(item: MemoryEntry, ref: MemoryRef): MemoryEntry {
        val previous = item.refs.find { it.sameRecord(ref) }
        if (previous != null) {
            if (permitted(previous)) return item
            // 同一条原文从另一种授权重新整理时仍需用户恢复。
            return item.copy(refs=item.refs.map { if (it == previous) ref.copy(suspended=true) else it })
        }
        val suspended = !item.independent && item.refs.none(::usable) && item.refs.any { it.source == ref.source }
        return item.copy(refs=item.refs+ref,paused=item.paused || suspended)
    }

    fun learn(evidence: List<MemoryEvidence>, history: Boolean = false, today: LocalDate = LocalDate.now()): MemoryBook {
        if (!policy.enabled) return this
        val result = entries.toMutableList()
        val feedback = mutableSetOf<String>()
        for (row in evidence.sortedBy { it.date }) {
            if (!policy.permits(row.source,history) || row.id.isBlank()) continue
            if (row.hasMethodFeedback()) feedback += row.id
            for (candidate in row.extractMemory(history,today)) {
                val fact = candidate.facts.single()
                if (fact in forgotten) continue
                val ref = candidate.refs.single()
                val match = result.indexOfFirst { it.supports(candidate) }
                if (match >= 0) {
                    result[match] = addReference(result[match],ref)
                    continue
                }
                val conflicts = result.filter { candidate.conflicts(it) && status(it,today) == "生效中" }
                val temporary = ref.source != MemorySource.IMPORT && candidate.until != null && candidate.until >= today &&
                    conflicts.all { ref.date >= latest(it) }
                when {
                    conflicts.isEmpty() || candidate.reason.isNotBlank() -> result.add(candidate)
                    !temporary -> result.add(candidate.copy(reason="信息冲突"))
                    else -> {
                        result.replaceAll { if (it in conflicts) it.copy(paused=true) else it }
                        result.add(candidate)
                    }
                }
            }
        }
        return if (history) copy(entries=result,historicalFeedback=historicalFeedback+feedback)
            else copy(entries=result,newFeedback=newFeedback+feedback)
    }

    fun pause(id: String) = copy(entries=entries.map { if (it.id == id) it.copy(paused=true) else it })

    fun resume(id: String, today: LocalDate = LocalDate.now()): MemoryBook {
        val item = entries.find { it.id == id && canResume(it,today) } ?: return this
        return activate(item.copy(paused=false,refs=item.refs.map {
            if (permitted(it)) it.copy(suspended=false) else it
        }))
    }

    // 只有明确独立保存才解除来源依赖，保留尚未删除的引用供用户回溯和遗忘。
    fun confirm(id: String, text: String, goalId: String, until: LocalDate?, today: LocalDate = LocalDate.now(),
                general: Boolean = false): MemoryBook {
        val item = entries.find { it.id == id && canConfirm(it) } ?: return this
        val summary = text.trim()
        require(summary.length in 1..160 && '\n' !in summary && '\r' !in summary && (until == null || until >= today))
        return activate(item.copy(text=summary,goalId=goalId,until=until,reason="",paused=false,
            independent=true,confirmed=today,facts=item.facts+memoryFact(summary),general=general && goalId.isEmpty()))
    }

    private fun activate(item: MemoryEntry) = copy(entries=entries.map {
        when {
            it.id == item.id -> item
            item.conflicts(it) -> it.copy(paused=true)
            else -> it
        }
    })

    fun removeSource(source: MemorySource, id: String) = dropRefs { it.source == source && it.id == id }
        .let { if (source == MemorySource.CHAT) it.copy(historicalFeedback=historicalFeedback-id,newFeedback=newFeedback-id) else it }
    fun pruneSources(source: MemorySource, liveIds: Set<String>) = dropRefs { it.source == source && it.id !in liveIds }
        .let { if (source == MemorySource.CHAT) it.copy(historicalFeedback=historicalFeedback.intersect(liveIds),
            newFeedback=newFeedback.intersect(liveIds)) else it }
    private fun dropRefs(remove: (MemoryRef) -> Boolean) = copy(entries=entries.mapNotNull { item ->
        val refs = item.refs.filterNot(remove)
        if (refs.isEmpty() && !item.independent) null else item.copy(refs=refs)
    })

    fun related(id: String): List<MemoryEntry> {
        val facts = entries.find { it.id == id }?.facts?.toMutableSet() ?: return emptyList()
        // 纠正前后都算同一件事，不扩展到碰巧出现在同一篇日记里的其他事实。
        while (true) {
            val before = facts.size
            val related = entries.filter { it.facts.any(facts::contains) }
            related.forEach { facts.addAll(it.facts) }
            if (before == facts.size) return related
        }
    }

    fun forget(id: String): MemoryBook {
        val remove = related(id)
        val origins = remove.flatMap { it.refs }.filter { it.source == MemorySource.CHAT }.map { it.id }.toSet()
        return copy(entries=entries-remove.toSet(),forgotten=forgotten+remove.flatMap { it.facts },
            historicalFeedback=historicalFeedback-origins,newFeedback=newFeedback-origins)
    }

    private fun latest(item: MemoryEntry) = item.confirmed ?: item.refs.filter(::usable).maxOf { it.date }
    private fun stale(item: MemoryEntry, today: LocalDate) =
        item.kind == MemoryKind.HABIT && latest(item).plusDays(90) <= today

    private fun scoped(goalId: String, today: LocalDate): List<MemoryEntry> {
        val items = entries.filter { it.inScope(goalId) }
        if (items.none { it.general }) return items
        // 原目标的例外只影响该目标。过期后先复核，不自动切回通用偏好。
        val specific = items.filter { !it.general && !it.paused &&
            status(it,today) in setOf("生效中","已到期，待复核") }.map { it.topic }.toSet()
        return items.filterNot { it.general && it.topic in specific }
    }

    // 复核提示仅供本机展示，不能拼进模型上下文。
    fun review(query: String, goalId: String = "", today: LocalDate = LocalDate.now()) = scoped(goalId,today).filter {
        !it.paused && when (status(it,today)) {
            "生效中" -> stale(it,today)
            "已到期，待复核" -> true
            "待确认" -> it.reason == "信息冲突"
            else -> false
        } && it.relevant(query)
    }

    fun select(
        query: String, goalId: String = "", excluded: Set<String> = emptySet(), important: Boolean = false,
        today: LocalDate = LocalDate.now(), localOnly: Boolean = false
    ): List<MemoryEntry> {
        if (!policy.enabled || !localOnly && !policy.model || query.isBlank()) return emptyList()
        val unresolved = if (important) review(query,goalId,today) else emptyList()
        return scoped(goalId,today).filter { item ->
            item.id !in excluded && status(item,today) == "生效中" &&
                item.relevant(query) && unresolved.none { it.id == item.id || it.conflicts(item) }
        }.sortedBy { if (it.kind == MemoryKind.HABIT) today.toEpochDay()-latest(it).toEpochDay() else 0L }
            .take(5).map { it.copy(refs=it.refs.filter(::usable)) }
    }
}
