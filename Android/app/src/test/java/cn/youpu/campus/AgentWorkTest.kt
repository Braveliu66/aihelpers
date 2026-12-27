package cn.youpu.campus

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AgentWorkTest {
    @Test fun prioritisesForegroundAndUrgencyButOldWorkGetsATurn() = runBlocking {
        var now = 0L
        val queue = AgentWorkQueue(clock = { now })
        queue.resize(1)
        val order = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        withTimeout(3000) {
            launch(start=CoroutineStart.UNDISPATCHED) { queue.run { gate.await() } }
            launch(start=CoroutineStart.UNDISPATCHED) { queue.runBackground { order.add("old") } }
            now += 60_000
            launch(start=CoroutineStart.UNDISPATCHED) { queue.runBackground { order.add("later") } }
            launch(start=CoroutineStart.UNDISPATCHED) { queue.run { order.add("foreground") } }
            launch(start=CoroutineStart.UNDISPATCHED) { queue.run(urgent=true) { order.add("urgent") } }
            gate.complete(Unit)
        }
        assertEquals(listOf("old","urgent","foreground","later"),order)
    }

    @Test fun shrinkingKeepsRunningTasksAndGrowingWakesWaiters() = runBlocking {
        val queue = AgentWorkQueue()
        val gate = CompletableDeferred<Unit>()
        val active = List(2) { launch(start=CoroutineStart.UNDISPATCHED) { queue.run { gate.await() } } }
        queue.resize(1)
        val waiter = async(start=CoroutineStart.UNDISPATCHED) { queue.run { "next" } }
        active.first().cancelAndJoin()
        assertFalse(waiter.isCompleted)
        assertTrue(active.last().isActive)
        queue.resize(2)
        assertEquals("next",withTimeout(3000) { waiter.await() })
        gate.complete(Unit)
        active.last().join()
    }

    @Test fun pressureDefersBackgroundAndRecoversAtNextDispatch() = runBlocking {
        var constrained = false
        val queue = AgentWorkQueue(constrained = { constrained })
        queue.resize(1)
        val gate = CompletableDeferred<Unit>()
        val first = launch(start=CoroutineStart.UNDISPATCHED) { queue.run { gate.await() } }
        val later = async(start=CoroutineStart.UNDISPATCHED) { queue.runBackground { "expensive" } }
        constrained = true
        queue.resize(4)
        assertEquals(1,queue.state.value.effective)
        assertNull(withTimeout(3000) { later.await() })
        assertNull(queue.runBackground { "expensive" })
        val urgent = async(start=CoroutineStart.UNDISPATCHED) { queue.run(urgent=true) { "ok" } }
        assertFalse(urgent.isCompleted)
        gate.complete(Unit)
        first.join()
        assertEquals("ok",withTimeout(3000) { urgent.await() })
        constrained = false
        assertEquals("normal",queue.runBackground { "normal" })
        assertEquals(4,queue.state.value.effective)
    }

    @Test fun cancelledWaiterAndThrownTaskLeaveNoSlotBehind() = runBlocking {
        val queue = AgentWorkQueue()
        queue.resize(1)
        val gate = CompletableDeferred<Unit>()
        val first = launch(start=CoroutineStart.UNDISPATCHED) { queue.run { gate.await() } }
        val cancelled = launch(start=CoroutineStart.UNDISPATCHED) { queue.run { fail("cancelled") } }
        cancelled.cancelAndJoin()
        assertEquals(0,queue.state.value.waiting)
        first.cancelAndJoin()
        assertTrue(runCatching { queue.run<Unit> { error("test") } }.isFailure)
        assertEquals(0,queue.state.value.running)
        assertEquals("ok",withTimeout(3000) { queue.run { "ok" } })
    }

    @Test fun cancellationAfterGrantBeforeResumeAlsoReturnsTheSlot() = runBlocking {
        val queue = AgentWorkQueue()
        queue.resize(1)
        val first = launch(start=CoroutineStart.UNDISPATCHED) { queue.run { awaitCancellation() } }
        val cancelled = launch(start=CoroutineStart.UNDISPATCHED) { queue.run { fail("cancelled") } }
        queue.resize(2)
        assertEquals(2,queue.state.value.running)
        cancelled.cancelAndJoin()
        assertEquals(1,queue.state.value.running)
        assertEquals("ok",withTimeout(3000) { queue.run { "ok" } })
        first.cancelAndJoin()
    }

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
