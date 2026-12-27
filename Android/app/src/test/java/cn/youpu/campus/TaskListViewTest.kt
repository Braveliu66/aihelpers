package cn.youpu.campus

import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskListViewTest {
    private val now = LocalDateTime.parse("2026-12-27T10:00")
    private fun row(id: String) = JSONObject().put("id", id).put("title", id).put("date", "2026-12-27").put("done", false)

    @Test fun nestedFolderRespectsExternalDependencies() {
        val folder = row("course").put("kind","folder")
        val child = row("lab").put("kind","folder").put("folder","course")
        val report = row("报告").put("folder","lab").put("parents",JSONArray(listOf("实验"))).put("tags",JSONArray(listOf("物理")))
        val experiment = row("实验")
        val all = listOf(folder, child, report, experiment)
        fun rows(tab: String) = taskFilterDocs(all,tab,"course","报告 #物理",now,false).map { it.itemId }
        assertEquals(emptyList<String>(),rows("接下来"))
        assertEquals(listOf("报告"),rows("等待中"))
        experiment.put("done",true)
        assertEquals(listOf("报告"),rows("接下来"))
    }

    @Test fun separateTrashAndDeadlineFromPlan() {
        val overdue = row("late").put("deadline","2026-12-26T09:00")
        val removed = row("bin").put("removed",1L)
        val later = row("later").put("date","2027-01-04")
        fun rows(tab: String) = taskFilterDocs(listOf(overdue,removed,later),tab,null,"",now,false).map { it.itemId }
        assertEquals(listOf("bin"),rows("回收站"))
        assertEquals(listOf("late"),rows("逾期"))
        assertEquals(listOf("later"),rows("等待中"))
        assertEquals(listOf("late","later"),rows("全部"))
    }
}
