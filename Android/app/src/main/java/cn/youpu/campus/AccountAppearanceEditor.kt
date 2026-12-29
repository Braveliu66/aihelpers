package cn.youpu.campus

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AccountAvatar(profile: AccountAppearance, fallback: String, size: Int) {
    val photo = rememberAvatarImage(profile.avatar)
    val name = profile.nickname.trim()
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(size.dp).clip(CircleShape).background(colors.primaryContainer),
        contentAlignment = Alignment.Center) {
        when {
            photo != null -> Image(photo, "自定义头像", Modifier.fillMaxSize())
            name.isNotEmpty() -> Text(name.take(name.offsetByCodePoints(0, 1)), maxLines = 1,
                color = colors.onPrimaryContainer, fontWeight = FontWeight.Bold, fontSize = (size * .45f).sp)
            else -> Image(painterResource(R.drawable.wenxiaodong), "${fallback}的默认头像", Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun AccountAppearanceEditor(initial: AccountAppearance, fallback: String, temporary: Boolean, onDismiss: () -> Unit,
                                     onSave: suspend (AccountAppearance) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var reading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            reading = true
            error = null
            try {
                val photo = resolver.readAvatarThumbnail(uri)
                draft = draft.copy(avatar = photo)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "无法读取这张照片，请换一张试试。"
            } finally {
                reading = false
            }
        }
    }
    val ready = !reading && !saving
    val valid = validAccountNickname(draft.nickname.trim())
    val colors = MaterialTheme.colorScheme
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() }, containerColor = colors.surface,
        title = { Text("编辑头像和昵称") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    AccountAvatar(draft, fallback, 72)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        OutlinedButton({ picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            Modifier.mintPress(), enabled = ready) {
                            Text(if (reading) "读取中…" else if (draft.avatar.isEmpty()) "选择头像" else "更换头像")
                        }
                        if (draft.avatar.isNotEmpty()) TextButton({ draft = draft.copy(avatar = ""); error = null },
                            enabled = ready) { Text("恢复默认头像") }
                    }
                }
                OutlinedTextField(draft.nickname, { draft = draft.copy(nickname = it); error = null },
                    Modifier.fillMaxWidth(), enabled = !saving, singleLine = true, isError = !valid,
                    label = { Text("昵称") },
                    placeholder = { Text(fallback, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = {
                        if (draft.nickname.isNotEmpty()) IconButton({ draft = draft.copy(nickname = ""); error = null },
                            enabled = !saving) { Glyph(R.drawable.mint_x, "清空昵称") }
                    },
                    supportingText = { Text(if (valid) "最多 20 个字，留空使用默认名称" else "请输入 20 个字以内的单行昵称") })
                Text(if (temporary) "头像会居中裁剪。体验模式下仅在本次会话中显示。"
                    else "头像会居中裁剪。确认后上传昵称和头像缩略图。审核通过后用于校园发帖、评论、组队和交友。审核期间保留原署名，首次通过前显示「校园同学」。请勿填写姓名、学号或登录名。",
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = colors.error) }
            }
        }, confirmButton = {
            Button({
                saving = true
                error = null
                scope.launch {
                    try {
                        onSave(draft.copy(nickname = draft.nickname.trim()))
                        onDismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiError) {
                        error = if (e.status == 400) "请检查昵称和头像，避免填写本人身份信息。" else "资料可能已变化，请返回「我的」刷新后确认。"
                    } catch (_: Exception) {
                        error = "提交结果未知，请返回「我的」核对状态。"
                    } finally {
                        saving = false
                    }
                }
            }, Modifier.mintPress(), enabled = ready && valid) { Text(if (saving) "保存中…" else if (temporary) "保存" else "确认并提交审核") }
        }, dismissButton = { TextButton(onDismiss, enabled = !saving) { Text("取消") } })
}
