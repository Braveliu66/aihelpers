package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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

@Composable
internal fun EditorFields(editor: ApiEditor) {
    var expanded by remember { mutableStateOf(false) }
    with(editor) {
        val service = presets.firstOrNull { it.second == base }?.first ?: "自定义"
        Box {
            OutlinedButton({ expanded = true },Modifier.fillMaxWidth()) {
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
        OutlinedTextField(secret,{ secret = it.trim() },Modifier.fillMaxWidth(),
            label = { Text(if (reuse) "API Key · 留空沿用原密钥" else "API Key") },
            visualTransformation = PasswordVisualTransformation(),singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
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
    var message by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(back) { Text("返回") }
            Text("模型与 API", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        Text(if (s.guest) "体验模式 · 密钥和聊天仅保留到退出本次体验。" else "密钥仅在本机按账号加密保存。移除密钥不会删除已保存的对话。",
            color = colors.onSurfaceVariant, fontSize = 14.sp)
        OutlinedButton(costs,Modifier.fillMaxWidth(),enabled = !s.busy) { Text("模型与费用 · 深入规划和后台建议") }
        EditorFields(main)
        Text("长对话压缩",fontSize = 19.sp,fontWeight = FontWeight.Bold)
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
            EditorFields(custom)
        }
        Text(when (method) {
            Compression.LOCAL -> "在本机截取关键片段，不调用摘要 API。复杂内容可能丢失细节。"
            else -> {
                val target = if (method == Compression.CUSTOM) custom else main
                val modelLabel = target.model.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                "保存后，需要压缩时会将本对话较早的普通问答和已有摘要发送到 ${chatEndpoint(target.base) ?: "所填地址"}$modelLabel，可能单独计费。摘要会发给聊天模型。不含联网和一次性资料。"
            }
        },fontSize = 14.sp,color = colors.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(16.dp),color = colors.surfaceContainer) {
            Column(Modifier.padding(14.dp),verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("发送前请核对服务地址",fontWeight = FontWeight.SemiBold)
                Text("发送聊天时，该地址将收到密钥、输入和本对话同地址的普通问答或摘要，可能产生费用。校园查询不会自动发给模型。",fontSize = 14.sp)
                Text(if (chatEndpoint(main.base) == "$DEEPSEEK/chat/completions" && main.model == FLASH)
                    "支持快速、深入和单次公开联网查证。搜索结果也会消耗 Token。"
                    else "当前适配使用标准聊天参数，思考方式由服务商决定。",fontSize = 13.sp,color = colors.primary)
            }
        }
        Text("数据管理",fontSize = 19.sp,fontWeight = FontWeight.Bold)
        Text("勾选后，普通对话中主动查询该项无需再确认。关闭时可单次允许。独立对话每次单独选择。",fontSize = 14.sp)
        availableSources.forEach { source ->
            Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                Text(source.label,Modifier.weight(1f))
                Switch(source in allowed,{ on -> allowed = if (on) allowed + source else allowed - source })
            }
        }
        if (message.isNotBlank() || s.error.isNotBlank()) Text(message.ifBlank { s.error },color = colors.error)
        Button({
            val api = if (method == Compression.CUSTOM) custom.build() else null
            val config = main.build(method,api)
            if (config == null) message = "请核对聊天和压缩配置的 HTTPS 地址、模型名、密钥及上下文窗口。换地址后需重填密钥。"
            else s.save(config,allowed,done=back)
        },Modifier.fillMaxWidth(),enabled = !s.busy) { Text("保存并返回") }
        OutlinedButton({ s.save(saved,allowed,done=back) },Modifier.fillMaxWidth(),enabled = !s.busy) { Text("仅保存数据权限") }
        if (saved != null || s.policy.deep != null || s.policy.background != null)
            TextButton({ s.save(null,allowed,true,back) },enabled = !s.busy) { Text("移除奶蛙全部模型密钥并关闭后台付费",color = colors.error) }
        Spacer(Modifier.height(12.dp))
    }
}
