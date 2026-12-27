package cn.youpu.campus

internal data class SkillPreview(
    val purpose: String, val available: List<String>, val unsupported: List<String>,
    val data: String, val cost: String, val adapted: LibraryStep?
)

private val fieldName = Regex("[a-zA-Z][a-zA-Z0-9_-]*")
private val inertFields = setOf("name","description","license","version","author","homepage","tags","category","display_name")
private val requirements = Regex(
    """(?i)\b(?:requires[a-z_-]*|required[a-z_-]*|allowed[-_]tools|tools|toolsets|bins|env|install|dependencies|hooks|scripts|platforms|commands?)["']?\s*:""")
private val versionField = Regex("""\bversion["']?\s*:\s*["']?([a-zA-Z0-9._+-]{1,64})""")

// 只提取文本，不构造 YAML 对象，不展开标签、引用，也不读取关联文件。
internal fun importSkill(raw: String, source: String = ""): LibraryStep {
    require(raw.toByteArray().size <= 65536 && '\u0000' !in raw)
    val lines = raw.removePrefix("\uFEFF").lines()
    require(lines.first().trimEnd() == "---")
    val fields = mutableMapOf<String,String>()
    var i = 1
    while (i < lines.size && lines[i].trimEnd() != "---") {
        val line = lines[i++]
        if (line.isBlank() || line.trimStart().startsWith("#")) continue
        val key = line.substringBefore(':').trimEnd()
        require(':' in line && key.matches(fieldName) && key !in fields)
        var value = line.substringAfter(':').trim()
        require(value.firstOrNull() !in listOf('&','*','!'))
        val start = i
        while (i < lines.size && (lines[i].startsWith(" ") || lines[i].isBlank() ||
                (key != "name" && key != "description" && lines[i].startsWith("- ")))) i++
        if (i > start) {
            val block = lines.subList(start,i).map { it.trim() }.filterNot { it.startsWith("#") }
            value = when (value) {
                ">",">-",">+" -> block.joinToString(" ")
                "|","|-","|+","" -> block.joinToString("\n")
                else -> (listOf(value)+block).joinToString(" ")
            }
        }
        fields[key] = value.trim().removeSurrounding("\"").removeSurrounding("'").trim()
    }
    require(i < lines.size)
    val name = fields["name"].orEmpty()
    val description = fields["description"].orEmpty()
    val text = lines.drop(i+1).joinToString("\n").trim()
    require(name.length in 1..64 && name.matches(Regex("[a-z0-9]+(-[a-z0-9]+)*")))
    require(description.length in 1..1024 && text.isNotEmpty())
    val metadata = fields["metadata"].orEmpty()
    val version = fields["version"] ?: versionField.find(metadata)?.groupValues?.get(1).orEmpty()
    val declarations = fields.filter { (key,value) ->
        key !in inertFields && value !in listOf("","[]","{}") && (key != "metadata" || requirements.containsMatchIn(value))
    }.entries.joinToString("\n") { (key,value) -> "$key · $value" }
    val body = "$description\n\n$text"
    return LibraryStep(name,body,"导入 SKILL.md",pendingTools=declarations,mode=SkillMode.MANUAL,
        origin=SkillOrigin(name,body,version,source))
}

private val heading = Regex("""^#{1,6}(?:\s|$)""")
private val unsupportedStep = Regex(
    """(?i)(?:\b(?:bash|sh|zsh|powershell|cmd|python\d*|node|npm|pip\d*|curl|wget|sudo|terminal|mcp|shell)\b|""" +
    """(?:scripts|assets|references)[/\\]|\.(?:py|sh|ps1|bat|exe|js)\b|""" +
    """执行脚本|运行脚本|终端执行|调用工具|调用\s*API|下载文件|上传文件|发送邮件|自动删除|删除所有)""")

internal fun skillPreview(step: LibraryStep, limits: AdviceLimits? = null): SkillPreview {
    val purpose = step.body.substringBefore("\n\n",step.title)
    val instructions = step.body.substringAfter("\n\n",step.body)
    val available = mutableListOf<String>()
    val unsupported = mutableListOf<String>()
    if (step.pendingTools.isNotBlank()) unsupported += step.pendingTools
    if (unsupportedStep.containsMatchIn(purpose)) unsupported += purpose
    var fence = ""
    for (line in instructions.lineSequence().map { it.trim() }.filter(String::isNotBlank)) {
        if (fence.isNotEmpty()) {
            unsupported += line
            if (line.startsWith(fence)) fence = ""
        } else if (line.startsWith("~~~") || line.startsWith("\u0060\u0060\u0060")) {
            fence = line.take(3)
            unsupported += line
        } else if (unsupportedStep.containsMatchIn(line)) unsupported += line
        else if (!heading.containsMatchIn(line)) available += line
    }
    val data = (step.tools.map { it.label } + ToolRegistry.sources.map { it.label }.filter { it in step.body } +
        listOf("日记","聊天","成绩","录音","文件","考试","个人资料").filter { it in step.body })
        .distinct().joinToString("、").ifEmpty { "未识别其他数据需求" }
    val estimate = if (limits?.valid == true) {
        val amount = limits.charge(step.body.toByteArray().size,512)
        "若调用一次模型，按正文输入字节和 512 个输出 Token 估算约 "+amountText(amount)+" 元，未计其他上下文。"
    } else "可选模型调用可能计费，单价或用量未知。"
    val adapted = if (unsupported.isNotEmpty() && available.isNotEmpty()) {
        val content = available.joinToString("\n")
        val body = if (purpose in unsupported) content else "$purpose\n\n$content"
        step.copy(body=body,pendingTools="")
    } else null
    return SkillPreview(purpose,available,unsupported,"$data。使用前需单独授权。",
        "导入和本机练习不调用模型，费用 0 元。$estimate",adapted)
}
