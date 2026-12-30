package cn.youpu.campus

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.TimeUnit

private val syncLock = Mutex()
private val localTopics = setOf("academic","campus","local")
private val remoteTopics = setOf("notices","message-states","experience","teams")
private val allTopics = localTopics + remoteTopics + setOf("market","friendship")
@Volatile private var remoteFlags:Pair<String,Map<String,JSONObject>> = "" to emptyMap()

internal fun AppMessage.remoteState(owner:String):AppMessage {
    if (!shared && !admin) return this
    val (account,flags)=remoteFlags
    if (account != owner || flags.isEmpty()) return this
    val state=flags[key] ?: return this
    if (admin) return if (state.optBoolean("read")) copy(read=true,deferred=false) else this
    return merge(copy(read=state.optBoolean("read"),deleted=state.optBoolean("deleted"),favorite=state.optBoolean("favorite")))
}

internal suspend fun safelyMessage(owner:String, block:suspend ()->Unit) {
    try { block() } catch (e: CancellationException) { throw e }
    catch (_:Exception) { messageProblem.value=owner to "部分消息尚未更新，联网后可重试。" }
}

private suspend fun sendState(session:DeviceSession,owner:String,admin:Boolean,action:String,ids:List<String>) {
    for (chunk in ids.chunked(500)) session.request(owner,if(admin) "notices/state" else "message-states","POST",
        JSONObject().put(if(admin) "ids" else "keys",JSONArray(chunk)).put("action",action))
}

private suspend fun flush(app:Application,owner:String,session:DeviceSession) {
    val pending=editInbox(app,owner).filter { it.pending.isNotEmpty() }
    for ((admin,records) in pending.groupBy { it.admin }) {
        for (action in records.flatMap { it.pending }.distinct()) {
            val batch=records.filter { action in it.pending }
            // 批量标记只同步列表状态。管理员的阅读回执仅在打开详情后发送。
            if (action=="mark") sendState(session,owner,false,"read",batch.map { it.key })
            else sendState(session,owner,admin,action,batch.map { if(admin) it.id.removePrefix("notice:") else it.key })
            val ids=batch.mapTo(hashSetOf()) { it.id }
            editInbox(app,owner) { list -> list.map {
                if (it.id in ids && action in it.pending) it.copy(pending=it.pending-action) else it
            } }
        }
    }
}

internal suspend fun messageAction(app:Application,owner:String,ids:Set<String>,action:String) {
    if(ids.isEmpty()) return
    editInbox(app,owner) { items -> items.map { if (it.id in ids) it.act(action) else it } }
    // 离线时保留本地状态，下一次同步重试。删除不会影响原业务。
    syncLock.withLock { flush(app,owner,DeviceSession(app)) }
}

internal suspend fun changeTargeting(app:Application,owner:String,enable:Boolean) {
    DeviceSession(app).request(owner,"notices/state","POST", JSONObject().put("ids",JSONArray())
        .put("action",if(enable) "targeting-on" else "targeting-off"))
    MessagePrefs(app,owner).data.edit().putBoolean("targeting",enable).apply()
    syncMessages(app,owner,setOf("notices"))
}

private suspend fun notices(app:Application,owner:String,session:DeviceSession) {
    val response=session.request(owner,"notices")
    val prefs=MessagePrefs(app,owner)
    prefs.data.edit().putBoolean("targeting",response.optBoolean("targeting",true)).apply()
    val rows=response.getJSONArray("items").objects()
    val items=rows.map { n ->
        AppMessage("notice:"+n.getString("id"),"system",n.getString("title"),n.getString("body"),if(n.optBoolean("collector")) "collector" else "",
            n.getLong("created"),read=n.optBoolean("read"),deleted=n.optBoolean("deleted"),favorite=n.optBoolean("favorite")).remoteState(owner)
    } + response.rows("activities").map { n ->
        val type=n.getString("type")
        val target=when(type) { "share" -> "好物分享"; "experience" -> "经验分享"; else -> "同频交友" }
        AppMessage("activity:$type:"+n.getString("id"),type,n.getString("title"),n.getString("body"),if(type=="friend") target else target+":"+n.optString("target"),
            n.getLong("created")).remoteState(owner)
    }
    val previousStamp=prefs.serviceStamp()
    val stamp=latestServiceNotice(items,previousStamp)
    if(stamp!=null && stamp!=previousStamp && app.currentMessages(owner)) {
        prefs.data.edit().putString("service-notice",stamp.id).putLong("service-time",stamp.time)
            .remove("service-hidden").apply()
    }
    val byId=items.associateBy { it.id }
    val fresh=mutableListOf<AppMessage>()
    val after=editInbox(app,owner) { old ->
        val known=old.associateBy { it.id }
        val silent by lazy { prefs.silent() }
        old.filterNot { it.admin || it.id.startsWith("activity:") } + byId.values.map { m ->
            val previous=known[m.id]
            when {
                m.servicePhase()!=null && !m.showServiceNotice(stamp,System.currentTimeMillis()) ->
                    (previous?.merge(m) ?: m).copy(deferred=false)
                previous!=null -> previous.merge(m)
                m.read || m.deleted || !prefs.enabled(m.type) || m.expired(System.currentTimeMillis()) -> m
                silent -> m.copy(deferred=true)
                else -> m.copy(deferred=true).also(fresh::add)
            }
        }
    }
    if(previousStamp!=null && previousStamp!=stamp) {
        app.getSystemService(NotificationManager::class.java).cancel(owner,messageNotificationId(previousStamp.id))
    }
    displayMessages(app,owner,fresh)
    val saved=after.filter { it.admin && !it.deleted }.mapTo(hashSetOf()) { it.id.removePrefix("notice:") }
    sendState(session,owner,true,"delivered",rows.filter { !it.optBoolean("delivered") }
        .map { it.getString("id") }.filter { it in saved })
}

internal suspend fun marketMessages(app:Application,owner:String,threads:List<MarketThread>,quiet:Boolean) {
    val prefs=MessagePrefs(app,owner).data
    val next=threads.filter { it.visible && !it.blocked && it.state!="closed" }
    val active=next.mapTo(hashSetOf()) { it.id }
    val known=prefs.getStringSet("marketActive",emptySet()).orEmpty()
    val signals=buildList {
        for (t in next) {
            val alertId = t.alertId()
            if (alertId != null) add(AppMessage(alertId,"market",
                listOf(t.peer.name,t.title).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "闲置集市" },
                "有 ${t.unread} 条未读消息","闲置集市:"+t.id,t.lastAt,sourceId=t.lastId,unreadCount=t.unread))
            val state=when {
                t.ended=="sold" -> "商品已售出"
                t.ended=="withdraw" -> "商品已下架"
                t.reservedHere -> "商品已为你预留"
                t.state=="pending" && t.selling -> "收到联系申请"
                t.state=="accepted" && t.id in known && t.id in prefs.getStringSet("marketPending",emptySet()).orEmpty() -> "联系申请已通过"
                else -> null
            }
            if(state!=null) add(AppMessage("market:${t.id}:$state","market",state,"点击查看相关商品和对话。","闲置集市:"+t.id))
        }
    }
    prefs.edit().putStringSet("marketActive",active)
        .putStringSet("marketPending",next.filter { it.state=="pending" }.mapTo(hashSetOf()) { it.id }).apply()
    val activeIds=next.mapNotNull { it.alertId() }.toSet()
    editInbox(app,owner) { list -> list.filterNot {
        it.id.startsWith("market:") && (it.id.substringAfter(':').substringBefore(':') !in active || (it.conversation && it.id !in activeIds))
    } }
    postMessages(app,owner,signals,quiet)
}

private suspend fun interactions(app:Application,owner:String,session:DeviceSession) {
    val items=try { session.request(owner,"experiences/me").rows("messages") }
        catch(e:ApiError) { if(e.status==403) emptyList() else throw e }
    val messages=items.map { n ->
        val summary=when(n.optString("kind")) { "answer" -> "收到新回答"; "accepted" -> "回答已被采纳"; else -> "收到评论或回复" }
        AppMessage("exp:"+n.getString("id"),"experience",summary,"点击查看经验分享互动。","经验分享:"+n.getString("post"),read=n.optBoolean("seen"))
    }
    val allowed=messages.associateBy { it.id }
    editInbox(app,owner) { old -> old.filterNot { it.id.startsWith("exp:") && it.id !in allowed }
        .map { m -> if(allowed[m.id]?.read==true) m.copy(read=true,deferred=false) else m } }
    postMessages(app,owner,messages)
}

internal suspend fun friendMessages(app:Application,owner:String,events:List<JSONObject>,activeThread:String?=null) {
    val options=app.getSharedPreferences(friendshipFile(owner,"events"),Context.MODE_PRIVATE)
    val revoked = events.filter { it.field("type")=="closed" }
        .mapTo(hashSetOf()) { "同频交友:"+it.field("ref") }
    val withdrawn = events.filter { it.field("type")=="recall" }
        .groupBy({ "同频交友:"+it.field("ref") },{ it.optString("messageId") })
    if(revoked.isNotEmpty() || withdrawn.isNotEmpty()) editInbox(app,owner) { rows -> rows.filterNot {
        it.target in revoked || (it.target in withdrawn && (it.sourceId.isEmpty() || it.sourceId in withdrawn.getValue(it.target)))
    } }
    val friends=if(events.any { it.field("type")=="message" })
        DeviceSession(app).request(owner,"friendship/conversations").rows("items").associateBy { it.field("id") }
        else emptyMap()
    val batch=events.mapNotNull { e ->
        val raw=e.field("type")
        val type=if(raw=="relationship") "mutual" else raw
        val label=when(raw) {
            "relationship" -> "好友与搭子关系有更新"
            "mutual" -> "恭喜，匹配成功！你们都选择了对方。"
            else -> noticeTypes[type] ?: return@mapNotNull null
        }
        if (!options.getBoolean(type,true) || !shouldNotifyFriend(raw,e.optional("ref"),activeThread,true)) return@mapNotNull null
        if(raw=="message") {
            val thread=e.field("ref")
            val key="同频交友:$thread"
            val source=e.optString("messageId","")
            if(key in revoked || (key in withdrawn && (source.isBlank() || source in withdrawn.getValue(key)))) return@mapNotNull null
            val info=friends[thread] ?: return@mapNotNull null
            val name=info.optJSONObject("peer")?.optString("nickname").orEmpty().ifBlank { "好友" }
            val count=info.optInt("unread")
            if(count<=0) return@mapNotNull null
            AppMessage("friend:"+e.getLong("id"),"friend",name,"有 ${count} 条未读消息",key,sourceId=source,unreadCount=count)
        } else AppMessage("friend:"+e.getLong("id"),"friend",label,"点击查看关系动态","同频交友")
    }
    postMessages(app,owner,batch)
}

private suspend fun missedFriendship(app:Application,owner:String,session:DeviceSession) {
    val options=app.getSharedPreferences(friendshipFile(owner,"events"),Context.MODE_PRIVATE)
    if(!options.contains("cursor")) return
    var after=maxOf(options.getLong("cursor",0),options.getLong("centerCursor",0))
    do {
        val packet=session.request(owner,"friendship/sync?after=$after")
        friendMessages(app,owner,packet.rows("events"))
        val next=packet.getLong("cursor")
        if(next<=after) break
        after=next
        options.edit().putLong("centerCursor",after).apply()
    } while(packet.optBoolean("more"))
    // 其他设备可能已经读完或解除关系，即使本轮没有新消息也要撤掉旧提醒。
    if(editInbox(app,owner).any { it.type=="friend" && it.conversation && !it.read }) {
        val threads=session.request(owner,"friendship/conversations").rows("items")
            .associate { "同频交友:"+it.getString("id") to it.optInt("unread") }
        editInbox(app,owner) { old -> old.mapNotNull { row ->
            when {
                row.type!="friend" || !row.conversation -> row
                row.target !in threads -> null
                threads[row.target]==0 -> row.copy(read=true,deferred=false)
                else -> row
            }
        } }
    }
}

internal suspend fun syncMessages(app:Application,owner:String,topics:Set<String> = allTopics) = syncLock.withLock {
    if (!app.currentMessages(owner)) return@withLock
    val device=DeviceSession(app)
    val prefs=MessagePrefs(app,owner)
    if(topics.size>1) messageProblem.value=null
    safelyMessage(owner) {
        flush(app,owner,device)
        if ("message-states" in topics) {
            val states=device.request(owner,"message-states").getJSONArray("items").objects().associateBy { it.getString("key") }
            remoteFlags=owner to states
            editInbox(app,owner) { list -> list.map { it.remoteState(owner) } }
        }
    }
    var noticesChecked=false
    if ("notices" in topics) safelyMessage(owner) {
        notices(app,owner,device)
        noticesChecked=true
    }
    if ("teams" in topics) safelyMessage(owner) {
        val alerts = try { device.request(owner,"teams?view=alerts").rows("items") }
            catch (e: ApiError) { if (e.status in setOf(403,404)) emptyList() else throw e }
        val keep=alerts.mapTo(hashSetOf()) { "teams:"+it.getLong("id") }
        val read=alerts.filter { it.optBoolean("read") }.mapTo(hashSetOf()) { "teams:"+it.getLong("id") }
        editInbox(app,owner) { list -> list.filterNot { it.type=="teams" && it.id !in keep }
            .map { if(it.id in read && !it.read) it.copy(read=true,deferred=false) else it } }
        postMessages(app,owner,alerts.map { a ->
            val room=a.getString("room")
            val chat=a.optString("kind")=="chat" && !a.isNull("seq")
            val label=a.getString("label")
            val name=a.optJSONObject("byline")?.optString("nickname").orEmpty()
            val title=listOf(name,a.optString("title")).filter { it.isNotBlank() && it!="null" }.joinToString(" · ")
            val apply=a.optString("kind")=="apply" && name.isNotBlank()
            AppMessage("teams:"+a.getLong("id"),"teams",if(apply) a.optString("title",label) else title.ifBlank { label },
                when { apply -> "${name}申请加入你的队伍"; title.isBlank()->"点击查看队伍动态"; else->label },
                "临时组队:"+room+when { chat -> "/chat"; apply -> "/requests"; else -> "" },
                (a.optLong("created")*1000).takeIf { it>0 } ?: System.currentTimeMillis(),
                sourceId=if(chat) a.getLong("seq").toString() else "",read=a.optBoolean("read"))
        })
    }
    if ("experience" in topics) safelyMessage(owner) { interactions(app,owner,device) }
    if ("market" in topics) safelyMessage(owner) {
        try {
            marketMessages(app,owner,device.request(owner,"market/inbox").rows("threads").map(::MarketThread),false)
        } catch (e:ApiError) {
            if (e.status!=403) throw e
            marketMessages(app,owner,emptyList(),true)
        }
    }
    if ("friendship" in topics) safelyMessage(owner) {
        try { missedFriendship(app,owner,device) } catch(e:ApiError) {
            if (e.status!=403) throw e
            editInbox(app,owner) { list -> list.filterNot { it.id.startsWith("friend:") } }
        }
    }
    if (topics.any { it in localTopics }) safelyMessage(owner) { checkReminders(app,owner,topics.intersect(localTopics)) }
    if (!prefs.silent() && messageProblem.value?.first!=owner) {
        val now=System.currentTimeMillis()
        val deferred=editInbox(app,owner).filter {
            it.shouldRecover(now,noticesChecked) && prefs.enabled(it.type) && (!it.shared || topics==allTopics)
        }
        displayMessages(app,owner,deferred,recovery=true)
    }
    if (topics==allTopics && messageProblem.value?.first!=owner && app.currentMessages(owner))
        prefs.data.edit().putLong("lastCheck",System.currentTimeMillis()).apply()
}

internal fun inboxWorkName(owner:String)="inbox-check-$owner"

internal fun cancelMessages(app:Application,owner:String) {
    WorkManager.getInstance(app).cancelUniqueWork(inboxWorkName(owner))
    cancelCompanionCheck(app,owner)
    cancelReminderAlarm(app)
    val manager=app.getSystemService(NotificationManager::class.java)
    manager.activeNotifications.filter { it.tag==owner }.forEach { manager.cancel(owner,it.id) }
    if(inbox.value.owner==owner) inbox.value=Inbox()
    if(remoteFlags.first==owner) remoteFlags="" to emptyMap()
}

class MessageWorker(context:Context,params:WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val app=applicationContext as Application
        val owner=inputData.getString("owner") ?: return Result.failure()
        if(!app.currentMessages(owner)) return Result.success()
        return try {
            if (DeviceSession(app).restore()?.canUse(owner,System.currentTimeMillis()/1000)!=true) return Result.success()
            syncMessages(app,owner)
            if(messageProblem.value?.first!=owner && app.currentMessages(owner))
                MessagePrefs(app,owner).data.edit().putLong("lastBackground",System.currentTimeMillis()).apply()
            safelyMessage(owner) { checkEventReminders(app,owner) }
            safelyMessage(owner) { recheckCompanionRisks(app,owner) }
            safelyMessage(owner) { AgentCoordinator.refresh(app,owner,RefreshCause.SCHEDULED) }
            val daily=DailyDevice(app,owner)
            if (daily.subscribed) daily.sync()
            Result.success()
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { if(runAttemptCount<3) Result.retry() else Result.success() }
    }
}

@Composable
internal fun ObserveMessages(model:CampusModel,journal:JournalSession,site:String) {
    val owner=journal.owner
    val app=model.getApplication<Application>()
    if (owner==GUEST || !app.currentMessages(owner)) return
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val live=model.live
    val currentSite by rememberUpdatedState(site)
    DisposableEffect(owner,lifecycle) {
        val observer=androidx.lifecycle.LifecycleEventObserver { _,e ->
            if (e==Lifecycle.Event.ON_STOP) messageForeground=null
            if (e==Lifecycle.Event.ON_START) messageForeground=owner to currentSite
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); messageForeground=null }
    }
    SideEffect { if(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) messageForeground=owner to site }
    LaunchedEffect(owner,lifecycle) {
        safelyMessage(owner) { editInbox(app,owner) }
        WorkManager.getInstance(app).cancelUniqueWork("daily-check-$owner")
        val request=PeriodicWorkRequestBuilder<MessageWorker>(15,TimeUnit.MINUTES)
            .setInputData(workDataOf("owner" to owner)).setInitialDelay(1,TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(inboxWorkName(owner),ExistingPeriodicWorkPolicy.UPDATE,request)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val watched=remoteTopics+setOf("academic","campus")
            // 消息补收独立于页面加载。让初次同步覆盖握手之前的积压，离线超时后先查一次，
            // 后续恢复时仍按主题补查，避免漏掉断线窗口。
            if (live!=null && !live.connected) withTimeoutOrNull(3000L) { live.online.first { it } }
            fun revisions()=watched.associateWith { live?.revision(it) ?: 0 }
            var previous=revisions()
            safelyMessage(owner) { syncMessages(app,owner,allTopics) }
            while (isActive) {
                snapshotFlow { revisions() }.first { it!=previous }
                delay(350)
                val next=revisions()
                val changed=watched.filterTo(mutableSetOf()) { next[it]!=previous[it] }
                previous=next
                safelyMessage(owner) { syncMessages(app,owner,changed) }
            }
        }
    }
    LaunchedEffect(owner,journal.version,model.academicRevision) {
        delay(300)
        safelyMessage(owner) {
            checkReminders(app,owner,setOf("local"))
            val today=LocalDate.now()
            val goals=journal.read { agentGoals().filter { it.status=="进行中" && it.end!=null && !it.end.isAfter(today) } }
            postMessages(app,owner,goals.map { AppMessage("goal:${it.id}:${it.end}","task",
                if(it.end==today) "目标今天到期" else "目标已过期",it.title,"目标与规划") })
        }
        safelyMessage(owner) { AgentCoordinator.refresh(app,owner,RefreshCause.LOCAL_CHANGE) }
    }
}

@Volatile internal var messageForeground:Pair<String,String>? = null
