package cn.youpu.campus

import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.Node
import org.commonmark.parser.Parser
import java.net.URI

private val markdown = Parser.builder().extensions(listOf(TablesExtension.create())).build()
private val plainMarkdown = Parser.builder().build()

internal fun Node.children() = generateSequence(firstChild) { it.next }.toList()

// Only format delimited math. Leave unsupported commands readable and copy the original Markdown.
internal val inlineFormula = Regex("""(?<!\$)\$(?!\s)([^$\n]+?)(?<!\s)\$(?![\d$])""")
private val symbols = mapOf(
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "Delta" to "Δ",
    "theta" to "θ", "lambda" to "λ", "mu" to "μ", "pi" to "π", "sigma" to "σ",
    "omega" to "ω", "infty" to "∞", "sum" to "∑", "int" to "∫", "partial" to "∂",
    "cdot" to "·", "times" to "×", "div" to "÷", "pm" to "±", "to" to "→",
    "leq" to "≤", "geq" to "≥", "neq" to "≠", "approx" to "≈"
)
private val command = Regex("""\\([A-Za-z]+) ?""")
private val power = Regex("""([_^])(?:\{([0-9+-]+)\}|([0-9]))""")
private val fraction = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""")
private val radical = Regex("""\\sqrt\{([^{}]+)\}""")
internal fun formulaText(source: String): String {
    val text = command.replace(source.trim()) { symbols[it.groupValues[1]] ?: it.value }
    val roots = radical.replace(text) { "√(" + it.groupValues[1] + ")" }
    val ratios = fraction.replace(roots) { "(" + it.groupValues[1] + ") / (" + it.groupValues[2] + ")" }
    return power.replace(ratios) {
        val alphabet = if (it.groupValues[1] == "^") "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻" else "₀₁₂₃₄₅₆₇₈₉₊₋"
        (it.groupValues[2] + it.groupValues[3]).map { digit -> alphabet["0123456789+-".indexOf(digit)] }.joinToString("")
    }
}

internal fun readChatAttachment(stream: java.io.InputStream): String {
    val bytes = ByteArray(65537)
    var count = 0
    while (count < bytes.size) {
        val read = stream.read(bytes,count,bytes.size-count)
        if (read < 0) break
        require(read > 0)
        count += read
    }
    require(count < bytes.size)
    return bytes.decodeToString(endIndex=count,throwOnInvalidSequence=true).removePrefix("\uFEFF").also {
        require(it.isNotBlank() && '\u0000' !in it)
    }
}

internal fun replyBlocks(text: String): List<Node> {
    // Avoid expanding a wide header into thousands of empty cells for each following line.
    val wide = text.lineSequence().any { line -> line.count { it == '|' } > 32 }
    return (if (wide) plainMarkdown else markdown).parse(text).children()
}

internal fun flowSteps(language: String, code: String): List<String>? {
    if (language != "flow") return null
    return code.lines().map { it.trim() }.filter { it.isNotEmpty() }
        .takeIf { it.size in 2..6 && it.all { step -> step.length <= 36 } }
}

internal fun replyImageUrl(url: String): Boolean {
    if (!publicLink(url)) return false
    val uri = URI(url)
    val host = uri.host
    return uri.port in listOf(-1,443) && '.' in host && ':' !in host &&
        host.substringAfterLast('.').all(Char::isLetter) && !host.endsWith(".local",ignoreCase = true)
}

internal const val replyStyle = """简单问题直接答，复杂问题先说结论，再按需用 Markdown 小标题、重点加粗、列表、表格或带语言的代码块。分步流程适合图示时可用标记为 flow 的围栏代码块，每行一个简短步骤，共 2 至 6 步。不编造图片网址，不把个人信息放入链接。"""
