package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
internal fun ChatHeader(s: AssistantSession, busy: Boolean, back: () -> Unit, page: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(56.dp),verticalAlignment = Alignment.CenterVertically) {
        IconButton(back,Modifier.rotate(180f)) { Glyph(R.drawable.ic_chevron_right,"返回",colors.onSurface,23) }
        Text(if (s.current.isolated) "独立对话" else "奶蛙",Modifier.weight(1f),
            color = colors.onSurface,fontWeight = FontWeight.SemiBold,fontSize = 19.sp)
        if (!s.current.isolated) TextButton({ page("hub") },enabled = !busy) { Text("助手") }
        IconButton({ page("history") },enabled = !busy) { Glyph(R.drawable.ic_messages_square,"历史对话",colors.onSurface,21) }
        TextButton({ s.select(ChatThread(false)) },enabled = !busy) {
            Glyph(R.drawable.ic_plus,null,colors.onSurface,18)
            Text("新对话",color = colors.onSurface,modifier = Modifier.padding(start = 3.dp))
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
        modifier = Modifier.semantics { contentDescription = "对话上下文预计占用 $label" }) {
        CircularProgressIndicator(progress = { ratio.coerceAtMost(1f) },modifier = Modifier.size(15.dp),
            strokeWidth = 2.dp,color = tint,trackColor = colors.outlineVariant)
        Text(label,Modifier.padding(start = 5.dp),fontSize = 12.sp,color = tint)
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
    toggleWeb: () -> Unit, settings: () -> Unit, send: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val config = s.config
    var menu by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(bottom = 10.dp),shape = RoundedCornerShape(26.dp),
        color = colors.surface,shadowElevation = 2.dp,border = BorderStroke(1.dp,colors.outlineVariant.copy(alpha = .55f))) {
        Column(Modifier.padding(8.dp)) {
            BasicTextField(s.input,{ s.input = it },Modifier.fillMaxWidth()
                .heightIn(min = 42.dp).padding(horizontal = 12.dp,vertical = 9.dp),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),maxLines = 5,enabled = !busy,
                decorationBox = { inner ->
                    Box {
                        if (s.input.isEmpty()) Text(if (web) "输入公开查询条件" else "发消息给奶蛙",color = colors.onSurfaceVariant)
                        inner()
                    }
                })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    IconButton({ menu = true },enabled = !busy) { Glyph(R.drawable.ic_settings,"模型与对话选项",colors.onSurface,21) }
                    DropdownMenu(menu,{ menu = false }) {
                        DropdownMenuItem(text = { Text("模型与 API") },onClick = { menu = false; settings() })
                        DropdownMenuItem(text = { Text("新建独立对话") },onClick = { menu = false; s.select(ChatThread(true)) })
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
                if (config?.deepSeek == true) TextButton({ menu = true },enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 3.dp)) { Text(if (web) "联网一次" else s.mode.label) }
                Spacer(Modifier.weight(1f))
                if (s.pending.isNotEmpty()) {
                    FilledTonalButton(s::stop) { Text("停止生成") }
                } else {
                    if (config != null) ContextMeter(s,config,settings)
                    FilledIconButton(send,enabled = !busy && s.input.isNotBlank(),shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.onSurface,contentColor = colors.surface)) {
                        Text("↑",Modifier.semantics { contentDescription = "发送" },fontSize = 23.sp,fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
