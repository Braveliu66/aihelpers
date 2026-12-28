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
import androidx.compose.ui.graphics.asImageBitmap
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia

@Composable
private fun EventField(label: String,value: String,limit: Int=500,multi: Boolean=false,update: (String)->Unit) {
    OutlinedTextField(value,{ update(it.take(limit)) },Modifier.fillMaxWidth(),label={ Text(label) },
        singleLine=!multi,minLines=if (multi) 3 else 1)
}

@Composable
private fun EventScopeEditor(title: String,selected: EventScope,me: EventIdentity,change: (EventScope)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { expanded=!expanded }.padding(vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title,fontWeight=FontWeight.SemiBold)
            EventCaption(selected.label)
        }
        Glyph(if (expanded) Art.mint_chevron_up else Art.mint_chevron_down)
    }
    if (expanded) {
        EventCaption("学院和年级需同时符合。每栏不选代表该栏不限。")
        for (college in listOf(true,false)) {
            val values = if (college) selected.colleges else selected.grades
            val options = if (college) me.colleges else me.grades
            Text(if (college) "学院" else "年级",style=MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for (option in (options+values).distinct()) {
                    val active = option in values
                    FilterChip(active,{
                        val next = if (active) values-option else values+option
                        change(if (college) selected.copy(colleges=next) else selected.copy(grades=next))
                    },label={ Text(option) })
                }
            }
            if (options.isEmpty()) EventCaption("暂未提供可选范围")
        }
    }
}

@Composable
private fun EventTime(label: String,value: LocalDateTime?,default: LocalDateTime,required: Boolean=false,
                      set: (LocalDateTime?)->Unit) {
    val context = LocalContext.current
    val time = value ?: default
    Row(verticalAlignment=Alignment.CenterVertically) {
        TextButton({
            DatePickerDialog(context,{ _,y,m,d ->
                TimePickerDialog(context,{ _,h,min -> set(LocalDateTime.of(y,m+1,d,h,min)) },
                    time.hour,time.minute,true).show()
            },time.year,time.monthValue-1,time.dayOfMonth).show()
        },Modifier.weight(1f)) {
            Text(label,Modifier.weight(1f))
            Text(value?.toString()?.replace("T"," ") ?: "未填写 ›")
        }
        if (!required && value!=null) IconButton({ set(null) }) { Glyph(Art.mint_x,"清除$label") }
    }
}

@Composable
private fun EventSessionForm(s: EventSession,change: (EventSession)->Unit) {
    EventTime("开始",s.start,s.start,true) { change(s.copy(start=it!!)) }
    EventTime("结束",s.end,s.start.plusHours(1)) { change(s.copy(end=it)) }
    EventField("地点",s.place) { change(s.copy(place=it)) }
    EventTime("开放",s.opens,s.start.minusDays(7)) { change(s.copy(opens=it)) }
    EventTime("截止",s.deadline,s.start) { change(s.copy(deadline=it)) }
    EventField("报名链接",s.signup,2048) { change(s.copy(signup=it.trim())) }
    EventField("报名方式、无需报名或其他说明",s.instructions,1000,true) { change(s.copy(instructions=it)) }
    EventField("限额人数 · 留空为未说明",s.limit.takeIf { it>0 }?.toString().orEmpty(),8) {
        if (it.isBlank() || it.all(Char::isDigit)) change(s.copy(limit=it.toIntOrNull() ?: 0))
    }
    EventToggle("名额已满",s.full) { change(s.copy(full=it)) }
}

@Composable
internal fun EventEditor(board: EventBoard,initial: CampusEvent,frame: Modifier,back: ()->Unit) {
    val profile = LocalAccountAppearance.current
    val me = board.page?.me ?: EventIdentity()
    var draft by remember(initial) { mutableStateOf(initial) }
    var personalName by remember(initial) { mutableStateOf(initial.nickname) }
    var personalAvatar by remember(initial) { mutableStateOf<String?>(null) }
    var images by remember(initial) { mutableStateOf(emptyMap<String,String>()) }
    var picking by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val editing = initial.id.isNotBlank()
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri!=null) scope.launch {
            loading=true
            try {
                val payload = if (picking=="avatar") requireNotNull(friendPhotoPayload(resolver.readAvatarThumbnail(uri)))
                    else encodeSharePhoto(resolver,uri)
                images=images+(picking to payload)
                warning=""
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { warning="无法读取图片，请选择其他图片" }
            finally { loading=false }
        }
    }
    Column(frame) {
        EventHeading(if (editing) "编辑活动" else "发布活动",back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            EventPanel {
                Text("发布身份",style=MaterialTheme.typography.titleMedium)
                if (editing) Text(if (draft.orgId.isEmpty()) "个人" else draft.nickname)
                else if (me.orgs.isNotEmpty()) {
                    PublisherChoice(me.orgs, draft.orgId) { id ->
                        if (draft.orgId.isEmpty()) {
                            personalName = draft.nickname
                            personalAvatar = images["avatar"]
                        }
                        draft = draft.copy(orgId = id, nickname = me.orgs[id] ?: personalName)
                        images = if (id.isEmpty() && personalAvatar != null) images + ("avatar" to personalAvatar.orEmpty())
                            else images - "avatar"
                    }
                }
                if (draft.orgId.isEmpty()) {
                    EventField("公开昵称",draft.nickname,30) { draft=draft.copy(nickname=it) }
                    if (profile.nickname.isNotEmpty() || profile.avatar.isNotEmpty()) TextButton({
                        if (profile.nickname.isNotEmpty()) draft=draft.copy(nickname=profile.nickname)
                        friendPhotoPayload(profile.avatar)?.let { images=images+("avatar" to it) }
                    }) { Text("带入本机昵称和头像") }
                }
                EventCaption(if (draft.orgId.isBlank()) "个人投稿审核后发布。修改待审期间保留原发布版本。" else "使用组织名称和头像直接发布。")
            }
            EventPanel {
                Text("基本信息",style=MaterialTheme.typography.titleMedium)
                EventField("活动标题",draft.title,100) { draft=draft.copy(title=it) }
                EventOptions(eventKinds,draft.kind) { draft=draft.copy(kind=it) }
                EventField("主办方",draft.host,100) { draft=draft.copy(host=it) }
                EventField("活动概述",draft.summary,3000,true) { draft=draft.copy(summary=it) }
                EventField("原文链接",draft.link,2048) { draft=draft.copy(link=it.trim()) }
                EventScopeEditor("谁能看",draft.visible,me) { draft=draft.copy(visible=it) }
                EventScopeEditor("谁能参加",draft.eligible,me) { draft=draft.copy(eligible=it) }
            }
            EventPanel {
                Text("活动图片",style=MaterialTheme.typography.titleMedium)
                EventCaption("只上传所选图片的压缩副本，不保留原图定位信息。")
                for ((key,label,original) in listOf(Triple("avatar","头像",initial.avatar),
                    Triple("poster","海报",initial.poster),Triple("qr","报名二维码",initial.qr))) {
                    if (key == "avatar" && draft.orgId.isNotEmpty()) continue
                    val chosen = images[key]
                    val has = (chosen ?: original).isNotBlank()
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(label,Modifier.weight(1f))
                        if (has) TextButton({ images=images+(key to "") }) { Text("移除") }
                        OutlinedButton({
                            picking=key
                            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        },enabled=!loading) { Text(if (has) "更换" else "选择") }
                    }
                    if (has && chosen==null) EventImage(board,original,label,Modifier.fillMaxWidth().height(110.dp))
                    else if (!chosen.isNullOrBlank()) {
                        val image = remember(chosen) { decodeSharePhoto(chosen,true).asImageBitmap() }
                        Image(image,label,Modifier.fillMaxWidth().height(110.dp))
                    }
                }
            }
            draft.sessions.forEachIndexed { i,s ->
                key(s.id) {
                    EventPanel {
                        Text("第 ${i+1} 场 · 北京时间",style=MaterialTheme.typography.titleMedium)
                        EventSessionForm(s) { updated ->
                            draft=draft.copy(sessions=draft.sessions.map { if (it.id==s.id) updated else it })
                        }
                        if (draft.sessions.size>1) TextButton({ draft=draft.copy(sessions=draft.sessions-s) }) { Text("移除此场次") }
                    }
                }
            }
            if (draft.sessions.size<20) OutlinedButton({
                draft=draft.copy(sessions=draft.sessions+newEventSession(draft.sessions.last().start.plusDays(1)))
            },Modifier.fillMaxWidth()) { Text("＋ 添加场次") }
            draft.benefits.forEachIndexed { i,b ->
                EventPanel {
                    fun replace(next: EventBenefit) { draft=draft.copy(benefits=draft.benefits.toMutableList().apply { set(i,next) }) }
                    Text("第 ${i+1} 项认定",style=MaterialTheme.typography.titleMedium)
                    EventOptions(eventTypes.values.toList(),eventTypes.getValue(b.type)) { name ->
                        replace(b.copy(type=eventTypes.entries.first { it.value==name }.key))
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                        Box(Modifier.weight(1f)) { EventField("数量",b.amount,24) { replace(b.copy(amount=it)) } }
                        Box(Modifier.weight(1f)) { EventField("单位",b.unit,24) { replace(b.copy(unit=it)) } }
                    }
                    EventField("模块或说明",b.label) { replace(b.copy(label=it)) }
                    EventField("签到、获奖或能否兼得等条件",b.condition,500,true) { replace(b.copy(condition=it)) }
                    EventToggle("跟随参加范围",b.scope==null) { replace(b.copy(scope=if (it) null else draft.eligible)) }
                    if (b.scope!=null) EventScopeEditor("认定范围",b.scope,me) { replace(b.copy(scope=it)) }
                    TextButton({ draft=draft.copy(benefits=draft.benefits.filterIndexed { index,_ -> index!=i }) }) { Text("移除认定") }
                }
            }
            if (draft.benefits.size<10) OutlinedButton({
                draft=draft.copy(benefits=draft.benefits+EventBenefit("culture"))
            },Modifier.fillMaxWidth()) { Text("＋ 添加认定或收益") }
            EventCaption("请勿推测认定信息。核实标记由管理员设置，编辑后需重新核实。")
        }
        if (warning.isNotEmpty()) Text(warning,color=MaterialTheme.colorScheme.error)
        if (board.error.isNotEmpty()) EventError(board)
        Button({
            warning=draft.problem().orEmpty()
            confirm=warning.isEmpty()
        },Modifier.fillMaxWidth().padding(vertical=10.dp),enabled=!loading && !board.busy && board.page!=null) {
            Text(if (draft.orgId.isEmpty()) "提交审核" else "直接发布")
        }
    }
    if (confirm) AlertDialog(onDismissRequest={ confirm=false },title={ Text(draft.title) },
        text={ Text("以「${draft.nickname}」发布 ${draft.sessions.size} 个场次。\n可见范围 · ${draft.visible.label}\n请确认公开内容和图片可分享。") },
        confirmButton={
            TextButton({
                confirm=false
                scope.launch { board.submit(draft,images,back) }
            }) { Text("确认提交") }
        },dismissButton={ TextButton({ confirm=false }) { Text("继续编辑") } })
}
