package cn.youpu.campus

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AgentWorkTest {
    @Test fun sharesTwoSlotsAndReleasesThemOnCancellation() = runBlocking {
        val wait = CompletableDeferred<Unit>()
        val running = List(2) { launch(start=CoroutineStart.UNDISPATCHED) {
            AgentWork.run { wait.await() }
        } }
        val queued = async(start=CoroutineStart.UNDISPATCHED) { AgentWork.run { "done" } }
        assertFalse(queued.isCompleted)
        running.first().cancelAndJoin()
        assertEquals("done",withTimeout(3000) { queued.await() })
        wait.complete(Unit)
        running.last().join()
    }
}
