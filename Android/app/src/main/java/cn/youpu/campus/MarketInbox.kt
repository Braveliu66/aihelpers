package cn.youpu.campus

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.ui.draw.rotate
import cn.youpu.campus.R.drawable as Art
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MarketPeerMenu(pages: MarketPages, person: MarketPerson) {
    val market = pages.market
    val mode = market.relations.find { it.peer.id == person.id }?.mode ?: "normal"
    var confirm by remember(person.id) { mutableStateOf("") }
    val choices = buildList {
        if (mode == "normal") add("屏蔽用户")
        if (mode != "block") add("拉黑")
        if (mode != "normal") add(if (mode == "block") "解除拉黑" else "解除屏蔽")
        add("举报用户")
    }
    MarketMenus("更多 ···", choices) {
        if (it == "举报用户") pages.report = "peer" to person.id else confirm = it
    }
    if (confirm.isNotEmpty()) {
        val next = when (confirm) {
            "屏蔽用户" -> "mute"
            "拉黑" -> "block"
            else -> "normal"
        }
        AlertDialog({ confirm = "" }, title = { Text(confirm + " · " + person.name) },
            text = {
                Column {
                    Text(when (next) {
                        "mute" -> "隐藏对方的商品和联系申请。消息仍可在屏蔽与黑名单中查看，不提醒，不计未读，不上移。对方不会收到屏蔽提示。"
                        "block" -> "双方将无法发送新消息或联系申请，已收到的聊天保留。"
                        else -> "不补发之前的消息提醒。对方设置的联系限制仍然有效。"
                    })
                    MarketDialogError(market)
                }
            },
            dismissButton = { TextButton({ confirm = "" }) { Text("取消") } },
            confirmButton = { Button({
                market.action(marketOp("relation", "peer" to person.id, "mode" to next)) {
                    confirm = ""
                    if (pages.page.startsWith("item/") && next == "mute") pages.back()
                }
            }, enabled = !market.busy) { Text("确认") } })
    }
}

@Composable
internal fun MarketRelations(pages: MarketPages) {
    val market = pages.market
    MarketTop("屏蔽与黑名单", pages::back)
    LazyColumn(verticalArrangement = marketGap) {
        items(market.relations, key = { it.peer.id }) { relation ->
            MarketPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(relation.peer.name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text(if (relation.mode == "mute") "已屏蔽" else "已拉黑")
                    MarketPeerMenu(pages, relation.peer)
                }
                market.threads.filter { it.peer.id == relation.peer.id && it.state != "closed" }.forEach { thread ->
                    TextButton({ pages.go("chat/" + thread.id) }) { Text(thread.heading + " ›") }
                }
            }
        }
        val unavailable = market.threads.filter { it.mode == "normal" && it.blocked && it.state == "accepted" }
        items(unavailable, key = { it.id }) { thread ->
            TextButton({ pages.go("chat/" + thread.id) }) { Text(thread.peer.name + " · 暂时无法联系 · 查看记录") }
        }
        if (market.relations.isEmpty() && unavailable.isEmpty()) item { Text("还没有设置联系限制") }
    }
}

@Composable
private fun ContactRow(pages: MarketPages, thread: MarketThread) {
    val preview = pages.market.messages[thread.id]?.lastOrNull()
    Row(Modifier.fillMaxWidth().mintPress().clickable { pages.go("chat/" + thread.id) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = marketGap) {
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center) {
            Text(thread.peer.name.take(1), fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(thread.peer.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(thread.peer.identity, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            Text(if (preview != null && preview.id == thread.lastId) preview.text else "查看对话",
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(marketTime(thread.lastAt).drop(5), fontSize = 12.sp)
            if (thread.unread > 0) Badge { Text(thread.unread.toString()) }
        }
    }
}

@Composable
private fun MessageGroup(pages: MarketPages, group: List<MarketThread>) {
    val first = group.first()
    val unread = group.sumOf { it.unread }
    val open = pages.expanded == first.item
    MarketPanel(Modifier.animateContentSize()) {
        Row(Modifier.fillMaxWidth().mintPress().clickable { pages.expanded = if (open) "" else first.item },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = marketGap) {
            MarketPhoto(pages.market, first.item, first.ended.isEmpty() && first.photo,
                Modifier.size(48.dp).clip(marketRound))
            Column(Modifier.weight(1f)) {
                Text(first.heading, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text((if (first.selling) "我卖的" else "我买的") + " · ${group.size} 人", fontSize = 13.sp)
            }
            if (unread > 0) Badge { Text(unread.toString()) }
            Box(Modifier.rotate(if (open) -90f else 90f)) {
                Glyph(Art.mint_chevron_right, if (open) "收起" else "展开", MaterialTheme.colorScheme.onSurfaceVariant, 17)
            }
        }
        if (open) group.forEach { thread ->
            HorizontalDivider()
            ContactRow(pages, thread)
        }
    }
}

@Composable
internal fun MarketInbox(pages: MarketPages) {
    val market = pages.market
    MarketTop("集市消息", pages::back) {
        TextButton({ pages.go("relations") }) { Text("屏蔽与黑名单") }
    }
    val tab = pages.tab
    val groups = marketGroups(market.threads, tab).values
    val (ended, active) = groups.partition { it.all { thread -> thread.folded } }
    val requests = market.threads.filter {
        it.visible && it.state == "pending" && when (tab) {
            1 -> !it.selling
            2 -> it.selling
            3 -> it.unread > 0
            else -> true
        }
    }
    LaunchedEffect(tab, active.firstOrNull()?.first()?.item) {
        if (pages.expanded == null && active.isNotEmpty()) pages.expanded = active.first().first().item
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = marketGap) {
        listOf("全部", "我买的", "我卖的", "未读").forEachIndexed { i, title ->
            SocialChoice(title, tab == i) { pages.tab = i; pages.expanded = null; pages.showEnded = false }
        }
    }
    var showRequests by remember { mutableStateOf(false) }
    LazyColumn(verticalArrangement = marketGap, contentPadding = PaddingValues(bottom = 16.dp)) {
        if (!market.schoolsReady) item { Text("部分消息服务暂不可用，稍后自动重试。", fontSize = 13.sp) }
        if (requests.isNotEmpty()) item {
            MarketPanel(Modifier.animateContentSize()) {
                TextButton({ showRequests = !showRequests }) {
                    Text("联系申请 · ${requests.size} " + if (showRequests) "⌃" else "⌄")
                }
                if (showRequests) requests.forEach { thread ->
                    Text((if (thread.selling) "待处理" else "等待卖家接受") + " · " + thread.title, fontSize = 13.sp)
                    ContactRow(pages, thread)
                }
            }
        }
        items(active, key = { it.first().item }) { MessageGroup(pages, it) }
        if (ended.isNotEmpty()) {
            item {
                TextButton({ pages.showEnded = !pages.showEnded }) {
                    Text("已结束聊天 · ${ended.size} 件 " + if (pages.showEnded) "⌃" else "⌄")
                }
            }
            if (pages.showEnded) items(ended, key = { it.first().item }) { MessageGroup(pages, it) }
        }
        if (requests.isEmpty() && groups.isEmpty()) item {
            Text(if (tab == 3) "没有未读消息" else "暂无相关对话", Modifier.padding(16.dp))
        }
    }
}
