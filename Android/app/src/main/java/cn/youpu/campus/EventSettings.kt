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

@Composable
internal fun EventToggle(title: String,value: Boolean,enabled: Boolean=true,set: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f))
        Switch(value,set,enabled=enabled)
    }
}

@Composable
internal fun EventSettings(board: EventBoard,frame: Modifier,back: ()->Unit,open: (String)->Unit) {
    var p by remember { mutableStateOf(board.prefs) }
    val scope = rememberCoroutineScope()
    val c = MaterialTheme.colorScheme
    val invalid = p.goals.any {
        it.unit.isBlank() || it.amount.toDoubleOrNull()?.let { value -> value>0 && value.isFinite() }!=true
    }
    Column(frame) {
        EventHeading("推荐偏好",back)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(13.dp)) {
            EventPanel {
                Text("我还需要",style=MaterialTheme.typography.titleMedium)
                EventCaption("手动填写还差的数量。只匹配相同单位，组织声明仍需核实，未核实的个人投稿不作补分依据。")
                for ((type,label) in eventTypes) {
                    val goal = p.goals.find { it.type==type }
                    fun update(next: EventGoal?) { p=p.copy(goals=p.goals.filterNot { it.type==type }+listOfNotNull(next)) }
                    EventToggle(label,goal!=null) {
                        update(if (it) EventGoal(type,"",when (type) { "culture" -> "次"; "volunteer" -> "小时"; else -> "学分" }) else null)
                    }
                    if (goal!=null) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(goal.amount,{ update(goal.copy(amount=it.trim().take(12))) },
                            Modifier.weight(1f),singleLine=true,label={ Text("还差") })
                        OutlinedTextField(goal.unit,{ update(goal.copy(unit=it.trim().take(12))) },
                            Modifier.weight(1f),singleLine=true,label={ Text("单位") })
                    }
                }
                if (invalid) Text("请输入正数和单位",color=c.error)
                if (board.agenda.records.isNotEmpty() && p.innovation) {
                    HorizontalDivider()
                    Text("本机创新记录",fontWeight=FontWeight.SemiBold)
                    EventCaption("供核对目标使用，未自动抵扣")
                    for (entry in board.agenda.records) EventCaption(entry)
                }
            }
            EventPanel {
                Text("感兴趣的活动",style=MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    eventKinds.forEach { kind ->
                        val active = kind in p.interests
                        FilterChip(active,{ p=p.copy(interests=if (active) p.interests-kind else p.interests+kind) },
                            label={ Text(kind) },shape=CircleShape)
                    }
                }
                EventCaption("偏好时段")
                EventOptions(eventPeriods,p.period) { p=p.copy(period=it) }
            }
            EventPanel {
                Text("本机授权",style=MaterialTheme.typography.titleMedium)
                EventCaption("默认关闭。只用当前账号已有的本机记录，不刷新教务，不上传日程和个人目标。")
                val academic = !board.guest && board.model.academic
                EventToggle("叠加课表和考试，检查冲突",p.school,academic || p.school) { p=p.copy(school=it) }
                EventToggle("检查已排时间的待办",p.tasks,!board.guest) { p=p.copy(tasks=it) }
                EventToggle("参考创新学分记录",p.innovation,academic || p.innovation) { p=p.copy(innovation=it) }
                if (!academic) EventCaption("教务登录后可用课表、考试和创新记录")
                if (board.prefs.innovation && board.agenda.records.isEmpty()) EventCaption("暂无可用的本机创新记录")
                if (p.school) TextButton({ open("通知设置") }) { Text("在通知设置中核对上课时间 ›") }
            }
            EventPanel {
                EventToggle("与网页同步关注和报名",p.sync,!board.guest) { p=p.copy(sync=it) }
                EventCaption("开启时合并两端标记，此后同步这两项的新增和取消。关闭后停止读写，已上传的标记仍保留。已参加和提醒只在本机。")
            }
            if (board.error.isNotEmpty()) EventError(board)
        }
        if (board.guest) EventCaption("访客预览不保存偏好")
        Button({ scope.launch { board.configure(p,back) } },Modifier.fillMaxWidth().padding(vertical=12.dp),
            enabled=!invalid && !board.busy && !board.loading && !board.guest) { Text(if (board.busy) "保存中…" else "保存偏好") }
    }
}

@Composable
internal fun EventComparison(board: EventBoard,rows: List<EventChoice>,me: EventIdentity,close: ()->Unit,open: (String)->Unit) {
    val session = remember(board) { board.model.assistant(board.journal) }
    val api = session.config
    val scope = rememberCoroutineScope()
    val candidates = eventCandidates(rows)
    val checked = board.checkedTime
    var waiting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var chosen by remember(candidates) { mutableStateOf(candidates.map { it.key }.toSet()) }
    val selected = candidates.filter { it.key in chosen }
    val preview = eventPrompt(selected,me,checked,board.prefs)
    AlertDialog(onDismissRequest=close,title={ Text("奶蛙推荐") },text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(9.dp)) {
            if (!session.ready) EventCaption("正在检查模型设置…")
            else if (api==null) Text("请先设置自己的模型和 API。本机推荐不受影响。")
            else {
                Text("从勾选的场次中选出一场，置顶显示推荐理由。实际认定以校方审核为准。")
                for (choice in candidates) Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(choice.key in chosen,{ checked ->
                        chosen=if (checked) chosen+choice.key else chosen-choice.key
                    },enabled=!waiting)
                    Text(choice.event.title+" · "+choice.session.start.format(eventStamp))
                }
                Text("仅本次发送给 ${java.net.URI(api.endpoint).host} 的 ${api.model}，可能产生费用。")
                EventCaption("将发送下列活动和目标、兴趣、时段的匹配结果，不含学籍、缺口数量和具体日程。")
                EventCaption(preview)
                if (waiting) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (problem.isNotBlank()) Text(problem,color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={
        if (api==null && session.ready) TextButton({ close(); open("模型与 API") }) { Text("去设置") }
        else TextButton({
            if (api!=null && !waiting) {
                waiting = true
                problem = ""
                scope.launch {
                    try {
                        board.verifyCandidates(selected)
                        val revision = session.accessRevision
                        fun current() = board.page?.me==me && board.journal.canExport &&
                            session.config===api && session.accessRevision==revision &&
                            checked==board.checkedTime && board.choices.containsAll(selected)
                        if (!current()) throw ApiError(409)
                        val reply = session.compareEvents(api,preview)
                        board.verifyCandidates(selected)
                        if (!current()) throw ApiError(409)
                        val pick = readEventPick(reply,selected,me,checked)
                        if (pick==null) {
                            problem="奶蛙未选出有效场次，保留当前排序。不会自动重试。"
                        } else {
                            board.usePick(pick)
                            close()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: ApiError) {
                        board.usePick(null)
                        board.clear()
                        board.retry++
                        board.info="活动信息或权限变化，请重新选择"
                        close()
                    } catch (_: Exception) { problem="未获得推荐，已发送的请求可能计费，不会自动重试。" }
                    finally { waiting=false }
                }
            }
        },enabled=api!=null && !waiting && !session.busy && selected.isNotEmpty()) { Text("仅本次发送") }
    },dismissButton={ TextButton(close) { Text(if (waiting) "停止" else "关闭") } })
}
