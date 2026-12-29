package cn.youpu.campus

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.util.UUID

private const val maxFeedbackLength = 1000
private val feedbackTypes = mapOf("bug" to "功能异常", "suggestion" to "改进建议", "other" to "其他")

internal class FeedbackDraft(val owner: String) {
    var content by mutableStateOf("")
    var category by mutableStateOf("bug")
    var busy by mutableStateOf(false)
        private set
    var sent by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    private var pending: JSONObject? = null
    val length get() = content.trim().let { it.codePointCount(0, it.length) }
    val invalid get() = length > maxFeedbackLength || '\u0000' in content
    val canSubmit get() = !busy && !sent && category in feedbackTypes && content.isNotBlank() && !invalid

    suspend fun submit(current: () -> String?, send: suspend (JSONObject) -> JSONObject) {
        if (!canSubmit || owner == GUEST || owner == previewOwner || current() != owner) return
        busy = true
        error = ""
        try {
            val text = content.trim()
            val body = pending?.takeIf { it.getString("category") == category && it.getString("content") == text }
                ?: JSONObject().put("requestId", UUID.randomUUID().toString())
                    .put("category", category).put("content", text)
                    .put("platform", "android").put("version", BuildConfig.VERSION_NAME)
            pending = body
            val id = send(body).getString("id")
            if (current() != owner) return
            require(UUID.fromString(id).toString().equals(id, ignoreCase = true))
            pending = null
            content = ""
            sent = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (current() != owner) return
            error = when ((e as? ApiError)?.status) {
                400 -> "请检查反馈内容和应用版本后重试。"
                401, 403 -> "请重新登录后提交反馈。"
                404 -> "反馈服务暂未开放，内容仍在此页。"
                409 -> {
                    pending = null
                    "提交编号冲突，请重试。"
                }
                429 -> "每个账号每小时可提交 5 条反馈，请稍后再试。"
                else -> "未能确认提交结果，可用原内容重试。"
            }
        } finally {
            busy = false
        }
    }
}

// 旋转屏幕时保留正文和重试编号，不写入系统保存状态。离开页面或换号即丢弃。
internal class FeedbackWorkspace : ViewModel() {
    var draft: FeedbackDraft? = null
}

@Composable
internal fun FeedbackScreen(model: CampusModel, owner: String, login: () -> Unit, back: () -> Unit) {
    AgentPage("问题反馈", back) {
        if (owner == GUEST || owner == previewOwner) {
            AgentGroup {
                Text("登录后即可提交反馈", style = MaterialTheme.typography.titleMedium)
                AgentCaption("遇到功能异常或有改进建议，都可以告诉我们。反馈仅管理员可见。")
                Button(login, Modifier.fillMaxWidth()) { Text("登录问小懂") }
            }
            return@AgentPage
        }
        val activity = LocalActivity.current as ComponentActivity
        val workspace = remember { ViewModelProvider(activity)[FeedbackWorkspace::class.java] }
        val draft = remember(owner) {
            workspace.draft?.takeIf { it.owner == owner } ?: FeedbackDraft(owner).also { workspace.draft = it }
        }
        DisposableEffect(draft) {
            onDispose {
                if (!activity.isChangingConfigurations && workspace.draft === draft) workspace.draft = null
            }
        }
        if (draft.sent) {
            AgentGroup {
                Text("反馈已收到", style = MaterialTheme.typography.titleMedium)
                AgentCaption("感谢你帮助我们改进问小懂。")
                Button(back, Modifier.fillMaxWidth()) { Text("完成") }
            }
            return@AgentPage
        }
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        AgentGroup {
            Text("反馈类型", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                feedbackTypes.forEach { (type, label) ->
                    FilterChip(draft.category == type, { draft.category = type; draft.error = "" }, label = { Text(label) }, enabled = !draft.busy)
                }
            }
            OutlinedTextField(draft.content, { draft.content = it; draft.error = "" }, Modifier.fillMaxWidth(),
                enabled = !draft.busy, minLines = 5, maxLines = 9, label = { Text("反馈内容") },
                placeholder = { Text(if (draft.category == "bug") "哪个页面出了问题？请写下操作步骤和实际结果。" else "你希望我们改进什么？") },
                isError = draft.invalid,
                supportingText = { Text(if ('\u0000' in draft.content) "内容包含无效字符，请修改后重试。" else "${draft.length} / $maxFeedbackLength") })
            AgentCaption("仅管理员可见。提交时附带安卓应用版本 ${BuildConfig.VERSION_NAME}，账号用于限次和去重。请勿填写密码、验证码或学号。")
            if (draft.error.isNotEmpty()) Text(draft.error, color = MaterialTheme.colorScheme.error)
            Button({
                focus.clearFocus()
                scope.launch {
                    draft.submit({ model.account?.owner }) { body ->
                        DeviceSession(model.getApplication()).request(owner, "feedback", "POST", body)
                    }
                }
            }, Modifier.fillMaxWidth(), enabled = draft.canSubmit) {
                Text(if (draft.busy) "正在提交…" else "提交反馈")
            }
        }
    }
}
