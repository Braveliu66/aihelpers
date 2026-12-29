package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal fun List<String>.toggleItem(item:String) = if (item in this) this - item else this + item

@Composable
internal fun FriendEditor(vm: FriendshipViewModel, page: String, status: JSONObject,
                          progress: FriendProgress, register: () -> Unit, done: () -> Unit) {
    val path = when (page) { "搭子需求" -> "activities"; "我的同频问卷" -> "answers"; else -> "profile" }
    var questions by remember { mutableStateOf(JSONObject()) }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) {
        try {
            if (path == "profile") preview = vm.ownSnapshot()?.takeIf { it.has(path) }
            coroutineScope {
                val meta=async {vm.repo.request("questions")}
                val value=async {vm.repo.request(path)}
                questions=meta.await()
                data = value.await().also {
                    if (path == "profile") vm.repo.cache(path,it)
                    if (path == "answers" && it.getInt("version") != questions.getInt("version")) throw ApiError(409)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is ApiError && e.status in setOf(401,403)) { preview = null; vm.revokeAccess() }
            vm.error = friendError(e)
        }
    }
    val initial = data
    if (initial == null) {
        if (preview != null) OwnFriendPreview(preview!!)
        else if (vm.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val save: (JSONObject) -> Unit = { payload -> vm.execute {
        vm.repo.request(path,"PUT",payload)
        if (path == "profile") vm.repo.cache(path,initial.cloneJson().apply {payload.keys().forEach {put(it,payload.get(it))}})
        vm.refresh()
        vm.notice = "已保存。已报名请在截止前更新报名。"
        done()
    } }
    when (path) {
        "profile" -> ProfileEditor(vm,initial,questions,status,save)
        "activities" -> ActivityEditor(vm,initial,questions,save)
        else -> QuestionEditor(vm,initial,questions,progress,register,done)
    }
}

@Composable
private fun ProfileEditor(vm: FriendshipViewModel, initial: JSONObject, questions: JSONObject,
                          status: JSONObject, save: (JSONObject)->Unit) {
    val nick=initial.field("nickname")
    var intro by remember { mutableStateOf(initial.field("intro")) }
    val avatar=initial.field("avatar")
    var college by remember { mutableStateOf(initial.optBoolean("showCollege")) }
    var grade by remember { mutableStateOf(initial.optBoolean("showGrade")) }
    var show by remember { mutableStateOf(initial.optBoolean("showInterests")) }
    var interests by remember { mutableStateOf(initial.strings("interests")) }
    var paused by remember { mutableStateOf(initial.optBoolean("paused")) }
    FriendPanel(accent = true) {
        FriendIdentity(friendJson("nickname" to nick,"avatar" to avatar,"gender" to status.field("gender"),
            "college" to status.optional("college").takeIf { college },"grade" to status.optional("grade").takeIf { grade }))
        if (intro.isNotBlank()) Text(intro)
        if (show) FriendHint(interests.joinToString(" · "))
        FriendHint("预览 · 教务性别与认证标识在推荐卡上展示。自填文字通过审核后展示。")
        when (initial.field("review")) {
            "pending" -> FriendHint("当前有内容正在审核。")
            "returned" -> FriendHint("资料已退回，请修改后重新提交。")
        }
    }
    FriendPanel {
        FriendTitle("交友资料", R.drawable.mint_circle_user_round)
        FriendHint("头像和昵称使用「我的」中已通过的版本。")
        FriendInput("介绍一下自己",intro) { intro = it }
        FriendCheck("公开年级",grade) { grade = it }
        FriendCheck("公开学院",college) { college = it }
    }
    FriendPanel {
        FriendTitle("兴趣标签", R.drawable.mint_heart)
        FriendChips(questions.strings("tags").associateWith { it },interests) {
            if (it in interests || interests.size < 32) interests = interests.toggleItem(it)
            else vm.error = "最多选择 32 个标签。"
        }
        FriendCheck("向匹配对象展示兴趣",show) { show = it }
        FriendCheck("暂停匹配与联系",paused) { paused = it }
        if (paused) FriendHint("保存后撤回未揭晓报名，暂停聊天和消息收取。恢复后可以重新报名。")
    }
    Button({ save(friendJson("intro" to intro.trim(),"showGrade" to grade,
        "showCollege" to college,"showInterests" to show,"interests" to JSONArray(interests),
        "paused" to paused,"revision" to initial.optLong("revision"))) },Modifier.fillMaxWidth().heightIn(min = 50.dp).mintPress(),
        enabled = !vm.busy) { Text("保存交友卡") }
}

internal class FriendProgress {
    var pending by mutableStateOf<JSONObject?>(null)
    var saved = false
        private set

    fun save(vm: FriendshipViewModel, next: () -> Unit = {}) {
        if (vm.busy) return
        val snapshot = pending ?: return next()
        vm.execute {
            vm.repo.request("answers","PUT",snapshot)
            pending = null
            saved = true
            next()
            vm.refresh()
        }
    }
}

@Composable
private fun QuestionEditor(vm: FriendshipViewModel, initial: JSONObject, questions: JSONObject,
                           progress: FriendProgress, register: () -> Unit, done: () -> Unit) {
    val items = remember { questions.rows("items") }
    if (items.isEmpty()) { FriendHint("暂时没有题目，请稍后刷新。"); return }
    val core = items.count { it.optBoolean("core") }.takeIf { it > 0 } ?: minOf(items.size,8)
    val supportsImportant = initial.optJSONArray("important") != null
    var answers by remember { mutableStateOf(initial.obj("answers")) }
    var marked by remember { mutableStateOf(friendPriorities(answers,initial.strings("important"))) }
    var extras by remember { mutableStateOf(if (supportsImportant) friendExtraQuestions(items,answers,core) else emptyList()) }
    var index by remember { mutableIntStateOf(extras.firstOrNull() ?: firstFriendGap(items,answers)) }
    var milestone by remember { mutableStateOf(false) }
    val count = items.take(core).count { !answers.isNull(it.getString("id")) }
    val total = if (index < core || milestone) core else items.size
    val answered = if (total == core) count else items.count { !answers.isNull(it.getString("id")) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _,event -> if (event == Lifecycle.Event.ON_STOP) progress.save(vm) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun changed() {
        progress.pending = friendJson("version" to questions.getInt("version"),"answers" to answers).apply {
            if (supportsImportant) put("important",JSONArray(friendPriorities(answers,marked)))
        }
    }
    FriendPanel(accent = true) {
        FriendTitle(if (supportsImportant) "已答 $answered / $total" else "已答 ${answers.length()} 题", R.drawable.mint_list_checks)
        if (supportsImportant) LinearProgressIndicator(progress = { answered.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        FriendHint("交朋友、综合需至少答 4 题，覆盖 2 个维度。只找搭子可以跳过问卷。" +
            if (supportsImportant) "答案和标记仅自己可见。" else "答案仅自己可见。")
        FriendHint(when {
            vm.busy -> "正在保存…"
            progress.pending == null -> "进度已同步"
            else -> "每组结束或退出时自动保存"
        })
        if (vm.error != null && progress.pending != null) {
            TextButton({ progress.save(vm) }) { Text("重试保存") }
            TextButton({ progress.pending = null; done() }) { Text("放弃未保存的修改并返回") }
        }
    }
    if (milestone || index >= items.size) {
        FriendPanel {
            val gap = firstFriendGap(items,answers)
            FriendTitle(when {
                gap == items.size -> "全部答完了"
                milestone -> "基础问答已完成"
                extras.isNotEmpty() -> "本周补充到这里就好"
                else -> "已走完问卷，还可以补答"
            })
            if (enoughFriendAnswers(items,answers)) Button({ progress.save(vm,register) },
                Modifier.fillMaxWidth(), enabled = !vm.busy) { Text("去报名") }
            if (gap < items.size) OutlinedButton({ milestone = false; extras = emptyList(); index = gap },
                Modifier.fillMaxWidth(), enabled = !vm.busy) { Text(if (milestone) "再完善一点" else "继续补答") }
            TextButton({ milestone = false; extras = emptyList(); index = 0 }, enabled = !vm.busy) { Text("从头查看和修改") }
            TextButton(done, enabled = !vm.busy) { Text("保存并返回") }
        }
        return
    }
    val item = items[index]
    val id = item.getString("id")
    fun advance() {
        val checkpoint = friendGroupEnd(items,index)
        milestone = index < core && count < core && items.take(core).all { !answers.isNull(it.getString("id")) }
        val extra = extras.indexOf(index)
        index = if (extra < 0) index + 1 else extras.getOrNull(extra + 1) ?: items.size
        if (checkpoint || milestone || index == items.size) progress.save(vm)
    }
    key(id) {
        FriendPanel {
            val group = if (index < core) "认识一下 · 第 ${index / 4 + 1} 组" else item.field("group","自愿补充")
            FriendHint(if (index in extras) "本周补充 · ${extras.indexOf(index)+1} / ${extras.size}" else "$group · 第 ${index + 1} 题")
            FriendTitle(item.field("text"))
            if (supportsImportant) {
                TextButton({
                    marked = marked.toggleItem(id)
                    if (!answers.isNull(id)) changed()
                }, enabled = !vm.busy && (id in marked || marked.size < 2)) {
                    Text((if (id in marked) "★" else "☆") + " 这对我很重要 · ${marked.size}/2")
                }
            }
            item.strings("options").forEachIndexed { i,label ->
                val active = answers.optInt(id,-1) == i
                OutlinedButton({
                    answers = answers.cloneJson().put(id,i)
                    changed()
                    advance()
                }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !vm.busy) {
                    Text((if (active) "✓ " else "") + label, fontWeight = FontWeight.Medium)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({
                    if (answers.isNull(id)) marked = marked - id
                    index--
                },enabled = !vm.busy && index > 0) { Text("上一题") }
                if (!answers.isNull(id)) TextButton({
                    answers = answers.cloneJson().apply { remove(id) }
                    marked = marked - id
                    changed()
                },enabled = !vm.busy) { Text("清除回答") }
                TextButton({
                    if (answers.isNull(id)) marked = marked - id
                    advance()
                },enabled = !vm.busy) { Text(if (answers.isNull(id)) "跳过" else "下一题") }
            }
        }
    }
    if (enoughFriendAnswers(items,answers)) Button({ progress.save(vm,register) },
        Modifier.fillMaxWidth(),enabled = !vm.busy) { Text("去报名") }
    TextButton(done,enabled = !vm.busy) { Text("保存并返回") }
}

@Composable
private fun ActivityEditor(vm: FriendshipViewModel, initial: JSONObject, questions: JSONObject,
                           save: (JSONObject)->Unit) {
    val values = remember { initial.rows("activities").toMutableStateList() }
    val menu = questions.rows("activities")
    val names = menu.associate { it.getString("id") to it.getString("name") }
    val goals = listOf("享受运动","轻松娱乐","共同进步","长期坚持","互相监督","随缘体验").intersect(questions.strings("tags").toSet())
    FriendPanel {
        FriendTitle("选择活动 · ${values.size}/12", R.drawable.mint_calendar_days)
        FriendHint("同一活动至少一人要选具体时段。双方时间都灵活时无法推荐。确认后才会使用活动偏好。")
        menu.groupBy { it.getString("category") }.forEach { (category,items) ->
            FriendHint(category)
            FriendChips(items.associate { it.getString("id") to it.getString("name") },values.map { it.getString("id") }) { id ->
                val index = values.indexOfFirst { it.field("id") == id }
                if (index >= 0) values.removeAt(index)
                else if (values.size < 12) values.add(friendJson("id" to id,"slots" to JSONArray(),"level" to 2,
                    "desiredLevel" to 0,"frequency" to 2,"goal" to goals.firstOrNull(),"note" to "","longTerm" to true))
            }
        }
    }
    values.forEachIndexed { index, value -> key(value.getString("id")) {
        val slots = value.strings("slots")
        fun edit(k:String,v:Any) { values[index] = value.cloneJson().put("confirmed",false).put(k,v) }
        FriendPanel {
            FriendTitle(names[value.getString("id")] ?: value.getString("id"), R.drawable.mint_clock_3)
            FriendCheck("想长期一起活动",value.optBoolean("longTerm")) { edit("longTerm",it) }
            FriendCheck("时间灵活","any" in slots) { edit("slots",if (it) JSONArray().put("any") else JSONArray()) }
            if ("any" !in slots) {
                val recurring = value.optBoolean("longTerm")
                val week = listOf("一","二","三","四","五","六","日")
                val dates = remember { (0L..27L).map { LocalDate.now(campusZone).plusDays(it).toString() } }
                var exact by remember(recurring) { mutableStateOf(!recurring) }
                if (recurring) FriendCheck("选具体日期",exact) { exact = it }
                var day by remember(exact) { mutableStateOf(if (exact) dates.first() else "1") }
                val periods = mapOf("morning" to "上午","afternoon" to "下午","evening" to "晚上")
                FriendChips(if (exact) dates.associateWith { it.drop(5) } else
                    week.mapIndexed { i,c -> (i+1).toString() to "周$c" }.toMap(), listOf(day)) { day = it }
                FriendChips(periods.mapKeys { "$day:${it.key}" },slots) { edit("slots",JSONArray(slots.toggleItem(it))) }
                FriendHint("已选时段 · 点击下方时段可移除")
                FriendChips(slots.associateWith {
                    val d = it.substringBefore(':')
                    (if (d.length == 1) "周" + week[d.toInt()-1] else d) + periods[it.substringAfter(':')]
                },slots) { edit("slots",JSONArray(slots-it)) }
            }
            val levels = mapOf("1" to "新手","2" to "普通","3" to "熟练")
            for ((k,label) in mapOf("level" to "自己的水平","desiredLevel" to "期待对方","frequency" to "活动频率")) {
                FriendHint(label)
                FriendChips(when (k) {
                    "level" -> levels
                    "desiredLevel" -> mapOf("0" to "不限") + levels
                    else -> mapOf("1" to "偶尔","2" to "每周","3" to "经常")
                },listOf(value.optInt(k).toString())) { edit(k,it.toInt()) }
            }
            FriendHint("活动目的")
            FriendChips(goals.associateWith { it },listOf(value.field("goal"))) { edit("goal",it) }
            FriendInput("补充说明 · 审核后展示",value.field("note")) { edit("note",it) }
            FriendCheck("确认时间、水平、频率、长期意愿和目标",value.optBoolean("confirmed")) { edit("confirmed",it) }
        }
    } }
    if (values.any { it.strings("slots").isEmpty() }) FriendHint("请为每个活动选择可用时段")
    Button({ save(friendJson("activities" to JSONArray(values))) },Modifier.fillMaxWidth().heightIn(min = 50.dp).mintPress(),
        enabled = !vm.busy && values.none { it.strings("slots").isEmpty() || !it.optBoolean("confirmed") }) { Text("保存活动需求") }
}
