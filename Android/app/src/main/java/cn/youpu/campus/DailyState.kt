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
import org.json.JSONObject
import java.time.Duration
import java.time.ZonedDateTime

internal class DailyState(val device: DailyDevice) {
    var status by mutableStateOf<DailyStatus?>(null)
    var report by mutableStateOf<DailyReport?>(null)
    var state by mutableStateOf("")
    var favorites by mutableStateOf<List<DailyItem>?>(null)
    var alerts by mutableStateOf(device.enabled)
    var blocked by mutableStateOf(!device.allowed)
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    private val updating = Mutex()

    private suspend fun update(block: suspend () -> Unit) = updating.withLock {
        busy = true
        error = ""
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = if (device.pending.isNotEmpty()) "已在本机标记看完，联网后将自动同步。" else "暂时无法同步，请稍后重试。"
        } finally {
            busy = false
        }
    }

    suspend fun refresh(detail: Boolean, home: Boolean) = update {
        blocked = !device.allowed
        val value = device.sync()
        status = value
        if (detail || home && value.showCard(device.pending)) {
            val latest = device.request("latest")
            state = latest.getString("state")
            report = latest.optJSONObject("report")?.let(::DailyReport)
        }
        if (detail) favorites = device.request("favorites").items().map(::DailyItem)
    }

    suspend fun subscribe(on: Boolean) = update {
        status = device.sync(on)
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
        update { status = device.sync() }
    }

    suspend fun favorite(item: DailyItem, add: Boolean) = update {
        val items = favorites ?: return@update
        device.request("favorites/" + item.id, if (add) "PUT" else "DELETE")
        val others = items.filterNot { it.id == item.id }
        favorites = if (add) listOf(item) + others else others
    }
}

@Composable
internal fun rememberDaily(device: DailyDevice, detail: Boolean, home: Boolean): DailyState {
    val state = remember(device) { DailyState(device) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle, detail, home) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                do {
                    state.refresh(detail, home)
                    val now = ZonedDateTime.now(beijing)
                    val due = now.with(dailyStart)
                    // 首页停留到出刊时间也刷新。已进入阅读页时不替换正在阅读的期号。
                    val next = if (now < due) Duration.between(now, due).toMillis() else 300_000L
                    delay(next.coerceIn(1000L, 300_000L))
                } while (home && !detail)
            }
        }
    }
    return state
}
