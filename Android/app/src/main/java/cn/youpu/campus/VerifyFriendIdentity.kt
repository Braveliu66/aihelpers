package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun VerifyFriendIdentity(model: CampusModel, onRevoked: () -> Unit = {}) {
    val owner = model.account?.owner ?: return
    if (model.preview) return
    val client = remember(owner) { DeviceSession(model.getApplication()) }
    val scope = rememberCoroutineScope()
    var show by remember(owner) { mutableStateOf(false) }
    var busy by remember(owner) { mutableStateOf(false) }
    var status by remember(owner) { mutableStateOf<JSONObject?>(null) }
    var message by remember(owner) { mutableStateOf("") }
    fun check(allow: Boolean? = null) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val body = allow?.let { JSONObject().put("authorized", it) }
                if (allow == true && model.academic) {
                    model.verificationSession(owner)?.let { (student, key) ->
                        body?.put("student", student)?.put("deviceKey", key)
                    }
                }
                val data = client.request(owner, "school/profile/verification",
                    if (allow == null) "GET" else "PUT", body)
                status = data
                if (allow == false) onRevoked()
                message = when {
                    allow == false -> "已撤销授权并清除学籍核验结果。"
                    data.optBoolean("pending") -> "等待核验，请稍后查看状态。若会话已失效，请先在教务入口恢复登录。"
                    data.optBoolean("verified") -> "已核验本校在读 · " +
                        if (data.optString("gender") == "female") "女" else "男"
                    !data.optBoolean("bound") -> "请先使用本校教务账号登录或完成有效绑定。"
                    else -> "暂无有效核验结果，请检查教务连接和在读状态。"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = null
                message = "未能确认核验状态，请检查连接后重试。"
            } finally {
                busy = false
            }
        }
    }
    OutlinedButton({ show = true; check() }, Modifier.fillMaxWidth().heightIn(min = 48.dp).mintPress(), enabled = !busy) {
        Glyph(R.drawable.mint_graduation_cap)
        Spacer(Modifier.width(8.dp))
        Text("教务个人资料 · 在读核验")
    }
    if (!show) return
    AlertDialog(
        onDismissRequest = { show = false },
        containerColor = MaterialTheme.colorScheme.surface,
        icon = { Glyph(R.drawable.mint_shield_check, size = 26) },
        title = { Text("核验教务个人资料") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy || model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(message)
                if (model.academic) model.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("仅本次允许教务服务在 15 分钟内核对学号，保存性别、在读状态、年级和学院用于本校交友核验。核验结果最长有效 180 天。临时组队仅使用在读状态、年级和学院。可随时在此撤销。")
                Text("报名后匹配对象将看到教务性别和在读认证。性别不可修改，年级与学院由你选择是否展示。")
                Text(if (model.academic) "使用学号与设备密钥定位已有教务会话。补验不会提交密码、重新登录或同步课表。"
                    else "需已绑定本人教务账号，等待已启用的教务采集服务使用现有会话补验。")
                if (status?.optBoolean("bound") == true) {
                    Button({ check(true) }, Modifier.fillMaxWidth().mintPress(), enabled = !busy && !model.busy) {
                        Text("授权并核验一次")
                    }
                }
                if (status?.optBoolean("authorized") == true) {
                    TextButton({ check(false) }, enabled = !busy) { Text("撤销并清除核验结果", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton({ check() }, enabled = !busy) { Text("查看核验状态") } },
        dismissButton = { TextButton({ show = false }) { Text("关闭") } }
    )
}
