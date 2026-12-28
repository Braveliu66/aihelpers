package cn.youpu.campus

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

@Composable
internal fun CollectorChallenge(app: Application, owner: String, notice: String) {
    var stage by remember { mutableStateOf("waiting") }
    var hint by remember { mutableStateOf("") }
    var step by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    fun submit(value: String) {
        if (stage == "waiting") return
        code = ""
        stage = "waiting"
        pending = value
        refresh++
    }
    LaunchedEffect(refresh) {
        val session = DeviceSession(app)
        try {
            do {
                val body = JSONObject().put("notice", notice)
                pending?.let { body.put("step", step).put("answer", it) }
                pending = null
                val result = session.request(owner, "notices/collector", "POST", body)
                step = result.optString("step")
                hint = if (result.isNull("hint")) "" else result.optString("hint")
                stage = result.getString("state")
                if (stage == "waiting") delay(1200)
            } while (stage == "waiting")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            stage = "error"
        }
    }
    AgentGroup {
        Text("教务身份验证", style = MaterialTheme.typography.titleMedium)
        if (stage in setOf("selected", "code", "retry") && hint.isNotBlank()) Text(hint)
        when (stage) {
            "choose" -> {
                Text("请选择验证方式，确认校方显示的身份后再获取验证码。")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ submit("app") }) { Text("哈工大 APP") }
                    OutlinedButton({ submit("sms") }) { Text("短信") }
                }
            }
            "selected" -> Button({ submit("send") }) { Text("获取验证码") }
            "code", "retry" -> {
                if (stage == "retry") Text("验证码错误，请重新输入。", color = MaterialTheme.colorScheme.error)
                OutlinedTextField(code, { if (it.length <= 6 && it.all { c -> c in '0'..'9' }) code = it },
                    label = { Text("六位验证码") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                Row {
                    Button({ submit(code) }, enabled = code.length == 6) { Text("提交验证") }
                    if (stage == "retry") TextButton({ submit("send") }) { Text("重新获取") }
                }
            }
            "waiting" -> LinearProgressIndicator(Modifier.fillMaxWidth())
            "closed" -> Text("本次验证已结束，请在管理后台查看核验结果。")
            else -> {
                Text("无法获取当前验证步骤，请检查连接。")
                TextButton({ stage = "waiting"; refresh++ }) { Text("刷新状态") }
            }
        }
    }
}
