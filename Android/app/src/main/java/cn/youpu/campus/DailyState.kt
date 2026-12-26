package cn.youpu.campus

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.ZonedDateTime

internal class DailyState(val device: DailyDevice) {
    var status by mutableStateOf(device.homeStatus)
    private var lead by mutableStateOf(status?.date?.let(device::homeHeadline))
    fun headline() = lead
    var report by mutableStateOf<DailyReport?>(null)
    var state by mutableStateOf("")
    var favorites by mutableStateOf<List<DailyItem>?>(null)
    var alerts by mutableStateOf(device.enabled)
    var blocked by mutableStateOf(!device.allowed)
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    var checkingCache by mutableStateOf(false)
        private set
    private val updating = Mutex()

    fun leaveDetail() {
        report = null
        favorites = null
        state = ""
    }

    private suspend fun preview() {
        if (device.owner == GUEST || device.owner == previewOwner) return
        checkingCache = true
        try {
            val session = DeviceSession(device.app)
            if (report == null) {
                val cached = session.preview(device.owner,"ai-daily/latest")
                report = cached?.optJSONObject("report")?.let { runCatching { DailyReport(it) }.getOrNull() }
                    ?.takeIf { it.date >= status?.date.orEmpty() }
            }
            if (favorites == null) {
                val cached = session.preview(device.owner,"ai-daily/favorites")
                favorites = cached?.let { runCatching { it.items().map(::DailyItem) }.getOrNull() }
            }
        } finally { checkingCache = false }
    }

    private suspend fun update(block: suspend () -> Unit) = updating.withLock {
        busy = true
        error = ""
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiError && e.status in listOf(401,403)) {
                leaveDetail()
                status = null
                lead = null
                device.clearHeadline()
            }
            error = if (device.pending.isNotEmpty()) "已在本机标记看完，联网后将自动同步。" else "暂时无法同步，请稍后重试。"
        } finally {
            busy = false
        }
    }

    suspend fun refresh(detail: Boolean, home: Boolean) = update {
        blocked = !device.allowed
        var confirmed = false
        try {
            if (detail) preview()
            val value = device.sync()
            status = value
            lead = device.homeHeadline(value.date)
            if (detail && report?.date?.let { it < value.date } == true) report = null
            if (detail || home && value.showCard(device.pending)) {
                val latest = device.request("latest")
                val next = latest.optJSONObject("report")?.let(::DailyReport)
                if (detail) {
                    state = latest.getString("state")
                    if (next == null || report?.sameContent(next) != true) report = next
                }
                device.rememberHeadline(next)
                lead = device.homeHeadline(value.date)
            }
            confirmed = true
            if (detail) favorites = device.request("favorites").items().map(::DailyItem)
        } catch (e: Exception) {
            if (detail) {
                if (!confirmed) report = null
                favorites = null
            }
            if (!confirmed && e is ApiError && e.status == 404) {
                lead = null
                device.clearHeadline()
            }
            throw e
        }
    }

    suspend fun subscribe(on: Boolean) = update {
        status = device.sync(on)
        device.rememberHeadline(report)
        lead = status?.date?.let(device::homeHeadline)
        if (!on) toggleAlerts(false)
    }

    fun toggleAlerts(on: Boolean) {
        blocked = on && !device.allowed
        alerts = on && !blocked
        device.alerts(alerts)
    }

    suspend fun finish(date: String) {
        device.finish(date)
        status = status?.let { it.copy(readDate = maxOf(date, it.readDate)) }
        lead = status?.date?.let(device::homeHeadline)
        update {
            status = device.sync()
            lead = status?.date?.let(device::homeHeadline)
        }
    }

    suspend fun favorite(item: DailyItem, add: Boolean) = update {
        val items = favorites ?: return@update
        device.request("favorites/" + item.id, if (add) "PUT" else "DELETE")
        val others = items.filterNot { it.id == item.id }
        favorites = if (add) listOf(item) + others else others
    }
}

internal fun dailyCheckDelay(now: ZonedDateTime, connected: Boolean): Long {
    val limit = if (connected) 900_000L else 300_000L
    val due = now.with(dailyStart)
    return if (now < due) Duration.between(now, due).toMillis().coerceIn(1000L, limit) else limit
}

@Composable
internal fun rememberDaily(device: DailyDevice, detail: Boolean, home: Boolean, live: LiveUpdates?): DailyState {
    val state = remember(device) { DailyState(device) }
    DisposableEffect(state,detail) {
        onDispose { if (detail) state.leaveDetail() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var nextHomeCheck by remember(state) { mutableLongStateOf(0L) }
    OnLiveUpdate(live, "daily") {
        nextHomeCheck = 0L
        // 不替换用户正在阅读的期号。其他页面只为已开启通知的订阅核对状态。
        if (!detail && (home || state.alerts) && state.status?.subscribed != false)
            state.refresh(false, home)
    }
    LaunchedEffect(state, lifecycle, detail, home) {
        if (!home && !detail) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                while (true) {
                    if (!detail) delay(nextHomeCheck - android.os.SystemClock.elapsedRealtime())
                    state.refresh(detail, home)
                    if (detail) break
                    val interval = dailyCheckDelay(ZonedDateTime.now(beijing), live?.connected == true)
                    nextHomeCheck = android.os.SystemClock.elapsedRealtime() + interval
                    delay(interval)
                }
            }
        }
    }
    return state
}
