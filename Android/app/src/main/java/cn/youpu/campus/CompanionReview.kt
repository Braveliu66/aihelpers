package cn.youpu.campus

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit

private fun workName(owner: String) = "companion-review-$owner"

internal fun cancelCompanionCheck(context: Context, owner: String) {
    WorkManager.getInstance(context).cancelUniqueWork(workName(owner))
}

internal fun scheduleCompanionCheck(context: Context, owner: String, busyUntil: Instant, replace: Boolean = false) {
    val until = Duration.between(Instant.now(),busyUntil).toMillis()
    val delay = if (until > 0) until else if (replace) 0L else TimeUnit.MINUTES.toMillis(15)
    val request = OneTimeWorkRequestBuilder<CompanionReviewWorker>()
        .setInputData(workDataOf("owner" to owner)).setInitialDelay(delay,TimeUnit.MILLISECONDS)
        .setBackoffCriteria(BackoffPolicy.LINEAR,15,TimeUnit.MINUTES).build()
    WorkManager.getInstance(context).enqueueUniqueWork(workName(owner),
        if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,request)
}

// 推迟时不写入普通通知队列。只传账号，唤醒后重新判断，不缓存上次的文字和决定。
internal suspend fun postCompanionRisk(context: Context, owner: String, notes: List<InsightNote>, revision: Long,
                                       fromWorker: Boolean = false): Boolean {
    val app = context.applicationContext as Application
    if (!app.currentMessages(owner)) return false
    if (notes.none { it.risk }) {
        cancelInsightNotice(app,owner)
        return false
    }
    val manager = app.getSystemService(NotificationManager::class.java)
    val prefs = MessagePrefs(app,owner)
    val state = insightState(app,owner)
    if (state.revision != revision || !state.notify) return false
    val shown = editInbox(app,owner).mapTo(hashSetOf()) { it.id }
    val note = state.nextRisk(notes,shown,Instant.now()) ?: return false
    fun allowed() = manager.areNotificationsEnabled() && prefs.enabled("ai") &&
        manager.getNotificationChannel("message-ai")?.importance != NotificationManager.IMPORTANCE_NONE
    suspend fun quiet() = companionQuiet(FocusStore.get(app).focusing(owner),
        reminderQuiet(app,owner,course=true,focus=false),prefs.night(),
        manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL)
    if (!allowed() || DeviceSession(app).restore()?.canUse(owner,Instant.now().epochSecond) != true) return false
    val policy = state.intervention
    val postpone = Instant.now() < policy.busyUntil || quiet()
    val readings = if (postpone || policy.signals.isEmpty()) emptyMap() else app.timingReadings(owner,state)
    val stillQuiet = postpone || (readings.isNotEmpty() && quiet())
    if (DeviceSession(app).restore()?.canUse(owner,Instant.now().epochSecond) != true) return false
    val fresh = insightState(app,owner)
    if (fresh.revision != revision || fresh.intervention != policy) return false
    val granted = readings.keys.all { it.granted(app) }
    return when (fresh.delivery(note,Instant.now(),allowed() && granted,stillQuiet,readings=readings)) {
        Delivery.InApp -> false
        Delivery.Later -> {
            if (!fromWorker) scheduleCompanionCheck(app,owner,policy.busyUntil)
            true
        }
        Delivery.Notify -> {
            val target = if (note.fact.id == "weekly-plan") "联合规划" else "目标与规划"
            postMessage(app,owner,AppMessage("risk-${note.fact.key}","ai","一项安排可能有冲突",
                "请打开${target}核对，原安排未改动。",target))
            false
        }
    }
}

internal suspend fun recheckCompanionRisks(context: Context, owner: String) {
    checkRisk(context,owner,false)
}

private suspend fun checkRisk(context: Context, owner: String, worker: Boolean) = withContext(Dispatchers.IO) {
    val app = context.applicationContext as Application
    if (!app.currentMessages(owner) || DeviceSession(app).restore()?.canUse(owner,Instant.now().epochSecond) != true)
        return@withContext false
    val state = insightState(app,owner)
    if (!state.notify || CampusSource.TASKS !in state.enabled) return@withContext false
    val day = LocalDate.now(beijing)
    val facts = companionSchedule(app,owner)
    val notes = JournalStore(app,owner).use { db ->
        val tasks = (db.today(day) + db.upcoming(day)).filter { it.finished == null }
        val now = Instant.now()
        (state.compare(facts,tasks,emptyList(),day,db.timedPlans(),now) +
            db.multiGoalRisks(app,state,now)).sortedByDescending { it.rank }
    }
    postCompanionRisk(app,owner,notes,state.revision,worker)
}

class CompanionReviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val owner = inputData.getString("owner") ?: return Result.failure()
        return try {
            if (checkRisk(applicationContext,owner,true)) Result.retry() else Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
    }
}
