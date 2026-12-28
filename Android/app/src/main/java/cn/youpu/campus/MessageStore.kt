package cn.youpu.campus

import android.app.*
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.LocalTime

internal const val OPEN_MESSAGE = "cn.youpu.campus.MESSAGE"
internal val messageTypes = linkedMapOf(
    "ai" to "助手与主动建议", "daily" to "已订阅的 AI 日报", "exam" to "考试",
    "grade" to "成绩", "course" to "课程", "sync" to "教务同步", "task" to "待办与目标",
    "teams" to "临时组队", "market" to "闲置集市", "friend" to "同频交友", "experience" to "经验与求助",
    "share" to "好物分享", "event" to "活动日历", "system" to "管理员通知", "account" to "账号状态"
) + channels

internal fun messageCategory(type: String) = when (type) {
    in channels,"event" -> "校园"
    "course","exam","grade","sync" -> "教务"
    "ai","daily" -> "AI"
    "teams","friend","market","share","experience" -> "互动"
    "task" -> "规划"
    else -> "系统"
}

internal data class AppMessage(
    val id: String, val type: String, val title: String, val body: String, val target: String,
    val time: Long = System.currentTimeMillis(), val important: Boolean = false,
    val read: Boolean = false, val favorite: Boolean = false, val deleted: Boolean = false,
    val pending: Set<String> = emptySet(), val deferred: Boolean = false
) {
    val admin get() = id.startsWith("notice:")
    val shared get() = type !in setOf("task","ai","sync","account","event") && !admin
    val key by lazy {
        MessageDigest.getInstance("SHA-256").digest("$type/$id".toByteArray()).joinToString("") { "%02x".format(it) }
    }
    fun expired(now: Long) = !favorite && now-time >= (if (important) 365L else 90L)*86400000L
    fun act(action:String): AppMessage {
        if (deleted) return this
        val changes = when {
            !admin && !shared -> emptySet()
            action == "delete" -> setOf("delete")
            action == "mark" -> pending + (if (admin) "mark" else "read")
            action == "read" -> pending - "mark" + action
            else -> (pending - "favorite" - "unfavorite") + action
        }
        return when (action) {
            "read","mark" -> copy(read=true,deferred=false,pending=changes)
            "delete" -> erased().copy(pending=changes)
            "favorite","unfavorite" -> copy(favorite=action=="favorite",pending=changes)
            else -> this
        }
    }
    fun erased() = copy(title="",body="",target="",deleted=true,read=true,favorite=false,pending=emptySet(),deferred=false)
    fun merge(incoming: AppMessage): AppMessage {
        if (incoming.deleted) return erased()
        if (deleted) return this
        val star = if (pending.any { it.endsWith("favorite") }) favorite else incoming.favorite
        return incoming.copy(read=read||incoming.read, favorite=star, pending=pending,
            deferred=deferred && !incoming.read && !read)
    }
    fun json() = JSONObject().put("id",id).put("type",type).put("title",title).put("body",body)
        .put("target",target).put("time",time).put("important",important).put("read",read)
        .put("favorite",favorite).put("deleted",deleted).put("pending",JSONArray(pending.toList())).put("deferred",deferred)
    companion object {
        fun parse(v:JSONObject):AppMessage {
            val actions = v.getJSONArray("pending")
            return AppMessage(v.getString("id"),v.getString("type"),v.getString("title"),v.getString("body"),
                v.getString("target"),v.getLong("time"),v.optBoolean("important"),v.optBoolean("read"),
                v.optBoolean("favorite"),v.optBoolean("deleted"),(0 until actions.length()).map { actions.getString(it) }.toSet(),
                v.optBoolean("deferred"))
        }
    }
}

internal fun quietWindow(now:Int, start:Int, end:Int) =
    if (start <= end) now in start until end else now >= start || now < end

internal class MessagePrefs(private val app:Application, private val owner:String) {
    val data = app.getSharedPreferences("notifications-$owner",Context.MODE_PRIVATE)
    fun enabled(type:String) = if (type=="daily") DailyDevice(app,owner).enabled else data.getBoolean("on-$type",type in setOf("ai","daily","exam","grade","market","friend"))
    fun minutes(type:String):List<Int> {
        val fallback = when(type) { "exam" -> "10080,1440,120"; "course" -> "15"; else -> "30" }
        return data.getString("minutes-$type",fallback).orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }
    }
    fun night() = data.getBoolean("night",false) && quietWindow(LocalTime.now().toSecondOfDay()/60,
        data.getInt("start",1320),data.getInt("end",420))
    fun silent() = night() || reminderQuiet(app,owner,data.getBoolean("inClass",false),data.getBoolean("focus",true))
    fun defer(m:AppMessage) = !(m.important && data.getBoolean("urgent",false)) && silent()
}

internal fun Application.currentMessages(owner:String) = owner != GUEST && owner != previewOwner &&
    getSharedPreferences("active-session",Context.MODE_PRIVATE).getString("owner",null)==owner

internal data class Inbox(val owner:String="", val items:List<AppMessage> = emptyList())
internal val inbox = MutableStateFlow(Inbox())
private val boxLock = Mutex()
internal val messageProblem = MutableStateFlow<Pair<String,String>?>(null)

internal suspend fun editInbox(app:Application,owner:String,
    change:(List<AppMessage>)->List<AppMessage> = { it }):List<AppMessage> = withContext(Dispatchers.IO) {
    boxLock.withLock {
        if (!app.currentMessages(owner)) return@withLock emptyList()
        val file = EncryptedFile(app,"messages-$owner")
        val old = inbox.value.takeIf { it.owner==owner }?.items ?: file.load()?.let { root ->
            val entries=root.getJSONArray("entries")
            List(entries.length()) { AppMessage.parse(entries.getJSONObject(it)) }
        }.orEmpty()
        val now=System.currentTimeMillis()
        val next=change(old).filterNot { it.expired(now) && it.pending.isEmpty() }.sortedByDescending { it.time }
        if (old != next) {
            file.save(JSONObject().put("entries",JSONArray(next.map { it.json() })))
            if (old.any { !it.read && !it.deleted }) {
                val still = next.filterNot { it.read || it.deleted }.mapTo(hashSetOf()) { it.id }
                val manager=app.getSystemService(NotificationManager::class.java)
                old.filter { !it.read && !it.deleted && it.id !in still }.forEach { manager.cancel(owner,it.notificationId()) }
            }
        }
        if (app.currentMessages(owner)) inbox.value=Inbox(owner,next)
        next
    }
}

private fun AppMessage.notificationId() = when {
    type == "daily" -> 1
    type == "ai" && id.startsWith("risk-") -> INSIGHT_NOTIFICATION
    else -> 1000 + (id.hashCode() and 0x3fffffff)
}

internal fun displayMessages(app:Application,owner:String,items:List<AppMessage>) {
    val manager=app.getSystemService(NotificationManager::class.java)
    if (items.isEmpty() || !manager.areNotificationsEnabled() || !app.currentMessages(owner)) return
    val prefs=MessagePrefs(app,owner)
    for ((type,batch) in items.filter { prefs.enabled(it.type) && !it.deleted && !it.read }.groupBy { it.type }) {
        val first=batch.maxBy { it.time }
        val name=messageTypes[type] ?: "消息"
        val channel = when (type) {
            "friend" -> "friendship"; "market" -> "market"; "daily" -> "ai-daily"; else -> "message-$type"
        }
        manager.createNotificationChannel(NotificationChannel(channel,name,NotificationManager.IMPORTANCE_DEFAULT))
        val id=first.notificationId()
        val intent=Intent(app,MainActivity::class.java).setAction(OPEN_MESSAGE)
            .putExtra("messageOwner",owner).putExtra("messageId",if(batch.size==1) first.id else "")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap=PendingIntent.getActivity(app,id,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val hidden=Notification.Builder(app,channel).setSmallIcon(R.drawable.ic_bell).setContentTitle("问小懂有新消息").build()
        val msg=Notification.Builder(app,channel).setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(if(batch.size==1) first.title else "$name · ${batch.size} 条新消息")
            .setContentText(if(batch.size==1 && type !in setOf("grade","friend","market","ai","system")) first.body else "打开问小懂查看")
            .setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(hidden).build()
        try { if (app.currentMessages(owner)) manager.notify(owner,id,msg) } catch (_:SecurityException) { }
    }
}

internal suspend fun postMessage(app:Application, owner:String, item:AppMessage, quiet:Boolean=false) =
    safelyMessage(owner) { postMessages(app,owner,listOf(item),quiet) }

internal suspend fun postMessages(app:Application, owner:String, items:List<AppMessage>,quiet:Boolean=false) {
    if (items.isEmpty() || !app.currentMessages(owner)) return
    val prefs=MessagePrefs(app,owner)
    val fresh=mutableListOf<AppMessage>()
    try {
        editInbox(app,owner) { old ->
            val ids=old.mapTo(hashSetOf()) { it.id }
            val silent by lazy { prefs.silent() }
            val revised = if (quiet) items.associateBy { it.id } else emptyMap()
            old.map { m ->
                val new = revised[m.id]
                if (new == null || m.deleted) m else m.copy(title=new.title,body=new.body,target=new.target)
            } + items.map { it.remoteState(owner) }.filter { ids.add(it.id) && !it.expired(System.currentTimeMillis()) }.map {
                if (quiet || it.read || it.deleted || !prefs.enabled(it.type)) it
                else if (silent && !(it.important && prefs.data.getBoolean("urgent",false))) it.copy(deferred=true)
                else it.also(fresh::add)
            }
        }
        displayMessages(app,owner,fresh)
    } catch (e: CancellationException) { throw e }
    catch (e:Exception) {
        messageProblem.value=owner to "消息未能保存，请检查本机空间。"
        Log.w("Youpu","Message storage unavailable")
        throw e
    }
}

internal suspend fun removeMessages(app:Application,owner:String,ids:Collection<String>) {
    if (ids.isEmpty()) return
    val keys = ids.toSet()
    editInbox(app,owner) { old -> old.filterNot { it.id in keys } }
}

internal suspend fun removeMessage(app:Application, owner:String,id:String) {
    editInbox(app,owner) { old -> old.filterNot { it.id==id } }
}
