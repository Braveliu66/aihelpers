package cn.youpu.campus

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun PublisherChoice(orgs: Map<String,String>, selected: String, change: (String)->Unit) {
    Text("发布身份", style = MaterialTheme.typography.titleSmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected.isEmpty(), { change("") }, label = { Text("个人") })
        orgs.forEach { (id,name) ->
            FilterChip(selected == id, { change(id) }, label = { Text(name) })
        }
    }
}

@Composable
internal fun OrganizationAvatar(avatar: String, name: String, size: Int) {
    val image = rememberAvatarImage(avatar)
    Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center) {
        if (image == null) Text(name.take(1), color = MaterialTheme.colorScheme.onPrimaryContainer)
        else Image(image, "组织头像", Modifier.fillMaxSize())
    }
}

@Composable
internal fun OrganizationScreen(app: Application, owner: String, back: () -> Unit) {
    val session = remember(owner) { DeviceSession(app) }
    val scope = rememberCoroutineScope()
    val endpoint = "campus/events/organizations"
    var items by remember { mutableStateOf(emptyList<JSONObject>()) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var avatar by remember { mutableStateOf("") }
    var intro by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                message = when(e.status) {
                    401 -> "请重新登录后再认证。"
                    403 -> "请先使用威海校区教务账号直接登录。"
                    404 -> "邀请码无效、已使用或已过期，请联系管理员。"
                    409 -> "组织或账号状态已变化，请重新进入查看。"
                    else -> "未能完成认证，请检查邀请码和组织资料。"
                }
            } catch (_: Exception) {
                message = "操作未完成，请检查网络后重试。"
            } finally {
                busy = false
            }
        }
    }
    fun reset() {
        code = ""
        name = ""
        avatar = ""
        intro = ""
        message = ""
    }
    LaunchedEffect(owner) { runAction { items = session.request(owner,endpoint).rows("items") } }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) runAction { avatar = app.contentResolver.readAvatarThumbnail(uri) }
    }
    AgentPage("组织认证",back) {
        items.forEach { org ->
            AgentGroup {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OrganizationAvatar(org.optString("avatar"),org.getString("name"),48)
                    Column {
                        Text(org.getString("name"), style = MaterialTheme.typography.titleMedium)
                        Text("已认证", color = MaterialTheme.colorScheme.primary)
                    }
                }
                org.optString("intro").takeIf { it.isNotEmpty() }?.let { AgentCaption(it) }
            }
        }
        AgentGroup {
            if (name.isEmpty()) {
                Text("使用邀请码认证", style = MaterialTheme.typography.titleMedium)
                AgentCaption("向管理员领取邀请码。认证后可用组织身份直接发布活动、经验、求助、组队、分享和闲置，个人昵称和头像保持不变。")
                OutlinedTextField(code, { code = it.trim().take(64) }, Modifier.fillMaxWidth(),
                    enabled = !busy, label = { Text("组织邀请码") }, singleLine = true)
                Button({ runAction {
                    name = session.request(owner,endpoint,"POST",JSONObject().put("op","check").put("code",code)).getString("name")
                } }, Modifier.fillMaxWidth(), enabled = !busy && code.isNotEmpty()) { Text("下一步") }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OrganizationAvatar(avatar,name,56)
                    Column {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        TextButton({ picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }, enabled = !busy) {
                            Text(if (avatar.isEmpty()) "选择组织头像" else "更换组织头像")
                        }
                    }
                }
                OutlinedTextField(intro, { intro = it.take(240) }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("组织简介（选填）") }, minLines = 3)
                AgentCaption("以上信息用于公开署名。确认后邀请码失效，组织交接或撤销请联系管理员。")
                Button({ runAction {
                    val result = session.request(owner,endpoint,"POST",JSONObject().put("op","claim")
                        .put("code",code).put("intro",intro).put("avatar",avatar))
                    items = items + result.put("intro",intro.trim()).put("avatar",avatar)
                    reset()
                    message = "认证成功，发布校园内容时可选择组织身份。"
                } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("确认认证") }
                TextButton(::reset, enabled = !busy) { Text("更换邀请码") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
        }
    }
}
