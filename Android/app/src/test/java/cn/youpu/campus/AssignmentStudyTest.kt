package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class AssignmentStudyTest {
    private val step = LibraryStep("高数复习","用途\n\n回忆定义\n对照例题","导入 SKILL.md",
        goalId="g",mode=SkillMode.RECOMMEND)
    private val skill = LibraryItem("skill",false,listOf(step))

    @Test fun recommendationsRespectGoalManualAndImportBoundaries() {
        val manual = LibraryItem("manual",false,listOf(step.copy(mode=SkillMode.MANUAL)))
        val unsafe = LibraryItem("unsafe",false,listOf(step.copy(pendingTools="外部依赖")))
        val items = listOf(skill,manual,unsafe,skill.copy(memory=true,id="private"),
            skill.withMode(SkillMode.PAUSED).copy(id="paused"))
        assertTrue(assignmentMethods(items,"other","高数复习",true).isEmpty())
        assertEquals(listOf(skill),assignmentMethods(items,"g","高数复习",false))
        assertEquals(listOf(skill,manual),assignmentMethods(items,"g","高数复习",true))
        assertEquals(listOf("回忆定义","对照例题"),skill.current.practiceSteps())
    }

    @Test fun checklistResumesOnlyForUnchangedTargetGoalAndMethodWithoutPersistingSource() {
        val start = assignmentSteps("a","task","v1","g",skill)
        val first = start.toggle(0)
        val saved = first.encode().toString()
        assertFalse(saved.contains("回忆定义"))
        assertFalse(saved.contains("高数复习"))
        assertEquals(first,decodeAssignmentSteps(JSONObject(saved)))
        assertEquals(start,first.toggle(0))
        assertTrue(first.matches(start))
        assertFalse(first.matches(assignmentSteps("a","task","v2","g",skill)))
        assertFalse(first.matches(assignmentSteps("other","task","v1","g",skill)))
        assertFalse(first.matches(assignmentSteps("a","task","v1","other",skill)))
        assertFalse(first.matches(assignmentSteps("a","task","v1","g",skill.edit(step.copy(body="换一份练习")))))
    }

    @Test fun onlyCurrentStudyAndMaterialAssignmentsCanStartOrContinue() {
        val now = Instant.parse("2026-12-28T01:00:00Z")
        val task = AgentTask.create(Assignment.STUDY,"高数",false,now).copy(status=WorkStatus.DECIDE)
        assertTrue(task.canStudy(now))
        assertTrue(task.acknowledge().copy(kind=Assignment.MATERIAL).canStudy(now))
        assertFalse(task.copy(kind=Assignment.JOB).canStudy(now))
        assertFalse(task.pause().canStudy(now))
        assertFalse(task.cancel().canStudy(now))
        assertFalse(task.copy(status=WorkStatus.VERIFY).canStudy(now))
        assertFalse(task.copy(problem="待核对").canStudy(now))
        assertFalse(task.canStudy(task.until))
    }
}
