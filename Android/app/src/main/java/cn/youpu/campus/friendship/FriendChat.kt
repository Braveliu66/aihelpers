package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.util.UUID

@Composable
internal fun FriendList(vm: FriendshipViewModel, open: (String)->Unit) {
    val updates by vm.updates.collectAsState()
    var items by remember { mutableStateOf<List<JSONObject>?>(null) }
    LaunchedEffect(updates) {
        try { items = vm.repo.request("conversations").rows("items") }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { items = null; vm.error = friendError(e) }
    }
    if (items == null && vm.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (items?.isEmpty() == true) FriendPanel(accent = true) {
        FriendTitle("慢慢认识一个人", R.drawable.mint_users_round)
        FriendHint("双方都点「想认识」后，聊天会出现在这里。")
    }
    items?.forEach { item ->
        FriendPanel {
            FriendIdentity(item.obj("peer"))
            val tags = buildList {
                if (item.field("friendship") == "accepted") add("好友")
                if (item.field("partner") == "accepted") add("长期搭子")
            }
            if (tags.isNotEmpty()) FriendHint(tags.joinToString(" · "))
            FriendLink("进入聊天 · ${item.optInt("unread")} 条未读", R.drawable.mint_message_circle) { open(item.getString("id")) }
        }
    }
}

@Composable
private fun LocalFriendMessages(messages: List<MarketMessage>) {
    FriendTitle("聊天记录", R.drawable.mint_messages_square)
    FriendHint("聊天仅保存在本机，未收取正文最多中转 72 小时。")
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        messages.forEach { message ->
            val colors = MaterialTheme.colorScheme
            val edge = 5.dp
            val radius = 17.dp
            val shape = if (message.mine) RoundedCornerShape(radius, radius, edge, radius)
                else RoundedCornerShape(radius, radius, radius, edge)
            Column(Modifier.align(if (message.mine) Alignment.End else Alignment.Start).widthIn(max = 265.dp)
                .background(if (message.mine) colors.primaryContainer else colors.background, shape)
                .padding(horizontal = 13.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(message.text)
                Text(friendDate(message.at), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
    LaunchedEffect(messages.size) { scroll.scrollTo(scroll.maxValue) }
}

@Composable
internal fun FriendChat(vm: FriendshipViewModel, thread: String, journal: JournalSession, leave: ()->Unit) {
    val updates by vm.updates.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    var conversation by remember { mutableStateOf<JSONObject?>(null) }
    var messages by remember { mutableStateOf(listOf<MarketMessage>()) }
    var text by remember { mutableStateOf("") }
    var fromOpener by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf<JSONObject?>(null) }
    var close by remember { mutableStateOf(false) }
    DisposableEffect(thread) {
        vm.inThread = thread
        onDispose { vm.inThread = null }
    }
    val started = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(thread,updates,revision,started) {
        if (!started) { conversation = null; return@LaunchedEffect }
        try {
            // 仅在刚从在线好友列表进入的会话中预览本机记录，好友卡和发信仍等本次核验。
            messages = vm.repo.history(thread)
            val item = vm.repo.request("conversations").rows("items").find { it.field("id") == thread }
            if (fromOpener && (item == null || text !in friendOpeners(item))) {
                text = ""
                fromOpener = false
            }
            conversation = item
            if (item == null) { messages = emptyList(); vm.error = "会话已结束。"; return@LaunchedEffect }
            pending = vm.repo.unsent(thread)
            if (vm.visible && item.optInt("unread") > 0) messages.lastOrNull { !it.mine && it.clientId.isNotBlank() }?.let {
                vm.repo.request("relationships/$thread","PUT",friendJson("action" to "read","lastId" to it.id))
                vm.refresh()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            conversation = null
            if (e is ApiError && e.status in setOf(401,403,404)) {
                messages = emptyList()
                if (e.status == 401) vm.revokeAccess()
            }
            vm.error = friendError(e)
        }
    }
    val c = conversation
    if (c == null) {
        if (messages.isNotEmpty()) FriendPanel { LocalFriendMessages(messages) }
        else if (vm.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val peer = c.getJSONObject("peer")
    val activities = c.rows("commonActivities").associate { it.getString("id") to it.getString("name") }
    FriendPanel(accent = true) {
        FriendIdentity(peer)
        if (c.field("weeklyAnswer").isNotBlank()) {
            FriendHint(c.field("weeklyQuestion"))
            Text(c.field("weeklyAnswer"))
        }
        if (activities.isNotEmpty()) OutlinedButton({ edit = JSONObject() }, Modifier.fillMaxWidth().mintPress()) {
            Glyph(R.drawable.mint_calendar_days, size = 18)
            Spacer(Modifier.width(8.dp))
            Text("邀请一起活动")
        }
    }
    c.rows("invitations").forEach { invite -> key(invite.getString("id")) {
        InvitationCard(vm,invite,activities[invite.field("activity")].orEmpty(),journal,
            { edit = invite },{ revision++ })
    } }
    edit?.let { invite ->
        InvitationEditor(vm,thread,activities,invite) { edit = null; revision++ }
    }
    FriendPanel {
        LocalFriendMessages(messages)
        val draft = pending
        if (draft == null) {
            if (text.isEmpty() && messages.isEmpty() && c.optInt("unread") == 0) {
                FriendHint("不知道怎么开口？点选后可以编辑，由你决定是否发送。")
                friendOpeners(c).forEach { suggestion ->
                    FriendLink(suggestion) { text = suggestion; fromOpener = true }
                }
            }
            FriendInput("消息",text,1000) { text = it; fromOpener = false }
        }
        else {
            Text("上次发送结果未确认 · $draft")
            TextButton({ vm.execute { vm.repo.discard(thread); pending = null; text = "" } }) { Text("放弃重试") }
        }
        val outgoing = draft ?: text.trim()
        Button({ vm.execute {
            try {
                vm.repo.send(thread,outgoing)
                if (text.trim() == outgoing) text = ""
            } finally { revision++ }
        } }, Modifier.fillMaxWidth().mintPress(), enabled = !vm.busy && outgoing.isNotBlank()) {
            Glyph(R.drawable.mint_send, tint = LocalContentColor.current, size = 18)
            Spacer(Modifier.width(8.dp))
            Text(if (draft == null) "发送" else "按原编号重试")
        }
    }
    FriendPanel {
        FriendTitle("保持联系", R.drawable.mint_users_round)
        mapOf("friendship" to "好友","partner" to "长期搭子").forEach { (kind,label) ->
            fun request(action: String) = vm.execute {
                vm.repo.request("relationships/$thread","PUT",friendJson("action" to action,"kind" to kind))
                revision++
            }
            when(c.field(kind)) {
                "sent" -> FriendHint("等待对方接受$label 申请")
                "accepted" -> Text("已成为$label")
                "received" -> Row {
                    TextButton({ request("accept") }) { Text("接受$label 申请") }
                    TextButton({ request("decline") }) { Text("拒绝") }
                }
                else -> TextButton({ request("request") }) { Text("申请成为$label") }
            }
        }
        TextButton({ close = true }) { Text("解除关系并结束聊天", color = MaterialTheme.colorScheme.error) }
    }
    if (close) AlertDialog(containerColor = MaterialTheme.colorScheme.surface, onDismissRequest = { close = false },text = { Text("结束与对方的所有关系？之后无法继续发送消息。") },
        confirmButton = { Button({ vm.execute {
            vm.repo.request("relationships/$thread","PUT",friendJson("action" to "close")); leave()
        } }) { Text("结束") } }, dismissButton = { TextButton({ close = false }) { Text("取消") } })
    FriendSafety(vm,peer.getString("id"),thread,leave)
}

@Composable
private fun InvitationCard(vm: FriendshipViewModel, invite: JSONObject, name: String, journal: JournalSession, edit: ()->Unit, refresh: ()->Unit) {
    val id = invite.getString("id")
    val at = invite.getLong("at")
    val end = invite.getLong("end")
    val place = invite.getString("place")
    val time = friendDate(at) + " — " + friendDate(end)
    fun respond(action: String) = vm.execute {
        vm.repo.request("invitations/$id","PUT",friendJson("revision" to invite.getInt("revision"),"action" to action))
        refresh()
    }
    FriendPanel {
        FriendTitle("活动邀约 · $name", R.drawable.mint_calendar_days)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Glyph(R.drawable.mint_clock_3, size = 17)
            Text(time)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Glyph(R.drawable.mint_map_pin, size = 17)
            Text(place)
        }
        when (invite.getString("state")) {
            "accepted" -> {
                Text("双方已确认")
                var label by remember(invite.optInt("revision")) { mutableStateOf("添加到我的待办") }
                if (end > System.currentTimeMillis()) OutlinedButton({
                    journal.write({
                        importInvitation(id,"$name · $time · $place",Instant.ofEpochMilli(at).atZone(campusZone).toLocalDate())
                    }) { label = if (it) "已加入待办" else "已添加过，请在待办中核对时间" }
                },enabled = !journal.writing) { Text(label) }
            }
            "declined" -> FriendHint("已拒绝")
            else -> if (at <= System.currentTimeMillis()) FriendHint("邀约已过期") else if (invite.optBoolean("mine")) {
                FriendHint("等待对方确认")
            } else Row {
                TextButton({ respond("decline") }) { Text("拒绝") }
                Button({ respond("accept") }) { Text("接受") }
            }
        }
        if (at > System.currentTimeMillis() && invite.field("state") != "declined") TextButton(edit) { Text("修改后重新确认") }
    }
}

internal fun inviteMillis(date: String, time: String) = runCatching {
    LocalDateTime.parse("${date}T$time").atZone(campusZone).toInstant().toEpochMilli()
}.getOrNull()

@Composable
private fun InvitationEditor(vm: FriendshipViewModel, thread: String, names: Map<String,String>, invite: JSONObject, done: ()->Unit) {
    val editing = invite.has("id")
    val id = remember { if (editing) invite.getString("id") else UUID.randomUUID().toString() }
    val day = LocalDate.now(campusZone).plusDays(1)
    var date by remember { mutableStateOf(if (editing) friendDate(invite.getLong("at"),"yyyy-MM-dd") else day.toString()) }
    var begin by remember { mutableStateOf(if (editing) friendDate(invite.getLong("at"),"HH:mm") else "15:00") }
    var finish by remember { mutableStateOf(if (editing) friendDate(invite.getLong("end"),"HH:mm") else "16:30") }
    var place by remember { mutableStateOf(invite.field("place")) }
    var activity by remember { mutableStateOf(invite.field("activity",names.keys.firstOrNull().orEmpty())) }
    val at = inviteMillis(date,begin) ?: 0
    val end = inviteMillis(date,finish) ?: 0
    val valid = activity.isNotBlank() && at > System.currentTimeMillis() && end > at && place.isNotBlank()
    AlertDialog(containerColor = MaterialTheme.colorScheme.surface, onDismissRequest = done,title = { FriendTitle("活动邀约") },text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editing) Text(names[activity].orEmpty()) else FriendChips(names,listOf(activity)) { activity = it }
            FriendInput("北京日期 YYYY-MM-DD",date,10) { date = it }
            FriendInput("开始 HH:mm",begin,5) { begin = it }
            FriendInput("结束 HH:mm",finish,5) { finish = it }
            FriendInput("建议校内公共场所",place,100) { place = it }
            FriendHint("请填写未来的同日时段。修改需对方再次确认，已添加的待办需手动调整。")
        }
    },confirmButton = {
        Button({ vm.execute {
            val body = friendJson("at" to at,"end" to end,"place" to place.trim())
            if (editing) vm.repo.request("invitations/$id","PUT",body.put("revision",invite.getInt("revision")).put("action","edit"))
            else vm.repo.request("invitations","POST",body.put("id",id).put("thread",thread).put("activity",activity))
            done()
        } },enabled = !vm.busy && valid) { Text("发送邀约") }
    },dismissButton = { TextButton(done) { Text("取消") } })
}
