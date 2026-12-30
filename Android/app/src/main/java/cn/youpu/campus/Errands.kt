package cn.youpu.campus

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import org.json.JSONObject

@Composable
internal fun ErrandsScreen(app: Application, owner: String, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val h = remember(owner) {
        val api = DeviceSession(app)
        ErrandHub(scope) { path, body ->
            if (body == null) api.request(owner, path) else api.request(owner, path, "POST", body)
        }
    }
    fun back() {
        if (!h.sending) {
            when {
                h.chat -> h.closeChat()
                h.page == "大厅" -> close()
                else -> h.back()
            }
        }
    }
    BackHandler { back() }
    LifecycleStartEffect(h) {
        h.load()
        onStopOrDispose { h.lock() }
    }
    val hallScroll = rememberLazyListState()
    val mineScroll = rememberLazyListState()
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding().imePadding()
        .wrapContentWidth().widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 12.dp).mintEnter(h.page)) {
        val title = when (h.page) {
            "大厅" -> "任务委托"
            "我的" -> "我的委托"
            "详情" -> if (h.chat) "站内沟通" else "委托详情"
            else -> h.page
        }
        MintTopBar(title, ::back) {
            if (h.page == "大厅") TextButton({ h.open("我的") }) { Text("我的委托") }
            if (h.page != "发布委托") TextButton({ h.load() }, enabled = !h.busy && !h.sending) { Text("刷新") }
        }
        if (h.busy || h.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (h.notice.isNotBlank()) Text(h.notice, Modifier.padding(8.dp), color = c.primary)
        if (h.error.isNotBlank()) Text(h.error, Modifier.padding(8.dp), color = c.error)
        when (h.page) {
            "大厅" -> ErrandList(h, hallScroll, false)
            "我的" -> ErrandList(h, mineScroll, true)
            "发布委托" -> ErrandForm(h)
            else -> h.detail?.let { ErrandDetail(h, it) }
        }
    }
}

internal val errandStates = mapOf(
    "pending" to "审核中", "rejected" to "已退回", "open" to "待接单", "active" to "进行中",
    "submitted" to "待确认完成", "done" to "已完成", "cancelled" to "已取消", "removed" to "已下架", "expired" to "已截止"
)

@Composable
internal fun ErrandSummary(job: JSONObject) {
    val c = MaterialTheme.colorScheme
    val fee = job.optInt("reward")
    val capacity = job.optInt("capacity", 1)
    val filled = job.optInt("filled", if (job.str("state") in listOf("active", "submitted", "done")) 1 else 0)
    val application = job.optJSONObject("myApplication")
    val state = when (application?.str("state")) {
        "accepted" -> errandStates[application.str("progress")]
        "withdrawn" -> "已撤回"
        "declined" -> "未选中"
        "pending" -> if (job.str("state") == "open") "等待选人" else null
        else -> null
    } ?: errandStates[job.str("state")].orEmpty()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(job.str("category"), color = c.primary, fontWeight = FontWeight.Bold)
        Text(state, Modifier.background(c.tertiaryContainer, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp), color = c.onTertiaryContainer, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        Text("已接 $filled / $capacity 人", color = c.primary, fontWeight = FontWeight.Bold)
    }
    TeamHeading(job.str("title"))
    val finalCount = filled.takeIf { job.str("state") in listOf("active", "submitted", "done", "cancelled") }
    Text(errandPay(fee, capacity, finalCount), color = c.primary, fontWeight = FontWeight.Bold)
    TeamSmall(job.str("area") + " · " + teamTime(job.optLong("deadline")) + " 接单截止")
    if (job.str("category") == "代购") Text("整单商品款上限 " + errandPrice(job.optInt("budget")), fontSize = 14.sp)
    val mode = if (job.optBoolean("instant")) "先到先接" else "发布者选人"
    TeamSmall("委托人 " + job.str("owner") + "  ·  " + mode)
}

@Composable
private fun ErrandList(h: ErrandHub, scroll: LazyListState, mine: Boolean) {
    val all = h.items ?: return
    val list = if (mine) all.filter { it.optBoolean("mine") == (h.mineTab == "我发布的") }
        else all.filter { h.category == "全部" || it.str("category") == h.category }
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = scroll, verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                if (mine) TeamChoices(listOf("我发布的", "我申请的"), h.mineTab) { h.mineTab = it }
                else TeamPanel(true) {
                    TeamHeading("看看同学需要什么帮助")
                    TeamSmall("接单后在站内沟通。费用由双方自行结算，平台不代付。")
                    TeamChoices(listOf("全部") + errandHints.keys, h.category) { h.category = it }
                }
            }
            if (list.isEmpty()) item {
                TeamPanel {
                    TeamHeading(when {
                        !mine -> "暂时没有可接的委托"
                        h.mineTab == "我发布的" -> "你还没有发布委托"
                        else -> "你还没有申请过委托"
                    })
                    TeamSmall(if (mine && h.mineTab == "我申请的") "回大厅看看有哪些任务适合你。" else "有事需要帮忙时，可以在这里发布委托。")
                }
            }
            items(list, key = { it.str("id") }) { job ->
                Box(Modifier.animateItem().clip(RoundedCornerShape(22.dp)).clickable(onClickLabel = "查看委托详情") {
                    h.open("详情", job.getString("id"))
                }) {
                    TeamPanel {
                        ErrandSummary(job)
                        if (job.str("reason").isNotBlank()) Text("退回原因 · " + job.str("reason"), color = c.error)
                    }
                }
            }
            if (all.size >= 100) item { TeamSmall("仅展示最近 100 条中的匹配结果") }
        }
        ExtendedFloatingActionButton({ h.open("发布委托") }, Modifier.align(Alignment.BottomEnd).padding(16.dp),
            containerColor = c.primary, contentColor = c.onPrimary) { Text("＋ 发布委托", fontWeight = FontWeight.Bold) }
    }
}
