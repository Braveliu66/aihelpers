package cn.youpu.campus

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Volatile internal var activeChat: Pair<String, String>? = null

@Composable
internal fun VisibleChat(app: Application, owner: String, target: String) {
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(owner, target) {
        val chat = owner to target
        activeChat = chat
        val clear = scope.launch { safelyMessage(owner) { clearConversation(app, owner, target) } }
        onStopOrDispose {
            clear.cancel()
            if (activeChat === chat) activeChat = null
        }
    }
}

internal fun copyChatText(context: android.content.Context, text: String) {
    val clip = ClipData.newPlainText("消息", text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
internal fun ChatTime(at: Long) {
    Box(Modifier.fillMaxWidth().padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
        Text(friendDate(at), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    }
}

// 只在打开、本人发送或留在末尾时跟随；插入更早的记录交给 LazyColumn 的稳定 key 保持原位。
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.ChatTimeline(
    latest: Any?, mine: Boolean, lastIndex: Int,
    content: @Composable (LazyListState) -> Unit
) {
    val state = rememberLazyListState()
    val dragging by state.interactionSource.collectIsDraggedAsState()
    val keyboard = WindowInsets.isImeVisible
    var seen by remember { mutableStateOf<Any?>(null) }
    var follow by remember { mutableStateOf(true) }
    var unseen by remember { mutableStateOf(false) }
    LaunchedEffect(dragging, state.canScrollForward) {
        if (dragging) follow = false
        else if (!state.canScrollForward) { follow = true; unseen = false }
    }
    LaunchedEffect(latest, keyboard) {
        if (latest == null) { seen = null; unseen = false; return@LaunchedEffect }
        val outgoing = seen != latest && mine
        if (seen == null || outgoing || follow && !dragging) {
            state.requestScrollToItem(lastIndex + 1)
            follow = true
            unseen = false
        } else if (seen != latest) unseen = true
        seen = latest
    }
    Box(Modifier.fillMaxWidth().weight(1f)) {
        content(state)
        if (unseen) FilledTonalButton({
            state.requestScrollToItem(lastIndex + 1)
            follow = true
            unseen = false
        }, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { Text("有新消息  ↓") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatBubble(
    author: PublicAuthor, mine: Boolean, text: String, at: Long,
    recalled: Boolean, continuation: Boolean = false, showName: Boolean = false,
    initiator: Boolean = false, quote: String? = null, reply: (() -> Unit)? = null,
    report: (() -> Unit)? = null, recall: (() -> Unit)? = null,
    photo: (@Composable () -> Unit)? = null, openPhoto: (() -> Unit)? = null
) {
    val c = MaterialTheme.colorScheme
    if (recalled) {
        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
            Text(if (mine) "你撤回了一条消息" else "${author.name}撤回了一条消息",
                fontSize = 13.sp, color = c.onSurfaceVariant)
        }
        return
    }
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var canRecall by remember { mutableStateOf(false) }
    LaunchedEffect(menu, at, recall != null) {
        if (menu && recall != null) {
            val left = at + 120_000L - System.currentTimeMillis()
            canRecall = left > 0
            if (canRecall) delay(left)
        }
        canRecall = false
    }
    val shape = if (mine) RoundedCornerShape(17.dp, 5.dp, 17.dp, 17.dp)
        else RoundedCornerShape(5.dp, 17.dp, 17.dp, 17.dp)
    @Composable fun avatar() {
        if (continuation) Spacer(Modifier.size(36.dp))
        else if (mine && author.avatarVersion.isEmpty() && !showName)
            AccountAvatar(LocalAccountAppearance.current, "我", 36)
        else PublisherAvatar(author, 36)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val limit = (maxWidth * .75f).coerceAtMost((maxWidth - 44.dp).coerceAtLeast(0.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp,
            if (mine) Alignment.End else Alignment.Start)) {
            if (!mine) avatar()
            Column(Modifier.widthIn(max = limit), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                if (showName && !continuation) Row(Modifier.padding(bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(author.name, Modifier.weight(1f,fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = c.onSurfaceVariant, fontSize = 12.sp)
                    if (initiator) Text("发起者",Modifier.background(c.primaryContainer, RoundedCornerShape(6.dp))
                        .padding(horizontal = 5.dp), color = c.onPrimaryContainer, fontSize = 11.sp)
                }
                Box {
                    val bg = if (mine) c.primaryContainer else c.surface
                    Column(Modifier.clip(shape).background(bg).combinedClickable(
                        onClick = { if (openPhoto != null) openPhoto() else menu = true },
                        onLongClickLabel = "消息操作", onLongClick = { menu = true }
                    ).then(if (photo == null) Modifier.padding(horizontal = 12.dp, vertical = 8.dp) else Modifier)) {
                        if (quote != null) Text(quote, Modifier.padding(bottom = 5.dp), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = if (mine) c.onPrimaryContainer else c.onSurfaceVariant,
                            fontSize = 13.sp)
                        if (photo != null) photo() else Text(text, fontSize = 16.sp, lineHeight = 23.sp,
                            color = if (mine) c.onPrimaryContainer else c.onSurface)
                    }
                    DropdownMenu(menu, { menu = false }) {
                        if (openPhoto != null) DropdownMenuItem({ Text("查看图片") }, { menu = false; openPhoto() })
                        else DropdownMenuItem({ Text("复制") }, { menu = false; copyChatText(context, text) })
                        if (reply != null) DropdownMenuItem({ Text("回复") }, { menu = false; reply() })
                        if (canRecall && recall != null) DropdownMenuItem({ Text("撤回") }, { menu = false; confirm = true })
                        if (report != null) {
                            HorizontalDivider()
                            DropdownMenuItem({ Text("举报", color = c.error) }, { menu = false; report() })
                        }
                    }
                }
            }
            if (mine) avatar()
        }
    }
    if (confirm && recall != null) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("撤回这条消息？") },
        text = { Text("已查看或保存在旧版设备上的内容可能仍然可见。") },
        confirmButton = { TextButton({ confirm = false; recall() }) { Text("撤回") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}

@Composable
internal fun ChatInput(value: String, change: (String) -> Unit, hint: String, enabled: Boolean,
                       sendEnabled: Boolean, send: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(c.surface.copy(alpha = .94f), RoundedCornerShape(26.dp))
        .border(1.dp, c.outlineVariant, RoundedCornerShape(26.dp)).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.text.BasicTextField(value, change, Modifier.weight(1f).padding(vertical = 12.dp),
            enabled = enabled, maxLines = 4, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.primary),
            decorationBox = { field -> Box { if (value.isEmpty()) Text(hint, color = c.onSurfaceVariant); field() } })
        FilledIconButton(send, Modifier.mintPress(), enabled = enabled && sendEnabled && value.isNotBlank()) {
            Glyph(R.drawable.mint_send, "发送", LocalContentColor.current)
        }
    }
}
