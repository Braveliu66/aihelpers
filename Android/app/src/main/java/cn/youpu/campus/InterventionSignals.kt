package cn.youpu.campus

import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.CalendarContract.Instances
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun InterventionSignal.supported(context: Context) = when (this) {
    InterventionSignal.Calendar -> true
    // 仅新版系统能让系统在返回结果之前按事件类型过滤。
    InterventionSignal.Usage -> Build.VERSION.SDK_INT >= 35
    InterventionSignal.Activity -> context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_STEP_COUNTER)
}

internal fun InterventionSignal.granted(context: Context): Boolean = when (this) {
    InterventionSignal.Calendar -> context.checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
        PackageManager.PERMISSION_GRANTED
    InterventionSignal.Usage -> supported(context) && context.getSystemService(AppOpsManager::class.java)
        ?.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),context.packageName) == AppOpsManager.MODE_ALLOWED
    InterventionSignal.Activity -> Build.VERSION.SDK_INT < 29 ||
        context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
}

// 在提供方筛选当前正在占用的实例，投影只有忙闲列，不取标题、人员、地点或备注。
private fun Context.calendarTiming(now: Long): TimingReading {
    val uri = Instances.CONTENT_URI.buildUpon()
    ContentUris.appendId(uri,now)
    ContentUris.appendId(uri,now + 1)
    val where = "${Instances.BEGIN} <= ? AND ${Instances.END} > ? AND ${Instances.VISIBLE} = 1 " +
        "AND (${Instances.STATUS} IS NULL OR ${Instances.STATUS} != ${Instances.STATUS_CANCELED}) " +
        "AND (${Instances.AVAILABILITY} IS NULL OR ${Instances.AVAILABILITY} != ${Instances.AVAILABILITY_FREE})"
    return contentResolver.query(uri.build(),arrayOf(Instances.AVAILABILITY),where,
        arrayOf(now.toString(),now.toString()),null)?.use {
        if (it.moveToFirst()) TimingReading.Busy else TimingReading.NoConflict
    } ?: TimingReading.Unknown
}

private fun Context.usageTiming(now: Long): TimingReading {
    if (Build.VERSION.SDK_INT < 35) return TimingReading.Unknown
    val query = UsageEventsQuery.Builder(now - 60_000,now)
        .setEventTypes(UsageEvents.Event.ACTIVITY_RESUMED,UsageEvents.Event.USER_INTERACTION).build()
    val events = getSystemService(UsageStatsManager::class.java)?.queryEvents(query) ?: return TimingReading.Unknown
    // 只看有没有近期交互，不取出任何单条事件或应用标识。
    return if (events.hasNextEvent()) TimingReading.Busy else TimingReading.NoConflict
}

private suspend fun Context.activityTiming(): TimingReading {
    val process = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(process)
    if (process.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return TimingReading.Unknown
    val manager = getSystemService(SensorManager::class.java) ?: return TimingReading.Unknown
    val sensor = manager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return TimingReading.Unknown
    val reading = CompletableDeferred<TimingReading>()
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            reading.complete(stepTiming(event.timestamp / 1_000_000,SystemClock.elapsedRealtime()))
        }
        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }
    if (!manager.registerListener(listener,sensor,SensorManager.SENSOR_DELAY_NORMAL)) return TimingReading.Unknown
    return try {
        withTimeoutOrNull(1500L) { reading.await() } ?: TimingReading.Unknown
    } finally {
        manager.unregisterListener(listener)
    }
}

internal suspend fun Application.timingReadings(owner: String, state: InsightState) = withContext(Dispatchers.IO) {
    val result = mutableMapOf<InterventionSignal,TimingReading>()
    val policy = state.intervention
    for (signal in policy.signals) {
        if (!currentMessages(owner)) break
        val current = insightState(this@timingReadings,owner)
        if (current.revision != state.revision || current.intervention != policy) break
        val reading = try {
            if (!signal.granted(this@timingReadings)) TimingReading.Unknown
            else when (signal) {
                InterventionSignal.Calendar -> calendarTiming(System.currentTimeMillis())
                InterventionSignal.Usage -> usageTiming(System.currentTimeMillis())
                InterventionSignal.Activity -> activityTiming()
            }
        } catch (e: CancellationException) { throw e }
        catch (_: RuntimeException) { TimingReading.Unknown }
        result[signal] = reading
        if (reading != TimingReading.NoConflict) break
    }
    result
}
