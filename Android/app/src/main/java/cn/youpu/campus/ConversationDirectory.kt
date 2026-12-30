package cn.youpu.campus

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private data class Conversation(val target:String,val name:String,val label:String,val unread:Int,
                                val author:PublicAuthor,val muted:Boolean=false,val at:Long=0,val lastChat:Long=at)

internal fun conversationRemovalKey(owner:String,target:String) = "removed-chat-" + readOwner(owner,target)

// 只比较聊天记录。撤回会使最新序号或时间变小，已读、邀约也不应恢复会话。
internal fun conversationVisible(lastChat:Long,removedThrough:Long) = lastChat > removedThrough

@Composable
internal fun ConversationDirectory(app:Application,owner:String,messages:List<AppMessage>,
                                   live:LiveUpdates?,refresh:Int,open:(String)->Unit) {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val c=MaterialTheme.colorScheme
    var rows by remember(owner) { mutableStateOf<List<Conversation>?>(null) }
    var failed by remember(owner) { mutableStateOf(false) }
    var confirm by remember(owner) { mutableStateOf<Conversation?>(null) }
    val prefs=remember(owner) { MessagePrefs(app,owner).data }
    val latest=messages.filter { it.conversation }.distinctBy { it.target }.associateBy { it.target }
    val stamp=remember { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
    val revisions=live?.let { listOf(it.revision("teams"),it.revision("market"),it.revision("friendship")) }
    LaunchedEffect(owner,lifecycle,latest,refresh,revisions) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                val session=DeviceSession(app)
                val items=mutableListOf<Conversation>()
                failed=false
                suspend fun load(block:suspend ()->Unit) {
                    try { block() } catch(e:CancellationException) { throw e }
                    catch(e:ApiError) { if(e.status !in setOf(403,404)) failed=true }
                    catch(_:Exception) { failed=true }
                }
                load {
                    for(room in session.request(owner,"teams?view=mine").rows("items")) {
                        val name=room.field("title").ifBlank { "我的队伍" }
                        val target="临时组队:"+room.getString("id")+"/chat"
                        items.add(Conversation(target,name,"临时组队",room.optInt("unread"),
                            publicAuthor(room.optJSONObject("byline"),name),room.optBoolean("muted"),
                            lastChat=room.optLong("lastChatSeq",latest[target]?.sourceId?.toLongOrNull() ?: 0L)))
                    }
                }
                load {
                    for(row in session.request(owner,"market/inbox").rows("threads")) {
                        val t=MarketThread(row)
                        if(t.folded || t.blocked || t.state=="closed") continue
                        items.add(Conversation("闲置集市:"+t.id,t.peer.name,
                            if(t.state=="pending") "联系申请" else t.title.ifBlank { "闲置集市" },t.unread,t.peer.byline,!t.visible,t.lastAt))
                    }
                }
                load {
                    for(thread in session.request(owner,"friendship/conversations").rows("items")) {
                        val peer=publicAuthor(thread.optJSONObject("peer"),"同频好友")
                        items.add(Conversation("同频交友:"+thread.getString("id"),peer.name,"同频交友",
                            thread.optInt("unread"),peer,at=thread.optLong("at"),
                            lastChat=thread.optLong("lastChatAt",thread.optLong("at"))))
                    }
                }
                if(app.currentMessages(owner)) rows=items.filter {
                    conversationVisible(it.lastChat,prefs.getLong(conversationRemovalKey(owner,it.target),-1L))
                }.sortedByDescending { maxOf(it.at,latest[it.target]?.time ?: 0L) }
                awaitCancellation()
            } finally { rows=null }
        }
    }
    val items=rows
    if(items==null) LinearProgressIndicator(Modifier.fillMaxWidth())
    if(failed) AgentCaption("部分会话暂时无法核实，请联网后刷新。")
    if(items?.isEmpty()==true) {
        Spacer(Modifier.height(32.dp))
        Text("暂无会话",style=MaterialTheme.typography.titleMedium)
        AgentCaption("加入队伍，或从集市和好友开始聊天。有新消息时会话会重新出现。")
        TextButton({open("临时组队")}) { Text("去组队大厅") }
    }
    LazyColumn(Modifier.fillMaxWidth().background(c.surface,MaterialTheme.shapes.large)) {
        items(items.orEmpty(),key={it.target}) { row ->
            Row(Modifier.fillMaxWidth().combinedClickable(onClick={ open(row.target) },
                onLongClickLabel="删除会话",onLongClick={ confirm=row }).padding(14.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                PublisherAvatar(row.author,44)
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(row.name,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(if(row.muted) "免打扰 · "+row.label else latest[row.target]?.body ?: row.label,
                        style=MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    val time=maxOf(row.at,latest[row.target]?.time ?: 0L)
                    if(time>0) Text(stamp.format(Instant.ofEpochMilli(time)),style=MaterialTheme.typography.labelSmall,color=c.onSurfaceVariant)
                    if(row.unread>0 && !row.muted) Badge { Text(if(row.unread>99)"99+" else row.unread.toString()) }
                }
            }
            HorizontalDivider(Modifier.padding(start=70.dp),color=c.outlineVariant)
        }
    }
    confirm?.let { row ->
        AlertDialog(onDismissRequest={ confirm=null },title={ Text("从本机列表删除会话？") },
            text={ Text("仅从当前账号在这台设备上的列表移除。聊天记录和关系都会保留，不影响对方。有新消息时会话会重新出现。") },
            confirmButton={ TextButton({
                if(app.currentMessages(owner)) {
                    prefs.edit().putLong(conversationRemovalKey(owner,row.target),row.lastChat).apply()
                    rows=rows?.filter { it.target!=row.target || conversationVisible(it.lastChat,row.lastChat) }
                }
                confirm=null
            }) { Text("删除",color=c.error) } },
            dismissButton={ TextButton({ confirm=null }) { Text("取消") } })
    }
}
