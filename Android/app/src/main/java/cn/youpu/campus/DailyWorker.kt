package cn.youpu.campus

import android.app.*
import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant

private const val CHANNEL = "ai-daily"
internal const val OPEN_DAILY = "cn.youpu.campus.OPEN_DAILY"
private val dailySync = Mutex()

internal fun dailyAfterFinish(date: String, pending: String, unread: String?): Pair<String,String?> {
    val through = maxOf(date,pending)
    return through to unread?.takeIf { it > through }
}

internal class DailyDevice(val app: Application, val owner: String) {
    private val prefs = app.getSharedPreferences("daily-$owner", Context.MODE_PRIVATE)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val work = WorkManager.getInstance(app)
    private val check = "daily-check-$owner"
    private val flush = "daily-read-$owner"
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    val enabled get() = prefs.getBoolean("alerts", true)
    val subscribed get() = prefs.getBoolean("subscribed",false)
    val pending get() = prefs.getString("pending", "").orEmpty()
    val homeStatus get() = prefs.getString("unreadDate",null)?.takeIf { subscribed && it > pending }
        ?.let { DailyStatus(true,"",it,true) }
    fun homeHeadline(date: String): Pair<String,String>? {
        if (date != prefs.getString("headlineDate",null) || date != homeStatus?.date) return null
        return prefs.getString("headline",null)?.let { it to prefs.getString("lead","").orEmpty() }
    }
    fun rememberHeadline(value: DailyReport?) {
        val editor = prefs.edit()
        if (value != null && value.date == homeStatus?.date)
            editor.putString("headlineDate",value.date).putString("headline",value.title).putString("lead",value.summary)
        else editor.remove("headlineDate").remove("headline").remove("lead")
        editor.apply()
    }
    fun clearHeadline() {
        prefs.edit().remove("unreadDate").remove("headlineDate").remove("headline").remove("lead").apply()
    }
    val allowed get() = notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun alerts(on: Boolean) {
        prefs.edit().putBoolean("alerts", on).apply()
        work.cancelUniqueWork(check)
        if (!on) notifications.cancel(owner, 1)
    }

    fun logout() {
        work.cancelUniqueWork(check)
        notifications.cancel(owner,1)
        work.cancelUniqueWork(flush)
    }

    fun finish(date: String) {
        val (through,unread) = dailyAfterFinish(date,pending,prefs.getString("unreadDate",null))
        // 同一次落盘更新已读进度和首页，避免补传完成后旧卡片重新出现。
        val editor = prefs.edit().putString("pending",through).putString("unreadDate",unread)
        if (unread == null) editor.remove("headlineDate").remove("headline").remove("lead")
        editor.apply()
        if (prefs.getString("notified", "") == date) notifications.cancel(owner, 1)
        val request = OneTimeWorkRequestBuilder<DailyWorker>()
            .setInputData(workDataOf("owner" to owner, "read" to true)).setConstraints(network).build()
        work.enqueueUniqueWork(flush, ExistingWorkPolicy.REPLACE, request)
    }

    suspend fun request(path: String, method: String = "GET", body: JSONObject? = null) =
        dailyRequest(app, owner, "ai-daily/$path", method, body)

    // 同一次确认同时用于同步已读、移除其他设备已看完的提醒和判断是否需要通知。
    suspend fun sync(subscribe: Boolean? = null): DailyStatus = dailySync.withLock {
        val date = pending
        val completed = if (date.isNotEmpty()) request("read", "PUT", JSONObject().put("date", date)) else null
        val result = when {
            subscribe != null -> request("subscription", "PUT", JSONObject().put("subscribed", subscribe))
            completed != null -> completed
            else -> request("subscription")
        }
        val status = DailyStatus(result)
        val unread = status.date.takeIf { status.showCard(pending) && status.ready }
        val editor = prefs.edit().putBoolean("subscribed",status.subscribed).putString("unreadDate",unread)
        if (completed != null && pending == date) editor.remove("pending")
        if (unread != prefs.getString("headlineDate",null)) editor.remove("headlineDate").remove("headline").remove("lead")
        editor.apply()
        val messageId="daily:"+status.date
        if (!status.subscribed || !status.showCard(pending) || !status.ready) {
            notifications.cancel(owner, 1)
            if (status.date.isNotEmpty()) safelyMessage(owner) {
                editInbox(app,owner) { list -> list.map {
                    if (it.type=="daily" && (!status.subscribed || it.id<=messageId)) it.copy(read=true,deferred=false) else it
                } }
            }
        } else if (status.remind(Instant.now(),pending,"")) {
            val quiet=!enabled || prefs.getString("notified","")==status.date
            postMessage(app,owner,AppMessage(messageId,"daily","AI 日报已更新","点击查看 ${status.date} 的 AI 动态。","AI 日报"),quiet)
        }
        return status
    }
}

internal fun cancelDaily(app: Application, owner: String) = DailyDevice(app, owner).logout()

class DailyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main.immediate) {
        val owner = inputData.getString("owner") ?: return@withContext Result.failure()
        val device = DailyDevice(applicationContext as Application, owner)
        val flush = inputData.getBoolean("read", false)
        if (flush && device.pending.isEmpty()) return@withContext Result.success()
        if (!flush && (!device.enabled || !device.allowed || Instant.now().atZone(beijing).toLocalTime() < dailyStart))
            return@withContext Result.success()
        try {
            device.sync()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (flush) Result.retry() else Result.success()
        }
    }
}
