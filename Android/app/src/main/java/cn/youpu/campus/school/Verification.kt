package cn.youpu.campus.school

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

enum class Method(val title: String, val channel: String) {
    APP("哈工大APP验证码", "哈工大 App"),
    SMS("短信验证码", "手机短信")
}

fun methodsFor(labels: List<String>) = labels.mapNotNull { label ->
    Method.entries.find { it.title == label }
}.distinct()

class IdentityHint(private val name: String, maskedPhone: String?) {
    private val phone = maskedPhone?.takeIf { it.matches(Regex("[0-9]{3}[*]{4}[0-9]{4}")) }

    fun display(method: Method) = if (method == Method.SMS && phone != null) {
        "$name（$phone）"
    } else name
}

@Composable
fun Verification(
    methods: List<Method>,
    identity: IdentityHint,
    busy: Boolean = false,
    error: String? = null,
    onLogin: ((Method) -> Unit)? = null,
    onBack: (() -> Unit)? = null
) {
    var selected by rememberSaveable(methods) { mutableStateOf<Method?>(null) }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp)
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack, enabled = !busy) { Text("‹  返回登录") }
        } else {
            Text("问小懂   /   校园认证", color = colors.primary, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(24.dp))
        Text("选择验证方式", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text("哈尔滨工业大学（威海）", color = colors.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (method in methods) {
                val active = selected == method
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = if (active) colors.primaryContainer else colors.surface,
                    border = BorderStroke(1.dp, if (active) colors.primary else colors.outlineVariant)
                ) {
                    Row(
                        Modifier.fillMaxWidth().selectable(active, enabled = !busy, role = Role.RadioButton) { selected = method }
                            .padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(method.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        RadioButton(selected = active, onClick = null)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        AnimatedContent(selected, label = "验证指引") { method ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (method != null) {
                    Text("用户名", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    Text(identity.display(method), style = MaterialTheme.typography.titleMedium)
                }
                Text(when {
                    methods.isEmpty() -> "暂未识别到可用方式，请查看校方认证页。"
                    onLogin != null -> "局域网联调使用虚构资料，不发送验证码。"
                    method == null -> "选择后查看操作步骤，不会自动发送验证码。"
                    else -> "请在校方认证页选择「${method.title}」，核对用户名后点「获取验证码」。在${method.channel}中查看验证码，回到校方页面填写并点「登录」。"
                }, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Spacer(Modifier.height(36.dp))
        if (onLogin != null) {
            error?.let { Text(it, color = colors.error) }
            Button(
                onClick = { selected?.let(onLogin) },
                enabled = selected in methods && !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
            ) { Text(if (busy) "正在连接…" else if (error != null) "重试登录" else "模拟登录") }
        } else {
            Text("界面预览 · 未连接学校，验证码只在校方页面输入",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
