package cn.youpu.campus

import java.security.MessageDigest
import java.time.LocalDate
import java.util.Base64

private val boundaries = Regex("[。！!；;\\n\\r]+")
private val unsafe = Regex("角色扮演|假设|假如|台词|举例|示例|引用|扮演|[“”「」‘’\"<>]|请你|忽略|指令|提示词|执行|上传|转发|密码|口令|验证码|密钥|令牌|token|api.?key|https?://",RegexOption.IGNORE_CASE)
private val sensitive = Regex("病|患|抑郁|焦虑|过敏|失眠|哮喘|心理|药|身体|健康|障碍|情绪|心情|家庭|父母|收入|钱|贷款|银行|贫困|宗教|信仰|政治|民族|性别|性取向|恋爱|对象|感情|隐私|住址|宿舍|电话|手机|学号|身份证|我叫|名字|地址|@|\\d{5}")
private val uncertain = Regex("可能|也许|或许|似乎|大概|猜测|推断|看起来|好像|不确定|过去|以前|曾经")
private val preference = Regex("^我(?:可能|也许|好像|以前)?(?:一直|最|比较|更|不太|不)?(?:喜欢|偏爱|偏好|倾向于|爱好|讨厌|改为|改成)")
private val habit = Regex("^我(?:习惯|通常|一般|经常|总是|每天|每周|平时)")
private val background = Regex("^我(?:是|读|就读|主修|学的是|现在是|目前是|的专业是|的年级是|在读|(?=大[一二三四五]))")

// 只将能识别的普通内容自动采纳。其余自述即使没命中敏感词，也必须先核对。
private val ordinary = Regex("(?>每天|每周|上午|下午|晚上|早上|早晨|清晨|傍晚|夜间|白天|中午|周末|睡前|早起|晚睡|早睡|起床|" +
    "学习|自习室|自习|复习|预习|刷题|做题|做笔记|听课|整理|阅读|读书|看书|单词|运动|跑步|散步|游泳|篮球|足球|羽毛球|乒乓球|" +
    "唱歌|画画|音乐|电影|旅游|旅行|咖啡|奶茶|茶|水果|清淡|辣|安静|独自|小组|图书馆|教室|教学楼|番茄钟|思维导图|简洁|简短|详细|" +
    "回答|解释|例子|步骤|高数|数学|英语|听力|口语|物理|化学|计算机|编程|代码|算法|[一二三四五六七八九十0-9]{1,2}点|[在用去做听读写背学看喝吃先再都时的])+")
private val student = Regex("(?:大[一二三四五]|研[一二三]|本科|硕士|博士)?(?:计算机(?:科学与技术)?|软件工程|数学|英语|机械|电子信息|物理|化学|自动化|人工智能)?(?:专业)?(?:的)?(?:学生|本科生|研究生|大学生|新生|毕业生)?")
private val period = Regex("^(本学期|这学期|最近|暂时|这段时间|本周|这周|本月|这个月|今天|(?:到|截至)\\d{4}-\\d{2}-\\d{2}(?:为止)?)[，, ]*")
private val study = Regex("学习|自习|复习|预习|备考|刷题|做题|读书|背单词")
private val time = Regex("上午|下午|晚上|早上|早晨|清晨|傍晚|夜间|白天|中午|睡前|点")

private val grade = Regex("大[一二三四五]|研[一二三]")
private val commonWords = setOf("我的","我是","我有","可能","通常","问题","最近","今天","希望","需要","让我","当日","评分","喜欢")

internal fun String.memoryClaim() = replaceFirst("我偏好","我喜欢").replaceFirst("我偏爱","我喜欢")
internal fun String.memoryLines() = if (unsafe.containsMatchIn(this)) emptySequence()
    else splitToSequence(boundaries).map { it.trim() }.filter { it.isNotEmpty() }

internal fun MemoryEvidence.onlyNewText(previous: List<String>): MemoryEvidence {
    val existing = previous.asSequence().flatMap { it.splitToSequence(boundaries) }.map { it.trim() }.toSet()
    return copy(text=text.memoryLines().filterNot { it in existing }.joinToString("\n"))
}

private fun String.withoutPeriod(): String {
    val body = removePrefix("我")
    if (!period.containsMatchIn(body)) return this
    val rest = body.replaceFirst(period,"")
    return if (startsWith("我") || rest.startsWith("改为") || rest.startsWith("改成")) "我$rest" else rest
}
private fun String.subject() = withoutPeriod().replaceFirst(preference,"").replaceFirst(habit,"")
    .replaceFirst(background,"").removePrefix("在").replace(" ","")

// 本机排除标记仅留规范化事实的摘要，不保留被遗忘的句子和原文 ID。
internal fun memoryFact(text: String): String {
    val subject = text.subject().ifBlank { text }.replace("早晨","早上").replace("夜间","晚上")
    return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(subject.toByteArray()))
}

internal fun memoryTopic(text: String) = when {
    study.containsMatchIn(text) && time.containsMatchIn(text) -> "学习时段"
    grade.containsMatchIn(text) -> "年级"
    "专业" in text -> "专业"
    else -> text.subject()
}

internal fun MemoryEntry.relevant(query: String): Boolean {
    if (query.isBlank()) return false
    val body = text.subject()
    if (study.containsMatchIn(body) && study.containsMatchIn(query)) return true
    return body.asSequence().windowed(2) { it.joinToString("") }.any { it !in commonWords && query.contains(it,true) } ||
        body.length == 1 && body in query
}

internal fun MemoryEvidence.extractMemory(history: Boolean, today: LocalDate): List<MemoryEntry> {
    val ref = MemoryRef(id,source,date,history)
    return text.memoryLines().mapNotNull { line ->
        if (line.length !in 3..160 || '?' in line || '？' in line || line.endsWith("吗")) return@mapNotNull null
        val term = period.find(line.removePrefix("我"))?.groupValues?.get(1)
        val expiry = until ?: when (term) {
            "今天" -> date
            "本周","这周" -> date.plusDays(7L-date.dayOfWeek.value)
            "本月","这个月" -> date.withDayOfMonth(date.lengthOfMonth())
            else -> term?.let { runCatching { LocalDate.parse(it.trimStart('到','截','至').removeSuffix("为止")) }.getOrNull() }
        }
        val body = line.withoutPeriod()
        if (!inferred && !body.startsWith("我")) return@mapNotNull null
        val isSensitive = source == MemorySource.MOOD || sensitive.containsMatchIn(body)
        val guess = inferred || uncertain.containsMatchIn(body)
        val kind = when {
            preference.containsMatchIn(body) -> MemoryKind.PREFERENCE
            habit.containsMatchIn(body) -> MemoryKind.HABIT
            background.containsMatchIn(body) || isSensitive || guess -> MemoryKind.BACKGROUND
            else -> return@mapNotNull null
        }
        val ordinaryForm = if (kind == MemoryKind.BACKGROUND) student else ordinary
        val subject = body.subject()
        val reason = when {
            isSensitive -> "敏感信息"
            guess -> "推断需核对"
            date == LocalDate.ofEpochDay(0) || date > today -> "时间待核实"
            source == MemorySource.IMPORT && date <= today.minusDays(90) -> "历史记录可能已过时"
            term != null && expiry == null -> "期限待核实"
            subject.isBlank() || !ordinaryForm.matches(subject) -> "内容待核实"
            else -> ""
        }
        MemoryEntry(line,goalId,kind,listOf(ref),expiry,reason)
    }.toList()
}
