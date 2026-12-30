package cn.youpu.campus

import android.app.*
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val AppMessage.conversation: Boolean get() = when(type) {
    "teams" -> target.endsWith("/chat")
    "friend" -> target.startsWith("同频交友:")
    "market" -> target.startsWith("闲置集市:") && id.substringAfterLast(':').length==36
    else -> false
}
internal fun AppMessage.alertGroup() = when {
    conversation -> target
    servicePhase()!=null -> "service-notice"
    else -> type
}
internal fun AppMessage.shouldRecover(now:Long,noticesChecked:Boolean=false) =
    deferred && !read && !deleted && !expired(now) && !id.startsWith("risk-") && (!admin || noticesChecked)

internal fun courseAlertTitle(at:Long,now:Long):String {
    val minutes=(at-now+59_999L)/60_000L
    return if(minutes>0) "${minutes} 分钟后上课" else "现在上课"
}

internal fun alertDestination(items:List<AppMessage>):String =
    if (items.size==1 || items.all { it.conversation && it.target==items.first().target })
        items.maxByOrNull { it.time }?.id.orEmpty() else ""

private val privateText=Regex("""验证码|校验码|一次性密码|集合点|api[ _-]?key|sk-[a-z0-9]{8,}|bearer\s+|密码[：:]""",RegexOption.IGNORE_CASE)
internal fun safePreview(text:String):String {
    val line=text.replace(Regex("""\s+""")," ").trim()
    return if(line.isEmpty() || privateText.containsMatchIn(line)) "有新消息" else line.take(72)
}

private val gradeCounts=Regex("""^新增 (\d+) 条，更新 (\d+) 条。""")
internal fun AppMessage.alertSummary():String = when {
    admin || type=="ai" -> "点击查看详情"
    type=="grade" -> gradeCounts.find(body)?.let {
        val (added,updated)=it.destructured
        listOf("新增" to added,"更新" to updated).filterNot { pair -> pair.second=="0" }
            .joinToString("，") { pair -> "${pair.first} ${pair.second} 条" }.ifEmpty { "请在教务页查看" }
    } ?: "请在教务页查看"
    else -> safePreview(body)
}

private fun senderIcon(title:String):Icon {
    val bitmap=Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888)
    val canvas=Canvas(bitmap)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color=Color.rgb(46,101,108)
    canvas.drawCircle(48f,48f,48f,paint)
    paint.color=Color.WHITE
    paint.textSize=46f
    paint.textAlign=Paint.Align.CENTER
    canvas.drawText(title.take(1),48f,48f-(paint.ascent()+paint.descent())/2,paint)
    return Icon.createWithBitmap(bitmap)
}

internal fun alertChannel(type:String) = when(type) {
    "friend" -> "friendship"
    "market" -> "market"
    "daily" -> "ai-daily"
    else -> "message-$type"
}

internal fun NotificationManager.ensureAlertChannel(type:String):String {
    val key=alertChannel(type)
    if(getNotificationChannel(key)==null) createNotificationChannel(NotificationChannel(key,
        messageTypes[type] ?: "消息",NotificationManager.IMPORTANCE_DEFAULT).apply {
            if(type in setOf("friend","teams","market")) enableVibration(true)
        })
    return key
}

internal suspend fun clearConversation(app:Application,owner:String,key:String) {
    editInbox(app,owner) { items -> items.map {
        if(it.target==key && it.conversation && !it.deleted && !it.read) it.act("read") else it
    } }
}

private fun Application.openAlert(owner:String,id:String,code:Int):PendingIntent {
    val intent=Intent(this,MainActivity::class.java).setAction(OPEN_MESSAGE)
        .putExtra("messageOwner",owner).putExtra("messageId",id)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(this,code,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

internal fun testAlert(app:Application,owner:String):String {
    val guest=owner==GUEST
    if(!guest && !app.currentMessages(owner)) return "请重新登录"
    val manager=app.getSystemService(NotificationManager::class.java)
    if(!manager.areNotificationsEnabled()) return "请先在系统设置中允许通知"
    val channel=manager.ensureAlertChannel(if(guest) "system" else "teams")
    if(manager.getNotificationChannel(channel)?.importance==NotificationManager.IMPORTANCE_NONE)
        return if(guest) "系统消息频道已关闭，请先打开该频道" else "临时组队频道已关闭，请先打开该频道"
    return try {
        val code=if(guest) 908 else 907
        manager.notify(owner,code,Notification.Builder(app,channel).setSmallIcon(R.drawable.ic_bell)
            .setContentTitle("问小懂 · 测试通知")
            .setContentText(if(guest) "仅本机测试，点此查看服务公告示例。" else "这是一条模拟组队消息，点此返回通知设置。")
            .setTimeoutAfter(120_000).setAutoCancel(true).setContentIntent(app.openAlert(owner,"test",code)).build())
        "已提交通知。请检查通知栏、声音及振动。"
    } catch (_:SecurityException) { "请在系统中允许通知" }
}

// 只预览当前有权领取的内容。不能确认收妥、推进已读位置或将私聊内容写入消息中心。
private suspend fun previewText(app:Application,owner:String,item:AppMessage):String? {
    val session=DeviceSession(app)
    val thread=item.target.substringAfter(':').substringBefore('/')
    if(item.sourceId.isBlank()) return null
    return try {
        java.util.UUID.fromString(thread)
        val row=when(item.type) {
            "teams" -> {
                val seq=item.sourceId.toLongOrNull()?.takeIf { it>0 } ?: return null
                session.request(owner,"teams?id=$thread&view=chat&after=${seq-1}").rows("posts")
                    .find { it.optLong("seq")==seq && !it.optBoolean("own") && !it.optBoolean("recalled") }
            }
            "market" -> session.request(owner,"market/pending?images=true&thread=$thread")
                .rows("messages").find { it.optString("thread")==thread && it.optString("id")==item.sourceId }
            "friend" -> {
                // 当前会话权限和未读数已在 friendMessages 中核对，前台可能已确认收妥。
                val local=FriendshipRepository(app,owner).history(thread)
                    .find { it.id==item.sourceId && !it.mine && !it.recalled }
                if(local!=null) return safePreview(local.text)
                session.request(owner,"friendship/messages/pending?thread=$thread").rows("messages")
                    .find { it.optString("thread")==thread && it.optString("id")==item.sourceId }
            }
            else -> null
        } ?: return null
        if(row.has("photo")) "[图片]" else safePreview(row.optString("body",row.optString("text")))
    } catch (e:CancellationException) { throw e } catch (_:Exception) { null }
}

private val deliveryLock=Mutex()
internal suspend fun displayMessages(app:Application,owner:String,items:List<AppMessage>,recovery:Boolean=false) {
    if(items.isEmpty()) return
    withContext(Dispatchers.IO) {
        deliveryLock.withLock {
            val manager=app.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled() || !app.currentMessages(owner)) return@withLock
            val prefs=MessagePrefs(app,owner)
            val ids=items.mapTo(hashSetOf()){it.id}
            val latest=editInbox(app,owner)
            val current=latest.filter { it.id in ids && it.deferred && prefs.enabled(it.type) && !it.deleted && !it.read }
            val done=mutableSetOf<String>()
            for (batch in current.groupBy { it.alertGroup() }.values) {
                val first=batch.maxBy { it.time }
                if(first.servicePhase()!=null && !first.showServiceNotice(prefs.serviceStamp(),System.currentTimeMillis())) continue
                val type=first.type
                val channel=manager.ensureAlertChannel(type)
                if (manager.getNotificationChannel(channel)?.importance==NotificationManager.IMPORTANCE_NONE) continue
                val chat=first.conversation
                if(chat && activeChat==(owner to first.target) && messageForeground?.first==owner) {
                    done.addAll(batch.map { it.id })
                    continue
                }
                val id=first.notificationId()
                val keyguard=app.getSystemService(KeyguardManager::class.java)
                val canShow=prefs.data.getBoolean("preview",true) && !keyguard.isDeviceLocked
                val sample=if(chat && canShow && !recovery) previewText(app,owner,first) else null
                if(!app.currentMessages(owner)) break
                val valid=inbox.value.let { box -> box.owner==owner && box.items.any {
                    it.id==first.id && it.deferred && !it.read && !it.deleted && it.target==first.target
                } }
                if(!valid || !prefs.enabled(type)) continue
                if(chat && activeChat==(owner to first.target) && messageForeground?.first==owner) {
                    done.addAll(batch.map { it.id })
                    continue
                }
                val visible=canShow && prefs.data.getBoolean("preview",true) && !keyguard.isDeviceLocked
                val title=when {
                    chat || batch.size==1 -> safePreview(first.title)
                    else -> "${messageTypes[type] ?: "通知"} · ${batch.size} 条新消息"
                }
                val content=when {
                    !visible -> "有新的${messageTypes[type].orEmpty()}提醒"
                    sample!=null -> sample
                    else -> first.alertSummary()
                }
                val hidden=Notification.Builder(app,channel).setSmallIcon(R.drawable.ic_bell).setContentTitle("问小懂有新消息").build()
                val builder=Notification.Builder(app,channel).setSmallIcon(R.drawable.ic_bell)
                    .setContentTitle(if(visible) title else "问小懂有新消息")
                    .setContentText(content).setContentIntent(app.openAlert(owner,alertDestination(batch),id))
                    .setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(hidden)
                if(chat && visible) {
                    val count=maxOf(first.unreadCount,latest.count { it.target==first.target && !it.deleted && !it.read })
                    val icon=senderIcon(title)
                    builder.setLargeIcon(icon)
                    val style=if(Build.VERSION.SDK_INT>=28) {
                        Notification.MessagingStyle(Person.Builder().setName("我").build())
                            .addMessage(content,first.time,Person.Builder().setName(title).setIcon(icon).build())
                    } else {
                        @Suppress("DEPRECATION")
                        Notification.MessagingStyle("我").addMessage(content,first.time,title)
                    }
                    builder.setStyle(style).setNumber(count).setCategory(Notification.CATEGORY_MESSAGE)
                }
                if(first.servicePhase()!=null) {
                    if(prefs.serviceStamp()?.id!=first.id) continue
                    builder.setTimeoutAfter((first.serviceExpiry()-System.currentTimeMillis()).coerceAtLeast(1))
                }
                if(recovery) builder.setOnlyAlertOnce(true)
                try {
                    manager.notify(owner,id,builder.build())
                    done.addAll(batch.map { it.id })
                } catch (_:SecurityException) { /* 权限变更。保留待提醒标记。 */ }
            }
            if(done.isNotEmpty()) editInbox(app,owner) { rows -> rows.map {
                if (it.id in done) it.copy(deferred=false) else it
            } }
        }
    }
}
