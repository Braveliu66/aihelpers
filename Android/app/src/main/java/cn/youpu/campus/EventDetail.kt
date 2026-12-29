package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art
import java.time.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyColumn

@Composable
internal fun EventHeading(name: String,back: ()->Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
        MintIcon(Art.mint_chevron_left,"返回",back)
        Text(name,Modifier.padding(start=6.dp),style=MaterialTheme.typography.titleLarge)
    }
}

internal fun eventInsert(e: CampusEvent,s: EventSession) = Intent(Intent.ACTION_INSERT)
    .setData(CalendarContract.Events.CONTENT_URI)
    .putExtra(CalendarContract.Events.TITLE,e.title)
    .putExtra(CalendarContract.Events.EVENT_LOCATION,s.place)
    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME,s.start.atZone(beijing).toInstant().toEpochMilli())
    .apply { s.end?.let { putExtra(CalendarContract.EXTRA_EVENT_END_TIME,it.atZone(beijing).toInstant().toEpochMilli()) } }

@Composable
internal fun EventDetail(board: EventBoard,item: EventChoice,frame: Modifier,back: ()->Unit,
                         edit: (CampusEvent)->Unit,open: (String)->Unit) {
    val event = item.event
    val s = item.session
    val m = item.mark
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = requireNotNull(board.page).me
    val now = homeClock()
    val active = event.state=="published"
    val able = active && !board.guest && !board.busy
    val waiting = s.opens!=null && s.opens>now
    val signup = able && item.closed==null && !waiting
    var action by remember(item.key) { mutableStateOf("") }
    var note by remember(item.key) { mutableStateOf("") }
    fun mark(next: EventMark) { scope.launch { board.mark(item,next) } }
    fun launch(intent: Intent) {
        try { context.startActivity(intent) }
        catch (_: ActivityNotFoundException) { Toast.makeText(context,"设备没有可处理此操作的应用",Toast.LENGTH_SHORT).show() }
        catch (_: SecurityException) { Toast.makeText(context,"当前无法打开，请检查设备权限",Toast.LENGTH_SHORT).show() }
    }
    fun web(url: String) {
        if (eventLink(url)) launch(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    }
    Column(frame.mintEnter(item.key)) {
        EventHeading("活动详情",back)
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item {
                EventPanel {
                    EventAuthor(board,event)
                    if (event.verified && event.orgIntro.isNotBlank()) EventCaption(event.orgIntro)
                    Text(event.title,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                    Text(event.kind+"  ·  "+event.stateText,color=c.primary)
                    if (board.guest) EventCaption("访客预览 · 虚构活动，登录后可关注或报名")
                    if (event.host.isNotBlank()) EventCaption("主办  ${event.host}")
                    if (event.note.isNotBlank() && event.owned) Text(event.note,color=c.tertiary)
                    if (event.summary.isNotBlank()) Text(event.summary)
                    if (eventLink(event.link)) TextButton({ web(event.link) }) {
                        Text((if (item.alsoSchool) "校方原文" else "查看原文")+" · ${Uri.parse(event.link).host}",Modifier.weight(1f,fill=false))
                        Glyph(Art.mint_arrow_up_right,size=16)
                    }
                    if (event.poster.isNotEmpty()) EventImage(board,event.poster,"活动海报",
                        Modifier.fillMaxWidth().height(290.dp).clip(RoundedCornerShape(13.dp)))
                }
            }
            item {
                EventPanel {
                    Text("场次与报名",style=MaterialTheme.typography.titleMedium)
                    if (event.sessions.size>1) {
                        val names = event.sessions.mapIndexed { i,slot -> "${i+1} · ${slot.start.format(eventStamp)}" }
                        EventOptions(names,names[event.sessions.indexOf(s)]) {
                            board.selection = EventKey(event.id,event.sessions[names.indexOf(it)].id)
                        }
                    }
                    val end = s.end?.let { if (it.toLocalDate()==s.start.toLocalDate()) it.toLocalTime().toString() else it.format(eventStamp) }
                    Text(s.start.format(eventStamp)+" – "+(end ?: "结束待定"),color=c.primary,fontWeight=FontWeight.Bold)
                    Text(s.place.ifBlank { "地点待定" })
                    if (s.limit>0) EventCaption("限额 ${s.limit} 人 · 非剩余名额")
                    s.opens?.let { EventCaption("开放报名  ${it.format(eventStamp)}") }
                    s.deadline?.let { EventCaption("报名截止  ${it.format(eventStamp)}") }
                    if (s.instructions.isNotBlank()) Text(s.instructions)
                    if (s.instructions.isBlank() && s.signup.isBlank() && event.qr.isBlank()) EventCaption("报名方式待核对")
                    val status = listOfNotNull(item.closed,if (waiting) "尚未开放" else null,
                        item.conflict?.let { "与${it}时间冲突" },if (s.start.toLocalDate() in board.agenda.uncertain) "课时待核对" else null)
                    if (status.isNotEmpty()) Text(status.joinToString(" · "),color=c.tertiary)
                    EventCaption("可见  ${event.visible.label}")
                    Text(if (event.source=="school" && event.eligible==EventScope()) "参加资格待核对，请以校方原文为准"
                        else "参加  ${event.eligible.label} · ${event.fit(me).label}")
                    if (eventLink(s.signup)) OutlinedButton({ web(s.signup) },enabled=signup) {
                        Text("前往报名 · ${Uri.parse(s.signup).host}",Modifier.weight(1f,fill=false))
                        Glyph(Art.mint_arrow_up_right,size=16)
                    }
                    if (event.qr.isNotEmpty()) {
                        EventCaption("报名二维码 · 点按放大，提交前请核对主办方")
                        EventImage(board,event.qr,"报名二维码",Modifier.fillMaxWidth().height(230.dp))
                    }
                    if (!event.localExample) EventCaption("报名由主办方办理，完成后请自行标记。所有时间均为北京时间。")
                }
            }
            item {
                EventPanel {
                    Text("认定与条件",style=MaterialTheme.typography.titleMedium)
                    if (event.benefits.isEmpty()) EventCaption("未注明学分或其他认定")
                    else {
                        Text(event.evidence,color=c.tertiary)
                        for (b in event.benefits) {
                            HorizontalDivider(color=c.outlineVariant)
                            Text(b.name,fontWeight=FontWeight.SemiBold)
                            if (b.label.isNotBlank()) Text(b.label)
                            Text(b.condition.ifBlank { "具体条件未说明" })
                            val eligibility = b.scope ?: event.eligible
                            EventCaption("认定范围  ${eligibility.label} · ${eligibility.fit(me).label}")
                        }
                        EventCaption("核对的是认定依据，实际获得情况以校方审核为准。")
                    }
                }
            }
            if (!board.guest && !event.localExample) item {
                EventPanel {
                    Text("我的安排",style=MaterialTheme.typography.titleMedium)
                    if (m.version>0 && m.version!=event.version) {
                        Text("活动有更新，请核对场次、报名和认定变化。",color=c.tertiary)
                        TextButton({ mark(m) },enabled=!board.busy) { Text("已核对变化") }
                    }
                    if (active || m.watched || m.attended) {
                        EventToggle("已参加 · 仅本机",m.attended,!board.busy && (m.attended || active && now>=s.start)) {
                            mark(m.copy(attended=it))
                        }
                        EventToggle("本场提醒",m.remind,!board.busy && (m.remind || active && now<s.start)) {
                            mark(m.copy(remind=it))
                        }
                        EventCaption("未标记报名时提前 1 小时提醒截止，开场前 30 分钟提醒，已注明结束时间和认定的场次结束后提示核对。联网定期检查，提醒可能延迟。系统通知遵守免打扰，需在通知设置中开启。")
                        TextButton({ open("通知设置") }) { Text("通知设置 ›") }
                        OutlinedButton({ launch(eventInsert(event,s)) },enabled=able) { Text("加入系统日程") }
                        EventCaption("将标题、时间和地点交给日历应用，由你确认保存。活动有变化时请自行调整。")
                    }
                }
            }
            if (!board.guest && !event.localExample) item {
                if (event.owned && event.state!="cancelled" && event.byline?.revoked != true) {
                    if (board.publications) Row {
                        TextButton({ edit(event) }) { Text("编辑活动") }
                        TextButton({ action="取消活动" }) { Text("取消活动",color=c.error) }
                    } else TextButton({ board.selection=null; board.tab=2; board.mine=3 }) { Text("前往我的发布管理最新版本") }
                } else if (!event.owned) TextButton({ action="举报活动" }) { Text("信息有误或举报") }
            }
        }
        if (board.error.isNotEmpty()) EventError(board)
        if (!board.guest && !event.localExample && (active || m.watched)) {
            Row(Modifier.padding(vertical=9.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                FilledTonalButton({ mark(m.copy(followed=!m.followed)) },Modifier.weight(1f),enabled=able || m.followed && !board.busy) {
                    Text(if (m.followed) "取消关注" else "关注")
                }
                Button({ mark(m.copy(registered=!m.registered)) },Modifier.weight(1.5f),enabled=signup || m.registered && !board.busy) {
                    Text(if (m.registered) "撤销报名标记" else "标记已报名")
                }
            }
        }
    }
    if (action.isNotEmpty()) {
        val cancel = action=="取消活动"
        AlertDialog(onDismissRequest={ action="" },title={ Text(action) },text={
            Column {
                if (cancel) Text("将取消整个活动及全部场次，请确认。")
                else OutlinedTextField(note,{ note=it.take(500) },label={ Text("请描述需要核对的问题") })
                if (board.error.isNotEmpty()) Text(board.error,color=c.error)
            }
        },confirmButton={
            TextButton({ scope.launch { board.action(event,cancel,note) { action="" } } },
                enabled=!board.busy && (cancel || note.isNotBlank())) { Text("确认") }
        },dismissButton={ TextButton({ action="" }) { Text("返回") } })
    }
}
