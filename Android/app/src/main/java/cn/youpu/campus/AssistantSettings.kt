package cn.youpu.campus

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val presets = listOf(
    Triple("DeepSeek",DEEPSEEK,FLASH),
    Triple("通义千问","https://dashscope.aliyuncs.com/compatible-mode/v1","qwen-plus"),
    Triple("OpenAI","https://api.openai.com/v1","gpt-4.1-mini"),
    Triple("自定义","","")
)

internal class ApiEditor(val saved: AssistantConfig?, main: Boolean) {
    var base by mutableStateOf(saved?.base ?: if (main) DEEPSEEK else "")
    var model by mutableStateOf(saved?.model ?: if (main) FLASH else "")
    var window by mutableStateOf((saved?.window ?: defaultWindow(base,model)).toString())
    var secret by mutableStateOf("")
    val reuse get() = saved != null && saved.endpoint == chatEndpoint(base)

    fun build(compression: Compression = Compression.LOCAL, custom: AssistantConfig? = null) = runCatching {
        val key = secret.ifBlank { if (reuse) saved!!.secret else "" }
        AssistantConfig(base,model,key,window.toInt(),compression,custom)
    }.getOrNull()
}

// 复制的文本边缘可能混入零宽空格或 BOM。不要把密钥中间的空白、换行拼接起来。
internal fun pastedModelKey(raw: CharSequence?) = raw?.toString()
    ?.trim { it.isWhitespace() || it == '\u200B' || it == '\uFEFF' || it == '\u2060' }
    ?.takeIf { value -> value.isNotEmpty() && value.all { it.code in 33..126 } }

private fun clipboardText(context: Context): CharSequence? {
    // 只在用户点击时取文本，不读取剪贴板 URI。
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
    return clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
}

@Composable
internal fun ModelKeyField(value: String, label: String, readClip: (Context) -> CharSequence? = ::clipboardText,
                           change: (String) -> Unit) {
    val context = LocalContext.current
    var show by remember { mutableStateOf(false) }
    var error by remember(value,label) { mutableStateOf<String?>(null) }
    fun paste(raw: CharSequence?) {
        val key = pastedModelKey(raw)
        error = when {
            key != null -> null
            raw.isNullOrBlank() -> "未读到剪贴板文字。请重新复制，或点进输入框用键盘粘贴。"
            raw.toString().trimStart().startsWith("Bearer ",ignoreCase = true) -> "请只粘贴密钥本身，去掉开头的 Bearer 和空格。"
            raw.trim().any { it.isWhitespace() } -> "请输入单行密钥，密钥中间不能含空格或换行。"
            else -> "密钥含不可见字符或非英文符号。请从服务商页面复制完整的原始密钥。"
        }
        if (key != null) change(key)
    }
    OutlinedTextField(value,{ if (it.isEmpty()) { change(""); error = null } else paste(it) },
        Modifier.fillMaxWidth(),label = { Text(label) },
        singleLine = true, isError = error != null,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text,
            capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({
                    paste(try { readClip(context) } catch (_: SecurityException) { null })
                }) { Text("粘贴") }
                TextButton({ show = !show }) { Text(if (show) "隐藏" else "显示") }
            }
        })
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
internal fun EditorFields(editor: ApiEditor) {
    var expanded by remember { mutableStateOf(false) }
    with(editor) {
        val service = presets.firstOrNull { it.second == base }?.first ?: "自定义"
        Box {
            TextButton({ expanded = true },Modifier.fillMaxWidth()) {
                Text("模型服务",Modifier.weight(1f),color = MaterialTheme.colorScheme.onSurface)
                Text("$service   ▾")
            }
            DropdownMenu(expanded,{ expanded = false }) {
                presets.forEach { (name,url,id) ->
                    DropdownMenuItem(text = { Text(name) },onClick = {
                        expanded = false
                        base = url
                        model = id
                        window = defaultWindow(url,id).toString()
                        secret = ""
                    })
                }
            }
        }
        OutlinedTextField(base,{ base = it.trim(); secret = ""; window = defaultWindow(base,model).toString() },Modifier.fillMaxWidth(),
            label = { Text("HTTPS 地址 · Chat Completions") },singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(model,{ model = it.trim(); window = defaultWindow(base,model).toString() },Modifier.fillMaxWidth(),label = { Text("模型名") },singleLine = true)
        ModelKeyField(secret,if (reuse) "API Key · 留空沿用原密钥" else "API Key") { secret = it }
        OutlinedTextField(window,{ if (it.length <= 7 && it.all(Char::isDigit)) window = it },
            Modifier.fillMaxWidth(),label = { Text("上下文窗口 · Token") },singleLine = true,
            supportingText = { Text("按实际模型填写，支持 2,048 至 4,000,000") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    }
}

@Composable
internal fun AssistantSettings(s: AssistantSession, costs: () -> Unit, back: () -> Unit) {
    val saved = s.config
    val main = remember { ApiEditor(saved,true) }
    val custom = remember { ApiEditor(saved?.custom,false) }
    var method by remember { mutableStateOf(saved?.compression ?: Compression.LOCAL) }
    var allowed by remember { mutableStateOf(s.allowed) }
    var grants by remember(s.shared) { mutableStateOf(s.shared) }
    var message by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    AgentPage("模型与 API",back) {
        Text(if (s.guest) "体验模式 · 密钥和聊天仅保留到退出本次体验。" else "密钥仅在本机按账号加密保存。移除密钥不会删除已保存的对话。",
            color = colors.onSurfaceVariant, fontSize = 14.sp)
        FilledTonalButton(costs,Modifier.fillMaxWidth().mintPress(),enabled = !s.busy) {
            Glyph(R.drawable.mint_chart_column,size = 18)
            Text("模型与费用",Modifier.padding(start = 8.dp))
        }
        AgentGroup { EditorFields(main) }
        Text("长对话压缩",fontSize = 18.sp,fontWeight = FontWeight.SemiBold)
        Text("发送前预计占用达到 80% 时，保留近期原文，压缩较早内容。仍可翻看全部原文。",fontSize = 14.sp)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Compression.entries.forEachIndexed { index, value ->
                SegmentedButton(method == value, { method = value },
                    SegmentedButtonDefaults.itemShape(index,Compression.entries.size)) {
                    Text(value.label,fontSize = 13.sp)
                }
            }
        }
        if (method == Compression.CUSTOM) {
            Text("压缩专用模型",fontWeight = FontWeight.SemiBold)
            AgentGroup { EditorFields(custom) }
        }
        Text(when (method) {
            Compression.LOCAL -> "在本机截取关键片段，不调用摘要 API。复杂内容可能丢失细节。"
            else -> {
                val target = if (method == Compression.CUSTOM) custom else main
                val modelLabel = target.model.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                "保存后，需要压缩时会将本对话较早的普通问答和已有摘要发送到 ${chatEndpoint(target.base) ?: "所填地址"}$modelLabel，可能单独计费。摘要会发给聊天模型。不含联网和一次性资料。"
            }
        },fontSize = 14.sp,color = colors.onSurfaceVariant)
        AgentGroup {
            Text("发送前请核对服务地址",fontWeight = FontWeight.SemiBold)
            Text("普通问题会带上同地址的普通问答或摘要。模型可按需补查获准的资料，每题最多 4 次问答请求，分次计费。另选的模型压缩单独计费。",fontSize = 14.sp)
            Text(if (chatEndpoint(main.base) == "$DEEPSEEK/chat/completions" && main.model == FLASH)
                "支持快速、深入和单次公开联网查证。搜索结果也会消耗 Token。"
                else "当前适配使用标准聊天参数，思考方式由服务商决定。",fontSize = 13.sp,color = colors.primary)
        }
        Text("发给聊天模型的资料",fontSize = 18.sp,fontWeight = FontWeight.SemiBold)
        Text(if (s.guest) "体验模式下，每次发送资料前都会询问。"
            else "按类别授权给当前选用的聊天模型。新授权在更换模型或地址后仍有效，旧版仅限原服务的许可除外。独立对话每次询问。",
            fontSize = 14.sp)
        if (s.shared.isEmpty()) Text("暂无长期授权",fontSize = 14.sp,color = colors.onSurfaceVariant)
        else if (saved != null) AgentGroup {
            Text("已授权给 ${saved.model}\n${saved.endpoint}\n关闭并保存即可撤销。",fontSize = 14.sp,color = colors.onSurfaceVariant)
            availableSources.filter { it in s.shared }.forEach { source ->
                Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                    Text(source.label,Modifier.weight(1f))
                    Switch(source in grants,{ on -> grants = if (on) grants + source else grants - source },enabled = !s.busy)
                }
            }
        }
        Text("本机查询",fontSize = 18.sp,fontWeight = FontWeight.SemiBold)
        AgentCaption("开启后，从助手手动查询该项可跳过确认。此处的许可仅用于本机查看。")
        AgentGroup {
            availableSources.forEach { source ->
                Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                    Text(source.label,Modifier.weight(1f))
                    Switch(source in allowed,{ on -> allowed = if (on) allowed + source else allowed - source })
                }
            }
        }
        if (message.isNotBlank() || s.error.isNotBlank()) Text(message.ifBlank { s.error },color = colors.error)
        Button({
            val api = if (method == Compression.CUSTOM) custom.build() else null
            val config = main.build(method,api)
            if (config == null) message = "请核对聊天和压缩配置的 HTTPS 地址、模型名、密钥及上下文窗口。换地址后需重填密钥。"
            else s.save(config,allowed,grants=grants,done=back)
        },Modifier.fillMaxWidth(),enabled = !s.busy) { Text("保存并返回") }
        OutlinedButton({ s.save(saved,allowed,grants=grants,done=back) },Modifier.fillMaxWidth(),enabled = !s.busy) { Text("仅保存数据权限") }
        if (saved != null || s.policy.deep != null || s.policy.background != null)
            TextButton({ s.save(null,allowed,remove=true,grants=emptySet(),done=back) },enabled = !s.busy) { Text("移除奶蛙全部模型密钥并关闭后台付费",color = colors.error) }
        Spacer(Modifier.height(12.dp))
    }
}
