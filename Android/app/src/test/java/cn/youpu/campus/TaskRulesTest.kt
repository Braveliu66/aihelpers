package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class TaskRulesTest {
    private val today = LocalDate.of(2026,12,27)
    private val noon = today.atTime(12,0)
    private fun task(id: String, vararg parents: String) = JSONObject().put("id",id)
        .put("title",id).put("date",today.toString()).put("done",false)
        .put("parents",JSONArray(parents.toList()))

    @Test fun lunarNewYearAndLeapMonth() {
        val event = task("a").put("repeat", "农历每年")
        assertEquals("2027-02-06", taskFinish(event.put("date", "2026-02-17"), now = noon).getString("date"))
        assertEquals("2026-07-14", taskFinish(event.put("date", "2025-06-25"),
            now = LocalDate.of(2025,6,25).atStartOfDay()).getString("date"))
    }

    @Test fun prerequisitesAndUndo() {
        val a = task("a")
        val b = task("b")
        val c = task("c","a","b")
        assertEquals("等待 2 项",taskWait(c,listOf(a,b,c),noon))
        val finished = taskFinish(a,now=noon)
        b.put("abandoned",true)
        assertEquals("",taskWait(c,listOf(finished,b,c),noon))
        assertEquals("等待 a",taskWait(c,listOf(taskUndo(finished),b,c),noon))
        assertFalse(a.getBoolean("done"))
        assertFalse(taskCycle(listOf(a,b,c)))
        assertTrue(taskCycle(listOf(task("a","c"),b,c)))
        assertTrue(taskCycle(listOf(task("loop","loop"))))
    }

    @Test fun nextPeriodLocksAgainAndUndoRestoresSchedule() {
        val a = task("a").put("repeat","每天").put("deadline","2026-12-27T18:00")
            .put("start","2026-12-27T17:00")
        val next = taskFinish(a,now=noon)
        val b = task("b","a")
        assertEquals("2026-12-28T18:00",next.getString("deadline"))
        assertEquals("",taskWait(b,listOf(next,b),noon))
        assertEquals("等待 a",taskWait(b,listOf(next,b),noon.plusDays(1)))
        assertEquals("2026-12-27T17:00",taskUndo(next).getString("start"))
        assertEquals("2026-12-27",taskUndo(next).getString("date"))
        assertFalse(a.has("history"))
        assertTrue(taskFinish(a.put("until","2026-12-27"),now=noon).getBoolean("done"))
    }

    @Test fun workingDayExceptionsAndTimeBoundary() {
        val a = task("a").put("repeat","调休工作日").put("exceptions","-2026-12-28, +2026-12-29")
        assertEquals("2026-12-29",taskFinish(a,now=noon).getString("date"))
        a.put("available", "2026-12-27T12:00")
        assertTrue(taskWait(a,listOf(a),noon.minusMinutes(1)).isNotEmpty())
        assertEquals("",taskWait(a,listOf(a),noon))
    }

    @Test fun independentEditsMergeButConflictingChangesDoNot() {
        val old = task("a")
        val mine = task("a").put("title","资料")
        val remote = task("a").put("star",true)
        val merged = taskCombine(old,mine,remote)!!
        assertEquals("资料",merged.getString("title"))
        assertTrue(merged.getBoolean("star"))
        assertNull(taskCombine(old,mine,task("a").put("title","试卷")))
        assertNull(taskCombine(old,mine,task("a").put("removed",12L)))
        assertNull(taskCombine(old,mine,JSONObject().put("id","a").put("purged",true)))
    }

    @Test fun naturalLanguage() {
        val t = quickTask("明天下午3点 交报告 #实验 @课程", listOf(task("f").put("title","课程")),today=today)
        assertEquals("交报告",t.getString("title"))
        assertEquals("2026-12-28T15:00",t.getString("deadline"))
        assertEquals("实验",t.getJSONArray("tags").getString(0))
        assertEquals("f",t.getString("folder"))
    }

    @Test fun nextTasksBothHomeWidthsUseTheSameOrder() {
        val first = task("first").put("deadline","2026-12-27T13:00")
        val second = task("second").put("deadline","2026-12-27T18:00")
        val third = task("third").put("priority",2)
        val docs = listOf(task("fourth"),task("deleted").put("removed",1),task("paused").put("paused",true),
            task("blocked","first"),task("folder").put("kind","folder"),task("archived").put("done",true),
            task("future").put("date","2026-12-28"),third,second,first)
        val ids = nextTaskDocs(docs,noon).map { it.getString("id") }
        assertEquals(listOf("first","second","third","fourth"),ids)
    }

    @Test fun deepDependenciesAndFolderLoops() {
        val chain = (1..2000).map { task(it.toString(),(it-1).toString()) }
        assertFalse(taskCycle(chain))
        assertTrue(taskCycle(chain + task("0","2000")))
        assertTrue(taskCycle(listOf(task("f").put("folder","g"), task("g").put("folder","f"))))
    }

    @Test fun skipAndUndoKeepOriginalDates() {
        val monthly = task("a").put("date","2027-01-31").put("repeat","每月")
        val skipped = taskFinish(monthly,skip=true,now=noon)
        assertEquals("2027-02-28",skipped.getString("date"))
        assertTrue(skipped.getJSONArray("history").getJSONObject(0).getBoolean("skip"))
        assertEquals("2027-01-31",taskUndo(skipped).getString("date"))
    }
}
