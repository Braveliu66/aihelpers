package cn.youpu.campus

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// 同一应用进程的子查询和资料分析共用额度。只在执行单项工作时持有，不跨用户确认或嵌套等待。
internal object AgentWork {
    private val slots = Semaphore(2)
    suspend fun <T> run(task: suspend () -> T): T = slots.withPermit { task() }
}
