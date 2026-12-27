package cn.youpu.campus

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AgentWorkState(
    val limit: Int = 2, val constrained: Boolean = false, val running: Int = 0, val waiting: Int = 0
) {
    val effective get() = if (constrained) 1 else limit
}

internal class AgentWorkQueue(
    private val constrained: () -> Boolean = { false },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private class Request(val background: Boolean, val rank: Long) {
        val ready = CompletableDeferred<Unit>()
        var granted = false
    }
    private val pending = mutableListOf<Request>()
    private var running = 0
    private val status = MutableStateFlow(AgentWorkState())
    val state = status.asStateFlow()

    fun resize(limit: Int) = dispatch(limit.coerceIn(1,4))

    // 只在名额变化时重排，不抢占已经开始的任务。唤醒协程放在锁外。
    private fun dispatch(limit: Int? = null, change: () -> Unit = {}) {
        val wake = mutableListOf<Request>()
        synchronized(pending) {
            change()
            if (limit == null && pending.isEmpty()) {
                status.value = state.value.copy(running=running,waiting=0)
                return
            }
            val next = AgentWorkState(limit ?: state.value.limit,constrained())
            if (next.constrained) {
                wake.addAll(pending.filter { it.background })
                pending.removeAll(wake)
            }
            while (running < next.effective && pending.isNotEmpty()) {
                val request = pending.minBy { it.rank }
                pending.remove(request)
                request.granted = true
                running++
                wake.add(request)
            }
            status.value = next.copy(running=running,waiting=pending.size)
        }
        wake.forEach { it.ready.complete(Unit) }
    }

    suspend fun <T> run(urgent: Boolean = false, task: suspend () -> T) = execute(urgent,null,task)
    suspend fun <T : Any> runBackground(task: suspend () -> T): T? = execute<T?>(false,{ null },task)

    private suspend fun <T> execute(urgent: Boolean, deferred: (() -> T)?, task: suspend () -> T): T {
        // 同级按到达顺序。前台、紧迫请求分别提前 5、10 秒，等待足够久的后台任务也能出队。
        val credit = when { urgent -> 10_000L; deferred == null -> 5_000L; else -> 0L }
        val request = Request(deferred != null,clock()-credit)
        try {
            dispatch { pending.add(request) }
            request.ready.await()
            currentCoroutineContext().ensureActive()
            return if (request.granted) task() else requireNotNull(deferred)()
        } finally {
            // 等待时取消，或刚获准还没恢复时取消，都归还这一份申请。
            dispatch {
                if (request.granted) running-- else pending.remove(request)
            }
        }
    }
}

// 同一应用进程的子查询和资料分析共用额度。只在执行单项工作时持有，不跨用户确认或嵌套等待。
internal object AgentWork {
    @Volatile private var app: Context? = null
    private val queue = AgentWorkQueue(constrained = ::constrained)
    val state = queue.state

    private fun constrained(): Boolean {
        val context = app ?: return false
        val power = context.getSystemService(PowerManager::class.java)
        return power?.isPowerSaveMode == true ||
            (Build.VERSION.SDK_INT >= 29 && power != null && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) ||
            ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }.lowMemory
    }

    @Synchronized fun configure(context: Context) {
        if (app != null) return
        app = context.applicationContext
        queue.resize(context.getSharedPreferences("agent-work",Context.MODE_PRIVATE).getInt("limit",2))
    }

    fun resize(limit: Int) {
        queue.resize(limit)
        app?.getSharedPreferences("agent-work",Context.MODE_PRIVATE)?.edit()?.putInt("limit",state.value.limit)?.apply()
    }

    suspend fun <T> run(urgent: Boolean = false, task: suspend () -> T): T = queue.run(urgent,task)

    // 后台冷启动时可能还没有 Activity。null 交给现有 Worker 稍后复核并重试。
    suspend fun <T : Any> runBackground(context: Context, task: suspend () -> T): T? {
        configure(context)
        return queue.runBackground(task)
    }
}
