package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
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
internal fun FriendResult(vm: FriendshipViewModel, round: String, leave: ()->Unit, chat: (String)->Unit) {
    var results by remember(round) { mutableStateOf<List<JSONObject>?>(null) }
    var viewing by remember(round) { mutableStateOf("") }
    var seen by remember(round) { mutableStateOf(false) }
    val updates by vm.updates.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val started = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(round,updates,revision,started) {
        if (!started) { results = null; return@LaunchedEffect }
        try { results = vm.repo.request("rounds/$round/candidates").rows("items") }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { results = null; vm.error = friendError(e) }
    }
    LaunchedEffect(results) {
        val card = results?.firstOrNull() ?: return@LaunchedEffect
        if (card.field("state") == "ready") {
            delay((card.getLong("decisionUntil") - vm.serverNow()).coerceAtLeast(0L))
            results = emptyList()
            vm.execute { vm.refresh() }
        }
    }
    AnimatedVisibility(results != null, enter = fadeIn() + expandVertically()) {
        val cards = results ?: return@AnimatedVisibility
        if (cards.isEmpty()) { FriendHint("本轮暂无可选的同学。"); return@AnimatedVisibility }
        val chosen = cards.firstOrNull { it.field("decision") == "accept" }
        val value = cards.firstOrNull { it.field("matchId") == viewing } ?: chosen ?: cards.first()
        val peer = value.getJSONObject("peer")
        val id = value.getString("matchId")
        var expanded by remember(id) { mutableStateOf(false) }
        var visible by remember(id) { mutableStateOf(false) }
        if (!seen && visible && lifecycle == Lifecycle.State.RESUMED && value.field("state") == "ready") LaunchedEffect(id) {
            withFrameNanos { }
            if (vm.serverNow() < value.getLong("decisionUntil")) try {
                vm.repo.request("matches/$id/seen","POST",JSONObject())
                seen = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e !is ApiError || e.status != 404) vm.error = "查看记录未同步，仍可能收到提醒。"
            }
        }
        fun decide(decision: String) = vm.execute {
            try {
                vm.repo.request("matches/$id/decision","PUT",friendJson("decision" to decision))
                vm.refresh()
            } finally {
                revision++
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (value.field("state") == "ready") FriendPanel {
                FriendTitle("本周推荐 · ${cards.indexOf(value)+1} / ${cards.size}", R.drawable.mint_users_round)
                FriendHint(friendDate(value.getLong("decisionUntil")) + " 前可选一人，也可以不选。单向选择保密，互选后立即锁定并开启聊天。")
                if (cards.size > 1) {
                    FriendChips(cards.mapIndexed { index, card ->
                        card.getString("matchId") to "${index + 1} · ${card.obj("peer").field("nickname")}" +
                            (if (card.optBoolean("relaxed")) " · 放宽" else "") + (if (card == chosen) "（已选）" else "")
                    }.toMap(), listOf(id)) { viewing = it }
                }
            }
            FriendPanel(accent = true) {
                FriendHint("$round · ${friendModes[value.field("resultMode")]}")
                if(value.optBoolean("relaxed")) FriendTitle("双方允许放宽 · 补充推荐")
                Box(Modifier.onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }) { FriendIdentity(peer) }
                if (peer.field("intro").isNotBlank()) Text(peer.field("intro"))
                if (peer.optBoolean("showInterests",true) && peer.strings("interests").isNotEmpty())
                    Text(peer.strings("interests").joinToString(" · "))
                val scores = value.obj("scores")
                val labels = listOfNotNull(scores.field("friendship").takeIf { it.isNotBlank() }?.let { "同频 $it 分" },
                    scores.field("partner").takeIf { it.isNotBlank() }?.let { "搭子 $it 分" })
                if (labels.isNotEmpty()) Row(Modifier.fillMaxWidth().clickable { expanded = !expanded },
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    labels.forEach { label ->
                        Text(label, Modifier.weight(1f).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                            .padding(12.dp), fontSize = 19.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                }
                TextButton({ expanded = !expanded }) { Text(if (expanded) "收起匹配依据" else "查看匹配依据") }
                if (expanded) {
                    if (!value.isNull("commonCount")) Text("共同回答 ${value.optInt("commonCount")} 题")
                    listOf("我" to "mySourceCategories","对方" to "sourceCategories").forEach { (name,key) ->
                        val sources = value.strings(key).mapNotNull { friendSources[it] }
                        FriendHint("$name · " + sources.joinToString("、").ifBlank { "仅基本条件" })
                    }
                    FriendHint("分数表示当前偏好的契合程度，无法预测交友成功率。")
                }
                value.strings("reasons").take(2).forEach { reason ->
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
                    value.field("state") == "matched" -> {
                        FriendTitle("恭喜，匹配成功！", R.drawable.mint_sparkles)
                        FriendHint("你们都想认识对方。从一个共同爱好聊起吧。")
                        Button({ chat(id) }, Modifier.fillMaxWidth().mintPress()) {
                            Text("已互选 · 聊一聊")
                        }
                    }
                    value == chosen -> {
                        Text("已选择这位同学，互选前可以撤回或改选。")
                        OutlinedButton({ decide("pending") }, Modifier.fillMaxWidth().mintPress(), enabled = !vm.busy) { Text("撤回选择") }
                    }
                    else -> {
                        FriendHint("认识对方不代表同意见面。")
                        Button({ decide("accept") }, Modifier.fillMaxWidth().mintPress(), enabled = !vm.busy) {
                            Text(if (chosen == null) "想认识这位同学" else "改选这位同学")
                        }
                    }
                }
            }
            if (value.field("state") == "ready") Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceEvenly) {
                if (cards.size > 1) TextButton({ viewing = cards[(cards.indexOf(value)+1) % cards.size].getString("matchId") }) { Text("看下一位") }
                if (chosen == null) TextButton(leave) { Text("暂时不选") }
            }
            key(id) {
                FriendSafety(vm,peer.field("publicId",peer.field("id")),id) { results = null; revision++ }
            }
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
