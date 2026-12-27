package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class ImportantTest {
    @Test fun examStaysWhileInProgressAndLastNoticeCanBeClosedAndRestored() {
        val end = java.time.LocalDateTime.of(2027,1,5,10,0)
        val exam = ImportantItem("exam","A","高数","考场","考试安排",
            due = end.minusHours(1).atZone(beijing).toInstant().toEpochMilli(),
            expires = end.atZone(beijing).toInstant().toEpochMilli())
        val notice = ImportantItem("notice","1","紧急通知","调整","校园资讯:1",campus = true)
        fun active(now: java.time.LocalDateTime, closed: Set<String> = emptySet()): List<ImportantItem> {
            val rows = rankImportant(listOf(exam.copy(),notice.copy()),now.atZone(beijing).toInstant().toEpochMilli())
            return ImportantView(now,rows,closed,emptyList()) { _, _ -> }.active
        }
        assertEquals(listOf(exam,notice),active(end.minusHours(2)))
        assertEquals(listOf(exam),active(end.minusSeconds(1),setOf(notice.key)))
        assertEquals(listOf(notice),active(end))
        assertTrue(active(end,setOf(notice.key)).isEmpty())
        assertTrue(active(end.plusDays(1),setOf(notice.key)).isEmpty())
        assertEquals(listOf(notice),active(end.plusDays(1)))
    }

    @Test fun academicRefreshReplacesChangedAndRemovedRowsWhileNoticesArePending() {
        val exam = ImportantItem("exam","1","高数","A101","考试安排")
        val notice = ImportantItem("notice","1","停课","周五","校园资讯:1",campus = true)
        val moved = exam.copy(version = "2",detail = "B202")
        val previous = listOf(exam,notice)
        assertEquals(listOf(moved,notice),mergeAcademic(previous,listOf(moved)))
        assertEquals(listOf(notice),mergeAcademic(previous,emptyList()))
    }

    @Test fun dismissedChangesKeepTheSameKeyWhenOnlyTheAcademicSnapshotWasSaved() {
        val history = org.json.JSONObject()
        fun row(snapshot: org.json.JSONObject, version: String, now: Long) =
            ImportantItem("exam",version,"高数",version,"考试安排",
                changedAt = eventChange(snapshot,"exam",version,now,true))
        val dismissed = row(history,"A101",1).key
        val restored = org.json.JSONObject(history.toString())
        assertEquals(dismissed,row(restored,"A101",2).key)
        assertNotEquals(dismissed,row(restored,"B202",3).key)
    }

    @Test fun unchangedExamSurvivesBackgroundRecheckWithoutReplacingItsCard() {
        fun exam(room: String) = ImportantItem("math","1","数学",room,"考试安排",
            exam = ExamEntry(org.json.JSONObject().put("考试地点",room)))
        val first = listOf(exam("A101"))
        assertTrue(sameEvents(first,listOf(exam("A101"))))
        assertFalse(sameEvents(first,listOf(exam("B202"))))
        assertFalse(sameEvents(first,emptyList()))
        assertFalse(sameEvents(first,listOf(first.single().copy(watched = true))))
    }

    @Test fun homeCacheOnlyUsesCurrentOwnerAndVisibleFields() {
        val data = org.json.JSONObject().put("owner","one").put("exams",org.json.JSONObject())
            .put("scores",org.json.JSONObject()).put("gpa",org.json.JSONObject()).put("profile",org.json.JSONObject())
        assertTrue(homeRecords(data,"one","other",false).isEmpty())
        assertTrue(homeRecords(data,"other","other",false).isEmpty())
        assertEquals(setOf("exams"),homeRecords(data,"one","one",true).keys)
        assertEquals(setOf("exams","scores","gpa"),homeRecords(data,"one","one",false).keys)
    }

    @Test fun upgradePreservesOrderAndExplicitRemoval() {
        val old = "daily:1:;tasks:0:;ai:1:"
        assertEquals("daily:1:;important:1:;tasks:0:;ai:1:", encodeHome(upgradeHome(old)))
        assertTrue(upgradeHome("").isEmpty())
        assertEquals(old, encodeHome(decodeHome(old)))
    }

    @Test fun deadlineAndTitleAreIndependent() {
        assertTrue(importantNotice("今天停课",null,0))
        assertTrue(importantNotice("报名",48*3600000L,0))
        assertFalse(importantNotice("报名",49*3600000L,0))
        assertFalse(importantNotice("重要通知",1,2))
    }

    @Test fun recheckingDoesNotResurfaceButRevertingTheScheduleDoes() {
        val history = org.json.JSONObject()
        assertEquals(0L,eventChange(history,"course","A",1,false))
        assertEquals(2L,eventChange(history,"course","B",2,true))
        assertEquals(2L,eventChange(history,"course","B",3,true))
        assertEquals(4L,eventChange(history,"course","A",4,true))
    }

    @Test fun urgentAndWatchedWinAndExpiredIsDropped() {
        val sample = ImportantItem("grade","1","成绩","更新","查成绩",changedAt = 100)
        val rows = listOf(sample,sample.copy(id="expired",expires = 12),
            sample.copy(id="watched",watched=true,changedAt=0),sample.copy(id="exam",due=500,changedAt=0))
        assertEquals(listOf("exam","watched","grade"),rankImportant(rows,200).map { it.id })
    }

    @Test fun newlyPublishedExamDoesNotNeedToBeWithinSevenDays() {
        val day = java.time.LocalDate.of(2026,12,26)
        val exam = InsightFact(CampusSource.EXAMS,"x","数学","A101",day.plusDays(30))
        val state = InsightState().apply { allow(CampusSource.EXAMS,true) }
        assertEquals("数学",state.compare(listOf(exam),emptyList(),emptyList(),day).single().fact.title)
        state.dismiss(exam.key)
        assertTrue(state.compare(listOf(exam),emptyList(),emptyList(),day).isEmpty())
        assertEquals("B202",state.compare(listOf(exam.copy(detail="B202")),emptyList(),emptyList(),day).single().fact.detail)
    }

    @Test fun repliesStayUnderRootWithOnlyOneIndent() {
        val rows = listOf("a","b","c","d","orphan")
        val parents = mapOf("b" to "a","d" to "b","orphan" to "gone")
        assertEquals(mapOf("a" to listOf("b","d"),"c" to emptyList(),"orphan" to emptyList()),
            discussionGroups(rows,parents))
    }
}
