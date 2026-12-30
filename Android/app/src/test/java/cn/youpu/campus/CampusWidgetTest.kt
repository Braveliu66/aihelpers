package cn.youpu.campus

import java.time.LocalDateTime
import java.time.LocalTime
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CampusWidgetTest {
    private val now = LocalDateTime.parse("2026-04-01T09:40")
    private fun lesson(slot: Int) = JSONObject().put("slot",slot).put("name","大学物理")
        .put("date","2026-04-01").put("room","教室")

    @Test fun courseBoundsUseActualClockOrShowSlotAndNoMadeUpCountdown() {
        val times = mapOf(1 to (LocalTime.of(8,0) to LocalTime.of(9,40)),
            3 to (LocalTime.of(11,0) to LocalTime.of(12,0)))
        val day = widgetLessons(listOf(lesson(3),lesson(1),lesson(2)),times,now)
        assertEquals(listOf(1,2,3),day.map { it.slot })
        assertTrue(day.first().ended)
        assertNull(day[1].start)
        assertFalse(day[1].ended)
        assertTrue(day[1].time.contains("3–4"))
        assertEquals("11:00 – 12:00",day.last().time)
        val at = now.atZone(beijing).toInstant().toEpochMilli()
        assertEquals(80L*60_000,day.last().countdownMillis(at))
        assertEquals(0L,day[1].countdownMillis(at))
        assertEquals(0L,day.first().countdownMillis(at))
    }

    @Test fun widgetPrivacyHidesLabelsWithoutChangingSourceRecords() {
        val task = quickTask("模拟任务",emptyList(),today=now.toLocalDate())
        val lesson = widgetLessons(listOf(lesson(1)),emptyMap(),now).single()
        val hidden = WidgetSnapshot("unit",now,null,listOf(lesson),null,listOf(task),0,null,
            courseNames=false,places=false,titles=false,nextRefresh=0)
        assertEquals("课程",hidden.name(lesson))
        assertEquals("",hidden.room(lesson.room))
        assertEquals("待办事项",hidden.taskName(task))
        val visible = hidden.copy(courseNames=true,places=true,titles=true)
        assertEquals("大学物理",visible.name(lesson))
        assertTrue(visible.room(lesson.room).contains("教室"))
        assertEquals("模拟任务",visible.taskName(task))
    }

    @Test fun unconfirmedExamsArePendingAndCancelledOrFinishedExamsAreNotUpcoming() {
        val pending = ExamReminder("id","模拟考试",null,null,"","",false)
        val finished = pending.copy(at=10,end=50)
        val upcoming = pending.copy(at=90,end=150)
        assertNull(widgetExams(listOf(pending,finished),50))
        assertTrue(widgetExams(listOf(finished,upcoming.copy(cancelled=true)),50)!!.isEmpty())
        assertEquals(listOf(upcoming),widgetExams(listOf(pending,upcoming),100))
    }

    @Test fun recurringWidgetCompletionCanBeUndoneButNotReplayedAgainstNextOccurrence() {
        val first = quickTask("每天模拟任务",emptyList(),today=now.toLocalDate())
        val id = first.getString("id")
        val tag = widgetTaskTag(first)
        val next = widgetTaskChange(listOf(first),tag,false,now,id)!!
        assertEquals("2026-04-02",next.getString("date"))
        assertNull(widgetTaskChange(listOf(next),tag,false,now.plusDays(1),id))
        val restored = widgetTaskChange(listOf(next),widgetTaskTag(next),true,now,id)!!
        assertEquals("2026-04-01",restored.getString("date"))
        assertTrue(restored.rows("history").isEmpty())
    }

    @Test fun widgetsDoNotAcceptStaleOrPausedTaskActions() {
        val items = listOf(quickTask("模拟任务",emptyList(),today=now.toLocalDate()))
        val item = items.single()
        val tag = widgetTaskTag(item)
        val id = item.getString("id")
        assertNull(widgetTaskChange(items,tag+"stale",false,now,id))
        val result = widgetTaskChange(items,tag,false,now,id)!!
        assertTrue(result.getBoolean("done"))
        assertNull(widgetTaskChange(listOf(result),tag,false,now,id))
        assertFalse(widgetTaskChange(listOf(result),widgetTaskTag(result),true,now,id)!!.getBoolean("done"))
        item.put("paused",true)
        assertNull(widgetTaskChange(items,widgetTaskTag(item),false,now,id))
    }
}
