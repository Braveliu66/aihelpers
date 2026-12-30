package cn.youpu.campus

import android.app.*
import android.appwidget.*
import android.content.*
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun clockText(ms: Long): String {
    val s = (ms + 999) / 1000
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
}

internal fun timeText(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("HH:mm"))

internal fun Context.exactAllowed() = Build.VERSION.SDK_INT < 31 ||
    getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

private const val ONGOING = 7201
private const val REMINDER = 7202
private const val PROGRESS = "focus.progress"
private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

private fun Context.openFocus(stop: String? = null) = PendingIntent.getActivity(this, if (stop == null) 0 else 1,
    Intent(this, FocusActivity::class.java).putExtra("stop", stop).setAction(stop)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), FLAGS)

private fun Context.control(timer: FocusTimer, action: Action) = PendingIntent.getBroadcast(this, action.ordinal,
    Intent(this, FocusReceiver::class.java).setAction(action.name).putExtra("revision", timer.revision).apply {
        if (action != Action.CHECK) data = android.net.Uri.parse("focus://stage/" + timer.revision)
    }, FLAGS)

class FocusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val action = Action.entries.find { it.name == intent.action } ?: Action.CHECK
        FocusStore.get(context).submit(action, intent.getStringExtra("revision")) { result.finish() }
    }
}

internal fun publishFocus(context: Context, t: FocusTimer, now: Moment, event: String?, clear: Boolean) = with(context) {
    val alarm = getSystemService(AlarmManager::class.java)
    val deadline = now.elapsed + t.left(now)
    val pending = control(t, Action.CHECK)
    if (!t.running) alarm.cancel(pending) else {
        try {
            if (exactAllowed()) alarm.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pending)
            else alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pending)
        } catch (_: SecurityException) {
            alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pending)
        }
    }
    val manager = AppWidgetManager.getInstance(this)
    val colors = campusColors(getSharedPreferences("active-session",Context.MODE_PRIVATE).getString("owner",null) ?: GUEST)
    for (provider in listOf(FocusSmall::class.java, FocusWide::class.java, FocusStrip::class.java)) {
        for (id in manager.getAppWidgetIds(ComponentName(this, provider))) {
            val options = manager.getAppWidgetOptions(id)
            fun layout(w: Int, h: Int): RemoteViews {
                val strip = h < 95 && w >= 200
                val small = w < 200
                val v = RemoteViews(packageName, if (strip) R.layout.focus_strip else R.layout.focus_widget)
                v.setImageViewBitmap(R.id.card_glass,widgetGlass(colors,w,h,provider == FocusWide::class.java,t))
                v.setTextColor(R.id.focus_phase,colors.primary.toArgb())
                for (item in listOf(R.id.focus_clock,R.id.focus_static)) v.setTextColor(item,colors.onSurface.toArgb())
                for (item in listOf(R.id.focus_toggle,R.id.focus_end))
                    v.setTextColor(item,android.graphics.Color.rgb(28,49,56))
                val title = if (t.status == Status.PAUSE) "已暂停" else t.phase.title
                v.setTextViewText(R.id.focus_phase, if (strip || small) title else "$title  ·  第 ${t.round} / ${t.prefs.every} 轮")
                v.setOnClickPendingIntent(R.id.focus_root, openFocus())
                v.setViewVisibility(R.id.focus_clock, if (t.running) View.VISIBLE else View.GONE)
                v.setViewVisibility(R.id.focus_static, if (t.running) View.GONE else View.VISIBLE)
                if (t.running) {
                    v.setChronometerCountDown(R.id.focus_clock, true)
                    v.setChronometer(R.id.focus_clock, deadline, null, true)
                } else {
                    v.setChronometer(R.id.focus_clock,0L,null,false)
                    v.setTextViewText(R.id.focus_static, clockText(t.left(now)))
                }
                val size = if (strip || small) if (t.left(now) >= 3600000) 18f else 23f else 32f
                for (item in listOf(R.id.focus_static, R.id.focus_clock)) v.setTextViewTextSize(item, TypedValue.COMPLEX_UNIT_SP, size)
                v.setTextViewText(R.id.focus_toggle, t.label.take(2))
                v.setOnClickPendingIntent(R.id.focus_toggle, control(t, t.primary))
                if (!small && t.status != Status.IDLE) {
                    v.setViewVisibility(R.id.focus_end, View.VISIBLE)
                    v.setOnClickPendingIntent(R.id.focus_end, openFocus(t.revision))
                } else v.setViewVisibility(R.id.focus_end, View.GONE)
                return v
            }
            val narrow = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            val tall = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110)
            manager.updateAppWidget(id, RemoteViews(
                layout(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, narrow),
                    options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, tall)), layout(narrow, tall)))
        }
    }
    val nm = getSystemService(NotificationManager::class.java)
    if (clear || t.running) nm.cancel(REMINDER)
    if (t.status == Status.IDLE) nm.cancel(ONGOING)
    if (!nm.areNotificationsEnabled()) return@with
    nm.createNotificationChannel(NotificationChannel(PROGRESS, "番茄计时", NotificationManager.IMPORTANCE_LOW))
    fun notice(channel: String) = Notification.Builder(this, channel).setSmallIcon(R.drawable.focus_notification)
        .setContentIntent(openFocus()).setVisibility(Notification.VISIBILITY_PUBLIC)
    try {
        if (t.status != Status.IDLE) {
            val info = when (t.status) {
                Status.RUN -> timeText(now.wall + t.left(now)) + " 结束"
                Status.PAUSE -> "已暂停 · " + clockText(t.remaining)
                else -> "等待开始 · " + clockText(t.left(now))
            }
            val n = notice(PROGRESS).setContentTitle("番茄专注 · " + t.phase.title)
                .setContentText(info).setOnlyAlertOnce(true).setOngoing(true)
                .setShowWhen(t.running).setUsesChronometer(t.running).setChronometerCountDown(true)
                .setWhen(now.wall + t.left(now))
                .addAction(Notification.Action.Builder(null, t.label, control(t, t.primary)).build())
            if (t.phase != Phase.FOCUS)
                n.addAction(Notification.Action.Builder(null, "跳过休息", control(t, Action.SKIP)).build())
            n.addAction(Notification.Action.Builder(null, "结束", openFocus(t.revision)).build())
            nm.notify(ONGOING, n.build())
        }
        if (event != null) {
            val alert = t.prefs.alert
            val channel = NotificationChannel("focus." + alert.name, "阶段提醒 · " + alert.title,
                if (alert == Alert.SILENT) NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_DEFAULT)
            if (alert != Alert.SOUND) channel.setSound(null, null)
            channel.enableVibration(alert == Alert.VIBRATE)
            nm.createNotificationChannel(channel)
            nm.notify(REMINDER, notice(channel.id).setContentTitle(event).setAutoCancel(true)
                .setContentText(when (t.status) {
                    Status.IDLE -> "本轮结束，辛苦了"
                    Status.WAIT -> "下一段 · " + t.phase.title
                    else -> "已进入" + t.phase.title
                }).setTimeoutAfter(60000).build())
        }
    } catch (_: SecurityException) {
        // Notification access can be withdrawn between checking and posting.
    }
}

open class FocusWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        FocusStore.get(context).submit { result.finish() }
    }
}
class FocusSmall : FocusWidget()
class FocusWide : FocusWidget()
class FocusStrip : FocusWidget()
