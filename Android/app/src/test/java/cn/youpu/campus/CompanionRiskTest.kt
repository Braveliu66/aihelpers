package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class CompanionRiskTest {
    private val day = LocalDate.parse("2026-12-22")
    private val now = Instant.parse("2026-12-22T05:00:00Z")
    private val start = now.plusSeconds(3600).toEpochMilli()
    private val hour = start until start + 3600000
    private val task = TimedPlan("t","实验报告",hour,start + 3600000,90,start)
    private val lesson = InsightFact(CampusSource.SCHEDULE,"w:1","物理","周二",occupied = listOf(hour))
    private val exam = lesson.copy(source = CampusSource.EXAMS, day = day)
    private fun granted() = InsightState().apply {
        allow(CampusSource.SCHEDULE,true)
        allow(CampusSource.EXAMS,true)
        allow(CampusSource.TASKS,true)
    }

    @Test fun onlyAuthorizedConflictsAreRisks() {
        val state = granted()
        fun notes(fact: InsightFact, plan: TimedPlan = task.copy(minutes=0)) =
            state.compare(listOf(fact),emptyList(),emptyList(),day,listOf(plan),now)
        assertTrue(notes(lesson.copy(occupied=listOf((start-3600000) until start))).none { it.risk })
        val moved = lesson.copy(detail="周二调整")
        val risk = notes(moved).single()
        assertTrue(risk.risk)
        assertFalse(risk.candidate.text.contains(task.title))
        assertTrue(notes(moved,task.copy(minutes=0,slot=(hour.last+1)..(hour.last+1000))).none { it.risk })
        assertTrue(notes(exam).single().risk)
        state.allow(CampusSource.TASKS,false)
        assertTrue(notes(moved).none { it.risk })
        assertTrue(notes(exam).none { it.risk })
    }

    @Test fun concreteGapOnlyAndNeverForPausedOrDoneTasks() {
        val state = granted()
        fun risks(plan:TimedPlan) = state.compare(emptyList(),emptyList(),emptyList(),day,listOf(plan),now)
        val gap = risks(task).single()
        assertTrue(gap.risk)
        assertTrue(risks(task.copy(minutes=60)).isEmpty())
        assertTrue(risks(task.copy(deadline=now.toEpochMilli())).isEmpty())
        state.dismiss(gap.fact.key)
        assertTrue(risks(task).isEmpty())
        for (flag in listOf("done","paused","abandoned"))
            assertNull(timedPlan(JSONObject().put(flag,true)))
    }

    @Test fun doubleBookedMinutesAreDeductedOnceAndOnlyWithPermission() {
        val state = granted()
        val blocked = lesson.copy(occupied=listOf(start until start+1200000,
            start+600000 until start+1800000))
        fun risks(minutes: Int) = state.compare(listOf(blocked),emptyList(),emptyList(),day,
            listOf(task.copy(slot=null,minutes=minutes)),now).filter { it.risk }
        assertTrue(risks(30).isEmpty())
        val gap = risks(31).single()
        assertTrue(gap.reason.contains("30 分钟"))
        assertFalse(gap.candidate.text.contains("30 分钟"))
        state.allow(CampusSource.SCHEDULE,false)
        assertTrue(risks(31).isEmpty())
        assertNull(task.copy(available=now.toEpochMilli()-1).gap(now,emptyList()))
    }

    @Test fun dateOnlyAndUnknownBellsDoNotInventTimeSlots() {
        val doc = JSONObject().put("title","作业").put("id","t")
            .put("start","2026-12-22").put("end","2026-12-22")
        assertNull(timedPlan(doc))
        val valid = timedPlan(doc.put("start","2026-12-22T09:00").put("end","2026-12-22T10:00"))!!
        assertEquals(3600000L,valid.slot!!.last+1-valid.slot.first)
        val week = Week(1,"秋","已核实",listOf(Lesson("高数",2,1,"","")))
        val monday = day.minusDays(1)
        assertTrue(scheduleFacts(week,monday) { null }.single().occupied.isEmpty())
        val occupied = scheduleFacts(week,monday) { classRange("14:00-15:00") }.single().occupied
        assertEquals(listOf(hour),occupied)
    }

    @Test fun laterLocalSlotsCanConflictWithoutCreatingNewTasksOrAlerts() {
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(start),ZoneId.systemDefault())
        val doc = JSONObject().put("title","复习").put("id","one")
            .put("start",at.minusHours(1).toString()).put("end",at.toString())
        val later = listOf(StudyWindow(at,at.plusMinutes(20)),StudyWindow(at.plusMinutes(30),at.plusMinutes(55)))
        val state = granted()
        fun notes(slots: List<StudyWindow>) = state.compare(listOf(exam),emptyList(),emptyList(),
            day,listOfNotNull(timedPlan(doc,slots)),now)
        assertFalse(notes(emptyList()).single().risk)
        val conflict = notes(later).single()
        assertTrue(conflict.risk)
        assertEquals(exam.key,conflict.fact.key)
        assertFalse(conflict.candidate.text.contains("复习"))
        assertFalse(notes(emptyList()).single().risk)
        state.allow(CampusSource.TASKS,false)
        assertFalse(notes(later).single().risk)
        assertNull(timedPlan(doc.put("paused",true),later))
    }

    @Test fun earlierLocalSlotDoesNotTurnRemainingEstimateIntoAnotherDeadline() {
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(start),ZoneId.systemDefault())
        val doc = JSONObject().put("title","实验报告").put("id","one").put("minutes",90)
            .put("start",at.plusHours(1).toString()).put("end",at.plusHours(2).toString())
            .put("deadline",at.plusHours(2).toString())
        val earlier = StudyWindow(at,at.plusMinutes(30))
        assertNotNull(timedPlan(doc)!!.gap(now,emptyList()))
        assertNull(timedPlan(doc,listOf(earlier))!!.gap(now,emptyList()))
        val plan = timedPlan(doc.put("minutes",121),listOf(earlier))!!
        val risk = granted().compare(emptyList(),emptyList(),emptyList(),day,listOf(plan),now).single()
        assertTrue(risk.risk)
        assertEquals("one",risk.fact.id)
        assertTrue(risk.reason.contains("120 分钟"))
    }

    @Test fun fourWeekAblationOnlyChangesContextGate() {
        // 每七天重复普通建议、空闲风险、专注中随后解除的风险、上课、系统勿扰、忽略、已过期。
        fun run(context: Boolean): List<Int> {
            val state = granted().apply { setStrong(true) }
            val shown = mutableSetOf<String>()
            var interrupted = 0
            var postponed = 0
            var valid = 0
            for (offset in 0L..27L) {
                val at = now.plusSeconds(86400*offset)
                val d = (offset % 7).toInt()
                val fact = exam.copy(id=offset.toString(),day=day.plusDays(offset),
                    expires=if (d == 6) at else at.plusSeconds(3600))
                val note = InsightNote(fact,"测试",100,d != 0)
                val busy = companionQuiet(d == 2,d == 3,false,d == 4)
                if (d == 5) state.dismiss(fact.key)
                fun send(note: InsightNote, time: Instant, interrupt: Boolean) {
                    when (state.delivery(note,time,true,context && interrupt,fact.key in shown)) {
                        Delivery.Notify -> {
                            assertTrue(shown.add(fact.key))
                            if (interrupt) interrupted++
                            if (d != 2) valid++
                        }
                        Delivery.Later -> postponed++
                        Delivery.InApp -> Unit
                    }
                }
                send(note,at,busy)
                send(note.copy(risk=note.risk && d != 2),at.plusSeconds(900),false)
            }
            return listOf(shown.size,interrupted,postponed,valid)
        }
        assertEquals(listOf(16,12,0,12),run(false))
        assertEquals(listOf(12,0,12,12),run(true))
        assertTrue(companionQuiet(false,false,true,false))
    }

    @Test fun weakDefaultExplicitLegacyPreferenceAndRecheck() {
        val state = granted()
        val note = InsightNote(exam.copy(expires=now.plusSeconds(1)),"风险",100,true)
        fun decide(quiet:Boolean=false, at:Instant=now) = state.delivery(note,at,true,quiet)
        assertEquals(Delivery.InApp,decide())
        state.data.put("alert",true)
        assertEquals(Delivery.Later,decide(quiet=true))
        assertEquals(Delivery.Notify,decide())
        val next = note.copy(fact=exam.copy(id="二"),rank=95)
        val shown = setOf("risk-${note.fact.key}")
        assertNull(state.nextRisk(listOf(note),shown,now))
        assertEquals(next,state.nextRisk(listOf(note,next),shown,now))
        assertEquals(Delivery.InApp,decide(at=now.plusSeconds(1)))
        assertEquals(Delivery.InApp,state.delivery(note,now,false,false))
        assertEquals(Delivery.InApp,state.delivery(note.copy(risk=false),now,true,false))
        state.dismiss(note.fact.key)
        assertEquals(Delivery.InApp,decide())
        val other = granted().apply { setStrong(true); allow(CampusSource.EXAMS,false) }
        assertEquals(Delivery.InApp,other.delivery(note,now,true,false))
        other.setStrong(false)
        assertFalse(other.notify)
    }
}
