package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

private class ErrandChoice(val op: String, val label: String, val prompt: String, val target: String? = null, val expectedState: String? = null)

@Composable
internal fun ErrandDetail(h: ErrandHub, job: JSONObject) {
    var choice by remember { mutableStateOf<ErrandChoice?>(null) }
    var now by remember(job) { mutableLongStateOf(nowTeam()) }
    val deadline = job.optLong("deadline")
    LaunchedEffect(job) {
        if (job.str("state") == "open" && deadline > now) {
            delay((deadline - now) * 1000)
            now = nowTeam()
        }
    }
    val actions = errandActions(job, now)
    val canMessage = "message" in actions
    val recheck = canMessage || "accept" in actions || choice != null
    LaunchedEffect(recheck) {
        if (recheck) {
            while (true) {
                delay(15_000)
                if (h.detail != null && !h.busy && !h.sending) h.load(silent = true)
            }
        }
    }
    if (canMessage && h.chat) {
        ErrandChat(h, job)
        return
    }
    val applied = job.optJSONObject("myApplication")
    val applicants = job.rows("applications").filter { it.str("state") == "pending" }
    val instant = job.optBoolean("instant")
    val width = Modifier.fillMaxWidth()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            TeamPanel(true) {
                ErrandSummary(job)
                HorizontalDivider()
                Text(job.str("body"))
                TeamSmall("报酬和商品款由双方自行结算，平台不代付。")
                if (job.str("reason").isNotBlank()) Text("退回原因 · " + job.str("reason"), color = MaterialTheme.colorScheme.error)
                if (job.str("state") == "open" && deadline <= now) TeamSmall("接单已截止，请刷新查看最新状态。")
                if (applied != null && applied.str("note").isNotBlank()) TeamSmall("我的申请 · " + applied.str("note"))
                if ("apply" in actions) {
                    val label = if (instant) "直接接单" else "申请接单"
                    Button({ choice = ErrandChoice("apply", label,
                        if (instant) "确认后直接接单，委托人将看到你的昵称及留言。请先核对费用和任务要求。"
                        else "委托人会看到你的昵称及留言，选中后才可在站内沟通。") }, width) { Text(label) }
                }
                if ("withdraw" in actions && applied != null) OutlinedButton({
                    choice = ErrandChoice("withdraw", "撤回申请", "撤回后，委托人将无法选择本次申请。", applied.getString("id"))
                }, width) { Text("撤回申请") }
                if (canMessage) {
                    if (job.optBoolean("mine")) {
                        job.rows("applications").firstOrNull { it.str("state") == "accepted" }
                            ?.str("note")?.takeIf { it.isNotBlank() }?.let { TeamSmall("接单留言 · $it") }
                    }
                    val size = job.rows("messages").size
                    Button({ h.chat = true }, width) { Text(if (size > 0) "站内沟通 · $size 条消息" else "站内沟通") }
                    if ("submit" in actions) OutlinedButton({
                        choice = ErrandChoice("submit", "提请完成", "确认已按约定完成任务？提交后由委托人核对。")
                    }, width) { Text("提请完成") }
                    if ("complete" in actions) OutlinedButton({
                        choice = ErrandChoice("complete", "确认完成", "请核对任务已完成。确认后结束站内沟通，平台不会扣款。")
                    }, width) { Text("确认完成") }
                    if (job.str("state") == "submitted" && !job.optBoolean("mine")) TeamSmall("已提请完成，等待委托人确认。")
                } else if (job.str("state") in listOf("active", "submitted") && "cancel" in actions) {
                    TeamSmall("对方的教务身份已失效，无法继续沟通或确认完成。")
                }
                if ("cancel" in actions) TextButton({
                    choice = ErrandChoice("cancel", "取消委托", "取消后不能继续接单或沟通，请先处理已约定的事项。", expectedState = job.str("state"))
                }) { Text("取消委托") }
                if (!job.optBoolean("mine")) TextButton({
                    choice = ErrandChoice("report", "举报委托", "请提供具体原因供管理员核查，避免填写私人信息。")
                }) { Text("举报委托") }
            }
        }
        if ("accept" in actions && !instant) {
            item { TeamHeading(if (applicants.isEmpty()) "暂无接单申请" else "待选申请 · ${applicants.size}") }
            items(applicants, key = { it.getString("id") }) { person ->
                val name = person.str("name")
                TeamPanel {
                    TeamHeading(name)
                    TeamSmall(person.str("note").ifBlank { "未填写留言" })
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button({ choice = ErrandChoice("accept", "选定接单人", "选定 $name 后，其他申请将自动结束。", person.getString("id")) }) {
                            Text("选这位同学")
                        }
                        TextButton({ choice = ErrandChoice("decline", "拒绝申请", "拒绝后，$name 将无法再次申请本次委托。", person.getString("id")) }) {
                            Text("拒绝")
                        }
                    }
                }
            }
        }
    }
    choice?.let { action ->
        val valid = when (action.op) {
            "accept", "decline" -> action.op in actions && applicants.any { it.str("id") == action.target }
            "withdraw" -> "withdraw" in actions && applied?.str("id") == action.target
            "cancel" -> "cancel" in actions && action.expectedState == job.str("state")
            "report" -> !job.optBoolean("mine")
            else -> action.op in actions
        }
        if (!valid) {
            SideEffect { choice = null }
            return@let
        }
        val limit = when (action.op) { "apply" -> 120; "report" -> 150; else -> 0 }
        var input by remember(action) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { if (!h.sending) choice = null }, title = { Text(action.label) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(action.prompt)
                if (limit > 0) OutlinedTextField(input, { if (it.length <= limit) input = it }, width,
                    enabled = !h.sending, maxLines = 4, label = { Text(if (action.op == "apply") "留言（选填）" else "举报原因") },
                    supportingText = { Text("${input.length} / $limit") })
                if (h.error.isNotBlank()) Text(h.error, color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton({
                val request = JSONObject().put("op", action.op)
                action.target?.let { request.put("target", it) }
                action.expectedState?.let { request.put("expectedState", it) }
                if (limit > 0) request.put(if (action.op == "apply") "note" else "reason", input.trim())
                h.send(request) { choice = null }
            }, enabled = !h.sending && !h.busy && (action.op != "report" || input.isNotBlank())) { Text(action.label) }
        }, dismissButton = { TextButton({ choice = null }, enabled = !h.sending) { Text("返回") } })
    }
}

@Composable
private fun ErrandChat(h: ErrandHub, job: JSONObject) {
    val messages = job.rows("messages")
    val c = MaterialTheme.colorScheme
    val scroll = rememberLazyListState()
    LaunchedEffect(messages.lastOrNull()?.str("id")) {
        if (messages.isNotEmpty() && (scroll.firstVisibleItemIndex == 0 || messages.last().optBoolean("mine"))) {
            scroll.scrollToItem(0)
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ h.chat = false }) { Text("‹ 返回委托详情") }
        TeamSmall("仅委托双方可见，最多显示最近 100 条。委托结束后关闭沟通。")
        LazyColumn(Modifier.weight(1f), state = scroll, reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (messages.isEmpty()) item { TeamSmall("还没有消息，可以先确认时间和交接地点。") }
            items(messages.asReversed(), key = { it.getString("id") }) { msg ->
                val own = msg.optBoolean("mine")
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (own) Alignment.End else Alignment.Start) {
                    TeamSmall((if (own) "我" else "对方") + " · " + teamTime(msg.optLong("created")))
                    Text(msg.str("body"), Modifier.widthIn(max = 280.dp)
                        .background(if (own) c.primaryContainer else c.surface, RoundedCornerShape(16.dp)).padding(12.dp),
                        color = if (own) c.onPrimaryContainer else c.onSurface)
                }
            }
        }
        Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(h.input, { if (it.length <= 500) h.input = it }, Modifier.weight(1f), enabled = !h.sending,
                maxLines = 4, placeholder = { Text("发送文字消息") }, shape = RoundedCornerShape(18.dp))
            Button(h::sendMessage, enabled = h.input.isNotBlank() && !h.sending) { Text("发送") }
        }
    }
}
