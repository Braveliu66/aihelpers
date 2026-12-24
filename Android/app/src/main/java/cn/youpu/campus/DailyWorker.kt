package cn.youpu.campus

import android.app.*
import android.content.Context
import android.content.Intent
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

private const val CHANNEL = "ai-daily"
internal const val OPEN_DAILY = "cn.youpu.campus.OPEN_DAILY"
private val dailySync = Mutex()

internal class DailyDevice(val app: Application, val owner: String) {
    private val prefs = app.getSharedPreferences("daily-$owner", Context.MODE_PRIVATE)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val work = WorkManager.getInstance(app)
    private val check = "daily-check-$owner"
    private val flush = "daily-read-$owner"
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    val enabled get() = prefs.getBoolean("alerts", false)
    val pending get() = prefs.getString("pending", "").orEmpty()
    val allowed get() = notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun alerts(on: Boolean) {
        prefs.edit().putBoolean("alerts", on).apply()
        if (on) {
            val request = PeriodicWorkRequestBuilder<DailyWorker>(15, TimeUnit.MINUTES)
                .setInputData(workDataOf("owner" to owner)).setConstraints(network).build()
            work.enqueueUniquePeriodicWork(check, ExistingPeriodicWorkPolicy.KEEP, request)
        } else {
            work.cancelUniqueWork(check)
            notifications.cancel(owner, 1)
        }
    }

    fun logout() {
        alerts(false)
        work.cancelUniqueWork(flush)
    }

    fun finish(date: String) {
        prefs.edit().putString("pending", maxOf(date, pending)).apply()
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
        val completed = if (date.isNotEmpty()) {
            val result = request("read", "PUT", JSONObject().put("date", date))
            if (pending == date) prefs.edit().remove("pending").apply()
            result
        } else null
        val result = when {
            subscribe != null -> request("subscription", "PUT", JSONObject().put("subscribed", subscribe))
            completed != null -> completed
            else -> request("subscription")
        }
        val status = DailyStatus(result)
        if (!status.subscribed || !status.showCard(pending) || !status.ready) {
            notifications.cancel(owner, 1)
        } else if (enabled && allowed && status.remind(Instant.now(), pending, prefs.getString("notified", "").orEmpty())) {
            notifyReady(status.date)
        }
        status
    }

    private fun notifyReady(date: String) {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "AI 日报", NotificationManager.IMPORTANCE_DEFAULT))
        val intent = Intent(app, MainActivity::class.java).setAction(OPEN_DAILY)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(app, 830, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notice = Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_bell)
            .setContentTitle("今天的 AI 日报已更新").setContentText("点击查看 $date 的 AI 动态")
            .setContentIntent(tap).setOnlyAlertOnce(true).build()
        try {
            notifications.notify(owner, 1, notice)
            prefs.edit().putString("notified", date).apply()
        } catch (_: SecurityException) {
            // 系统可在检查后收回通知权限。
        }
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
