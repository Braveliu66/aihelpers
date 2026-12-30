package cn.youpu.campus

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val messageTabs = listOf("全部","教务","校园","规划","AI","互动","系统","收藏").associateWith { it }
private val messageStamp=DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())

@Composable
private fun messages(owner:String):List<AppMessage> {
    val box by inbox.collectAsState()
    return remember(owner,box) { if(box.owner!=owner) emptyList() else box.items.filterNot { it.deleted } }
}

@Composable
internal fun messageUnread(owner:String) = messages(owner).count { !it.read }

@Composable
internal fun MessageSummary(owner:String,wide:Boolean,campus:Boolean,open:()->Unit) {
    val app=androidx.compose.ui.platform.LocalContext.current.applicationContext as Application
    val prefs=remember(owner) { MessagePrefs(app,owner) }
    val list=messages(owner).filter { !it.read && (!campus || it.type in channels && prefs.enabled(it.type)) }
    val c=MaterialTheme.colorScheme
    Surface(onClick=open,shape=RoundedCornerShape(20.dp),color=c.surface,modifier=Modifier.fillMaxWidth().mintPress()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if(campus) "校园订阅" else "消息中心",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                Glyph(R.drawable.mint_chevron_right,tint=c.onSurfaceVariant,size=16)
            }
            if(list.isNotEmpty()) Text("${list.size} 条未读",fontSize=21.sp,color=c.primary,fontWeight=FontWeight.Bold)
            if(wide) list.take(3).forEach { Text(it.title,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=14.sp) }
            if(list.isEmpty()) Text(if(campus) "在通知设置中订阅栏目" else "没有未读消息",fontSize=13.sp,color=c.onSurfaceVariant)
        }
    }
}

@Composable
internal fun MessageScreen(model:CampusModel,journal:JournalSession,initialSettings:Boolean,initialId:String?=null,root:Boolean=false,
                           close:()->Unit,open:(String)->Unit) {
    val owner=journal.owner
    val app=model.getApplication<Application>()
    val all=messages(owner)
    val scope=rememberCoroutineScope()
    val c=MaterialTheme.colorScheme
    var settings by rememberSaveable { mutableStateOf(initialSettings) }
    var conversations by rememberSaveable(owner) { mutableStateOf(root) }
    var category by rememberSaveable { mutableStateOf("全部") }
    var unread by rememberSaveable { mutableStateOf(false) }
    var selected by remember(owner) { mutableStateOf(emptySet<String>()) }
    var detail by rememberSaveable(owner) { mutableStateOf(initialId?.takeIf { it.isNotBlank() }) }
    var confirm by remember(owner) { mutableStateOf(emptySet<String>()) }
    var directoryRefresh by remember(owner) { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val problem by messageProblem.collectAsState()
    val current=all.find { it.id==detail }
    val list=all.filter { (!unread || !it.read) && when(category) {
        "收藏" -> it.favorite; "全部" -> true; else -> messageCategory(it.type)==category
    } }
    fun back() {
        when {
            settings && !initialSettings -> settings=false
            detail!=null -> detail=null
            selected.isNotEmpty() -> selected=emptySet()
            else -> close()
        }
    }
    BackHandler { back() }
    if(owner==GUEST) {
        Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding(),horizontalAlignment=Alignment.CenterHorizontally) {
            MintTopBar(if(settings) "消息通知" else "消息中心",close)
            Column(Modifier.weight(1f).padding(20.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                Box(Modifier.size(68.dp).background(c.primaryContainer,CircleShape),contentAlignment=Alignment.Center) {
                    Glyph(R.drawable.mint_bell,size=30)
                }
                Spacer(Modifier.height(18.dp))
                AgentCaption("登录后使用消息中心和通知设置。")
                GuestNotificationTest(app,initialId=="test")
            }
        }
        return
    }
    if(settings) {
        MessageSettings(app,owner,::back)
        return
    }
    fun act(ids:Set<String>,op:String) {
        selected=emptySet()
        scope.launch { safelyMessage(owner) { messageAction(app,owner,ids,op) } }
    }
    fun refresh() {
        if(busy) return
        scope.launch {
            busy=true
            try {
                safelyMessage(owner) { syncMessages(app,owner) }
                directoryRefresh++
            } finally { busy=false }
        }
    }
    LaunchedEffect(initialId,owner) {
        if(initialId.isNullOrBlank() || !app.currentMessages(owner)) return@LaunchedEffect
        val item=editInbox(app,owner).firstOrNull { it.id==initialId && !it.deleted }
        if(item!=null && !item.admin && item.target.isNotBlank()) {
            editInbox(app,owner) { rows -> rows.map { if(it.id==initialId) it.act("read") else it } }
            open(item.target)
        }
    }
    LaunchedEffect(current?.id) {
        if(current!=null && (current.admin || !current.read)) safelyMessage(owner) { messageAction(app,owner,setOf(current.id),"read") }
    }
    Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding().mintEnter(detail),
        horizontalAlignment=Alignment.CenterHorizontally) {
        MintTopBar(if(detail==null) "消息中心" else "消息详情",::back) {
            if(detail==null) {
                TextButton(::refresh,Modifier.mintPress(),enabled=!busy) { Text("刷新") }
                MintIcon(R.drawable.mint_settings,"通知设置") { settings=true }
            }
        }
        Column(Modifier.widthIn(max=660.dp).fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)) body@{
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(problem?.first==owner) Text(problem!!.second,color=c.error,fontSize=13.sp)
            if(detail==null) {
                ServiceNoticeBanner(app,owner) { id -> detail=id }
                LibraryTabs(linkedMapOf("chat" to "会话","alerts" to "通知"),if(conversations)"chat" else "alerts") {
                    conversations=it=="chat"; selected=emptySet()
                }
                Spacer(Modifier.height(8.dp))
                if(conversations) {
                    ConversationDirectory(app,owner,all,model.live,directoryRefresh,open)
                    return@body
                }
            }
            if(detail!=null) {
                if(current==null) {
                    Text("消息已撤回、过期或暂不可用。",Modifier.padding(18.dp))
                    return@body
                }
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    AgentGroup {
                        Text(messageTypes[current.type].orEmpty()+"  ·  "+messageStamp.format(Instant.ofEpochMilli(current.time)),
                            color=c.primary,style=MaterialTheme.typography.bodySmall)
                        Text(current.title,fontWeight=FontWeight.Bold,fontSize=23.sp,lineHeight=31.sp)
                        if(current.admin) AgentCaption("管理员可查看本通知的送达和阅读时间。")
                        if(current.body.isNotBlank()) {
                            HorizontalDivider(Modifier.padding(vertical=6.dp),color=c.outlineVariant)
                            Text(current.body,lineHeight=27.sp)
                        }
                    }
                    if(current.admin && current.target=="collector") key(owner,current.id) { CollectorChallenge(app,owner,current.id.removePrefix("notice:")) }
                    else if(current.target.isNotBlank()) Button({ open(current.target) },Modifier.fillMaxWidth().mintPress()) {
                        Text("打开 "+current.target.substringBefore(':'))
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        TextButton({ act(setOf(current.id),if(current.favorite) "unfavorite" else "favorite") },Modifier.mintPress()) {
                            Glyph(R.drawable.mint_star,size=18)
                            Text(if(current.favorite) "取消收藏" else "收藏",Modifier.padding(start=6.dp))
                        }
                        TextButton({ confirm=setOf(current.id) }) { Text("删除",color=c.error) }
                    }
                }
            } else {
                LibraryTabs(messageTabs,category) { category=it; selected=emptySet() }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                    if(selected.isEmpty()) {
                        FilterChip(unread,{ unread=!unread },{ Text("未读 ${list.count { !it.read }}") },
                            shape=CircleShape,border=null,colors=FilterChipDefaults.filterChipColors(
                                containerColor=c.surface,selectedContainerColor=c.primaryContainer,selectedLabelColor=c.primary))
                        TextButton({ act(list.filterNot { it.read }.mapTo(hashSetOf()) { it.id },"mark") },enabled=list.any { !it.read }) { Text("全部已读") }
                        TextButton({ confirm=list.mapTo(hashSetOf()) { it.id } },enabled=list.isNotEmpty()) { Text("清理当前列表") }
                    } else {
                        TextButton({selected=emptySet()}) { Text("取消 ${selected.size}") }
                        TextButton({selected=list.mapTo(hashSetOf()){it.id}}) { Text("全选") }
                        TextButton({act(selected,"mark")}) { Text("已读") }
                        TextButton({confirm=selected}) { Text("删除",color=c.error) }
                    }
                }
                Text("长按可删除或多选。管理员可查看所发通知的送达及首次打开时间。批量标记已读不会发送阅读回执。",
                    style=MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant)
                LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    if(list.isEmpty()) item {
                        Column(Modifier.fillMaxWidth().padding(vertical=48.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Glyph(if(category=="收藏") R.drawable.mint_star else R.drawable.mint_bell,size=32)
                            Text(if(unread) "当前没有未读消息" else "暂无消息",Modifier.padding(12.dp),color=c.onSurfaceVariant)
                        }
                    }
                    items(list,key={it.id}) { m ->
                        var menu by remember(owner) { mutableStateOf(false) }
                        fun toggle() { selected=if(m.id in selected) selected-m.id else selected+m.id }
                        val bg=if(m.id in selected) c.primaryContainer else c.surface
                        Surface(color=bg,shape=RoundedCornerShape(18.dp)) {
                            Column(Modifier.fillMaxWidth().mintPress().combinedClickable(
                                onLongClickLabel=if(selected.isEmpty()) "删除或多选" else "切换选择",
                                onLongClick={ if(selected.isEmpty()) menu=true else toggle() },onClick={
                                if(selected.isNotEmpty()) toggle()
                                else if(!m.admin && m.target.isNotBlank()) { act(setOf(m.id),"read");open(m.target) }
                                else detail=m.id
                            }).padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    if(m.id in selected) Glyph(R.drawable.mint_check,"已选择",size=17)
                                    else if(!m.read) Box(Modifier.padding(end=6.dp).size(8.dp).background(c.primary,CircleShape)
                                        .semantics { contentDescription="未读" })
                                    Text(messageTypes[m.type].orEmpty(),Modifier.weight(1f),fontSize=13.sp,
                                        color=if(m.read) c.onSurfaceVariant else c.primary)
                                    if(m.favorite) Glyph(R.drawable.mint_star,"已收藏",size=16)
                                    Spacer(Modifier.width(6.dp))
                                    Text(messageStamp.format(Instant.ofEpochMilli(m.time)),fontSize=12.sp,color=c.onSurfaceVariant)
                                }
                                Text(m.title,fontWeight=if(m.read) FontWeight.Medium else FontWeight.Bold,fontSize=17.sp)
                                if(m.body.isNotBlank()) Text(m.body,maxLines=2,overflow=TextOverflow.Ellipsis,color=c.onSurfaceVariant,fontSize=14.sp)
                            }
                            DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                                DropdownMenuItem(text={ Text("多选") },onClick={menu=false;toggle()})
                                DropdownMenuItem(text={ Text("删除",color=c.error) },onClick={menu=false;confirm=setOf(m.id)})
                            }
                        }
                    }
                }
            }
        }
    }
    if(confirm.isNotEmpty()) AlertDialog(onDismissRequest={confirm=emptySet()},
        title={Text("删除 ${confirm.size} 条消息？")}, text={Text("原始内容和个人计划会保留。已同步的消息也会从其他设备移除。")},
        confirmButton={TextButton({ act(confirm,"delete");detail=null;confirm=emptySet() }) {Text("删除",color=c.error)}},
        dismissButton={TextButton({confirm=emptySet()}) {Text("取消")}})
}
