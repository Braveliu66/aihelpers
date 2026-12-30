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
import kotlinx.coroutines.NonCancellable
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection

// 用户自有凭据只随本次确认的 HTTPS 请求发送，不复用校园服务客户端或信任库。
private suspend fun customPortrait(ledger: ModelLedger, endpoint: String, key: String, model: String, prompt: String, tags: List<String>) =
    withContext(Dispatchers.IO) {
        require(compatibleModelUrl(endpoint) && key.isNotBlank() && model.isNotBlank())
        val instruction = """请从用户选择的资料提炼交友倾向，不推断身份、性别、健康或心理诊断。
            输出纯 JSON，结构为 {"friendship":{"values":[],"communication":[],"socialPreference":[]},
            "partner":{"activityGoals":[],"pace":[]},"interests":[]}，数组仅选这些标签：${tags.joinToString()}。"""
        val body = friendJson("model" to model,"messages" to JSONArray()
            .put(friendJson("role" to "system","content" to instruction))
            .put(friendJson("role" to "user","content" to prompt)))
        body.put("max_tokens",1024)
        val api = AssistantConfig(endpoint,model,key)
        val conn = URL(endpoint).openConnection() as HttpsURLConnection
        val ticket = ledger.begin("交友画像",api,body)
        var answer: Answer? = null
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 8000
            conn.readTimeout = 60000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization","Bearer $key")
            conn.setRequestProperty("Content-Type","application/json")
            ensureActive()
            conn.outputStream.use { ensureActive(); it.write(body.toString().toByteArray()) }
            check(conn.responseCode in 200..299)
            val input = conn.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(65536)
                var size = 0
                while (size < buffer.size) {
                    val n = reader.read(buffer,size,buffer.size-size)
                    if (n == -1) break
                    size += n
                }
                require(size < buffer.size)
                String(buffer,0,size)
            }
            val response = JSONObject(input)
            val usage = response.optJSONObject("usage")
            answer = Answer("",tokens=usage?.optInt("total_tokens") ?: 0,
                inputTokens=usage?.optInt("prompt_tokens") ?: 0,outputTokens=usage?.optInt("completion_tokens") ?: 0)
            val data = JSONObject(response.getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content"))
            require(data.keys().asSequence().all { it in setOf("friendship","partner","interests") })
            for (group in listOf("friendship","partner")) {
                if (data.has(group)) require(data.getJSONObject(group).keys().asSequence().all { it in traitNames && traitGroup(it) == group })
            }
            for (field in traitNames.keys) {
                val obj = if (field == "interests") data else data.obj(traitGroup(field))
                if (obj.has(field)) obj.getJSONArray(field).let { list ->
                    require(list.length() <= 32 && (0 until list.length()).all { list.get(it) is String })
                }
            }
            data
        } finally {
            conn.disconnect()
            withContext(NonCancellable) { ledger.foreground(ticket,api,answer) }
        }
    }

private suspend fun sourceText(source: String, day: LocalDate, journal: JournalSession,
                               repo: FriendshipRepository, questions: JSONObject) = when (source) {
    "profile" -> repo.request("profile").field("intro")
    "interests" -> repo.request("profile").strings("interests").joinToString()
    "activities" -> repo.request("activities").rows("activities").joinToString("\n") { a ->
        val name = questions.rows("activities").find { it.field("id") == a.field("id") }?.field("name")
        "$name　${a.field("goal")}　${a.field("note")}"
    }
    "questionnaire" -> {
        val answers = repo.request("answers").obj("answers")
        questions.rows("items").mapNotNull { q ->
            q.strings("options").getOrNull(answers.optInt(q.getString("id"),-1))?.let { q.field("text") + it }
        }.joinToString("\n")
    }
    "focus" -> journal.focus.total(journal.owner,day,ZoneId.systemDefault())?.let {
        "专注 ${it.ms/60000} 分钟，完成 ${it.count} 轮"
    }.orEmpty()
    "tasks" -> journal.read { completed(day).joinToString("\n") { it.title } }
    "journal" -> journal.read { entry(day)?.entry?.let { listOf(it.win,it.obstacle,it.next).filter(String::isNotBlank).joinToString("\n") }.orEmpty() }
    else -> ""
}

private fun buildPortrait(traits: Map<String,List<String>>, sources: List<String>, disclosed: List<String>, rev: Long): JSONObject {
    val output = friendJson("sourceCategories" to JSONArray(sources),"publicFields" to JSONArray(disclosed),"revision" to rev,
        "friendship" to JSONObject(),"partner" to JSONObject())
    for ((key,values) in traits) {
        val obj = if (key == "interests") output else output.getJSONObject(traitGroup(key))
        obj.put(key,JSONArray(values))
    }
    return output
}

@Composable
internal fun PortraitEditor(vm: FriendshipViewModel, journal: JournalSession, status: JSONObject, done: () -> Unit) {
    val vault = remember { vm.repo.file("provider") }
    var endpoint by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var custom by remember { mutableStateOf(false) }
    var questions by remember { mutableStateOf<JSONObject?>(null) }
    var rev by remember { mutableLongStateOf(0L) }
    var traits by remember { mutableStateOf(mapOf<String,List<String>>()) }
    var sources by remember { mutableStateOf(listOf<String>()) }
    var disclose by remember { mutableStateOf(listOf<String>()) }
    val input = remember { mutableStateMapOf<String,String>() }
    var day by remember { mutableStateOf(LocalDate.now()) }
    val provider = status.field("provider")
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) {
        try {
            preview = vm.ownSnapshot()?.takeIf { it.has("portrait") }
            val p = vm.repo.request("portrait")
            preview = preview?.cloneJson()?.put("portrait",p)
            vm.repo.cache("portrait",p)
            rev = p.optLong("revision")
            traits = traitNames.keys.associateWith { p.trait(it) }
            sources = p.strings("sourceCategories")
            disclose = p.strings("publicFields")
            questions = vm.repo.request("questions")
            vault.load()?.let { endpoint = it.field("endpoint"); secret = it.field("secret"); model = it.field("model") }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is ApiError && e.status in setOf(401,403)) { preview = null; vm.revokeAccess() }
            vm.error = friendError(e)
        }
    }
    val q = questions
    if (q == null) {
        if (preview != null) OwnFriendPreview(preview!!)
        else if (vm.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val tags = q.strings("tags")
    FriendPanel {
        FriendTitle("从日常中找共同点", R.drawable.mint_sparkles)
        FriendHint("可以直接在下方手动选标签。只有你选中的片段才会进入预览，确认发送后模型才会收到内容。")
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, RoundedCornerShape(16.dp)),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconButton({ day = day.minusDays(1) }, Modifier.mintPress()) { Glyph(R.drawable.mint_chevron_left, "前一天") }
            Text(day.toString(), fontWeight = FontWeight.SemiBold)
            val enabled = day < LocalDate.now()
            IconButton({ day = day.plusDays(1) }, Modifier.mintPress(), enabled = enabled) {
                Glyph(R.drawable.mint_chevron_right, "后一天", MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else .3f))
            }
        }
        friendSources.forEach { (id,label) ->
            val daily = id in setOf("journal","focus","tasks")
            val k = if (daily) "$id/$day" else id
            FriendCheck(label + if (daily) " · $day" else "",k in input) { on ->
                if (!on) input.remove(k) else vm.execute {
                    val text = sourceText(id,day,journal,vm.repo,q)
                    if (text.isBlank()) vm.error = "这项暂时没有可用内容。"
                    else input[k] = text.take(4000)
                }
            }
        }
        input.keys.toList().forEach { k ->
            FriendInput(friendSources[k.substringBefore('/')] + k.removePrefix(k.substringBefore('/')),input[k].orEmpty(),4000) { input[k] = it }
            TextButton({ input.remove(k) }) { Text("移除这段") }
        }
    }
    FriendPanel {
        FriendTitle("本次分析", R.drawable.mint_shield_check)
        FriendChips(mapOf("platform" to "问小懂提供","custom" to "自定义模型"),listOf(if (custom) "custom" else "platform")) { custom = it == "custom" }
        if (custom) {
            FriendInput("完整 HTTPS 地址（兼容 chat/completions）",endpoint,500) { if (it != endpoint) secret = ""; endpoint = it }
            FriendInput("模型名称",model,100) { model = it }
            ModelKeyField(secret,"API 密钥") { secret = it }
            Row {
                TextButton({ vm.execute { vault.save(friendJson("endpoint" to endpoint,"secret" to secret,"model" to model)); vm.notice = "已加密保存在本机" } },
                    enabled = compatibleModelUrl(endpoint) && secret.isNotBlank()) { Text("本机保存配置") }
                TextButton({ vm.execute { vault.forget(); secret = ""; endpoint = ""; model = "" } }) { Text("清除配置") }
            }
        }
        val destination = if (custom) "$endpoint · $model · 个人账户付费"
            else if (provider.isBlank()) "平台模型尚未配置，可手动填写" else "问小懂 → $provider · 使用平台额度"
        FriendHint(destination)
        val parts = input.filterValues { it.isNotBlank() }
        val text = parts.entries.joinToString("\n") { friendSources[it.key.substringBefore('/')] + "：" + it.value.trim() }
        val selected = parts.keys.map { it.substringBefore('/') }.distinct()
        var confirm by remember(text,destination) { mutableStateOf(false) }
        Button({ confirm = true }, Modifier.fillMaxWidth().mintPress(), enabled = !vm.busy && text.length in 1..4000 &&
            (if (custom) compatibleModelUrl(endpoint) && secret.isNotBlank() && model.isNotBlank() else provider.isNotBlank())) {
            Text("预览并授权一次（${text.length}/4000）")
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, containerColor = MaterialTheme.colorScheme.surface,
            title = { FriendTitle("确认本次外发", R.drawable.mint_shield_check) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(destination)
                    FriendHint("以下内容用于生成交友画像草稿。生成后会替换编辑中的标签，需再次确认才用于匹配。")
                    Text(text)
                }
            },confirmButton = {
                TextButton({ confirm = false; vm.execute {
                    val draft = if (custom) {
                        // 自配密钥和所选资料不会发给平台。外发前只重新核对当前设备会话与参与资格。
                        if (!vm.repo.request("status").optBoolean("eligible")) throw ApiError(403)
                        try { customPortrait(journal.ledger,endpoint,secret,model,text,tags) }
                        catch (e: ModelError) { vm.notice = e.hint; return@execute }
                    }
                    else vm.repo.request("portrait/generate","POST",friendJson("consent" to true,"text" to text,
                        "provider" to provider,"sourceCategories" to JSONArray(selected)))
                    val next = traitNames.keys.associateWith { draft.trait(it).distinct() }
                    require(next.values.any { it.isNotEmpty() } && next.values.all { v -> v.size <= 32 && v.all { it in tags } })
                    traits = next
                    sources = selected
                    disclose = emptyList()
                    input.clear()
                    vm.notice = "画像草稿已生成，请核对下方标签"
                } }) { Text("同意本次发送") }
            },dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
    FriendPanel {
        FriendTitle("用于匹配的标签", R.drawable.mint_heart)
        FriendHint("可逐项修正或取消。对方能看到所用资料类别，只有勾选公开的标签会展示给对方。")
        if (sources.isNotEmpty()) Text("依据 · " + sources.mapNotNull { friendSources[it] }.joinToString("、"))
        var expanded by remember { mutableStateOf("") }
        traitNames.forEach { (key,name) ->
            val current = traits[key].orEmpty()
            FriendLink("$name · " + current.joinToString("、").ifEmpty { "点选标签" }) { expanded = if (expanded == key) "" else key }
            if (expanded == key) {
                FriendChips(tags.associateWith { it },current) {
                    if (it in current || current.size < 32) traits = traits + (key to current.toggleItem(it))
                    else vm.error = "每项最多选择 32 个标签。"
                }
                FriendCheck("公开$name",key in disclose) { disclose = disclose.toggleItem(key) }
            }
        }
        Button({ vm.execute {
            val card = buildPortrait(traits,sources,disclose,rev)
            vm.repo.request("portrait","PUT",card)
            vm.repo.cache("portrait",card)
            vm.notice = "已确认画像，报名后请在截止前更新"
            done()
        } }, Modifier.fillMaxWidth().heightIn(min = 50.dp).mintPress(), enabled = !vm.busy) { Text("确认用于匹配") }
        TextButton({ vm.execute {
            vm.repo.request("portrait","PUT",buildPortrait(traitNames.keys.associateWith { emptyList() },emptyList(),emptyList(),rev))
            vm.repo.cache("portrait",JSONObject())
            done()
        } }, enabled = !vm.busy) { Text("撤销画像授权并清空标签", color = MaterialTheme.colorScheme.error) }
    }
}
