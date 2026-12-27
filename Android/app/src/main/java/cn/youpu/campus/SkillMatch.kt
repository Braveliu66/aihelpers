package cn.youpu.campus

internal data class SkillSelection(
    val applied: List<LibraryItem>, val recommended: List<LibraryItem>,
    val reasons: Map<String,String>, val steps: List<String>, val bySkill: Map<String,List<String>>
)

private val terms = Regex("""[\p{IsHan}]+|[a-z0-9]{2,}""")
private val generic = setOf("练习","今天","学习","训练","帮我","技能","使用","方法","安排","一下","分钟")
private val skip = Regex("不要|不用|别用|别使用|不使用|不想|不需要|暂停|取消|别套用")
private val bullet = Regex("""^(?:[-*•]|\d+[.、)])\s*""")
private val duration = Regex("""(?i)(?<!\d)(\d{1,9})\s*(?:分钟|min(?:utes?)?\b)""")

// 中文按相邻两个字匹配。只看技能名和导入的用途，避免正文中的无关词触发自动使用。
private fun skillTerms(text: String) = terms.findAll(text.lowercase()).flatMap { word ->
    val value = word.value
    if (value.first() in 'a'..'z') listOf(value) else value.windowed(2)
}.filterNot { it in generic }.toSet()

private data class Candidate(val item: LibraryItem, val rank: Int, val reason: String)
private data class PracticeLine(val id: String, val text: String) {
    val minutes = duration.find(text)?.groupValues?.get(1)?.toIntOrNull()
    val key = text.replaceFirst(bullet,"").replace(duration,"").trim().trimEnd('。','.').lowercase()
        .ifEmpty { text }
}

internal fun matchSkills(
    items: List<LibraryItem>, goal: String, query: String, minutes: Int? = null,
    selected: Set<String> = emptySet(), excluded: Set<String> = emptySet()
): SkillSelection {
    val words = skillTerms(query)
    val negative = skip.containsMatchIn(query)
    val candidates = items.mapNotNull { item ->
        if (negative || item.memory || item.id in excluded || !item.usable(goal)) return@mapNotNull null
        val step = item.current
        if (item.id in selected) return@mapNotNull Candidate(item,Int.MAX_VALUE,"本次指定")
        if (item.mode == SkillMode.MANUAL) return@mapNotNull null
        val title = step.title.trim()
        val purpose = if (step.imported) step.body.substringBefore("\n\n","") else ""
        val exact = title.isNotBlank() && query.contains(title,true)
        val matches = skillTerms("$title $purpose").intersect(words)
        if (!exact && matches.isEmpty()) return@mapNotNull null
        val rank = (if (exact) 100 else matches.size) + (if (step.goalId.isEmpty()) 0 else 1)
        Candidate(item,rank,"匹配「"+(if (exact) title else matches.first())+"」")
    }.sortedByDescending { it.rank }
    val applied = mutableListOf<LibraryItem>()
    val recommended = mutableListOf<LibraryItem>()
    val reasons = mutableMapOf<String,String>()
    val lines = linkedMapOf<String,PracticeLine>()
    for ((item,_,reason) in candidates) {
        val step = item.current
        val additions = step.practiceSteps().asSequence()
            .map { PracticeLine(item.id,it) }.associateBy { it.key }
        val extra = additions.filterKeys { it !in lines }
        val conflict = additions.any { (key,line) -> key in lines && line.minutes != lines[key]?.minutes }
        val total = if (minutes == null) 0L else (lines.values+extra.values).sumOf { it.minutes?.toLong() ?: 1L }
        reasons[item.id] = when {
            item.mode == SkillMode.RECOMMEND && item.id !in selected -> {
                recommended += item
                "$reason，按设置仅推荐"
            }
            conflict -> {
                recommended += item
                "同一步骤的时长不同，请选择一种安排"
            }
            extra.isEmpty() -> "步骤已经包含在本次练习中"
            minutes != null && total > minutes -> "剩余时间不足，本次未加入"
            else -> {
                applied += item
                lines.putAll(extra)
                reason
            }
        }
    }
    var remaining = (minutes ?: 0) - lines.values.sumOf { it.minutes ?: 0 }
    var flexible = lines.values.count { it.minutes == null }
    val bySkill = lines.values.groupBy({ it.id }) { line ->
        if (minutes == null || line.minutes != null) line.text else {
            val share = remaining / flexible--
            remaining -= share
            line.text+" · $share 分钟"
        }
    }
    return SkillSelection(applied,recommended,reasons,bySkill.values.flatten(),bySkill)
}
