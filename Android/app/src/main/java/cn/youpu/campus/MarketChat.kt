package cn.youpu.campus

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import cn.youpu.campus.R.drawable as Art
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
internal fun MarketChat(pages: MarketPages, id: String) {
    val market = pages.market
    val thread = market.threads.find { it.id == id }
    if (thread == null) {
        MarketTop("交易对话", pages::back)
        Text(if (market.busy) "加载对话中…" else "联系已结束或暂时无法获取。")
        return
    }
    val messages = market.messages[id].orEmpty()
    val latest = messages.lastOrNull()
    val pending = thread.state == "pending"
    val accepted = thread.state == "accepted"
    val gone = thread.ended.isNotEmpty()
    fun read() = market.action(marketOp("read", "thread" to id, "lastId" to thread.lastId))
    LaunchedEffect(thread.lastId, latest?.id, thread.unread) {
        if (thread.unread > 0 && latest?.id == thread.lastId) read()
    }
    MarketTop(thread.peer.name, pages::back) { MarketPeerMenu(pages, thread.peer) }
    Text(thread.peer.identity, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
    if (accepted) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = marketGap, verticalAlignment = Alignment.CenterVertically) {
        if (thread.mode == "mute") Text("静默接收", fontSize = 13.sp)
        if (thread.visible) TextButton({
            val last = marketGroups(market.threads, 0)[thread.item]?.firstOrNull() ?: return@TextButton
            market.action(marketOp("finish", "item" to thread.item, "lastId" to last.lastId)) {
                pages.showEnded = false
                pages.expanded = ""
                pages.go("inbox")
            }
        }, enabled = !market.busy) { Text("结束聊天") }
        if (thread.unread > 0 && latest?.id != thread.lastId)
            TextButton({ read() }, enabled = !market.busy) { Text("标记已读") }
        if (!gone && thread.selling) MarketMenus("管理商品 ▾",
            listOf(if (thread.reserved) "取消预留" else "为对方预留", "标记售出", "下架")) {
            when (it) {
                "为对方预留" -> if (!thread.blocked)
                    market.action(marketOp("reserve", "item" to thread.item, "thread" to thread.id))
                "取消预留" -> market.action(marketOp("release", "item" to thread.item))
                "标记售出" -> pages.removal = thread.item to "sold"
                "下架" -> pages.removal = thread.item to "withdraw"
            }
        }
    }
    if (gone) {
        Text(if (thread.ended == "sold") "商品已售出" else "商品已下架", Modifier.padding(vertical = 8.dp))
    } else if (thread.title.isBlank()) {
        Text("商品暂不可见", Modifier.padding(vertical = 8.dp))
    } else {
        Surface({ pages.go("item/" + thread.item) }, Modifier.mintPress(), shape = marketRound) {
            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = marketGap) {
                if (thread.photo) MarketPhoto(market, thread.item, true, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
                Column(Modifier.weight(1f)) {
                    Text(thread.title, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("¥" + marketPrice(thread.price) + " · " + when {
                        thread.reservedHere -> "已为本次交易预留"
                        thread.reserved -> "已预留"
                        else -> "在售"
                    }, fontSize = 13.sp)
                }
                Glyph(Art.mint_chevron_right, "详情", MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(latest?.id) {
        if (messages.isNotEmpty()) scroll.scrollToItem(messages.lastIndex)
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, verticalArrangement = marketGap,
            contentPadding = PaddingValues(vertical = 14.dp)) {
            if (messages.isEmpty()) item { Text("本机暂无聊天记录", fontSize = 13.sp) }
            items(messages, key = { it.id }) { message ->
                Column(Modifier.fillMaxWidth(),
                    horizontalAlignment = if (message.mine) Alignment.End else Alignment.Start) {
                    Text(marketTime(message.at), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Surface(Modifier.widthIn(max = 282.dp).padding(top = 4.dp),
                        shape = if (message.mine) RoundedCornerShape(18.dp, 5.dp, 18.dp, 18.dp)
                            else RoundedCornerShape(5.dp, 18.dp, 18.dp, 18.dp),
                        color = if (message.mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                        Text(message.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                    }
                }
            }
        }
        when {
            thread.blocked || thread.mode == "block" -> Text("当前无法联系对方")
            pending && thread.selling -> Row(horizontalArrangement = marketGap) {
                OutlinedButton({ market.action(marketOp("ignore", "thread" to id)) { pages.back() } },
                    enabled = !market.busy) { Text("忽略") }
                Button({ market.action(marketOp("accept", "thread" to id)) },
                    enabled = !market.busy) { Text("接受并聊天") }
            }
            pending -> Text("联系申请已发送，等待卖家接受。")
            !accepted -> Text("联系申请已关闭")
            else -> ComposeMessage(market, thread, latest)
        }
    }
}

@Composable
private fun ComposeMessage(market: MarketState, thread: MarketThread, latest: MarketMessage?) {
    var text by remember { mutableStateOf("") }
    var offer by remember { mutableStateOf(false) }
    val enabled = !market.busy && !market.canRetry
    fun send(content: String, ok: () -> Unit = {}) =
        market.action(marketOp("send", "thread" to thread.id, "text" to content.trim())) { ok() }
    if (thread.ended.isEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = marketGap) {
        val invitation = latest?.takeIf { !it.mine && it.text.startsWith("面交邀请 · ") }
        if (invitation != null) {
            TextButton({ send("确认面交 · " + invitation.text.removePrefix("面交邀请 · ")) }, enabled = enabled) {
                Text("确认面交")
            }
            TextButton({ send("这个安排不方便，暂不接受面交邀请。") }, enabled = enabled) { Text("拒绝") }
        }
        TextButton({ offer = true }, enabled = enabled) { Text(if (invitation == null) "约面交" else "改约") }
        TextButton({ text = if (thread.selling) "今天方便面交吗？" else "价格可以优惠吗？" },
            enabled = enabled) { Text(if (thread.selling) "询问时间" else "询价") }
    }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, marketRound).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = marketGap) {
        MarketField("发消息", text, 1000, Modifier.weight(1f), lines = 3) { text = it }
        Button({
            val draft = text
            send(draft) { if (text == draft) text = "" }
        }, Modifier.mintPress(), enabled = enabled && text.isNotBlank(), contentPadding = PaddingValues(12.dp)) {
            Glyph(Art.mint_send, "发送", LocalContentColor.current, 19)
        }
    }
    if (offer && thread.ended.isEmpty()) MeetingDialog(enabled, { offer = false }) {
        offer = false
        send("面交邀请 · $it")
    }
}

@Composable
private fun MeetingDialog(enabled: Boolean, close: () -> Unit, invite: (String) -> Unit) {
    val context = LocalContext.current
    var time by remember { mutableStateOf(LocalDateTime.now(beijing).plusHours(1).withSecond(0).withNano(0)) }
    var place by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(close, title = { Text("约面交") }, text = {
        Column(verticalArrangement = marketGap) {
            Text("北京时间 · 建议在公共区域见面")
            TextButton({
                DatePickerDialog(context, { _, y, m, d ->
                    time = LocalDateTime.of(y, m + 1, d, time.hour, time.minute)
                }, time.year, time.monthValue - 1, time.dayOfMonth).show()
            }) { Text("日期　" + time.toLocalDate()) }
            TextButton({
                TimePickerDialog(context, { _, h, m -> time = time.withHour(h).withMinute(m) },
                    time.hour, time.minute, true).show()
            }) { Text("时间　" + time.format(DateTimeFormatter.ofPattern("HH:mm"))) }
            MarketField("面交地点", place, 80) { place = it }
            if (error) Text("请选择未来时间并填写地点", color = MaterialTheme.colorScheme.error)
        }
    }, dismissButton = { TextButton(close) { Text("取消") } }, confirmButton = {
        Button({
            val detail = marketMeeting(time, place, LocalDateTime.now(beijing))
            if (detail == null) error = true else invite(detail)
        }, enabled = enabled) { Text("发送邀请") }
    })
}
