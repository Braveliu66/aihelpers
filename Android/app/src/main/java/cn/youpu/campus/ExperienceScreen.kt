package cn.youpu.campus

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import cn.youpu.campus.R.drawable as Art
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
private fun JSONObject.time(key: String = "created") = timeFormat.format(Instant.ofEpochSecond(optLong(key)))
private fun JSONObject.stateName() = when (optString("state")) {
    "pending" -> "待审核"
    "returned" -> "已退回"
    "approved" -> "待本机保存"
    else -> if (optString("kind") == "help") (if (optBoolean("solved")) "已解决" else "待解决") else "经验"
}

@Composable
internal fun ExperienceScreen(app: Application, owner: String, live: LiveUpdates?, initialPost: String? = null, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val b = remember(owner,initialPost) { ExperienceBoard(app,owner,scope) }
    val scroll = listOf(rememberLazyListState(),rememberLazyListState(),rememberLazyListState())
    val draft = b.draft
    val p = b.current
    val mine = b.mine
    val names = mapOf("menu" to "我的","posts" to "我的发帖与审核","answers" to "我的回答",
        "favorites" to "我的收藏","local" to "已转为经验 · 仅本机","inbox" to "互动消息")
    fun back() {
        when {
            b.busy -> return
            draft != null -> b.draft = null
            p != null -> b.run { b.current = null; b.load() }
            b.denied -> close()
            mine.isNotEmpty() -> b.show(if (mine == "menu" || mine == "inbox") "" else "menu")
            else -> close()
        }
    }
    BackHandler { back() }
    LaunchedEffect(b) {
        if (initialPost == null) b.show("") else b.run {
            val id = runCatching { java.util.UUID.fromString(initialPost).toString() }.getOrNull()
            if (id == null) b.message = "帖子链接无效，请返回查看最新消息"
            else b.readDetail(id,withProfile = true)
        }
    }
    OnLiveUpdate(live, "experience") {
        // 互动只更新本人消息，不重新下载分页列表或打断正在编辑的草稿。
        snapshotFlow { !b.busy && b.draft == null }.first { it }
        if (!b.denied && b.mine != "local") b.run { b.me = b.store.get("/me") }
    }
    // 只在有待转换记录且模块可见时复查审核结果，绝不触发教务登录。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pending = b.me.rows("archives").any { !it.optBoolean("finished") && it.optString("state") != "returned" }
    LaunchedEffect(lifecycle, pending) {
        if (pending) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(30_000)
                if (!b.busy && b.draft == null && b.current == null && b.mine != "local") {
                    b.run {
                        val next = b.store.get("/me")
                        val changed = b.store.reconcile(next)
                        if (changed || next.optJSONArray("archives")?.toString() != b.me.optJSONArray("archives")?.toString()) {
                            b.load()
                        }
                    }
                }
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding()
        .wrapContentWidth().widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 12.dp)
        .mintEnter(if (draft != null) "draft" else p?.optString("id") ?: mine)) {
        val title = when {
            draft != null -> if (draft.source != null) "转为经验帖" else if (draft.kind == "help") "发起求助" else "写经验"
            p != null -> p.stateName()
            else -> names[mine] ?: "经验分享"
        }
        MintTopBar(title, ::back) {
            if (p == null && draft == null && mine.isEmpty() && !b.denied) {
                TextButton({ b.show("inbox") }) { Text(if (b.unread>0) "消息 ${b.unread}" else "消息") }
                TextButton({ b.show("menu") }) { Text("我的") }
            }
        }
        if (b.busy && !b.previewing && (draft != null || p == null && b.items.isEmpty())) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (b.message.isNotEmpty()) {
            Text(b.message,Modifier.padding(vertical=8.dp),color=MaterialTheme.colorScheme.primary)
            if (!b.denied && mine.isEmpty() && p == null && draft == null && b.items.isEmpty())
                TextButton({ b.show("local") }) { Text("离线查看本机转帖记录") }
        }
        when {
            draft != null -> WriteExperience(b,draft)
            p != null -> ExperienceDetail(b,p)
            mine == "local" -> ExperienceList(b,scroll[2])
            b.denied -> {
                Button({ b.show("") }) { Text("重新读取本地身份") }
                TextButton({ b.show("local") }) { Text("查看本机转帖记录") }
            }
            mine == "menu" -> MarketPanel(Modifier.verticalScroll(rememberScrollState())) {
                AuthorName(b.me.optString("alias"), Modifier.fillMaxWidth(), large = true)
                for (key in listOf("posts","answers","favorites","local","inbox")) {
                    TextButton({ b.show(key) },Modifier.fillMaxWidth()) { Text(names.getValue(key)) }
                }
                HorizontalDivider()
                Text("个人资料与站内提醒",Modifier.padding(vertical=12.dp),fontWeight=FontWeight.Bold)
                for ((k,label) in listOf("college" to "使用已核验的学院资料","answers" to "有人回答我的问题",
                    "replies" to "评论与回复","accepted" to "我的回答被采纳")) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(label,Modifier.weight(1f))
                        Switch(b.me.optBoolean(if (k=="college") "useCollege" else k),{ on -> b.run {
                            b.store.post(JSONObject().put("op","setting").put("kind",k).put("enabled",on))
                            b.load()
                        } },enabled=!b.busy)
                    }
                }
                Text(b.colleges[b.me.optString("college")]?.let { "已核验 · $it" } ?:
                    "未使用有效学院资料时，仅展示全校内容及自己的发帖。不会访问教务网站。",fontSize=13.sp)
            }
            mine=="inbox" -> LazyColumn(verticalArrangement = marketGap) {
                if (b.me.rows("messages").isEmpty()) item { Text("暂无互动消息") }
                items(b.me.rows("messages")) { n ->
                    ListItem(headlineContent={ Text(n.getString("title")) },supportingContent={ Text(
                        (if (n.optBoolean("seen")) "" else "● 未读 · ") + when(n.getString("kind")){
                            "answer" -> "收到新回答"; "accepted" -> "你的回答已被采纳"; else -> "收到评论或回复"
                        }) },modifier=Modifier.mintPress().clip(marketRound).clickable { b.run {
                            b.store.post(JSONObject().put("op","read").put("id",n.getString("id")))
                            b.current=b.store.detail(n.getString("post"))
                        } })
                }
            }
            else -> {
                if (mine.isEmpty()) {
                    Row(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
                        listOf("看经验","求助").forEachIndexed { i,label ->
                            SocialChoice(label, b.tab == i) { b.show("", i) }
                        }
                        Spacer(Modifier.weight(1f))
                        Button({ b.draft=ExperienceDraft(b.filters[b.tab].kind) },Modifier.mintPress(),enabled=!b.busy) {
                            Text(if(b.tab==0) "＋ 写经验" else "＋ 求助")
                        }
                    }
                    key(b.tab) { ExperienceSearch(b,scroll[b.tab]) }
                } else TextButton({ b.run { b.load() } }) { Text("刷新") }
                ExperienceList(b,scroll[if (mine.isEmpty()) b.tab else 2])
            }
        }
    }
}

@Composable
private fun ExperienceSearch(b: ExperienceBoard, list: LazyListState) {
    val f=b.filters[b.tab]
    var query by remember { mutableStateOf(f.query) }
    var filter by remember { mutableStateOf(false) }
    fun apply(next: ExperienceFilter) = b.run {
        val filter = next.copy(query=query)
        if (filter != f) {
            b.items = emptyList()
            b.more = false
            b.filters[b.tab] = filter
            list.scrollToItem(0)
        }
        b.load()
    }
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        SocialSearch(query, "搜索标题或正文", Modifier.weight(1f), { query = it.take(120) }) { apply(f) }
        TextButton({ apply(f) }, enabled = !b.busy) { Text("搜索") }
        val count = listOf(f.categories.isNotEmpty(), f.scope.isNotEmpty(), f.sort.isNotEmpty(),
            f.status.isNotEmpty()).count { it }
        SocialFilter(count) { filter = true }
    }
    if (filter) {
        var next by remember { mutableStateOf(f) }
        SocialSheet("筛选与排序", { filter = false }, actions = {
            FilledTonalButton({ filter = false; query = ""; apply(ExperienceFilter(f.kind)) },
                Modifier.weight(1f).mintPress(), enabled = !b.busy) { Text("清空条件") }
            Button({ filter = false; apply(next) }, Modifier.weight(1.4f).mintPress(), enabled = !b.busy) { Text("应用") }
        }) {
            Text("可见范围", fontWeight = FontWeight.SemiBold)
            Picks(mapOf("" to "全部","school" to "全校帖","college" to "学院帖"),setOf(next.scope)){next=next.copy(scope=it)}
            Text(if (f.kind == "help") "解决状态" else "排序", fontWeight = FontWeight.SemiBold)
            if (f.kind=="help") Picks(mapOf("" to "全部","open" to "待解决","solved" to "已解决"),setOf(next.status)){next=next.copy(status=it)}
            else Picks(mapOf("" to "最新","likes" to "最多点赞","favorites" to "最多收藏"),setOf(next.sort)){next=next.copy(sort=it)}
            Text("分类 · 可多选", fontWeight = FontWeight.SemiBold)
            Picks(experienceTopics.associateWith{it},next.categories){next=next.copy(categories=next.categories.toggle(it))}
        }
    }
}

private fun Set<String>.toggle(s:String) = if(s in this) this-s else this+s

@Composable
private fun Picks(options:Map<String,String>,selected:Set<String>,onSelect:(String)->Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        options.forEach { (id, label) ->
            SocialChoice(label, id in selected) { onSelect(id) }
        }
    }
}

@Composable
private fun PostAuthor(post: JSONObject, modifier: Modifier, large: Boolean = false) {
    val name = post.getString("author")
    if (post.optString("orgId").isBlank()) {
        AuthorName(name, modifier, large)
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OrganizationAvatar(post.optString("orgAvatar"), name, if (large) 36 else 26)
        Text(name, Modifier.weight(1f, false), maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.SemiBold)
        Text("认证组织", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
    }
}

@Composable
private fun ExperienceList(b:ExperienceBoard,list: LazyListState) {
    LazyColumn(state=list,verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(vertical=14.dp)) {
        if (b.items.isEmpty() && (!b.busy || b.previewing)) item { Text(if(b.mine=="local") "本机暂无已转换记录" else "暂无匹配的帖子") }
        items(b.items,key = { it.getString("id") }) { p ->
            Surface({ b.open(p) },Modifier.fillMaxWidth().mintPress(),shape=marketRound) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                    Text(p.stateName()+"  ·  "+p.strings("categories").joinToString(" / "),color=MaterialTheme.colorScheme.primary,fontSize=13.sp)
                    Text(p.getString("title"), fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                    Text(p.getString("body"), maxLines = 3, lineHeight = 23.sp, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val colleges=b.colleges
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PostAuthor(p, Modifier.weight(1f))
                        Text(p.time(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(p.strings("colleges").joinToString("、"){ colleges[it]?:"学院" }.ifEmpty{"全校"}, fontSize = 12.sp)
                    Text("讨论 ${p.optInt("count")}     收藏 ${p.optInt("favorites")}"+
                        if(p.optString("kind")=="story")"     赞 ${p.optInt("likes")}" else "",fontSize=13.sp)
                }
            }
        }
        if(b.more) item { TextButton({b.run{b.load(true)}}){Text("加载更多")} }
    }
}

@Composable
private fun ExperiencePicture(b:ExperienceBoard,id:String,local:Boolean=false) {
    var failed by remember(id) { mutableStateOf(false) }
    val picture by produceState<android.graphics.Bitmap?>(null,id,local) {
        try {
            value = if (!local && id.length <= 36) b.store.picture(id) else {
                val jpeg = if (id.length > 36) id else b.store.image(id, true)
                withContext(Dispatchers.Default) { decodeSharePhoto(jpeg, false) }
            }
        } catch(e:CancellationException){ throw e } catch(_:Exception){failed=true}
    }
    var preview by remember(id) { mutableStateOf(false) }
    picture?.let { bitmap ->
        Image(bitmap.asImageBitmap(), "配图", Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height)
            .clip(marketRound).clickable(onClickLabel = "放大配图") { preview = true })
        if (preview) PhotoViewer(1, 0, { preview = false }) { _, modifier -> Image(bitmap.asImageBitmap(), "配图", modifier) }
    }
        ?: Text(if(failed)"图片暂不可用" else "加载配图…")
}

@Composable
private fun WriteExperience(b:ExperienceBoard,d:ExperienceDraft) {
    val context=LocalContext.current
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        b.run {
            for (uri in uris.take(9-d.photos.size)) d.photos=d.photos+encodeSharePhoto(context.contentResolver,uri)
        }
    }
    MarketPanel(Modifier.verticalScroll(rememberScrollState())) {
        if (d.kind == "story") {
            val orgs = b.me.rows("orgs").associate { it.getString("id") to it.getString("name") }
            if (d.base == null && orgs.isNotEmpty()) {
                PublisherChoice(orgs, d.orgId) { d.orgId = it }
            } else if (d.orgId.isNotBlank()) Text("组织身份 · " + d.base?.optString("author").orEmpty())
            if (d.orgId.isNotEmpty()) AgentCaption("使用组织名称和头像，直接发布。")
        }
        if(d.source!=null) Text("经验发布后服务器删除原求助和讨论，完整记录仅保留在本机。请用自己的话补充解决办法。")
        d.base?.optString("reason")?.takeIf{it.isNotBlank()}?.let { Text("退回原因 · $it") }
        OutlinedTextField(d.title,{d.title=it.take(120)},Modifier.fillMaxWidth(),label={Text("标题")},singleLine=true)
        OutlinedTextField(d.body,{d.body=it.take(20000)},Modifier.fillMaxWidth(),minLines=5,label={Text("正文")},
            placeholder={Text(if(d.kind=="help")"遇到了什么问题？试过哪些方法？" else "当时的情况、具体做法和踩过的坑…")})
        Text("分类 · 至少选择一项",fontWeight=FontWeight.Bold)
        Picks(experienceTopics.associateWith{it},d.topics){ d.topics=d.topics.toggle(it) }
        val colleges=b.colleges
        Text("可见范围 · "+d.colleges.joinToString("、"){colleges[it]?:"指定学院"}.ifEmpty{"全校"},fontWeight=FontWeight.Bold)
        if (d.base==null&&d.source==null) {
            Text("不选学院时全校可见。可多选，提交后固定。",fontSize=13.sp)
            Picks(colleges,d.colleges){d.colleges=d.colleges.toggle(it)}
        }
        d.photos.forEachIndexed { i,id ->
            key(id,i) { ExperiencePicture(b,id) }
            TextButton({d.photos=d.photos.filterIndexed { index,_ -> index!=i }}){Text("移除第 ${i+1} 张")}
        }
        if(d.photos.size<9) OutlinedButton({picker.launch("image/*")},enabled=!b.busy){Text("添加配图 · ${d.photos.size}/9")}
        Button({b.submit(d)},Modifier.fillMaxWidth().mintPress(),enabled=!b.busy&&d.topics.isNotEmpty()&&d.title.isNotBlank()&&d.body.isNotBlank()) {
            Text(if (d.orgId.isEmpty()) "提交审核" else "直接发布")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ColumnScope.ExperienceDetail(b:ExperienceBoard,p:JSONObject) {
    val id=p.getString("id")
    val help=p.getString("kind")=="help"
    val local=p.has("localStory")
    val public=p.getString("state")=="published" && !local
    val mine=p.optBoolean("owned")
    val accepted=p.optString("accepted")
    val solved=p.optBoolean("solved")
    val replies=p.rows("replies")
    var discussion by remember(id) { mutableStateOf(false) }
    val conversion=p.optJSONObject("conversion")
    val label=conversionLabel(mine,solved,conversion?.optString("state").orEmpty())
    var action by remember(id){mutableStateOf("")}
    var target by remember(id){mutableStateOf<String?>(null)}
    var text by remember(id){mutableStateOf("")}
    fun ask(op:String,rid:String?=null){ action=op;target=rid;text="" }
    LazyColumn(Modifier.weight(1f).clip(marketRound).background(MaterialTheme.colorScheme.surface),
        verticalArrangement=Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(14.dp)) {
        item {
            PostAuthor(p, Modifier.fillMaxWidth(), large = true)
            p.optString("orgIntro").takeIf { it.isNotBlank() }?.let { AgentCaption(it) }
            Text(p.getString("title"), Modifier.padding(vertical = 10.dp), fontSize = 22.sp, lineHeight = 30.sp,
                fontWeight = FontWeight.Bold)
            Text(p.time(), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if(p.optLong("updated")!=p.optLong("created")) Text("编辑于 "+p.time("updated"),fontSize=12.sp)
            Text(p.strings("categories").joinToString(" · ")+"  /  "+
                p.strings("colleges").joinToString("、"){b.colleges[it]?:"指定学院"}.ifEmpty{"全校"},
                color=MaterialTheme.colorScheme.primary,fontSize=13.sp)
            if(p.optString("reason").isNotBlank()) Text("退回原因 · "+p.getString("reason"))
            Text(p.getString("body"),Modifier.padding(vertical=14.dp),fontSize=17.sp,lineHeight=27.sp)
        }
        if (!b.previewing) items(p.strings("photos")) { pic -> ExperiencePicture(b,pic,local) }
        item {
            if(local) {
                Text("历史讨论 · 仅本机可见")
                Row {
                    TextButton({b.run{b.current=b.store.detail(p.getString("localStory"))}}){Text("查看经验帖")}
                    TextButton({ask("delete")}){Text("删除本机记录")}
                }
            } else if (!b.previewing) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if(public) {
                        if(help&&mine) TextButton({b.act("solve",enabled=!solved)}){
                            Text(if(solved)"重新打开问题" else "标记已解决")
                        }
                        if(!mine) TextButton({ask("report")}){Text("举报")}
                    }
                    if(mine) {
                        if(conversion==null&&(public||p.optString("state")=="returned")) TextButton({
                            val linked=b.me.rows("archives").find{ it.getString("story")==id && !it.getBoolean("finished") }
                            if(linked==null) b.draft=ExperienceDraft(p.getString("kind"),p)
                            else b.run{b.draft=ExperienceDraft("story",p,b.store.detail(linked.getString("source")))}
                        }){Text("编辑")}
                        TextButton({ask("withdraw")}){Text("撤下")}
                    }
                }
                if (p.optString("state")=="approved") Text("审核已通过，等待提交设备保存最新讨论。")
                if (!public && mine && p.optBoolean("hasPublished")) TextButton({b.run{b.current=b.store.detail(id)}}){Text("查看已公开版本")}
            }
            HorizontalDivider()
            if(public||local) TextButton({ discussion = true },Modifier.fillMaxWidth()) {
                Text((if(help)"回答与追问" else "评论")+" · "+replies.size)
            }
        }
    }
    if (discussion && (public || local)) {
        val byId = replies.associateBy { it.getString("id") }
        DiscussionSheet(replies.map {
            DiscussionRow(it.getString("id"),if (it.isNull("parent")) null else it.getString("parent"),
                it.getString("author"),it.getString("body"),it.time(),it.getString("id") == accepted)
        },b.busy,5000,{ discussion = false },help,local || b.previewing,actions = { rid ->
            val r = byId.getValue(rid)
            if (help && r.isNull("parent")) {
                val chosen = rid == accepted
                TextButton({b.act("like",rid,!r.getBoolean("liked"))},enabled = !b.busy) {
                    Text((if(r.getBoolean("liked"))"已赞 " else "赞 ")+r.getInt("likes"))
                }
                if(mine) TextButton({b.act("solve",if(chosen)null else rid,!chosen)},enabled = !b.busy) {
                    Text(if(chosen)"取消采纳" else if(!p.isNull("accepted"))"改采纳" else "采纳")
                }
            }
            if(r.optBoolean("owned")) TextButton({ask("remove",rid)}){Text("删除")}
            else TextButton({ask("report",rid)}){Text("举报")}
        }) { parent, body, done -> b.act("reply",parent,body = body,sent = done) }
    }
    if (public) Row(Modifier.fillMaxWidth().padding(vertical = 7.dp).background(
        MaterialTheme.colorScheme.surface.copy(.94f), marketRound).padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton({ discussion = true }, Modifier.weight(1f).mintPress(), enabled = !b.busy,
            contentPadding = PaddingValues(horizontal = 8.dp)) { Text(if (help) "写回答" else "写评论") }
        if (help && label != null) Button({ b.convert(p) }, Modifier.weight(1f).mintPress(), enabled = !b.busy,
            contentPadding = PaddingValues(horizontal = 8.dp)) { Text(label) }
        Row(Modifier.widthIn(max = 165.dp).horizontalScroll(rememberScrollState())) {
            if (!help) ShareReaction(Art.mint_heart, "点赞", p.getInt("likes"), p.getBoolean("liked"), !b.busy) {
                b.act("like", enabled = !p.getBoolean("liked"))
            }
            ShareReaction(Art.mint_star, "收藏", p.getInt("favorites"), p.getBoolean("favorited"), !b.busy) {
                b.act("favorite", enabled = !p.getBoolean("favorited"))
            }
        }
    }
    if(b.prompt) AlertDialog(onDismissRequest={b.prompt=false},title={Text("问题解决了！")},
        text={Text("愿意把解决办法整理成经验，帮助遇到同样问题的同学吗？")},
        confirmButton={Button({b.convert(p)}){Text("转为经验帖")}},
        dismissButton={TextButton({b.prompt=false}){Text("暂时不了")}})
    if(action.isNotEmpty()) {
        val input=action=="report"
        AlertDialog(onDismissRequest={action=""},title={Text(when(action){
            "report"->"举报原因"; "delete"->"删除本机记录？"; "withdraw"->"撤下帖子及讨论？"
            else->"删除发言？"
        })},text={
            if(input) OutlinedTextField(text,{text=it.take(500)},minLines=3)
            else Text("确认后无法恢复。")
        },confirmButton={TextButton({
            if(action=="delete") b.run{b.store.delete(p);b.current=null;b.load()}
            else b.act(action,target,body=text)
            action=""
        },enabled=!b.busy&&(!input||text.isNotBlank())){Text("确认")}},
            dismissButton={TextButton({action=""}){Text("取消")}})
    }
}
