package cn.youpu.admin

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.*
import kotlinx.coroutines.CancellationException
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val NAME = "youpu.review"
private const val FEEDBACK_CHANNEL = "$NAME.feedback"
internal const val OPEN_FEEDBACK = "cn.youpu.admin.OPEN_FEEDBACK"
internal const val OPEN_REVIEW = "cn.youpu.admin.OPEN_REVIEW"
@Volatile internal var foreground = false

// 仅存系统密钥库保护的令牌、已提醒的版本键和最新反馈编号。原文和图片均不落盘。
internal class Device(private val context: Context) {
    private val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun save(token: String) {
        val key = KeyGenerator.getInstance("AES","AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(NAME,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key)
        check(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(token.toByteArray())
        check(prefs.edit().clear().putString("credential",Base64.encodeToString(bytes,Base64.NO_WRAP)).commit())
    }

    fun load(): String? {
        val value = prefs.getString("credential",null) ?: return null
        val bytes = Base64.decode(value,Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,keys().getKey(NAME,null) as SecretKey,GCMParameterSpec(128,bytes,0,12))
        return cipher.doFinal(bytes,12,bytes.size-12).decodeToString()
    }

    fun clear() {
        prefs.edit().clear().apply()
        manager.cancelAll()
        WorkManager.getInstance(context).cancelUniqueWork(NAME)
        keys().deleteEntry(NAME)
    }

    fun schedule() {
        val work = PeriodicWorkRequestBuilder<ReviewWorker>(15, TimeUnit.MINUTES)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,work)
    }

    fun remember(queue: Queue, background: Boolean = false): Int {
        val previous = prefs.getStringSet("seen", emptySet()).orEmpty()
        val current = queue.keys
        val added = (current - previous).size
        val latest = prefs.getString("feedback", null)
        val unread = queue.feedback?.unread ?: 0
        prefs.edit().putStringSet("seen",current).putString("feedback",queue.feedback?.latestId).apply()
        if (unread == 0 && latest != null) manager.cancel(2)
        if (background && !foreground) {
            if (added > 0) notify(1, NAME, "新增待审", "新增 $added 条待审内容", OPEN_REVIEW)
            if (queue.hasNewFeedback(latest)) notify(2, FEEDBACK_CHANNEL, "用户反馈",
                "收到新反馈，当前有 $unread 条未读", OPEN_FEEDBACK)
        }
        return added
    }

    fun notificationsEnabled() = manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    fun mutedChannel(feedback: Boolean) = listOfNotNull(NAME, FEEDBACK_CHANNEL.takeIf { feedback }).firstOrNull {
        manager.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE
    }

    private fun notify(id: Int, channel: String, label: String, text: String, action: String) {
        if (!notificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(channel,label, NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context,id, Intent(context,MainActivity::class.java).setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
        manager.notify(id, Notification.Builder(context,channel).setSmallIcon(R.drawable.ic_review)
            .setContentTitle("问小懂管理").setContentText(text)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build())
    }
}

class ReviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        if (foreground) return Result.success()
        val device = Device(applicationContext)
        return try {
            val token = device.load() ?: return Result.success()
            try {
                val queue = Queue().update(request("queue",token))
                if (!foreground && token == device.load()) device.remember(queue, background = true)
            } catch (e: ResponseError) {
                if (e.status == 401 && !foreground && token == device.load()) device.clear()
            }
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result.success() }
    }
}
