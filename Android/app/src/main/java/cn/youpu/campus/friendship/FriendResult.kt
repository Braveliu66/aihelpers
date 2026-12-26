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
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import kotlinx.coroutines.delay

private val resultStates = mapOf("ready" to "待确认","matched" to "已互选","expired" to "已结束",
    "empty" to "未匹配","computing" to "计算中","none" to "暂无结果")

@Composable
internal fun FriendHistory(vm: FriendshipViewModel, open: (String)->Unit) {
    var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
    LaunchedEffect(Unit) {
        try { rows = vm.repo.request("history").rows("items") }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { vm.error = friendError(e) }
    }
    if (rows == null && vm.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (rows?.isEmpty() == true) FriendPanel(accent = true) {
        FriendTitle("暂无匹配记录", R.drawable.mint_calendar_days)
        FriendHint("报名后，可在这里回顾每一周。")
    }
    rows?.forEach { item ->
        FriendPanel {
            val state = item.field("state")
            val label = item.field("roundId") + " · " + (resultStates[state] ?: "已结束")
            if (state in setOf("ready","matched") && item.has("matchId")) FriendLink(label, R.drawable.mint_calendar_days) { open(item.getString("roundId")) }
            else Text(label)
            friendModes[item.field("resultMode")]?.let { FriendHint(it) }
        }
    }
}

@Composable
internal fun FriendResult(vm: FriendshipViewModel, round: String, chat: (String)->Unit) {
    var result by remember { mutableStateOf<JSONObject?>(null) }
    val updates by vm.updates.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(updates,revision) {
        try { result = vm.repo.request("rounds/$round/result") }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { result = null; vm.error = friendError(e) }
    }
    LaunchedEffect(result) {
        val card = result ?: return@LaunchedEffect
        if (card.field("state") == "ready") {
            delay((card.getLong("decisionUntil") - vm.serverNow()).coerceAtLeast(0L))
            result = friendJson("state" to "expired")
            vm.execute { vm.refresh() }
        }
    }
    AnimatedVisibility(result != null, enter = fadeIn() + expandVertically()) {
        val value = result ?: return@AnimatedVisibility
        if (value.field("state") !in setOf("ready","matched")) { FriendHint("本次匹配已结束。"); return@AnimatedVisibility }
        val peer = value.getJSONObject("peer")
        val id = value.getString("matchId")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FriendPanel(accent = true) {
                FriendHint("$round · ${friendModes[value.field("resultMode")]}")
                FriendIdentity(peer)
                if (peer.field("intro").isNotBlank()) Text(peer.field("intro"))
                if (peer.strings("interests").isNotEmpty()) Text(peer.strings("interests").joinToString(" · "))
                val scores = value.obj("scores")
                val labels = listOfNotNull(scores.optional("friendship")?.let { "同频 $it 分" },
                    scores.optional("partner")?.let { "搭子 $it 分" })
                if (labels.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    labels.forEach { label ->
                        Text(label, Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                            .padding(12.dp), fontSize = 19.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                }
                value.strings("reasons").forEach { reason ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(R.drawable.mint_sparkles, size = 16)
                        Text(reason)
                    }
                }
                value.rows("commonActivities").forEach { item ->
                    Text("${item.field("name")} · ${item.field("time")}")
                    peer.obj("notes").optional(item.field("id"))?.let { FriendHint(it) }
                }
                val portrait = peer.obj("portrait")
                traitNames.forEach { (k,name) ->
                    val tags = portrait.trait(k).ifEmpty { portrait.strings(k) }
                    if (tags.isNotEmpty()) FriendHint(name + " · " + tags.joinToString("、"))
                }
                if (peer.field("weeklyAnswer").isNotBlank()) {
                    HorizontalDivider()
                    FriendHint(value.field("weeklyQuestion"))
                    Text(peer.field("weeklyAnswer"))
                }
                when {
                    value.field("state") == "matched" -> Button({ chat(id) }, Modifier.fillMaxWidth().mintPress()) {
                        Text("已互选 · 聊一聊")
                    }
                    value.field("decision") == "accept" -> Text("等待双方确认。只有互选后才会开启聊天。")
                    value.field("decision") == "decline" -> Text("已跳过本次匹配。")
                    else -> {
                        FriendHint(friendDate(value.optLong("decisionUntil")) + " 前决定。认识对方不代表同意见面。")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            fun decide(decision: String) = vm.execute {
                                vm.repo.request("matches/$id/decision","PUT",friendJson("decision" to decision))
                                revision++
                                vm.refresh()
                            }
                            OutlinedButton({ decide("decline") }, Modifier.weight(1f).mintPress(), enabled = !vm.busy) { Text("暂时不了") }
                            Button({ decide("accept") }, Modifier.weight(1f).mintPress(), enabled = !vm.busy) { Text("想认识") }
                        }
                    }
                }
            }
            FriendPanel {
                FriendTitle("本次匹配参考", R.drawable.mint_list_checks)
                listOf("我" to "mySourceCategories","对方" to "sourceCategories").forEach { (name,key) ->
                    val labels = value.strings(key).mapNotNull { friendSources[it] }
                    Text("$name · ${labels.size} 类依据")
                    FriendHint(labels.joinToString("、").ifBlank { "仅基本条件" })
                }
                FriendHint("资料类别反映判断依据的丰富程度。分数仅供参考。")
            }
            FriendSafety(vm,peer.field("publicId",peer.field("id")),id) { result = null }
        }
    }
}

@Composable
internal fun FriendSafety(vm: FriendshipViewModel, peer: String, match: String, blocked: ()->Unit) {
    var action by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var evidence by remember { mutableStateOf("") }
    var rating by remember { mutableIntStateOf(4) }
    var met by remember { mutableStateOf(false) }
    FriendPanel {
        FriendTitle("反馈与安全", R.drawable.mint_shield_check)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("反馈","举报","拉黑").forEach { k ->
                TextButton({ action = k; reason = ""; evidence = "" },
                    Modifier.weight(1f).mintPress().background(MaterialTheme.colorScheme.background, RoundedCornerShape(14.dp))) {
                    Text(k, color = if (k == "拉黑") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
    if (action.isNotEmpty()) AlertDialog(containerColor = MaterialTheme.colorScheme.surface, onDismissRequest = { action = "" },title = { Text(action) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (action) {
                    "反馈" -> {
                        Text("这次匹配合适吗？")
                        FriendChips((1..5).associate { it.toString() to "$it 分" },listOf(rating.toString())) { rating = it.toInt() }
                        FriendInput("建议（可选）",reason) { reason = it }
                        FriendCheck("已一起参加活动",met) { met = it }
                    }
                    "举报" -> {
                        FriendInput("举报原因",reason) { reason = it }
                        FriendInput("自愿提供的证据（可选）",evidence,1000) { evidence = it }
                        FriendHint("只会提交在此填写的内容，聊天记录不会自动上传。")
                    }
                    else -> Text("拉黑后结束联系，双方将无法继续发送消息或再次匹配。")
                }
            }
        },confirmButton = {
            TextButton({ vm.execute {
                when (action) {
                    "反馈" -> vm.repo.request("feedback","POST",friendJson("matchId" to match,"rating" to rating,
                        "comment" to reason,"met" to met))
                    "举报" -> vm.repo.request("reports","POST",friendJson("peer" to peer,"reason" to reason,"evidence" to evidence))
                    else -> {
                        vm.repo.request("blocks/$peer","PUT",friendJson("blocked" to true))
                        blocked()
                    }
                }
                action = ""
                vm.notice = "已提交"
                vm.refresh()
            } },enabled = !vm.busy && (action != "举报" || reason.isNotBlank())) { Text("确认") }
        },dismissButton = { TextButton({ action = "" }) { Text("取消") } })
}

@Composable
internal fun FriendSettings(vm: FriendshipViewModel, close: ()->Unit) {
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) vm.notice = "系统通知未开启，重新打开应用仍可查看更新"
    }
    var blocks by remember { mutableStateOf(listOf<JSONObject>()) }
    var reports by remember { mutableStateOf(listOf<JSONObject>()) }
    var revision by remember { mutableIntStateOf(0) }
    var exiting by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        try {
            blocks = vm.repo.request("blocks").rows("items")
            reports = vm.repo.request("reports").rows("items")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { vm.error = friendError(e) }
    }
    FriendPanel {
        FriendTitle("通知设置", R.drawable.mint_bell)
        FriendHint("后台仍能运行时可以接收提醒。退出后下次打开补查。聊天仅本机保存，未收取正文最长保留 72 小时。")
        if (Build.VERSION.SDK_INT >= 33) TextButton({ permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("允许系统通知") }
        noticeTypes.forEach { (key,label) ->
            var enabled by remember { mutableStateOf(vm.prefs.getBoolean(key,true)) }
            FriendCheck(label,enabled) { enabled = it; vm.enableNotice(key,it) }
        }
    }
    FriendPanel {
        FriendTitle("黑名单", R.drawable.mint_shield_check)
        if (blocks.isEmpty()) FriendHint("暂无拉黑记录")
        blocks.forEach { p ->
            TextButton({ vm.execute {
                vm.repo.request("blocks/${p.getString("publicId")}","PUT",friendJson("blocked" to false))
                revision++
            } }) { Text("解除拉黑 · ${p.field("nickname")}") }
        }
    }
    FriendPanel {
        FriendTitle("我的举报", R.drawable.mint_notebook_pen)
        if (reports.isEmpty()) FriendHint("暂无举报记录")
        reports.forEach { report -> key(report.getString("id")) {
            var appeal by remember { mutableStateOf("") }
            val state = report.field("state")
            val label = when (state) { "closed" -> "已处理"; "appeal" -> "申诉中"; else -> "待处理" }
            Text(label + " · " + report.field("reply").ifBlank { report.field("reason") })
            if (state == "closed") {
                FriendInput("补充说明或申诉",appeal) { appeal = it }
                TextButton({ vm.execute {
                    vm.repo.request("reports/${report.getString("id")}","PUT",friendJson("appeal" to appeal))
                    appeal = ""; revision++
                } },enabled = appeal.isNotBlank() && !vm.busy) { Text("提交申诉") }
            }
        } }
    }
    TextButton({ exiting = true }, Modifier.fillMaxWidth().mintPress()) {
        Text("删除交友资料并退出", color = MaterialTheme.colorScheme.error)
    }
    if (exiting) AlertDialog(containerColor = MaterialTheme.colorScheme.surface, onDismissRequest = { exiting = false },
        text = { Text("确认删除交友资料并停止匹配和联系？本机已保存的聊天不会上传。") },
        confirmButton = { Button({ vm.execute {
            vm.exit()
            close()
        } }) { Text("删除并退出") } },dismissButton = { TextButton({ exiting = false }) { Text("取消") } })
}
