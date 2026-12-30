package cn.youpu.campus

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val teamTypes = linkedMapOf("比赛" to "🏆","课设" to "📚","运动" to "🏸","拼车" to "🚗")
internal fun nowTeam() = System.currentTimeMillis()/1000
internal val teamZone = ZoneId.of("Asia/Shanghai")
private val teamDate = DateTimeFormatter.ofPattern("M月d日 HH:mm").withZone(teamZone)
internal fun teamTime(at: Long) = teamDate.format(Instant.ofEpochSecond(at))
internal fun JSONObject.str(k:String) = if (isNull(k)) "" else optString(k)
internal fun teamAction(op:String) = JSONObject().put("op",op)
internal data class TeamFilter(val kind:String="", val query:String="", val sort:String="", val college:String="", val hours:Int=0, val full:Boolean=false) {
    fun path(offset:Int,now:Long):String {
        fun enc(value:String) = URLEncoder.encode(value.trim(),"UTF-8")
        val until = if(hours==0) 0L else now+hours*3600
        return "teams?kind=${enc(kind)}&q=${enc(query)}&sort=$sort&college=${enc(college)}&until=$until&full=$full&offset=$offset" + if(offset==0)"&view=home" else ""
    }
}

internal fun mergeTeamPosts(old:List<JSONObject>,new:List<JSONObject>): List<JSONObject> {
    val merged = old.associateByTo(sortedMapOf()) { it.getLong("seq") }
    for (post in new) {
        val seq = post.getLong("seq")
        if (merged[seq]?.optBoolean("recalled") != true) merged[seq] = post
    }
    return merged.values.toList()
}

internal class TeamHub(val app:Application, val owner:String, private val scope:CoroutineScope, initial:String?) {
    private val api=DeviceSession(app)
    var page by mutableStateOf(if(initial==null) "大厅" else "详情")
    var from="大厅"
    var id by mutableStateOf(initial.orEmpty().substringBefore('/'))
    var filter by mutableStateOf(TeamFilter())
    var tab by mutableStateOf(when(initial?.substringAfter('/',"")) {
        "chat" -> "群聊"
        "requests" -> "审批"
        else -> "留言板"
    })
    var details by mutableStateOf(false)
    var requestOffset by mutableIntStateOf(0)
    var setup by mutableStateOf(JSONObject())
    var mine by mutableStateOf(JSONObject())
    var summary by mutableStateOf(JSONObject())
    var list by mutableStateOf(listOf<JSONObject>())
    var more by mutableStateOf(false)
    var room by mutableStateOf(JSONObject())
    var pin by mutableStateOf<JSONObject?>(null)
    var posts by mutableStateOf(listOf<JSONObject>())
    var older by mutableStateOf(false)
    var error by mutableStateOf("")
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)
    var sending by mutableStateOf(false)
    var ready by mutableStateOf(false)
    var showForm by mutableStateOf(false)
    var report by mutableStateOf<JSONObject?>(null)
    var confirm by mutableStateOf<Pair<String,()->Unit>?>(null)
    var time by mutableLongStateOf(nowTeam())
    private var submit:Job?=null
    private var fetch:Job?=null
    private var dirty=false
    private val pages=object:LinkedHashMap<TeamFilter,List<JSONObject>>(8,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<TeamFilter,List<JSONObject>>) = size>6
    }

    private fun clearRoom(){
        posts=emptyList(); room=JSONObject(); pin=null; report=null; confirm=null; showForm=false; details=false
    }
    fun lock(){
        fetch?.cancel();submit?.cancel();sending=false
        busy=false;ready=false
        clearRoom()
        mine=JSONObject();summary=JSONObject();setup=JSONObject();list=emptyList();pages.clear()
    }
    fun tick(){
        time=nowTeam()
        if(room.has("finish") && time>=room.optLong("finish")+604800){
            clearRoom();back()
        }
    }
    fun open(next:String,key:String=""){
        if(sending)return
        fetch?.cancel()
        if(next=="详情" && page!="编辑" && page!="详情") from=page
        if(next!="编辑") clearRoom()
        page=next;id=key;tab="留言板";requestOffset=0;message="";error="";details=false
        busy=false;ready=false
        if(next!="编辑" || !setup.has("templates")) load()
    }
    fun back(){
        when(page){
            "编辑" -> if(id.isEmpty()) open("大厅") else open("详情",id)
            "详情" -> open(from)
            else -> open("大厅")
        }
    }
    private fun failed(e:Exception){
        if(e is CancellationException)throw e
        error=when((e as? ApiError)?.status){
            401 -> {lock();"登录已过期，请重新登录"}
            403 -> {lock();"请使用本校教务账号登录或有效绑定。组织发布还需有效的负责人权限"}
            404 -> if(page=="详情"){clearRoom();pages.clear();"队伍不存在、已过期或不在可见范围"}
                else {lock();"组队服务暂未开放"}
            409 -> "名额或队伍状态已变化，请刷新后重试"
            400 -> "请检查日期、人数与填写内容"
            else -> "加载失败，请检查网络后重试"
        }
    }
    fun change(value:TeamFilter){
        filter=value;list=pages[value].orEmpty();more=false
        load(debounce=true)
    }
    fun signal(){
        if(page=="编辑")return
        if(sending || busy)dirty=true else load(delta=true)
    }
    fun load(append:Boolean=false,delta:Boolean=false,debounce:Boolean=false){
        if(sending || (page=="编辑" && setup.has("templates")))return
        fetch?.cancel()
        busy=true;error=""
        if(!delta && !append)ready=false
        fetch=scope.launch {
            try {
                if(debounce)delay(280)
                when(page){
                    "详情" -> detail(append,delta)
                    "编辑" -> setup=api.request(owner,"teams?view=setup")
                    "我的队伍" -> mine=api.request(owner,"teams?view=mine")
                    else -> {
                        val packet=api.request(owner,filter.path(if(append)list.size else 0,nowTeam()))
                        currentCoroutineContext().ensureActive()
                        if(!append){
                            setup=JSONObject().apply {for(k in listOf("me","templates","colleges","college","grade","organizations"))put(k,packet.opt(k))}
                            summary=packet.getJSONObject("mine")
                        }
                        val rows=packet.rows("items")
                        list=if(append)(list+rows).distinctBy{it.str("id")} else experienceRows(list,rows)
                        pages[filter]=list
                        more=packet.optBoolean("more")
                    }
                }
                ready=true
            }catch(e:Exception){failed(e)}
            finally{if(isActive){busy=false;if(dirty){dirty=false;signal()}}}
        }
    }
    private suspend fun detail(append:Boolean,delta:Boolean){
        val view=when(tab){
            "群聊" -> "chat"
            "成员" -> "members"
            "审批" -> "requests&offset=$requestOffset"
            else -> "board"
        }
        var cursor=when {
            append -> "&before="+(posts.firstOrNull()?.optLong("seq")?:0)
            delta && posts.isNotEmpty() -> "&after="+posts.last().getLong("seq")
            else -> ""
        }
        while(true){
            val packet=api.request(owner,"teams?id=$id&view=$view$cursor")
            currentCoroutineContext().ensureActive()
            val next=packet.getJSONObject("team")
            // 退队重入或撤回旧页消息后，增量游标已不能代表整段可见历史。
            if (room.optBoolean("joined") && !next.optBoolean("joined")) {
                clearRoom();tab="留言板";mine=JSONObject()
            } else if(room.optBoolean("joined") && room.str("historyVersion")!=next.str("historyVersion")){
                posts=emptyList();older=false;pin=null;report=null;confirm=null
                room=next
                if(cursor.isNotEmpty()){
                    cursor=""
                    continue
                }
            }
            if(tab=="审批" && requestOffset>0 && requestOffset>=next.optInt("waiting")){
                requestOffset=0
                return detail(false,false)
            }
            if(tab=="审批" && (!next.optBoolean("leader") || next.optLong("finish")<=time)){
                tab="留言板";requestOffset=0;return detail(false,false)
            }
            if(listOf("me","college","grade").any {setup.str(it)!=packet.str(it)})
                setup=JSONObject(setup.toString()).put("me",packet.str("me")).put("college",packet.str("college")).put("grade",packet.str("grade"))
            room=next
            pin=packet.optJSONObject("pin")
            val fresh=packet.rows("posts")
            posts=if(cursor.isEmpty() || !next.optBoolean("joined"))fresh else mergeTeamPosts(posts,fresh)
            if(!cursor.startsWith("&after"))older=packet.optBoolean("more")
            if(!cursor.startsWith("&after") || !packet.optBoolean("more"))break
            cursor="&after="+posts.last().getLong("seq")
        }
        if(view=="chat" && posts.isNotEmpty() && room.optInt("unread")>0){
            api.request(owner,"teams","POST",teamAction("seen").put("id",id).put("seq",posts.last().getLong("seq")))
            room=JSONObject(room.toString()).put("unread",0)
        }
    }
    fun send(body:JSONObject,done:()->Unit={}){
        if(sending)return
        fetch?.cancel();busy=false;sending=true;error="";message=""
        val op=body.str("op")
        if(!body.has("id") && id.isNotEmpty())body.put("id",id)
        submit=scope.launch {
            try{
                val result=api.request(owner,"teams","POST",body)
                currentCoroutineContext().ensureActive()
                sending=false;dirty=false;done()
                when(op){
                    "create","edit" -> open("详情",result.str("id"))
                    "cancelDraft","leave","end" -> open("我的队伍")
                    else -> load(delta=true)
                }
                // 申请与招募审核状态由详情返回，避免实时更新后仍显示旧提示。
                if(op=="report")message="举报已提交"
            }catch(e:Exception){
                if(op=="recall" && e is ApiError && e.status==409)
                    error="消息已超过两分钟或当前不可撤回"
                else failed(e)
            }
            finally{sending=false}
        }
    }
}

@Composable
internal fun TeamsScreen(app:Application,owner:String,live:LiveUpdates?,journal:JournalSession,initial:String?,close:()->Unit){
    val scope=rememberCoroutineScope()
    val h=remember(owner,initial){TeamHub(app,owner,scope,initial)}
    val scroll=rememberLazyListState()
    fun back(){if(!h.sending){if(h.page=="大厅")close() else h.back()}}
    BackHandler {back()}
    LifecycleStartEffect(h){
        h.load()
        onStopOrDispose {h.lock();if(h.page=="编辑")h.page="大厅"}
    }
    OnLiveUpdate(live,"teams"){h.signal()}
    LaunchedEffect(h){while(isActive){delay(1000);h.tick()}}
    val colors=MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding()
        .wrapContentWidth().widthIn(max=660.dp).fillMaxWidth().padding(horizontal=12.dp).mintEnter(h.page)){
        val joined=h.page=="详情" && h.room.optBoolean("joined")
        val title=when(h.page){
            "大厅" -> "临时组队"
            "编辑" -> if(h.id.isEmpty())"发起组队" else "修改招募"
            "详情" -> h.room.str("title").ifBlank { "队伍详情" }
            else -> h.page
        }
        MintTopBar(title,::back){
            if(h.page=="大厅"){
                val waiting=h.summary.optInt("waiting")
                val unread=h.summary.optInt("unread")
                TextButton({h.open("我的队伍")}){ Text("我的队伍"+(if(waiting>0)" · 待审$waiting" else "")+(if(unread>0)" · $unread 未读" else "")) }
            }
            if(joined) MintIcon(R.drawable.mint_ellipsis, "队伍详情与操作") { h.details=true }
            else if(h.page!="编辑" || !h.setup.has("templates"))TextButton({h.load()},enabled=!h.busy&&!h.sending){Text("刷新")}
        }
        AnimatedVisibility(h.busy || h.sending){LinearProgressIndicator(Modifier.fillMaxWidth())}
        if(h.error.isNotBlank())Text(h.error,color=colors.error)
        if(h.message.isNotBlank())Text(h.message,color=colors.primary)
        when(h.page){
            "大厅" -> TeamHall(h,scroll)
            "我的队伍" -> MyTeams(h)
            "编辑" -> if(h.setup.has("templates"))TeamForm(h) else TeamSmall(if(h.busy)"正在读取比赛、课设、运动和拼车模板…" else "请刷新后继续填写")
            else -> if(h.room.has("id")) TeamRoom(h,journal)
        }
    }
    h.confirm?.let{(title,action)->
        AlertDialog(onDismissRequest={h.confirm=null},title={Text(title)},confirmButton={
            TextButton({h.confirm=null;action()}){Text("确认")}
        },dismissButton={TextButton({h.confirm=null}){Text("取消")}})
    }
    h.report?.let{target->
        var reason by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={h.report=null},title={Text("提交举报")},text={
            OutlinedTextField(reason,{reason=it.take(150)},label={Text("请说明原因，相关内容将交管理员核实")})
        },confirmButton={TextButton({h.send(target.put("reason",reason)){h.report=null}},enabled=reason.isNotBlank()&&!h.sending){Text("提交")}})
    }
}
