package cn.youpu.campus

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// 仅管理员公告能声明服务状态。正文只作纯文本展示，不解析地址或修改连接配置。
private val phases=listOf("服务器升级","服务器迁移","维护中","服务已恢复")
internal fun AppMessage.servicePhase():String? {
    if (!admin || type!="system" || target.isNotEmpty()) return null
    val heading=title.trim()
    return phases.firstOrNull { heading==it || heading.startsWith("【$it】") }
}

internal data class ServiceStamp(val time:Long,val id:String)
internal fun latestServiceNotice(items:List<AppMessage>,previous:ServiceStamp?):ServiceStamp? =
    items.asSequence().filter { it.servicePhase()!=null }
        .map { ServiceStamp(it.time,it.id) }.plus(listOfNotNull(previous))
        .maxWithOrNull(compareBy<ServiceStamp> { it.time }.thenBy { it.id })

// 只保留最新编号与时间。新状态已读、删除或撤回后，不再回退到先前的停机预告。
internal fun MessagePrefs.serviceStamp():ServiceStamp? =
    data.getString("service-notice",null)?.let { ServiceStamp(data.getLong("service-time",0),it) }

internal fun AppMessage.serviceExpiry() = time + (if(servicePhase()=="服务已恢复") 1 else 7) * 86_400_000L
internal fun AppMessage.showServiceNotice(latest:ServiceStamp?,now:Long) =
    !read && !deleted && latest?.id==id && servicePhase()!=null && now<serviceExpiry()

@Composable
internal fun ServiceNoticeBanner(app:Application,owner:String,open:(String)->Unit) {
    val box by inbox.collectAsState()
    if(box.owner!=owner) return
    val prefs=remember(owner) { MessagePrefs(app,owner) }
    val stamp=prefs.serviceStamp() ?: return
    val item=box.items.firstOrNull { it.id==stamp.id } ?: return
    if(!item.showServiceNotice(stamp,System.currentTimeMillis())) return
    var hidden by remember(owner,item.id) {
        mutableStateOf(prefs.data.getString("service-hidden",null)==item.id)
    }
    if(hidden) return
    LaunchedEffect(owner,item.id) {
        delay((item.serviceExpiry()-System.currentTimeMillis()).coerceAtLeast(0))
        hidden=true
    }
    val phase=item.servicePhase() ?: return
    val stampText=remember(item.time) {
        DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(item.time))
    }
    val summary=item.title.trim().removePrefix("【$phase】").trim().takeIf { it.isNotEmpty() && it!=phase }
    ServiceNoticeCard(phase,summary ?: item.body,"管理员 · $stampText 发布",{ open(item.id) }) {
        prefs.data.edit().putString("service-hidden",item.id).apply()
        hidden=true
    }
}

@Composable
internal fun ServiceNoticeCard(phase:String,summary:String,source:String,open:()->Unit,dismiss:()->Unit) {
    val colors=MaterialTheme.colorScheme
    Surface(onClick=open,shape=MaterialTheme.shapes.large,
        color=if(phase=="维护中") colors.tertiaryContainer else colors.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start=16.dp,end=4.dp,top=4.dp,bottom=8.dp),verticalAlignment=Alignment.Top) {
            Column(Modifier.weight(1f).padding(top=9.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                    Glyph(R.drawable.mint_bell,tint=LocalContentColor.current,size=17)
                    Text(phase,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                }
                Text(summary,style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text("$source  ›  查看详情",style=MaterialTheme.typography.bodySmall)
            }
            IconButton(dismiss) { Glyph(R.drawable.mint_x,"收起本条提示",tint=LocalContentColor.current,size=16) }
        }
    }
}
