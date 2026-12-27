package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class InterventionPolicyTest {
    private val now = Instant.parse("2026-12-28T04:00:00Z")
    private val end = now.plusSeconds(3600)

    @Test fun temporaryBusyEndsPreciselyAndNeverExtendsTheRiskWindow() {
        val policy = InterventionPolicy(busyUntil = now.plusSeconds(900))
        assertEquals(Delivery.Later,policy.decide(now,end))
        assertEquals(Delivery.Notify,policy.decide(now.plusSeconds(900),end))
        assertEquals(Delivery.Later,policy.decide(now.plusSeconds(900),end,quiet=true))
        assertEquals(Delivery.InApp,policy.decide(end,end))
        assertEquals(Delivery.InApp,policy.decide(now,null))
        assertEquals(Delivery.Notify,InterventionPolicy().decide(now,end.plusSeconds(7 * 86400)))
    }

    @Test fun optionalSourcesNeverOverrideQuietAndMissingEvidenceIsUnknown() {
        val off = InterventionPolicy()
        assertTrue(off.signals.isEmpty())
        for (signal in InterventionSignal.entries) {
            val policy = off.copy(signals=setOf(signal))
            val clear = mapOf(signal to TimingReading.NoConflict)
            val busy = mapOf(signal to TimingReading.Busy)
            assertEquals(Delivery.Notify,off.decide(now,end,readings=busy))
            assertEquals(Delivery.Later,policy.decide(now,end,readings=busy))
            assertEquals(Delivery.InApp,policy.decide(now,end))
            assertEquals(Delivery.InApp,policy.decide(now,end,readings=mapOf(signal to TimingReading.Unknown)))
            assertEquals(Delivery.Notify,policy.decide(now,end,readings=clear))
            assertEquals(Delivery.Later,policy.decide(now,end,quiet=true,readings=clear))
            assertEquals(Delivery.InApp,policy.decide(end,end,readings=busy))
        }
    }

    @Test fun stepTimestampUsesElapsedTimeAndDoesNotNeedStepCounts() {
        assertEquals(TimingReading.Unknown,stepTiming(0,100_000))
        assertEquals(TimingReading.Unknown,stepTiming(101_000,100_000))
        assertEquals(TimingReading.Busy,stepTiming(99_000,100_000))
        assertEquals(TimingReading.NoConflict,stepTiming(1_000,100_000))
    }

    @Test fun accountSettingsAreIndependentAndOldPreferencesNeedNoAuxiliaryGrants() {
        val state = InsightState(JSONObject().put("alert",true))
        val originalAccess = state.revision
        assertEquals(InterventionPolicy(),state.intervention)
        state.busyUntil(end)
        state.allowTiming(InterventionSignal.Calendar,true)
        state.allowTiming(InterventionSignal.Usage,true)
        state.allowTiming(InterventionSignal.Calendar,false)
        val loaded = InsightState(JSONObject(state.data.toString()))
        assertEquals(InterventionPolicy(end,setOf(InterventionSignal.Usage)),loaded.intervention)
        assertEquals(originalAccess,loaded.revision)
        assertTrue(loaded.notify)
        assertTrue(loaded.enabled.isEmpty())
        assertEquals(InterventionPolicy(),InsightState().intervention)
    }

    @Test fun partialSignalsAndRiskWithoutATimeLimitStayInApp() {
        val state = InsightState().apply {
            allow(CampusSource.TASKS,true)
            setStrong(true)
            allowTiming(InterventionSignal.Usage,true)
            allowTiming(InterventionSignal.Calendar,true)
        }
        val fact = InsightFact(CampusSource.TASKS,"weekly-plan","联合规划","核对时间")
        val unknown = InsightNote(fact,"未确定截止时间",97,true)
        val current = unknown.copy(fact=fact.copy(expires=end))
        val partial = mapOf(InterventionSignal.Calendar to TimingReading.NoConflict)
        val complete = partial + (InterventionSignal.Usage to TimingReading.NoConflict)
        assertEquals(current,state.nextRisk(listOf(unknown,current),emptySet(),now))
        assertEquals(Delivery.InApp,state.delivery(unknown,now,true,false,readings=complete))
        assertEquals(Delivery.InApp,state.delivery(current,now,true,false,readings=partial))
        assertEquals(Delivery.Notify,state.delivery(current,now,true,false,readings=complete))
        state.setStrong(false)
        assertEquals(Delivery.InApp,state.delivery(current,now,true,false,readings=complete))
    }

    @Test fun recheckOnlyNotifiesForCurrentAuthorizedUnseenEvidence() {
        val state = InsightState().apply {
            allow(CampusSource.TASKS,true)
            setStrong(true)
            allowTiming(InterventionSignal.Calendar,true)
        }
        val fact = InsightFact(CampusSource.TASKS,"weekly-plan","联合规划","可用时段不足",expires=end)
        val note = InsightNote(fact,"需核对",98,true)
        val clear = mapOf(InterventionSignal.Calendar to TimingReading.NoConflict)
        fun decide(item: InsightNote = note, at: Instant = now) = state.delivery(item,at,true,false,readings=clear)
        state.busyUntil(now.plusSeconds(600))
        assertEquals(Delivery.Later,decide())
        assertEquals(note,state.nextRisk(listOf(note),emptySet(),now))
        assertNull(state.nextRisk(listOf(note),setOf("risk-${fact.key}"),now))
        assertEquals(Delivery.InApp,decide(note.copy(risk=false)))
        assertEquals(Delivery.InApp,decide(at=end))
        state.busyUntil(Instant.EPOCH)
        assertEquals(Delivery.InApp,state.delivery(note,now,true,false))
        assertEquals(Delivery.Notify,decide())
        state.dismiss(fact.key)
        assertEquals(Delivery.InApp,decide())
        val revised = note.copy(fact=fact.copy(revision="changed"))
        assertEquals(Delivery.Notify,decide(revised))
        state.allow(CampusSource.TASKS,false)
        assertEquals(Delivery.InApp,decide(revised))
    }
}
