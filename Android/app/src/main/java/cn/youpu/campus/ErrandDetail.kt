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

internal class ErrandChoice(
    val op: String, val label: String, val prompt: String, val target: String? = null,
    val expectedState: String? = null, val expectedFilled: Int? = null, val expectedName: String? = null
) {
    fun request(input: String = "") = JSONObject().apply {
        put("op", op)
        target?.let { put("target", it) }
        expectedState?.let { put("expectedState", it) }
        expectedFilled?.let { put("expectedFilled", it) }
        if (op == "apply") put("note", input.trim())
        if (op == "report") put("reason", input.trim())
    }
}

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
    val assignments = errandAssignments(job)
    val owner = job.optBoolean("mine")
    val filled = job.optInt("filled")
    val recheck = assignments.isNotEmpty() || (owner && job.str("state") == "open") || choice != null
    LaunchedEffect(recheck) {
        if (recheck) {
            while (true) {
                delay(15_000)
                if (h.detail != null && !h.busy && !h.sending) h.load(silent = true)
            }
        }
    }
    if (h.chat) {
        val peer = assignments.firstOrNull { it.id.orEmpty() == h.chatTarget && "message" in it.actions }
        if (peer != null) ErrandChat(h, job, peer.name)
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
                if ("stop" in actions) OutlinedButton({
                    choice = ErrandChoice("stop", "停止招募", "已有 $filled 人接单。停止招募后不再补位，已接单人可继续完成任务。",
                        expectedFilled = filled)
                }, width) { Text("提前停止招募") }
                if ("cancel" in actions && job.str("state") in listOf("open", "pending")) TextButton({
                    choice = ErrandChoice("cancel", "取消委托", "取消后不能再接单，尚未处理的申请将结束。", expectedState = job.str("state"))
                }) { Text("取消委托") }
                if (!job.optBoolean("mine")) TextButton({
                    choice = ErrandChoice("report", "举报委托", "请提供具体原因供管理员核查，避免填写私人信息。")
                }) { Text("举报委托") }
            }
        }
        items(assignments, key = { it.id ?: "single" }) { person ->
            AssignmentCard(h, person, owner) { choice = it }
        }
        if ("accept" in actions && !instant) {
            item { TeamHeading(if (applicants.isEmpty()) "暂无接单申请" else "待选申请 · ${applicants.size}") }
            items(applicants, key = { it.getString("id") }) { person ->
                val name = person.str("name")
                TeamPanel {
                    TeamHeading(name)
                    TeamSmall(person.str("note").ifBlank { "未填写留言" })
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button({ choice = ErrandChoice("accept", "选定接单人", "确认选择 $name 接单？名额用完时其他申请将自动结束。", person.getString("id")) }) {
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
            "stop" -> "stop" in actions && action.expectedFilled == filled
            "cancel" -> if (action.target == null) "cancel" in actions && action.expectedState == job.str("state")
                else assignments.any {
                    it.id == action.target && "cancel" in it.actions && it.progress == action.expectedState && it.name == action.expectedName
                }
            "submit", "complete" -> assignments.any { it.id == action.target && action.op in it.actions }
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
                h.send(action.request(input)) { choice = null }
            }, enabled = !h.sending && !h.busy && (action.op != "report" || input.isNotBlank())) { Text(action.label) }
        }, dismissButton = { TextButton({ choice = null }, enabled = !h.sending) { Text("返回") } })
    }
}

@Composable
private fun AssignmentCard(h: ErrandHub, person: ErrandAssignment, owner: Boolean, confirm: (ErrandChoice) -> Unit) {
    val name = person.name.ifBlank { "校园同学" }
    val width = Modifier.fillMaxWidth()
    TeamPanel {
        TeamSmall((if (owner) "接单人 · " else "我的接单 · ") + errandStates[person.progress].orEmpty())
        if (owner) {
            TeamHeading(name)
            if (person.note.isNotBlank()) TeamSmall("接单留言 · " + person.note)
        }
        if ("message" in person.actions) Button({ h.openChat(person.id) }, width) { Text("与 $name 沟通") }
        else if ("cancel" in person.actions) TeamSmall("对方的教务身份已失效，无法继续沟通或确认完成。")
        if ("submit" in person.actions) OutlinedButton({
            confirm(ErrandChoice("submit", "提请完成", "确认已完成你的部分？提交后由委托人核对。", person.id))
        }, width) { Text("提请完成") }
        if ("complete" in person.actions) OutlinedButton({
            confirm(ErrandChoice("complete", "确认完成", "确认 $name 已完成约定任务？确认后结束与这位同学的沟通。", person.id))
        }, width) { Text("确认完成") }
        if ("cancel" in person.actions) TextButton({
            val who = if (owner) "$name 的接单" else "你的接单"
            confirm(ErrandChoice("cancel", "取消接单", "确认取消$who？此操作不会取消其他人的接单。", person.id, person.progress, expectedName = person.name))
        }) { Text("取消接单") }
    }
}

@Composable
private fun ErrandChat(h: ErrandHub, job: JSONObject, name: String) {
    val messages = job.rows("messages")
    val c = MaterialTheme.colorScheme
    val scroll = rememberLazyListState()
    LaunchedEffect(messages.lastOrNull()?.str("id")) {
        if (messages.isNotEmpty() && (scroll.firstVisibleItemIndex == 0 || messages.last().optBoolean("mine"))) {
            scroll.scrollToItem(0)
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(h::closeChat, enabled = !h.sending) { Text("‹ 返回委托详情") }
        TeamHeading("与 " + name.ifBlank { "校园同学" } + " 沟通")
        TeamSmall("仅你和对方可见，最多显示最近 100 条。接单结束后关闭沟通。")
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
