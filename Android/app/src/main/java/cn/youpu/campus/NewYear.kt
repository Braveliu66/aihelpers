package cn.youpu.campus

import android.app.*
import android.content.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Locale

private const val NEW_YEAR_CHANNEL = "new-year"
private const val OPEN_NEW_YEAR = "cn.youpu.campus.NEW_YEAR"
private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
private val clockRevision = mutableIntStateOf(0)
private val newYearLock = Mutex()

internal fun LocalDate.fireworksYear(): Int? = when (dayOfYear) {
    1 -> year
    lengthOfYear() -> year + 1
    else -> null
}

internal fun ZonedDateTime.countdownTo(year: Int): String {
    val midnight = LocalDate.of(year, 1, 1).atStartOfDay(zone)
    val seconds = (midnight.toEpochSecond() - toEpochSecond()).coerceAtLeast(0)
    return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
}

private val wishes = listOf(
    "愿你早八不迟到，晚霞不缺席",
    "愿你想选的课，刚好有余量",
    "愿威海的风，吹来你的好消息",
    "愿你看海的路上，总有好朋友同行",
    "愿每个努力的夜晚，都有回音",
    "愿你有奔赴山海的勇气，也有睡懒觉的周末"
)

internal fun nextNewYearWish(current: String?) = wishes.filterNot { it == current }.random()

internal fun LocalDate.autoFireworks(shown: Int) = dayOfYear == 1 && year > shown
internal fun ZonedDateTime.newYearAlertDue(sent: Int) = dayOfYear == 1 && hour == 0 && year > sent
internal fun ZonedDateTime.nextNewYear(): ZonedDateTime = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone)

internal class NewYearState {
    var today by mutableStateOf(LocalDate.now())
    var playing by mutableStateOf(false)

    fun close(startedOn: LocalDate) {
        if (startedOn == today) playing = false
    }

    fun openFrom(intent: Intent) {
        if (intent.action == OPEN_NEW_YEAR && LocalDate.now().dayOfYear == 1) playing = true
    }
}

class NewYearReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 手动调钟或更换时区后，前台等待也须以新的当地午夜为准。
        if (intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED)
            clockRevision.intValue++
        val app = context.applicationContext as Application
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { app.refreshNewYear() } finally { pending.finish() }
        }
    }
}

private suspend fun Application.refreshNewYear() {
    try {
        // 闹钟和前台倒计时共用同一把锁和本机标记，避免零点重复提醒。
        newYearLock.withLock { scheduleAndNotify(ZonedDateTime.now()) }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { /* 无法确认权限或免打扰状态，留待下次前台核对。 */ }
}

private suspend fun Application.scheduleAndNotify(now: ZonedDateTime) {
    val alarm = getSystemService(AlarmManager::class.java)
    val pending = PendingIntent.getBroadcast(this, 0, Intent(this, NewYearReceiver::class.java), FLAGS)
    val manager = getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled() ||
        manager.getNotificationChannel(NEW_YEAR_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) {
        alarm.cancel(pending)
        return
    }
    val time = now.nextNewYear().toInstant().toEpochMilli()
    try {
        if (exactAllowed()) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
        else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
    } catch (_: SecurityException) {
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
    }

    val prefs = getSharedPreferences(NEW_YEAR_CHANNEL, Context.MODE_PRIVATE)
    if (!now.newYearAlertDue(prefs.getInt("sent", 0))) return
    val owner = getSharedPreferences("active-session", Context.MODE_PRIVATE).getString("owner", null) ?: GUEST
    val settings = MessagePrefs(this, owner)
    if (settings.silent() || (settings.data.getBoolean("focus", true) && FocusStore.get(this).focusing(owner))) return
    val open = Intent(this, MainActivity::class.java).setAction(OPEN_NEW_YEAR)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    try {
        manager.createNotificationChannel(NotificationChannel(NEW_YEAR_CHANNEL, "元旦祝福", NotificationManager.IMPORTANCE_DEFAULT))
        manager.notify(NEW_YEAR_CHANNEL, now.year, Notification.Builder(this, NEW_YEAR_CHANNEL)
            .setSmallIcon(R.drawable.mint_sparkles)
            .setContentTitle("${now.year}，新年快乐！")
            .setContentText("问小懂为你留了一场烟花，点开看看吧。")
            .setContentIntent(PendingIntent.getActivity(this, 0, open, FLAGS))
            .setTimeoutAfter(now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli() -
                now.toInstant().toEpochMilli())
            .setOnlyAlertOnce(true).setAutoCancel(true).build())
        prefs.edit().putInt("sent", now.year).apply()
    } catch (_: SecurityException) { /* 通知权限已变化，保留应用内烟花。 */ }
}

@Composable
internal fun NewYearGreeting(state: NewYearState) {
    val app = LocalContext.current.applicationContext as Application
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, clockRevision.intValue) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val prefs = app.getSharedPreferences(NEW_YEAR_CHANNEL, Context.MODE_PRIVATE)
            while (isActive) {
                val now = ZonedDateTime.now()
                val today = now.toLocalDate()
                state.today = today
                if (today.autoFireworks(prefs.getInt("shown", 0))) {
                    prefs.edit().putInt("shown", now.year).apply()
                    state.playing = true
                } else if (today.fireworksYear() == null) state.playing = false
                withContext(Dispatchers.IO) { app.refreshNewYear() }
                val next = today.plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
                delay((next - System.currentTimeMillis()).coerceAtLeast(1L))
            }
        }
    }
    val date = state.today
    val year = date.fireworksYear() ?: return
    if (state.playing) key(date) {
        NewYearFireworks(year, eve = date.year != year) { state.close(date) }
    }
}
