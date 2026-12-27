package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class StudyPlannerTest {
    private val day = LocalDate.of(2026,12,28)
    private val now = day.atTime(14,0)
    private fun slot(from: Long, until: Long) = StudyWindow(now.plusMinutes(from),now.plusMinutes(until))
    private fun task(id: String, period: StudyWindow? = null) = JSONObject()
        .put("id",id).put("title",id).put("date",(period?.start?.toLocalDate() ?: day).toString())
        .put("start",period?.start?.toString()).put("end",period?.end?.toString())

    private fun PlanItem.slots() = listOf(StudyWindow(day.atTime(start!!),day.atTime(end!!))) + extraSlots.orEmpty()

    @Test fun onlyFillUncoveredMinutesAndKeepExistingSlots() {
        val original = task("数学",slot(60,90)).put("minutes",180)
        val source = original.toString()
        val extras = mapOf("数学" to listOf(slot(95,115)))
        fun plan(minutes: Int) = planStudy(listOf(original),listOf(StudyNeed("数学",minutes)),
            listOf(slot(0,120)),emptyList(),extras,now,true,0)
        assertTrue(plan(50).items.isEmpty())
        val proposal = plan(70)
        val item = proposal.items.single()
        assertEquals(0,proposal.missingMinutes)
        assertEquals("数学",item.existing?.id)
        assertTrue(item.goals.isEmpty())
        assertEquals(source,item.source)
        assertEquals(source,original.toString())
        assertEquals(listOf(slot(60,90),slot(0,20),slot(95,115)),item.slots())
    }

    @Test fun twoHoursGiveEarlierDeadlineFirstAndKeepBreak() {
        val docs = listOf(task("公式").put("priority",2),task("错题").put("deadline",now.plusMinutes(45).toString()))
        val needs = listOf(StudyNeed("公式",30),StudyNeed("错题",45))
        val proposal = planStudy(docs,needs,listOf(slot(0,120)),emptyList(),emptyMap(),now,true,15)
        assertEquals(listOf("错题","公式"),proposal.items.map { it.title })
        assertEquals(listOf(slot(0,45),slot(60,90)),proposal.items.flatMap { it.slots() })
        assertNull(planIssue(proposal.items,emptyList(),emptyList(),docs,day,emptyMap()))
    }

    @Test fun splitOnlyWhenAllowedAndClipEachWindowAtAvailabilityAndEarlierDeadline() {
        val doc = task("物理").put("available",now.plusMinutes(10)).put("deadline",now.plusMinutes(1510))
        val need = StudyNeed("物理",100,now.plusMinutes(1500))
        val windows = listOf(slot(1440,1530),slot(-30,60),slot(0,45))
        fun plan(split: Boolean) = planStudy(listOf(doc),listOf(need),windows,listOf(slot(30,45)),
            emptyMap(),now,split,0)
        assertEquals(listOf(slot(10,30),slot(45,60),slot(1440,1500)),plan(true).items.single().slots())
        assertEquals(5,plan(true).missingMinutes)
        assertTrue(plan(false).items.isEmpty())
        assertEquals(100,plan(false).missingMinutes)
        assertTrue(plan(false).messages.single().contains("连续"))
    }

    @Test fun preserveLockedAndUnselectedTasksAndBlockUnfinishedDependencies() {
        val docs = listOf(task("前置",slot(0,10)),task("锁定",slot(15,30)),task("未选"),
            task("等待").put("parents",JSONArray().put("前置")),task("重复").put("repeat","day"),
            task("可排"),task("暂停").put("paused",true))
        val needs = listOf(StudyNeed("锁定",30,locked=true),StudyNeed("等待",10),StudyNeed("重复",10),
            StudyNeed("暂停",10),StudyNeed("可排",60))
        val proposal = planStudy(docs,needs,listOf(slot(0,100)),emptyList(),
            mapOf("未选" to listOf(slot(30,40))),now,false,0)
        assertEquals(listOf(slot(40,100)),proposal.items.single().slots())
        assertEquals(45,proposal.missingMinutes)
        assertEquals(4,proposal.missingCount)
        assertTrue(proposal.messages.any { it.contains("等待") && it.contains("前置") })
        assertTrue(proposal.messages.any { it.contains("锁定") && it.contains("15") })
    }

    @Test fun displaceOnlyConflictingSlotAndRetainEarlierHistoryWithoutCountingIt() {
        val docs = listOf(task("英语",slot(-1440,-1410)))
        val extras = mapOf("英语" to listOf(slot(0,45),slot(90,105)))
        val proposal = planStudy(docs,listOf(StudyNeed("英语",60)),listOf(slot(0,120)),listOf(slot(0,15)),
            extras,now,true,0)
        val item = proposal.items.single()
        assertEquals(day,item.day)
        assertEquals(listOf(slot(15,60),slot(-1440,-1410),slot(90,105)),item.slots())
        assertNull(planIssue(proposal.items,emptyList(),emptyList(),docs,day,extras))
    }

    @Test fun preserveRunningSlotAndHistoryButCountOnlyFutureMinutes() {
        val docs = listOf(task("阅读",slot(-15,15)))
        val extras = mapOf("阅读" to listOf(slot(-90,-60)))
        fun plan(busy: List<StudyWindow>) = planStudy(docs,listOf(StudyNeed("阅读",35)),listOf(slot(0,60)),
            busy,extras,now,true,0)
        val proposal = plan(emptyList())
        assertEquals(listOf(slot(-15,15),slot(-90,-60),slot(15,35)),proposal.items.single().slots())
        assertNull(planIssue(proposal.items,emptyList(),emptyList(),docs,day,extras))
        assertTrue(plan(listOf(slot(5,10))).items.isEmpty())
    }

    @Test fun pastMainSlotCanBeReplacedWithTomorrowAndAllHistorySurvives() {
        val docs = listOf(task("阅读",slot(-60,-15)))
        val extras = mapOf("阅读" to listOf(slot(-1500,-1450)))
        val proposal = planStudy(docs,listOf(StudyNeed("阅读",30)),listOf(slot(1440,1500)),
            emptyList(),extras,now,true,0)
        assertEquals(listOf(slot(1440,1470),slot(-1500,-1450),slot(-60,-15)),proposal.items.single().slots())
        assertNull(planIssue(proposal.items,emptyList(),emptyList(),docs,day,extras))
    }

    @Test fun limitedTimeReservesEachSubjectBeforeExtraWorkByWeightThenPriority() {
        val docs = listOf(task("数学1").put("priority",2),task("数学2"),task("英语"))
        val needs = listOf(StudyNeed("英语",60,subject="英语"),StudyNeed("数学1",60,subject="数学"),
            StudyNeed("数学2",60,subject="数学",weight=1))
        val proposal = planStudy(docs,needs,listOf(slot(0,50)),emptyList(),emptyMap(),now,true,5)
        assertEquals(listOf("数学2","英语"),proposal.items.map { it.title })
        assertEquals(listOf(slot(0,30),slot(35,50)),proposal.items.flatMap { it.slots() })
        assertEquals(135,proposal.missingMinutes)
        assertEquals(3,proposal.missingCount)
        val regular = planStudy(docs,needs.map { it.copy(weight=0) },listOf(slot(0,50)),
            emptyList(),emptyMap(),now,true,5)
        assertEquals("数学1",regular.items.first().title)
    }

    @Test fun overlappingWindowsDoNotDoubleCountAnInterruptedDay() {
        val need = StudyNeed("英语",60)
        val proposal = planStudy(listOf(task("英语")),listOf(need,need),
            listOf(slot(-5,20),slot(5,40)),listOf(slot(20,21)),emptyMap(),now.plusSeconds(1),true,5)
        assertEquals(listOf(slot(1,20),slot(25,40)),proposal.items.single().slots())
        assertEquals(26,proposal.missingMinutes)
    }

    @Test fun remainingTimeFollowsDeadlinesEvenForTwoTasksFromOneSubject() {
        val docs = listOf(task("数学1"),task("数学2"),task("英语"))
        val needs = listOf(StudyNeed("数学1",15,now.plusMinutes(20),subject="数学"),
            StudyNeed("数学2",60,now.plusMinutes(60),subject="数学"),StudyNeed("英语",60,subject="英语"))
        val proposal = planStudy(docs,needs,listOf(slot(0,60)),emptyList(),emptyMap(),now,true,0)
        assertEquals(listOf(slot(0,15),slot(15,45),slot(45,60)),proposal.items.flatMap { it.slots() })
    }
}
