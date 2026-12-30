package cn.youpu.campus

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

@Composable
private fun PersonCard(row:JSONObject){
    val name=row.str("nickname")
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        if(row.has("avatarVersion"))PublishedBy(row,Modifier.weight(1f))
        else {
            AccountAvatar(AccountAppearance(name,row.str("avatar")),name,36)
            Text(name,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
        }
        if(row.optBoolean("leader"))Text("队长",color=MaterialTheme.colorScheme.primary)
        if(row.optBoolean("confirmed"))TeamSmall("已确认")
    }
}

@Composable
private fun Approval(h:TeamHub,row:JSONObject,full:Boolean){
    val key=row.str("id")
    var reject by remember{mutableStateOf(false)}
    TeamPanel{
        PersonCard(row)
        Text(listOf("college","grade").joinToString(" · "){row.str(it).ifBlank{"未核验"}})
        TeamSmall(listOf("role","experience","note").map{row.str(it)}.filter{it.isNotBlank()}.joinToString(" · "))
        Row{
            Button({h.send(teamAction("accept").put("target",key))},enabled=!full&&!h.sending){Text(if(full)"候补中" else "同意")}
            TextButton({reject=true}){Text("拒绝")}
            TextButton({h.report=teamAction("report").put("target",key)}){Text("举报")}
        }
        if(reject)TeamChoices(listOf("分工不符","时间不合适","暂不合适"),""){
            h.send(teamAction("reject").put("target",key).put("reason",it))
        }
    }
}

@Composable
private fun TeamSummary(h:TeamHub,journal:JournalSession,t:JSONObject,ended:Boolean){
    val joined=t.optBoolean("joined")
    val leader=t.optBoolean("leader")
    val draft=t.optJSONObject("draft")
    val info=if(t.has("title"))t else draft?:t
    val count=t.optInt("count")
    val cap=info.optInt("capacity")
    val open=!ended&&!t.optBoolean("closed")&&h.time<info.optLong("deadline")
    TeamPanel(true){
        TeamSmall(info.str("kind")+" · $count/$cap 人")
        t.optJSONObject("byline")?.let{PublishedBy(it)} ?: TeamSmall(t.str("captain"))
        TeamHeading(info.str("title"))
        Text(teamTime(info.optLong("start"))+" — "+teamTime(info.optLong("end")))
        TeamSmall(info.strings("fields").joinToString(" · "))
        TeamSmall(t.strings("colleges").joinToString("、").ifEmpty{"全校"}+" · "+teamTime(info.optLong("deadline"))+" 截止申请")
        if(info.str("note").isNotBlank())Text(info.str("note"))
        if(ended){
            TeamSmall("只读回顾 · "+teamTime(t.optLong("finish")+604800)+" 后清理")
        }else if(!joined){
            when{
                !open -> TeamSmall("招募已结束")
                t.str("requested").isNotEmpty()->TextButton({h.send(teamAction("withdraw").put("target",t.str("requested")))}){Text(if(count>=cap)"候补中 · 撤回" else "待审批 · 撤回")}
                count>=cap -> TeamSmall("已满员")
                else -> Button({h.showForm=true},Modifier.fillMaxWidth(),enabled=h.ready){Text("申请加入")}
            }
            TextButton({h.report=teamAction("report")}){Text("举报队伍")}
        }else{
            if(draft!=null){
                Text(if(t.optBoolean("pending"))"待审核 · "+draft.str("title") else "已退回 · "+t.str("noteAdmin"))
                TextButton({h.confirm="撤回待审内容？" to {h.send(teamAction("cancelDraft"))}}){Text("撤回修改")}
            }
            Row(Modifier.horizontalScroll(rememberScrollState())){
                if(leader){
                    TextButton({h.open("编辑",h.id)}){Text("修改招募")}
                    if(open && t.has("title"))TextButton({h.confirm="停止招募并关闭未处理申请？" to {h.send(teamAction("stop"))}}){Text("停止招募")}
                    TextButton({h.confirm="解散队伍并进入七天只读期？" to {h.send(teamAction("end"))}}){Text("解散")}
                }else{
                    TextButton({h.confirm="退出后无法查看队内信息，确认退出？" to {h.send(teamAction("leave"))}}){Text("退出队伍")}
                    TextButton({h.report=teamAction("report")}){Text("举报队伍")}
                }
            }
            if(t.has("title"))OutlinedButton({
                val start=t.optLong("start")
                h.confirm="将「"+t.str("title")+"」加入 "+teamTime(start)+" 的待办？" to {
                    journal.write({importTeam(t.str("id"),t.str("title")+" · "+teamTime(start),Instant.ofEpochSecond(start).atZone(teamZone).toLocalDate())}){
                        h.message=if(it)"已加入待办" else "已添加过，请在待办中核对时间"
                    }
                }
            },enabled=!journal.writing){Text("加入我的安排")}
            if(t.optBoolean("offered"))Button({h.confirm="确认接任队长？" to {h.send(teamAction("handover"))}}){Text("接任队长")}
        }
    }
}

@Composable
internal fun TeamRoom(h:TeamHub,journal:JournalSession){
    val t=h.room
    val joined=t.optBoolean("joined")
    val leader=t.optBoolean("leader")
    val members=t.rows("members")
    val ended=h.time>=t.optLong("finish")
    val chat=h.tab=="群聊"
    val board=h.tab=="留言板"
    val total=if(h.time<t.optLong("deadline"))t.optInt("waiting") else 0
    val tabs=buildList{add("留言板");add("群聊");add("成员");if(leader && !ended)add("审批")}
    if(h.showForm && !joined && !ended) TeamApply(h)
    Column(Modifier.fillMaxSize()){
        if(joined){
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                tabs.forEach{label->
                    val badge=when(label){"群聊"->t.optInt("unread");"审批"->total;else->0}
                    FilterChip(h.tab==label,{
                        if(!h.sending && h.tab!=label) {
                            h.tab=label;h.requestOffset=0;h.posts=emptyList();h.older=false;h.load()
                        }
                    },{Text(label+if(badge>0)" $badge" else "")})
                }
            }
        }
        if (joined && h.details) {
            AlertDialog(onDismissRequest={ h.details=false },title={Text("队伍详情")},text={
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TeamSummary(h,journal,t,ended)
                    if (!ended) TextButton({ h.send(teamAction("mute")) }) {
                        Text(if(t.optBoolean("muted")) "恢复群聊提醒" else "群聊免打扰")
                    }
                    TextButton({ h.details=false; h.load() },enabled=!h.busy && !h.sending) { Text("刷新队伍") }
                }
            },confirmButton={TextButton({h.details=false}){Text("关闭")}})
        }
        if(joined && (chat || board)) {
            key(h.id,h.tab) { TeamConversation(h,chat,leader,ended) }
            return@Column
        }
        LazyColumn(Modifier.weight(1f).mintEnter(h.tab),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(vertical=10.dp)){
            if(!joined) item("summary"){TeamSummary(h,journal,t,ended)}
            if(joined){
                when(h.tab){
                    "审批" -> {
                        if(total==0)item{TeamSmall("暂无待审批申请")}
                        if(total>20)item{
                            Row(verticalAlignment=Alignment.CenterVertically){
                                TextButton({h.requestOffset-=20;h.load()},enabled=h.requestOffset>0&&!h.busy){Text("上一页")}
                                TeamSmall("第 ${h.requestOffset/20+1} 页 · 共 $total 人")
                                TextButton({h.requestOffset+=20;h.load()},enabled=h.requestOffset+20<total&&!h.busy){Text("下一页")}
                            }
                        }
                        if(total>0)items(t.rows("requests"),key={it.str("id")}){a->Approval(h,a,t.optInt("count")>=t.optInt("capacity"))}
                    }
                    "成员" -> items(members,key={it.str("id")}){m->
                        val key=m.str("id")
                        TeamPanel{
                            PersonCard(m)
                            if(!ended && key!=h.setup.str("me"))Row{
                                if(leader){
                                    TextButton({h.confirm="邀请 "+m.str("nickname")+" 接任队长？" to {h.send(teamAction("transfer").put("target",key))}}){Text("转让队长")}
                                    TextButton({h.confirm="移除 "+m.str("nickname")+"？" to {h.send(teamAction("remove").put("target",key))}}){Text("移除")}
                                }
                                TextButton({h.report=teamAction("report").put("target",key)}){Text("举报")}
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TeamConversation(h: TeamHub, chat: Boolean, leader: Boolean, ended: Boolean) {
    val t = h.room
    val version = t.str("historyVersion")
    val bySeq = remember(h.posts) { h.posts.associateBy { it.getLong("seq") } }
    var quote by remember(version) { mutableStateOf<Long?>(null) }
    var input by remember { mutableStateOf("") }
    var nonce by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var pinning by remember(leader) { mutableStateOf(false) }
    val pin = h.pin
    var expanded by remember(pin?.optLong("seq")) { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    if (chat) VisibleChat(h.app, h.owner, "临时组队:${h.id}/chat")
    Column(Modifier.fillMaxSize().mintEnter(h.tab)) {
        if (pin != null) {
            Row(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(15.dp))
                .clickable { expanded = true }.padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(R.drawable.mint_megaphone, "置顶公告", size = 17)
                Text(pin.str("body"), Modifier.weight(1f), maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                TeamSmall(if (ended || t.optBoolean("confirmed")) "查看" else "待确认")
            }
            if (expanded) AlertDialog(onDismissRequest={ expanded=false },title={ Text("置顶公告") },text={
                val members = t.rows("members")
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(pin.str("body"))
                    TeamSmall("已确认 ${members.count { it.optBoolean("confirmed") }}/${members.size}")
                }
            },confirmButton={
                if (!ended && !t.optBoolean("confirmed")) TextButton({
                    h.send(teamAction("confirm").put("seq",pin.getLong("seq"))) { expanded=false }
                }) { Text("我知道了") } else TextButton({ expanded=false }) { Text("关闭") }
            },dismissButton={
                if (!ended) TextButton({ expanded=false; h.report=teamAction("report").put("seq",pin.getLong("seq")) }) { Text("举报") }
            })
        }
        val last = h.posts.lastOrNull()
        ChatTimeline(last?.getLong("seq"), last?.optBoolean("own") == true, h.posts.size) { scroll ->
            LazyColumn(Modifier.fillMaxSize(),state=scroll,verticalArrangement=Arrangement.spacedBy(7.dp),
                contentPadding=PaddingValues(vertical=10.dp)) {
                item("start") {
                    Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
                        TeamSmall(if(chat) "只能看到本次入队后的消息" else "分工和集合安排留在这里，新成员也能回看。")
                        if (h.older) TextButton({ h.load(append=true) },enabled=!h.busy && !h.sending) { Text("更早的内容") }
                    }
                }
                itemsIndexed(h.posts,key={ _,p -> p.getLong("seq") }) { index,p ->
                    val previous = h.posts.getOrNull(index - 1)
                    val at = p.getLong("created")
                    val stamp = previous == null || at - previous.getLong("created") >= 300
                    if (stamp) ChatTime(at * 1000)
                    val own = p.optBoolean("own")
                    val seq = p.getLong("seq")
                    val from = publicAuthor(p.optJSONObject("byline"), p.str("name"))
                    val reference = if (p.isNull("reply")) null else {
                        val source = bySeq[p.optLong("reply")]
                        when {
                            source == null -> "引用 · 较早的内容"
                            source.optBoolean("recalled") -> "引用 · 消息已撤回"
                            else -> "引用 · " + source.str("body").take(48)
                        }
                    }
                    // 队内不能靠昵称合并陌生人，重名也应分别显示头像。
                    ChatBubble(from,own,p.str("body"),at * 1000,p.optBoolean("recalled"),
                        continuation = !stamp && own && previous.optBoolean("own") && !previous.optBoolean("recalled"),
                        showName = true, initiator = p.optBoolean("isInitiator"), quote = reference,
                        reply = if (ended) null else ({ quote=seq; pinning=false }),
                        report = if (ended || own) null else ({ h.report=teamAction("report").put("seq",seq) }),
                        recall = if (!ended && own && h.time-at in 0L until 120L) ({
                            h.send(teamAction("recall").put("seq",seq)) {
                                h.posts=h.posts.map { old ->
                                    if (old.getLong("seq") == seq) old.cloneJson().put("recalled",true).put("body","") else old
                                }
                                if (quote == seq) quote=null
                            }
                        }) else null)
                }
            }
        }
        if (ended) {
            TeamSmall("只读回顾 · ${teamTime(t.optLong("finish")+604800)} 后清理")
            return@Column
        }
        val source = quote?.let { bySeq[it] }?.takeUnless { it.optBoolean("recalled") }
        if (source != null) TextButton({ quote=null }) { Text("取消引用 · "+source.str("body").take(30),maxLines=1) }
        if (leader && !chat) Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(pinning,{ pinning=it; quote=null })
            TeamSmall("发布为置顶公告，重新收集确认")
        }
        ChatInput(input,{ input=it.take(1200) },if(chat)"发消息" else "写留言",!h.sending,h.ready) {
            val body=teamAction(if(chat)"chat" else if(pinning)"pin" else "board").put("body",input.trim()).put("nonce",nonce)
            if (source != null) body.put("reply",source.getLong("seq"))
            h.send(body) { input="";quote=null;pinning=false;nonce=UUID.randomUUID().toString() }
        }
    }
}
