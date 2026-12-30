package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.*
import org.commonmark.node.Text as Literal
import org.commonmark.node.Image as Picture

@Composable
internal fun AssistantReply(text: String, chart: GradeChart? = null, streaming: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    var destination by remember(text) { mutableStateOf("") }
    val blocks = if (streaming) {
        // Keep displaying the last complete parse while tokens arrive faster than the layout pass.
        val latest by rememberUpdatedState(text)
        val parsed by produceState(initialValue = emptyList<Node>()) {
            snapshotFlow { latest }.conflate().collect {
                value = withContext(Dispatchers.Default) { replyBlocks(it) }
            }
        }
        parsed
    } else remember(text) { replyBlocks(text) }
    val link = remember(text) { { url: String -> destination = url } }
    val split = if (blocks.firstOrNull() is Heading) 2 else 1
    SelectionContainer {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp,vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)) {
            blocks.forEachIndexed { index, block ->
                ReplyBlock(block,link)
                if (chart != null && index + 1 == minOf(split,blocks.size)) GradeFigure(chart)
            }
        }
    }
    if (!streaming && text.isNotBlank()) {
        val context = LocalContext.current
        var copied by remember(text) { mutableStateOf(false) }
        LaunchedEffect(copied) { if (copied) { delay(1500); copied=false } }
        TextButton({ copyChatText(context,text); copied=true }, contentPadding = PaddingValues(horizontal = 5.dp)) {
            Text(if (copied) "已复制" else "复制回答", fontSize = 13.sp, color = colors.onSurfaceVariant)
        }
    }
    if (destination.isNotEmpty()) {
        val handler = LocalUriHandler.current
        var failed by remember(destination) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { destination = "" },title = { Text("在浏览器中打开？") },
            text = { Text(if (failed) "未能打开链接" else destination,Modifier.verticalScroll(rememberScrollState()),
                color = colors.onSurfaceVariant) },
            confirmButton = { TextButton({
                runCatching { handler.openUri(destination) }.onSuccess { destination = "" }.onFailure { failed = true }
            }) { Text("打开") } },dismissButton = { TextButton({ destination = "" }) { Text("取消") } })
    }
}

@Composable
private fun ReplyBlock(node: Node, link: (String) -> Unit, depth: Int = 0) {
    val colors = MaterialTheme.colorScheme
    val children = remember(node) { node.children() }
    when {
        depth >= 8 -> Text(richText(node,link))
        node is Heading -> {
            val size = when (node.level) { 1 -> 22; 2 -> 20; else -> 17 }
            Text(richText(node,link),Modifier.padding(top = if (node.previous == null) 0.dp else 8.dp).semantics { heading() },
                fontWeight = FontWeight.Bold,fontSize = size.sp,lineHeight = (size + 8).sp)
        }
        node is BulletList || node is OrderedList -> Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            children.forEachIndexed { index, item ->
                Row {
                    if (node is OrderedList) Text("${(node.markerStartNumber ?: 1) + index}.",
                        Modifier.widthIn(min = 26.dp).padding(end = 6.dp),fontWeight = FontWeight.SemiBold,lineHeight = 27.sp)
                    else Box(Modifier.padding(start = 5.dp,end = 11.dp,top = 11.dp * LocalDensity.current.fontScale).size(5.dp)
                        .background(colors.primary,CircleShape))
                    Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        item.children().forEach { ReplyBlock(it,link,depth + 1) }
                    }
                }
            }
        }
        node is BlockQuote -> Column(Modifier.fillMaxWidth().background(colors.primary.copy(alpha = .055f),RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp,vertical = 10.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            children.forEach { ReplyBlock(it,link,depth + 1) }
        }
        node is ThematicBreak -> HorizontalDivider(Modifier.padding(vertical = 5.dp),color = colors.outlineVariant)
        node is FencedCodeBlock -> {
            val language = node.info.orEmpty().substringBefore(' ')
            val steps = flowSteps(language,node.literal)
            when {
                steps != null -> Steps(steps)
                language == "math" || language == "latex" -> DisplayFormula(node.literal)
                else -> CodeBlock(language,node.literal)
            }
        }
        node is IndentedCodeBlock -> CodeBlock("",node.literal)
        node is TableBlock -> ReplyTable(node,link)
        else -> {
            val value = richText(node,link)
            if (value.length > 4 && value.startsWith("$$") && value.endsWith("$$")) {
                DisplayFormula(value.text.drop(2).dropLast(2))
            } else if (value.isNotBlank()) Text(value,fontSize = 16.sp,lineHeight = 27.sp)
            children.filterIsInstance<Picture>().filter { replyImageUrl(it.destination) }.forEach {
                ReplyImage(it.destination,richText(it,link).text)
            }
        }
    }
}

@Composable
private fun DisplayFormula(source: String) {
    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow,RoundedCornerShape(12.dp))
        .horizontalScroll(rememberScrollState()).padding(14.dp),contentAlignment = Alignment.Center) {
        Text(remember(source) { formulaText(source) },fontFamily = FontFamily.Serif,fontSize = 19.sp,lineHeight = 30.sp)
    }
}

@Composable
private fun richText(node: Node, link: (String) -> Unit): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    return remember(node,colors,link) {
        buildAnnotatedString {
            fun visit(part: Node, depth: Int) {
                if (depth > 64) return
                fun inner() = part.children().forEach { visit(it,depth + 1) }
                when (part) {
                    is Literal -> {
                        val literal = part.literal
                        var start = 0
                        for (match in inlineFormula.findAll(literal)) {
                            append(literal.substring(start,match.range.first))
                            withStyle(SpanStyle(fontFamily = FontFamily.Serif)) { append(formulaText(match.groupValues[1])) }
                            start = match.range.last + 1
                        }
                        append(literal.substring(start))
                    }
                    is HtmlInline -> append(part.literal)
                    is HtmlBlock -> append(part.literal.trimEnd())
                    is SoftLineBreak, is HardLineBreak -> append('\n')
                    is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inner() }
                    is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inner() }
                    is Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace,background = colors.surfaceVariant,
                        fontSize = 14.sp)) { append(" " + part.literal + " ") }
                    is Link -> if (publicLink(part.destination)) {
                        val style = SpanStyle(color = colors.primary,textDecoration = TextDecoration.Underline)
                        withLink(LinkAnnotation.Clickable(part.destination,TextLinkStyles(style)) { link(part.destination) }) { inner() }
                    } else inner()
                    is Picture -> if (part === node || part.parent !== node || !replyImageUrl(part.destination)) inner()
                    else -> inner()
                }
            }
            visit(node,0)
        }
    }
}

@Composable
private fun ReplyTable(node: TableBlock, link: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val rows = remember(node) { node.children().flatMap { it.children() }.map { it.children() } }
    if (rows.isEmpty()) return
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val widths = remember(rows,fontScale) {
        rows.first().indices.map { i ->
            val longest = rows.maxOf { row ->
                row.getOrNull(i)?.children()?.sumOf { (it as? Literal)?.literal?.length ?: 5 } ?: 0
            }
            (longest.coerceIn(3,11) * 15 * fontScale + 24).dp
        }
    }
    val width = widths.fold(0.dp) { a,b -> a+b }
    val shape = RoundedCornerShape(15.dp)
    Column(Modifier.clip(shape).border(1.dp,colors.outlineVariant.copy(alpha = .65f),shape)
        .horizontalScroll(rememberScrollState()).width(width)) {
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .5f))
            Row(Modifier.background(if (index == 0) colors.primaryContainer else colors.surface)) {
                row.forEachIndexed { i,cell ->
                    Text(richText(cell,link),Modifier.width(widths[i]).padding(horizontal = 10.dp,vertical = 9.dp),
                        color = if (index == 0) colors.onPrimaryContainer else colors.onSurface,
                        fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,fontSize = 14.sp,lineHeight = 22.sp)
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(language: String, code: String) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1800); copied = false } }
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainerLow,RoundedCornerShape(14.dp))) {
        Row(Modifier.fillMaxWidth().background(colors.onSurface.copy(alpha = .045f),RoundedCornerShape(topStart = 14.dp,topEnd = 14.dp))
            .padding(start = 14.dp,end = 6.dp),verticalAlignment = Alignment.CenterVertically) {
            Text(language.ifBlank { "代码" },Modifier.weight(1f),fontSize = 13.sp,fontWeight = FontWeight.SemiBold,maxLines = 1)
            TextButton({
                copyChatText(context, code)
                copied = true
            },Modifier.mintPress()) { Text(if (copied) "已复制" else "复制代码",fontSize = 13.sp) }
        }
        Text(code.trimEnd('\n'),Modifier.horizontalScroll(rememberScrollState()).padding(14.dp),
            fontFamily = FontFamily.Monospace,fontSize = 14.sp,lineHeight = 21.sp)
    }
}

@Composable
private fun Steps(steps: List<String>) {
    val colors = MaterialTheme.colorScheme
    val marker = 28.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(Modifier.fillMaxWidth().background(colors.primary.copy(alpha = .05f),RoundedCornerShape(16.dp))
        .padding(horizontal = 16.dp,vertical = 14.dp)) {
        steps.forEachIndexed { i, label ->
            if (i > 0) Box(Modifier.padding(start = marker / 2 - 1.dp).width(2.dp).height(14.dp).background(colors.primary.copy(alpha = .35f)))
            Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(marker).background(colors.primary,CircleShape),contentAlignment = Alignment.Center) {
                    Text((i+1).toString(),fontWeight = FontWeight.Bold,color = colors.onPrimary,fontSize = 13.sp)
                }
                Text(label,fontWeight = FontWeight.Medium,lineHeight = 23.sp)
            }
        }
    }
}
