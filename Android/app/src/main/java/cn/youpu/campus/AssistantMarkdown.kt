package cn.youpu.campus

import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.Node
import org.commonmark.parser.Parser
import java.net.URI

private val markdown = Parser.builder().extensions(listOf(TablesExtension.create())).build()
private val plainMarkdown = Parser.builder().build()

internal fun Node.children() = generateSequence(firstChild) { it.next }.toList()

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
