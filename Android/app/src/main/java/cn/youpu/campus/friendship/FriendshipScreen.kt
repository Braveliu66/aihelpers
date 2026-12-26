package cn.youpu.campus

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.delay

private val friendCard = RoundedCornerShape(22.dp)

@Composable
internal fun FriendPanel(accent: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background = if (accent) Modifier.background(Brush.linearGradient(
        listOf(colors.primaryContainer, colors.surface)), friendCard)
    else Modifier.background(colors.surface, friendCard)
    Column(Modifier.fillMaxWidth().then(background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun FriendTitle(label: String, icon: Int? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        if (icon != null) Glyph(icon)
        Text(label, style = MaterialTheme.typography.titleMedium, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun FriendHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun FriendCheck(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).mintPress()
        .toggleable(checked, role = Role.Checkbox, onValueChange = change).heightIn(min = 46.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Checkbox(checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FriendChips(options: Map<String, String>, selected: Collection<String>, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (id, name) ->
            val active = id in selected
            val background by animateColorAsState(if (active) colors.primaryContainer else colors.onSurface.copy(alpha = .055f))
            Text(name, Modifier.mintPress().clip(RoundedCornerShape(15.dp)).background(background)
                .selectable(active) { change(id) }.heightIn(min = 40.dp)
                .padding(horizontal = 13.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                color = if (active) colors.primary else colors.onSurface)
        }
    }
}

@Composable
internal fun FriendInput(label: String, value: String, max: Int = 200, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(value, { if (it.length <= max) change(it) }, Modifier.fillMaxWidth(),
        label = { Text(label) }, maxLines = 5, singleLine = max <= 50, shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = colors.outlineVariant))
}

@Composable
internal fun FriendLink(label: String, icon: Int? = null, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(13.dp)).clickable(onClick = action)
        .heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (icon != null) Box(Modifier.size(34.dp).background(colors.primaryContainer, RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center) { Glyph(icon, size = 18) }
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Glyph(R.drawable.mint_chevron_right, tint = colors.onSurfaceVariant, size = 16)
    }
}

@Composable
private fun FriendWelcome() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surface, CircleShape),
            contentAlignment = Alignment.Center) { Glyph(R.drawable.mint_users_round, size = 25) }
        Column {
            Text("遇见同频的人", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            FriendHint("每周一次，慢慢认识")
        }
    }
}

internal val friendIcons = listOf("🌱","🦊","🐳","🐸","🍊","🪐","🐼","🌙")
internal fun friendIcon(code: String) = friendIcons.getOrNull((code.takeLast(2).toIntOrNull() ?: 1)-1) ?: "🌱"

@Composable
internal fun FriendIdentity(peer: JSONObject) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        FriendAvatar(peer.field("avatar"))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FriendTitle(peer.field("nickname", "本校同学").ifBlank { "本校同学" }, R.drawable.mint_badge_check)
            FriendHint(listOfNotNull(genders[peer.field("gender")],"本校在读已核验",peer.optional("grade"),
                peer.optional("college")).filter { it.isNotBlank() }.joinToString(" · "))
        }
    }
}

@Composable
internal fun FriendshipScreen(vm: FriendshipViewModel?, model: CampusModel, journal: JournalSession, close: () -> Unit) {
    var page by remember { mutableStateOf("同频交友") }
    var thread by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    val status = vm?.status?.collectAsState()?.value
    val registration = remember(status?.field("roundId"),status?.optBoolean("registered"),reload) { RegistrationDraft() }
    fun open(name: String) { vm?.error = null; page = name }
    fun back() {
        when(page) {
            "同频交友" -> close()
            "聊天" -> open("我的朋友")
            else -> open("同频交友")
        }
    }
    BackHandler { back() }
    LaunchedEffect(vm) {
        vm?.clearNotices()
        vm?.execute { vm.refresh(showCache = true) }
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        MintTopBar(page, ::back) {
            if (vm != null) TextButton({ vm.execute { vm.refresh(showCache = true); reload++ } },
                Modifier.mintPress(), enabled = !vm.busy) { Text("刷新") }
        }
        if (vm?.busy == true) LinearProgressIndicator(Modifier.fillMaxWidth())
        vm?.error?.let { Text(it,Modifier.padding(horizontal = 18.dp),color = colors.error) }
        key(page,reload,status?.optBoolean("eligible")) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().mintEnter(page).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp,vertical = 10.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    vm == null -> {
                        FriendPanel(accent = true) {
                            FriendWelcome()
                            Text("每周推荐最多 3 位本校同学。选一位想认识的人，彼此选中就能开聊。")
                        }
                        FriendPanel {
                            FriendHint("示例 · 虚构资料")
                            FriendIdentity(friendJson("nickname" to "小屿", "avatar" to "avatar_08", "gender" to "female"))
                            Text("同频 92 分  ·  羽毛球搭子 85 分", color = colors.primary, fontWeight = FontWeight.Bold)
                            FriendHint("都喜欢拍照，也都想周六下午打一场轻松的球。")
                        }
                        FriendPanel {
                            FriendTitle("仅限本校在读同学", R.drawable.mint_shield_check)
                            Text("请登录并核验学籍后参加。报名会向匹配对象展示教务性别和在读认证。")
                        }
                    }
                    vm.offline != null -> OfflineFriend(vm.offline!!)
                    status == null -> FriendHint(if (vm.busy) "等待核验报名资格…" else "点刷新重新核对报名资格。")
                    page == "隐私与设置" -> FriendSettings(vm,close)
                    !status.optBoolean("eligible") -> FriendPanel {
                        FriendTitle("先核对本校在读身份", R.drawable.mint_shield_check)
                        Text("同频交友需要教务核验的性别与在读状态，个人不能修改。补验完成后请点刷新。")
                        VerifyFriendIdentity(model,vm::revokeAccess)
                        FriendLink("隐私与设置 · 举报记录与退出") { open("隐私与设置") }
                    }
                    status.optBoolean("paused") && page != "我的交友卡" -> FriendPanel {
                        FriendTitle("交友已暂停", R.drawable.mint_shield_check)
                        FriendHint("已暂停匹配、联系和消息收取。可前往交友卡取消暂停并保存。")
                        FriendLink("我的交友卡") { open("我的交友卡") }
                        FriendLink("隐私与设置") { open("隐私与设置") }
                    }
                    page == "同频交友" -> FriendHome(vm,status,registration,::open) { result = it; open("匹配结果") }
                    page in listOf("匹配记录","我的朋友") && status.field("resultState") == "none" &&
                        status.optInt("unread") == 0 -> FriendHint("还没有揭晓过匹配结果。报名后请在揭晓时间回来看看。")
                    page == "我的同频画像" -> PortraitEditor(vm,journal,status) { back() }
                    page == "匹配记录" -> FriendHistory(vm) { result = it; open("匹配结果") }
                    page == "匹配结果" -> FriendResult(vm,result) { thread = it; open("聊天") }
                    page == "我的朋友" -> FriendList(vm) { thread = it; open("聊天") }
                    page == "聊天" -> FriendChat(vm,thread,journal) { back() }
                    else -> FriendEditor(vm,page,status) { back() }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun OfflineFriend(snapshot: JSONObject) {
    FriendPanel {
        FriendTitle("离线 · 仅展示本机已保存的资料", R.drawable.mint_cloud)
        FriendHint("上次更新 " + friendDate(snapshot.getLong("updated"),"yyyy-MM-dd HH:mm"))
        val p = snapshot.obj("profile")
        if (p.has("nickname")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FriendAvatar(p.field("avatar"))
                Text(p.field("nickname"))
            }
            FriendHint(p.field("intro"))
        }
        val round = snapshot.obj("round")
        if (round.has("id")) Text(round.field("id") + if (round.optBoolean("registered")) " 已报名" else " 未报名")
        traitNames.forEach { (field,label) ->
            val tags = snapshot.obj("portrait").trait(field)
            if (tags.isNotEmpty()) Text(label + " · " + tags.joinToString("、"))
        }
        FriendHint("重新联网后点刷新，核对最新状态。")
    }
}

private class RegistrationDraft {
    var loaded by mutableStateOf(false)
    var mode by mutableStateOf("friendship")
    var choice by mutableStateOf<String?>(null)
    var lower by mutableStateOf(false)
    var answer by mutableStateOf("")
}

@Composable
private fun FriendHome(vm: FriendshipViewModel, status: JSONObject, draft: RegistrationDraft,
                       open: (String) -> Unit, result: (String) -> Unit) {
    val round = status.getString("roundId")
    var left by remember(status) { mutableLongStateOf(((status.getLong("revealAt") - vm.serverNow()) / 1000).coerceAtLeast(0)) }
    LaunchedEffect(status) {
        val reveal = status.getLong("revealAt")
        do {
            left = ((reveal - vm.serverNow()) / 1000).coerceAtLeast(0)
            delay(if (left > 0) 1000 else 5000)
        } while (left > 0)
        vm.execute { vm.refresh() }
    }
    val state = status.field("resultState")
    if (state in listOf("ready","matched","empty","computing","expired")) {
        FriendPanel {
            when (state) {
                "expired" -> Text("上轮已结束。本周可以重新报名，不会自动补配。")
                "empty" -> Text("上轮没有合适的人。可以调整偏好，下周再见。")
                "computing" -> Text("正在为你寻找合适的人…")
                else -> FriendLink(if (state == "ready") "查看本周推荐" else "已互选 · 查看匹配卡") {
                    result(status.getString("resultRoundId"))
                }
            }
        }
    }
    var registrationError by remember { mutableStateOf(false) }
    LaunchedEffect(draft) {
        if (draft.loaded) return@LaunchedEffect
        try {
            if (status.optBoolean("registered")) {
                val saved = vm.repo.request("rounds/$round/registration")
                draft.mode = saved.field("mode","friendship")
                draft.choice = saved.optional("targetGender")
                draft.lower = saved.optBoolean("allowLowerScore")
                draft.answer = saved.field("weeklyAnswer")
            }
            draft.loaded = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { registrationError = true }
    }
    val colors = MaterialTheme.colorScheme
    FriendPanel(accent = true) {
        FriendWelcome()
        Text("距揭晓 · 北京时间", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            listOf(left / 86400 to "天", left / 3600 % 24 to "时", left / 60 % 60 to "分").forEach { (value, unit) ->
                Row(Modifier.weight(1f).background(colors.surface.copy(alpha = .78f), RoundedCornerShape(16.dp))
                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    Text(value.toString().padStart(2, '0'), color = colors.primary, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                    Text(" $unit", color = colors.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        }
        FriendHint(friendDate(status.getLong("cutoffAt")) + " 截止  ·  " + friendDate(status.getLong("revealAt")) + " 揭晓")
        if (registrationError) Text("报名状态未能同步，请刷新。", color = colors.error)
    }
    if (draft.loaded) {
        FriendPanel {
            val own = status.field("gender")
            val registered = status.optBoolean("registered")
            val mode = draft.mode
            val target = matchGender(mode,own,draft.choice)
            FriendTitle(if (registered) "已参加 · 可修改本周意愿" else "这周想认识怎样的人？")
            friendModes.forEach { (id,label) ->
                val active = id == mode
                val background by animateColorAsState(if (active) colors.primaryContainer else colors.background)
                Row(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(16.dp)).background(background)
                    .selectable(active, role = Role.RadioButton) { draft.mode = id }.padding(13.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(active, onClick = null)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(label,fontWeight = FontWeight.Bold)
                        FriendHint(when (id) {
                            "friendship" -> "聊得来，也能尊重彼此的节奏"
                            "partner" -> "有共同活动，时间也合得上"
                            else -> "先找既聊得来又能一起做事的人，未找到再按共同意愿匹配"
                        })
                    }
                }
            }
            Text("希望匹配")
            FriendChips(genders,listOf(target)) { draft.choice = it }
            FriendCheck("双方都愿意时，允许放宽同频分门槛",draft.lower) { draft.lower = it }
            if (mode != "friendship") FriendLink("我的活动需求", R.drawable.mint_calendar_days) { open("搭子需求") }
            var review by remember { mutableStateOf(false) }
            Button({ review = true }, Modifier.fillMaxWidth().heightIn(min = 50.dp).mintPress(), enabled = !vm.busy) {
                Text(if (registered) "确认更新报名" else "参加本周匹配")
            }
            if (review) ConfirmRegistration(vm,status,draft,target,open) { review = false }
            if (registered) TextButton({ vm.execute {
                vm.repo.request("rounds/$round/registration","DELETE")
                vm.refresh(showCache = true)
            } }) { Text("取消本周报名") }
        }
    }
    FriendPanel {
        FriendLink("我的朋友 · ${status.optInt("unread")} 条未读", R.drawable.mint_messages_square) { open("我的朋友") }
        listOf("我的交友卡" to R.drawable.mint_circle_user_round, "性格与价值观" to R.drawable.mint_heart,
            "我的同频画像" to R.drawable.mint_sparkles, "搭子需求" to R.drawable.mint_calendar_days,
            "匹配记录" to R.drawable.mint_clock_3, "隐私与设置" to R.drawable.mint_shield_check).forEach { (label, icon) ->
            HorizontalDivider(Modifier.padding(start = 44.dp), color = colors.onSurface.copy(alpha = .07f))
            FriendLink(label, icon) { open(label) }
        }
    }
}

@Composable
private fun ConfirmRegistration(vm: FriendshipViewModel, status: JSONObject, draft: RegistrationDraft, target: String,
                                open: (String) -> Unit, dismiss: () -> Unit) {
    val mode = draft.mode
    var profile by remember { mutableStateOf<JSONObject?>(null) }
    var activities by remember { mutableStateOf(listOf<String>()) }
    var portrait by remember { mutableStateOf(JSONObject()) }
    var questions by remember { mutableStateOf(JSONObject()) }
    var answered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            questions = vm.repo.request("questions")
            if (mode != "friendship") activities = vm.repo.request("activities").rows("activities").map { it.getString("id") }
            if (mode != "partner") answered = vm.repo.request("answers").obj("answers").length() > 0
            portrait = vm.repo.request("portrait")
            profile = vm.repo.request("profile")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { vm.error = friendError(e); dismiss() }
    }
    val enough = mode == "partner" || answered || profile?.strings("interests")?.isNotEmpty() == true ||
        traitNames.keys.any { traitGroup(it) != "partner" && portrait.trait(it).isNotEmpty() }
    val ready = enough && profile != null && !profile!!.optBoolean("paused") && (mode == "friendship" || activities.isNotEmpty())
    AlertDialog(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surface, title = { FriendTitle("确认本周意愿", R.drawable.mint_check) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${friendModes[mode]} · ${genders[target]} · 最多推荐 3 人")
            FriendHint("双方性别偏好都须符合。综合优先推荐综合人选，剩余名额按共同意愿推荐。每周可选一人，互选前可以改选，互选后锁定。")
            Text("揭晓时，最多 3 位候选人能看到你的交友卡、本周公开回答、教务性别（${genders[status.field("gender")]}）和在读认证。",fontWeight = FontWeight.Bold)
            if (profile?.optBoolean("paused") == true) FriendLink("去交友卡恢复匹配") { dismiss(); open("我的交友卡") }
            if (profile != null && mode != "friendship" && activities.isEmpty())
                FriendLink("去填写活动和可用时间") { dismiss(); open("搭子需求") }
            if (profile != null && !enough) FriendLink("请先回答至少一道性格问题或填写兴趣") { dismiss(); open("性格与价值观") }
            if (questions.has("threshold")) FriendHint("最低 ${questions.optInt("threshold")} 分" +
                if (draft.lower) " · 双方都允许时最低 ${questions.optInt("relaxed")} 分" else "")
            Text(questions.field("weeklyQuestion","正在读取本周问题…"))
            FriendChips(questions.strings("weeklyOptions").associateWith { it }, listOf(draft.answer)) { draft.answer = it }
            FriendInput("公开回答",draft.answer) { draft.answer = it }
            FriendHint("自填文字审核通过后展示。填写性格问答或完善兴趣，有助于找到合适的人。")
        }
    },confirmButton = {
        Button({ vm.execute {
            val body = friendJson("mode" to mode,"targetGender" to target,"allowLowerScore" to draft.lower,
                "profileRevision" to profile!!.optLong("revision"),"portraitRevision" to portrait.optLong("revision"),
                "activityIds" to JSONArray(activities),"weeklyAnswer" to draft.answer.trim(),"confirmDisplay" to true,"confirmThree" to true)
            try { vm.repo.request("rounds/${status.getString("roundId")}/registration","PUT",body) }
            finally { dismiss() }
            vm.refresh(showCache = true)
            vm.notice = "本周报名已保存"
        } },enabled = ready && !vm.busy) { Text("确认报名") }
    },dismissButton = { TextButton(dismiss) { Text("返回") } })
}
