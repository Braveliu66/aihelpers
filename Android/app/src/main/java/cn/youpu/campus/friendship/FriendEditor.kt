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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal fun List<String>.toggleItem(item:String) = if (item in this) this - item else this + item

@Composable
internal fun FriendEditor(vm: FriendshipViewModel, page: String, status: JSONObject, done: () -> Unit) {
    val path = when (page) { "搭子需求" -> "activities"; "性格与价值观" -> "answers"; else -> "profile" }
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
                data = value.await().also { if (path == "profile") vm.repo.cache(path,it) }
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
        else -> QuestionEditor(vm,initial,questions,save)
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

@Composable
private fun QuestionEditor(vm: FriendshipViewModel, initial: JSONObject, questions: JSONObject,
                           save: (JSONObject)->Unit) {
    var answers by remember { mutableStateOf(initial.obj("answers")) }
    val questionsList = questions.rows("items")
    FriendPanel(accent = true) {
        FriendTitle("已答 ${answers.length()} / ${questionsList.size} 题", R.drawable.mint_list_checks)
        if (questionsList.isNotEmpty()) LinearProgressIndicator(
            progress = { (answers.length().toFloat() / questionsList.size).coerceAtMost(1f) }, modifier = Modifier.fillMaxWidth())
        FriendHint("交朋友需共同回答至少 4 题，覆盖至少 2 个维度。答满 8 道共同题目可充分体现契合度。答案不会展示。")
    }
    questionsList.forEachIndexed { index, item ->
        if (index == 12) FriendTitle("本周补充")
        val id = item.getString("id")
        val answer = answers.optInt(id,-1).toString()
        FriendPanel {
            Text("${index+1} · ${item.field("text")}",fontWeight = FontWeight.Bold)
            FriendChips(item.strings("options").mapIndexed { i,text -> i.toString() to text }.toMap(),listOf(answer)) {
                answers = answers.cloneJson().apply { if (answer == it) remove(id) else put(id,it.toInt()) }
            }
        }
    }
    Button({ save(friendJson("version" to questions.getInt("version"),"answers" to answers)) },
        Modifier.fillMaxWidth().heightIn(min = 50.dp).mintPress(),enabled = !vm.busy) { Text("保存 · 已答 ${answers.length()} 题") }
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
