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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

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
        if(peer.has("avatarVersion")) {
            PublisherAvatar(publicAuthor(peer,"校园同学"),54)
            Spacer(Modifier.width(12.dp))
        } else FriendAvatar(peer.field("avatar"))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FriendTitle(peer.field("nickname", "本校同学").ifBlank { "本校同学" }, R.drawable.mint_badge_check)
            FriendHint(listOfNotNull(genders[peer.field("gender")],"教务已认证",peer.optional("grade"),
                peer.optional("college")).filter { it.isNotBlank() }.joinToString(" · "))
        }
    }
}

@Composable
internal fun FriendshipScreen(vm: FriendshipViewModel?, journal: JournalSession, initialThread: String? = null, close: () -> Unit) {
    var page by remember(initialThread) { mutableStateOf(if (initialThread.isNullOrBlank()) "同频交友" else "聊天") }
    var thread by remember(initialThread) { mutableStateOf(initialThread.orEmpty()) }
    var result by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    val status = vm?.status?.collectAsState()?.value
    val registration = remember(status?.field("roundId"),status?.optBoolean("registered"),reload) {
        RegistrationDraft(status?.optJSONObject("registration"),status?.obj("lastPreferences") ?: JSONObject())
    }
    val progress = remember(vm,page,reload,status?.optBoolean("eligible"),status?.optBoolean("paused")) { FriendProgress() }
    fun open(name: String) { vm?.error = null; page = name }
    fun back() {
        when(page) {
            "同频交友" -> close()
            "聊天" -> open("我的朋友")
            "我的同频问卷" -> if (vm != null) progress.save(vm) {
                if (progress.saved && status?.optBoolean("registered") == true) {
                    vm.notice = "问卷已保存。如需本期生效，请在截止前更新报名。"
                }
                open("同频交友")
            } else close()
            else -> open("同频交友")
        }
    }
    BackHandler { back() }
    LaunchedEffect(vm) {
        vm?.clearNotices()
        vm?.execute { vm.refresh(showCache = true, reuseRecent = true) }
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        MintTopBar(page, ::back) {
            if (vm != null) TextButton({ vm.execute { vm.refresh(showCache = true); reload++ } },
                Modifier.mintPress(), enabled = !vm.busy && progress.pending == null) { Text("刷新") }
        }
        vm?.error?.let { Text(it,Modifier.padding(horizontal = 18.dp),color = colors.error) }
        key(vm,page,thread,reload,status?.optBoolean("eligible")) {
            val chatting = page == "聊天" && status?.optBoolean("eligible") == true &&
                !status.optBoolean("paused") && vm?.offline == null
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().mintEnter(page)
                .then(if (chatting) Modifier.fillMaxHeight() else Modifier.verticalScroll(rememberScrollState()))
                .padding(horizontal = 14.dp,vertical = 8.dp),verticalArrangement = Arrangement.spacedBy(if (chatting) 0.dp else 12.dp)) {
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
                            FriendTitle("仅限本校教务认证用户", R.drawable.mint_shield_check)
                            Text("教务直登或绑定本人教务账号后可自愿报名。推荐卡将展示教务性别和认证标识。")
                        }
                    }
                    vm.offline != null -> OwnFriendPreview(vm.offline!!)
                    status == null -> FriendHint(if (vm.busy) "等待核验报名资格…" else "点刷新重新核对报名资格。")
                    page == "隐私与设置" -> FriendSettings(vm,close)
                    !status.optBoolean("eligible") -> FriendPanel {
                        val bound=status.optBoolean("authenticated")
                        FriendTitle(if(bound)"教务已认证" else "需要本校教务身份", R.drawable.mint_shield_check)
                        Text(when {
                            !bound -> "请使用本校教务账号登录或完成有效绑定。"
                            status.field("gender").isBlank() -> "教务个人信息缺少有效性别。请在教务个人资料中同步后再试。"
                            else -> "当前交友权限已暂停。"
                        })
                        FriendLink("隐私与设置 · 举报记录与退出") { open("隐私与设置") }
                    }
                    status.optBoolean("paused") && page != "我的交友卡" -> FriendPanel {
                        FriendTitle("交友已暂停", R.drawable.mint_shield_check)
                        FriendHint("已暂停匹配、联系和消息收取。恢复后仍需本人报名。")
                        PauseFriendship(vm,true)
                        FriendLink("我的交友卡") { open("我的交友卡") }
                        FriendLink("隐私与设置") { open("隐私与设置") }
                    }
                    page == "同频交友" -> FriendHome(vm,status,registration,::open) { result = it; open("匹配结果") }
                    page in listOf("匹配记录","我的朋友") && status.field("resultState") == "none" &&
                        status.optInt("unread") == 0 -> FriendHint("还没有揭晓过匹配结果。报名后请在揭晓时间回来看看。")
                    page == "我的同频画像" -> PortraitEditor(vm,journal,status) { back() }
                    page == "匹配记录" -> FriendHistory(vm) { result = it; open("匹配结果") }
                    page == "匹配结果" -> FriendResult(vm,result,::back) { thread = it; open("聊天") }
                    page == "我的朋友" -> FriendList(vm) { thread = it; open("聊天") }
                    page == "聊天" -> FriendChat(vm,thread,journal) { back() }
                    else -> FriendEditor(vm,page,status,progress,{
                        registration.review = true
                        open("同频交友")
                    }) { back() }
                }
                if (!chatting) Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
internal fun OwnFriendPreview(snapshot: JSONObject) {
    FriendPanel {
        FriendTitle("我的资料 · 本机记录", R.drawable.mint_cloud)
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
        FriendHint("报名、揭晓和好友信息以联网核验结果为准。")
    }
}

private class RegistrationDraft(saved:JSONObject?, previous:JSONObject) {
    var mode by mutableStateOf((saved ?: previous).field("mode","friendship"))
    var choice by mutableStateOf((saved ?: previous).optional("targetGender"))
    var lower by mutableStateOf(saved?.optBoolean("allowLowerScore") == true)
    var answer by mutableStateOf(saved?.field("weeklyAnswer").orEmpty())
    var review by mutableStateOf(false)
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
                "empty" -> {
                    Text("这周暂时没有遇到特别合适的同学。我们会保留你的偏好，下次参加时不用重新填写。")
                    FriendLink("修改偏好") { open(if (draft.mode == "partner") "搭子需求" else "我的同频问卷") }
                }
                "computing" -> Text("正在为你寻找合适的人…")
                else -> FriendLink(if (state == "ready") "查看本周推荐" else "已互选 · 查看匹配卡") {
                    result(status.getString("resultRoundId"))
                }
            }
        }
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
    }
    key(round) {
        FriendPanel {
            val own = status.field("gender")
            val registered = status.optBoolean("registered")
            val mode = draft.mode
            val target = matchGender(mode,own,draft.choice)
            FriendTitle(if (registered) "已报名 · ${friendModes[status.obj("registration").field("mode")] ?: "本周匹配"}" else "这周想认识怎样的人？")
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
                            else -> "双方都选综合时两项都要达标，与单模式同学只按共同意愿匹配"
                        })
                    }
                }
            }
            Text("希望匹配")
            FriendChips(genders,listOf(target)) { draft.choice = it }
            FriendCheck("双方都允许且有人未获推荐时，可由 70 分放宽到最低 50 分",draft.lower) { draft.lower = it }
            if (mode != "friendship") FriendLink("我的活动需求", R.drawable.mint_calendar_days) { open("搭子需求") }
            val needsAnswers = mode != "partner" && status.optInt("answeredCount",-1) in 0..3
            Button({ if (needsAnswers) open("我的同频问卷") else draft.review = true },
                Modifier.fillMaxWidth().heightIn(min = 50.dp).mintPress(), enabled = !vm.busy) {
                Text(if (needsAnswers) "先答几题再报名" else if (registered) "修改报名" else "参加本周匹配")
            }
            if (draft.review) ConfirmRegistration(vm,status,draft,target,open) { draft.review = false }
            if (registered) TextButton({ vm.execute {
                vm.repo.request("rounds/$round/registration","DELETE")
                vm.refresh(showCache = true)
            } }) { Text("取消本周报名") }
        }
    }
    FriendPanel {
        val answered = status.optInt("answeredCount",-1)
        FriendLink("我的同频问卷" + if (answered >= 0) " · $answered / 25" else "", R.drawable.mint_heart) { open("我的同频问卷") }
        if (answered in 0..24) FriendHint(if (status.optInt("coreCount") >= 8)
            "基础问答已完成，其余题目可以按兴趣补答。" else "先试试 8 道基础题，其余自愿补充。")
        FriendLink("我的朋友 · ${status.optInt("unread")} 条未读", R.drawable.mint_messages_square) { open("我的朋友") }
        listOf("我的交友卡" to R.drawable.mint_circle_user_round,
            "我的同频画像" to R.drawable.mint_sparkles, "搭子需求" to R.drawable.mint_calendar_days,
            "匹配记录" to R.drawable.mint_clock_3, "隐私与设置" to R.drawable.mint_shield_check).forEach { (label, icon) ->
            HorizontalDivider(Modifier.padding(start = 44.dp), color = colors.onSurface.copy(alpha = .07f))
            FriendLink(label, icon) { open(label) }
        }
        PauseFriendship(vm,false)
    }
}

@Composable
private fun PauseFriendship(vm: FriendshipViewModel, paused: Boolean) {
    var confirm by remember { mutableStateOf(false) }
    val label = if (paused) "恢复交友" else "暂停交友"
    TextButton({ confirm = true }, enabled = !vm.busy) { Text(label) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },title = { Text(label) },
        text = { Text(if (paused) "恢复联系和收取消息，仍需本人确认本周报名。" else "撤回未揭晓报名，暂停匹配、联系和收取消息。") },
        confirmButton = { Button({ vm.execute {
            val card = vm.repo.request("profile")
            val fields = listOf("revision","intro","interests","showInterests","showGrade","showCollege")
            val body = JSONObject(card,fields.toTypedArray()).put("paused",!paused)
            vm.repo.request("profile","PUT",body)
            confirm = false
            vm.refresh()
        } },enabled = !vm.busy) { Text(label) } },
        dismissButton = { TextButton({ confirm = false }) { Text("返回") } })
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
            coroutineScope {
                val meta=async { vm.repo.request("questions") }
                val acts=async { if(mode!="friendship") vm.repo.request("activities").rows("activities")
                    .filter{it.optBoolean("confirmed")}.map{it.getString("id")} else emptyList() }
                val answers=async { if(mode!="partner") vm.repo.request("answers") else JSONObject() }
                val traits=async { vm.repo.request("portrait") }
                val card=async { vm.repo.request("profile") }
                questions=meta.await()
                activities=acts.await()
                val saved = answers.await()
                if (mode != "partner" && saved.getInt("version") != questions.getInt("version")) throw ApiError(409)
                answered=enoughFriendAnswers(questions.rows("items"),saved.obj("answers"))
                portrait=traits.await()
                profile=card.await()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { vm.error = friendError(e); dismiss() }
    }
    val enough = mode == "partner" || answered
    val ready = enough && profile != null && !profile!!.optBoolean("paused") && (mode == "friendship" || activities.isNotEmpty())
    AlertDialog(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surface, title = { FriendTitle("确认本周意愿", R.drawable.mint_check) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${friendModes[mode]} · ${genders[target]} · 最多推荐 3 人")
            FriendHint("双方性别偏好都须符合。两人都选综合时两项都要达标。揭晓后 72 小时内可选一人，互选前可改选，互选后锁定。")
            Text("揭晓时，最多 3 位候选人能看到你的交友卡、本周公开回答、教务性别（${genders[status.field("gender")]}）和教务认证标识。",fontWeight = FontWeight.Bold)
            if (profile?.optBoolean("paused") == true) FriendLink("去交友卡恢复匹配") { dismiss(); open("我的交友卡") }
            if (profile != null && mode != "friendship" && activities.isEmpty())
                FriendLink("去确认活动偏好和可用时间") { dismiss(); open("搭子需求") }
            if (profile != null && !enough) FriendLink("请先回答至少 4 题，覆盖至少 2 个维度") { dismiss(); open("我的同频问卷") }
            if (questions.has("threshold")) FriendHint("最低 ${questions.optInt("threshold")} 分" +
                if (draft.lower) " · 双方都允许时最低 ${questions.optInt("relaxed")} 分" else "")
            Text(questions.field("weeklyQuestion","正在读取本周问题…"))
            FriendChips(questions.strings("weeklyOptions").associateWith { it }, listOf(draft.answer)) { draft.answer = it }
            FriendInput("公开回答 · 可跳过",draft.answer) { draft.answer = it }
            FriendHint("本周话题不参与评分，自填文字审核通过后展示。")
            if (draft.answer.isNotBlank()) TextButton({ draft.answer = "" }) { Text("跳过本周话题") }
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
