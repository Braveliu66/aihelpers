package cn.youpu.campus

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
    Surface(onClick=open,shape=RoundedCornerShape(22.dp),color=c.surface,modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(if(campus) "校园订阅" else "消息中心",fontWeight=FontWeight.Bold)
            Text("${list.size} 条未读",fontSize=21.sp,color=c.primary,fontWeight=FontWeight.Bold)
            if(wide) list.take(3).forEach { Text(it.title,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=14.sp) }
            if(list.isEmpty()) Text(if(campus) "在通知设置中订阅栏目" else "没有未读消息",fontSize=13.sp,color=c.onSurfaceVariant)
        }
    }
}

@Composable
internal fun MessageScreen(model:CampusModel,journal:JournalSession,initialSettings:Boolean,initialId:String?=null,
                           close:()->Unit,open:(String)->Unit) {
    val owner=journal.owner
    val app=model.getApplication<Application>()
    val all=messages(owner)
    val scope=rememberCoroutineScope()
    val c=MaterialTheme.colorScheme
    var settings by rememberSaveable { mutableStateOf(initialSettings) }
    var category by rememberSaveable { mutableStateOf("全部") }
    var unread by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var detail by rememberSaveable { mutableStateOf(initialId?.takeIf { it.isNotBlank() }) }
    var confirm by remember { mutableStateOf(emptySet<String>()) }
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
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
            TextButton(close) { Text("返回") }
            Text("登录后使用消息中心和通知设置。")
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
            try { safelyMessage(owner) { syncMessages(app,owner) } } finally { busy=false }
        }
    }
    LaunchedEffect(current?.id) {
        if(current!=null && (current.admin || !current.read)) safelyMessage(owner) { messageAction(app,owner,setOf(current.id),"read") }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=16.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            TextButton(::back) { Text("返回") }
            Text(if(detail==null) "消息中心" else "消息详情",Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=21.sp)
            if(detail==null) {
                TextButton(::refresh,enabled=!busy) { Text("刷新") }
                TextButton({ settings=true }) { Text("设置") }
            }
        }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(problem?.first==owner) Text(problem!!.second,color=c.error,fontSize=13.sp)
        if(detail!=null) {
            if(current==null) {
                Text("消息已撤回、过期或暂不可用。",Modifier.padding(18.dp))
                return@Column
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(15.dp)) {
                Text(messageTypes[current.type].orEmpty()+"  ·  "+messageStamp.format(Instant.ofEpochMilli(current.time)),color=c.primary)
                Text(current.title,fontWeight=FontWeight.Bold,fontSize=23.sp)
                Text(current.body,lineHeight=26.sp)
                if(current.admin) Text("管理员可查看本通知的送达和阅读时间。",fontSize=13.sp,color=c.onSurfaceVariant)
                if(current.target.isNotBlank()) Button({ open(current.target) }) { Text("打开 "+current.target.substringBefore(':')) }
                Row {
                    TextButton({ act(setOf(current.id),if(current.favorite) "unfavorite" else "favorite") }) {
                        Text(if(current.favorite) "取消收藏" else "收藏")
                    }
                    TextButton({ confirm=setOf(current.id) }) { Text("删除",color=c.error) }
                }
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                for(name in listOf("全部","教务","校园","规划","AI","互动","系统","收藏")) {
                    FilterChip(category==name,{ category=name; selected=emptySet() },{ Text(name) })
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                if(selected.isEmpty()) {
                    FilterChip(unread,{ unread=!unread },{ Text("未读 ${list.count { !it.read }}") })
                    TextButton({ act(list.filterNot { it.read }.mapTo(hashSetOf()) { it.id },"mark") },enabled=list.any { !it.read }) { Text("全部已读") }
                    TextButton({ confirm=list.mapTo(hashSetOf()) { it.id } },enabled=list.isNotEmpty()) { Text("清理当前列表") }
                } else {
                    TextButton({selected=emptySet()}) { Text("取消 ${selected.size}") }
                    TextButton({selected=list.mapTo(hashSetOf()){it.id}}) { Text("全选") }
                    TextButton({act(selected,"mark")}) { Text("已读") }
                    TextButton({confirm=selected}) { Text("删除",color=c.error) }
                }
            }
            Text("点击查看，长按多选。管理员可查看其发布通知的送达时间和首次打开时间。批量标记不会发送阅读回执。",fontSize=12.sp,color=c.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(list.isEmpty()) item {
                    Text(if(unread) "当前没有未读消息" else "暂无消息",Modifier.padding(20.dp),color=c.onSurfaceVariant)
                }
                items(list,key={it.id}) { m ->
                    fun toggle() { selected=if(m.id in selected) selected-m.id else selected+m.id }
                    val bg=when { m.id in selected -> c.primaryContainer; m.read -> c.surface; else -> c.surfaceVariant }
                    Surface(color=bg,shape=RoundedCornerShape(18.dp)) {
                        Column(Modifier.fillMaxWidth().combinedClickable(onLongClick=::toggle,onClick={
                            if(selected.isNotEmpty()) toggle() else detail=m.id
                        }).padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                val prefix=if(m.id in selected) "✓ " else if(!m.read) "● " else ""
                                Text(prefix+messageTypes[m.type].orEmpty()+if(m.favorite) "  ★" else "",Modifier.weight(1f),fontSize=13.sp,color=c.primary)
                                Text(messageStamp.format(Instant.ofEpochMilli(m.time)),fontSize=12.sp,color=c.onSurfaceVariant)
                            }
                            Text(m.title,fontWeight=if(m.read) FontWeight.Medium else FontWeight.Bold,fontSize=17.sp)
                            if(m.body.isNotBlank()) Text(m.body,maxLines=2,overflow=TextOverflow.Ellipsis,color=c.onSurfaceVariant,fontSize=14.sp)
                        }
                    }
                }
            }
        }
    }
    if(confirm.isNotEmpty()) AlertDialog(onDismissRequest={confirm=emptySet()},
        title={Text("删除 ${confirm.size} 条消息？")}, text={Text("原始内容和个人计划会保留。已同步的消息也会从其他设备移除。")},
        confirmButton={TextButton({ act(confirm,"delete");detail=null;confirm=emptySet() }) {Text("删除")}},
        dismissButton={TextButton({confirm=emptySet()}) {Text("取消")}})
}
