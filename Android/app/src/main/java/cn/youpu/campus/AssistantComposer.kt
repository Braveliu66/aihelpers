package cn.youpu.campus

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatHeader(s: AssistantSession, busy: Boolean, back: () -> Unit, page: (String) -> Unit,
                        titleIcon: @Composable () -> Unit) {
    MintTopBar(if (s.current.isolated) "独立对话" else "奶蛙",back,titleIcon) {
        val colors = MaterialTheme.colorScheme
        Row(Modifier.background(colors.surface.copy(alpha = .87f),CircleShape),
            verticalAlignment = Alignment.CenterVertically) {
            if (!s.current.isolated) IconButton({ page("hub") },Modifier.mintPress().size(46.dp),enabled = !busy) {
                Glyph(R.drawable.mint_sparkles,"助手",colors.primary,21)
            }
            IconButton({ page("history") },Modifier.mintPress().size(46.dp),enabled = !busy) {
                Glyph(R.drawable.mint_messages_square,"历史对话",colors.onSurface,20)
            }
            IconButton({ s.select(ChatThread(false)) },Modifier.mintPress().size(46.dp),enabled = !busy) {
                Glyph(R.drawable.mint_plus,"新对话",colors.onSurface,21)
            }
        }
    }
}

private fun countLabel(n: Int) = String.format(Locale.US,"%,d",n)

@Composable
private fun ContextMeter(s: AssistantSession, config: AssistantConfig, settings: () -> Unit) {
    var details by remember { mutableStateOf(false) }
    val chat = s.current
    val context = remember(config,chat) { chatContext(config,chat.turns,chat.summary) }
    val tokens = context.withDraft(s.pending.ifEmpty { s.input })
    val ratio = tokens.toFloat()/config.window
    val label = if (ratio < 0.01f) "<1%" else "${(ratio * 100).toInt()}%"
    val colors = MaterialTheme.colorScheme
    val tint = if (tokens >= config.threshold) colors.primary else colors.onSurfaceVariant
    TextButton({ details = true },contentPadding = PaddingValues(horizontal = 6.dp),
        modifier = Modifier.widthIn(max = 72.dp).semantics { contentDescription = "对话上下文预计占用 $label" }) {
        CircularProgressIndicator(progress = { ratio.coerceAtMost(1f) },modifier = Modifier.size(15.dp),
            strokeWidth = 2.dp,color = tint,trackColor = colors.outlineVariant)
        Text(label,Modifier.padding(start = 5.dp),fontSize = 12.sp,color = tint,maxLines = 1)
    }
    if (details) AlertDialog(onDismissRequest = { details = false },title = { Text("上下文用量") },text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("约 ${countLabel(tokens)} / ${countLabel(config.window)} Token",fontWeight = FontWeight.Bold)
            LinearProgressIndicator(progress = { ratio.coerceAtMost(1f) },modifier = Modifier.fillMaxWidth())
            Text("${config.model} · ${config.compression.label}")
            Text("按当前任务的普通对话、摘要、系统提示和输入估算。下次普通发送时达到 $compactPercent% 会自动压缩，历史原文保留。实际计费以服务商为准。")
            context.summary?.let { summary ->
                Text("已压缩前 ${summary.covered} 轮 · ${summary.method}",fontWeight = FontWeight.SemiBold)
                Text(summary.text)
            }
            val usage = chat.turns.lastOrNull()?.answer?.tokens ?: 0
            if (usage > 0) Text("上次问答实际用量 ${countLabel(usage)} Token（不含单独的压缩请求）")
        }
    },confirmButton = { TextButton({ details = false }) { Text("知道了") } },
        dismissButton = { TextButton({ details = false; settings() },enabled = !s.busy) { Text("压缩设置") } })
}

@Composable
internal fun ChatComposer(s: AssistantSession, busy: Boolean, web: Boolean, attached: Boolean,
    toggleWeb: () -> Unit, settings: () -> Unit, send: () -> Unit, advice: AdviceChat? = null,
    attach: (String) -> Unit) {
    val input = advice?.input ?: s.input
    val colors = MaterialTheme.colorScheme
    val config = s.config
    var menu by remember { mutableStateOf(false) }
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            try {
                val material = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    requireNotNull(resolver.openInputStream(uri)).use { readChatAttachment(it) }
                }
                attach(material)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { s.error = "请选择 64 KB 以内的 UTF-8 文本或 Markdown 文件。" }
            finally { loading = false }
        }
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 14.dp,vertical = 10.dp),shape = RoundedCornerShape(29.dp),
        color = colors.surface.copy(alpha = .95f),shadowElevation = 6.dp,border = BorderStroke(1.dp,colors.outlineVariant)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val narrow = maxWidth < 340.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f
            Row(Modifier.padding(horizontal = 6.dp,vertical = 5.dp),verticalAlignment = Alignment.CenterVertically) {
                Box {
                    if (config?.deepSeek == true && !narrow) {
                        TextButton({ menu = true },Modifier.widthIn(max = 86.dp).mintPress(),enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 5.dp)) {
                            Text(if (web) "联网一次" else s.mode.label,fontSize = 13.sp)
                            Glyph(R.drawable.mint_chevron_down,"模型与对话选项",colors.primary,14)
                        }
                    } else IconButton({ menu = true },Modifier.mintPress(),enabled = !busy) {
                        Glyph(R.drawable.mint_plus,"附件与对话选项",colors.onSurfaceVariant,21)
                    }
                    DropdownMenu(menu,{ menu = false }) {
                        if (advice == null && narrow && config != null) ContextMeter(s,config,settings)
                        if (advice == null && config != null) DropdownMenuItem(
                            text = { Text("添加文本附件") },enabled = !attached && !web && !loading,
                            onClick = { menu=false; picker.launch(arrayOf("text/plain","text/markdown")) })
                        DropdownMenuItem(text = { Text("模型与 API") },onClick = { menu = false; settings() })
                        if (advice == null) DropdownMenuItem(text = { Text("新建独立对话") },onClick = { menu = false; s.select(ChatThread(true)) })
                        if (config?.deepSeek == true) {
                            HorizontalDivider()
                            Thinking.entries.forEach { value ->
                                DropdownMenuItem(text = { Text(value.label + if (value == s.mode) "  ✓" else "") },
                                    onClick = { menu = false; s.mode = value })
                            }
                            DropdownMenuItem(text = { Text(if (web) "取消联网" else "联网一次") },enabled = !attached,
                                onClick = { menu = false; toggleWeb() })
                        }
                    }
                }
                BasicTextField(input,{
                    if (advice == null) {
                        if (it.isBlank()) s.clearChoices() else if (it != s.input) s.chosenSkills = emptySet()
                        s.input = it
                    } else advice.input = it
                },Modifier.weight(1f).padding(vertical = 9.dp,horizontal = 3.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),maxLines = 5,enabled = !busy,
                    decorationBox = { inner ->
                        Box {
                            if (input.isEmpty()) Text(if (advice != null) "继续追问…" else if (web) "输入公开查询条件" else "发消息给奶蛙",
                                color = colors.onSurfaceVariant,maxLines = 1)
                            inner()
                        }
                    })
                if (advice == null && !narrow && config != null && s.pending.isEmpty()) ContextMeter(s,config,settings)
                if (s.pending.isNotEmpty()) {
                    FilledIconButton(s::stop,Modifier.mintPress().semantics { contentDescription = "停止生成" },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.onSurface)) {
                        Box(Modifier.size(14.dp).background(colors.surface,RoundedCornerShape(3.dp)))
                    }
                } else FilledIconButton(send,Modifier.mintPress(),enabled = !busy && !loading && input.isNotBlank(),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.primary)) {
                    Glyph(R.drawable.mint_send,"发送",LocalContentColor.current,20)
                }
            }
        }
    }
}
