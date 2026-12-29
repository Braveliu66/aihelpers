package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class AcademicStoreTest {
    @Test fun identicalAcademicRecheckKeepsOtherSectionsAndReference() {
        val first = JSONObject("""{"items":[{"data":{"room":"A"}}]}""")
        val same = JSONObject(first.toString()).put("savedDay","2026-12-27")
        val changed = JSONObject("""{"items":[{"data":{"room":"B"}}]}""")
        assertSame(first, retainedAcademic(first,same))
        assertSame(changed, retainedAcademic(first,changed))
        assertSame(changed, retainedAcademic(null,changed))
        assertFalse(shouldReadAcademic(same,false,"2026-12-27"))
        assertTrue(shouldReadAcademic(same,false,"2026-12-28"))
        assertTrue(shouldReadAcademic(same,true,"2026-12-27"))
        assertTrue(shouldReadAcademic(null,false,"2026-12-27"))
    }

    @Test fun pushInvalidatesOnlyPrivateSectionsAndLateDownloadsCannotClearANewerHint() {
        val changes = AcademicChanges()
        assertFalse(changes.pending("a", "scores"))
        changes.invalidate("a")
        val first = changes.revision
        assertTrue(changes.pending("a", "scores"))
        assertFalse(changes.pending("b", "scores"))
        assertFalse(changes.pending("a", "rooms"))
        changes.invalidate("a")
        changes.saved("a", "scores", first)
        assertTrue(changes.pending("a", "scores"))
        changes.saved("a", "scores", changes.revision)
        assertFalse(changes.pending("a", "scores"))
        assertTrue(changes.pending("a", "exams"))
        assertTrue(changes.pending("a", "jobs"))
    }

    @Test fun genderIsPartOfTheSameOfflineProfileAsCollege() {
        val profile = schoolResponse("profile", """[{"data":{"性别":"女","学院":"示例学院"}}]""")
        val row = JSONObject(profile.toString()).getJSONArray("items").getJSONObject(0).getJSONObject("data")
        assertEquals("女", row.valueOfField("性别"))
        assertEquals("示例学院", row.valueOfField("学院"))
        assertNull(JSONObject().valueOfField("性别"))
    }

    @Test fun retainedCopyOnlyOpensAfterSameSchoolAccountSignsBackIn() {
        val owner = readOwner("school", "1000")
        val other = readOwner("school", "1001")
        val data = JSONObject().put("owner", owner).put("scores", JSONObject())
        assertNull(savedAcademic(data, null, owner, "scores"))
        assertNull(savedAcademic(data, other, owner, "scores"))
        assertNull(savedAcademic(data, other, other, "scores"))
        assertNull(savedAcademic(data, readOwner("account", "1000"), owner, "scores"))
        assertNotNull(savedAcademic(data, readOwner("school", "1000"), owner, "scores"))
    }

    @Test fun offlineWeekSelectionUsesCompleteBatch() {
        val data = schoolResponse("rooms", """{"first_week":17,"last_week":18,"term":"秋季","rooms":[{"week":17,"room":"A"},{"week":18,"room":"B"},{"week":18,"room":"C"}]}""")
        val batch = data.getJSONObject("batch")
        assertEquals(1, roomsForWeek(batch, 17).length())
        assertEquals(2, roomsForWeek(batch, 18).length())
        assertEquals(3, batch.getJSONArray("rooms").length())
        assertTrue(runCatching { schoolResponse("rooms", """{"first_week":17,"last_week":18,"rooms":[{"week":17}]}""") }.isFailure)
    }
    @Test fun onlyAMissingWholeBatchNeedsTheSchoolBrowser() {
        assertTrue(schoolResponse("rooms", "null").isNull("batch"))
        assertTrue(schoolResponse("rooms", """{"rooms":[]}""").isNull("batch"))
        val filtered = schoolResponse("rooms?week=4", """{"rooms":[]}""")
        assertFalse(filtered.isNull("batch"))
        val batch = schoolResponse("rooms", """{"term":"秋季","first_week":2,"last_week":2,"rooms":[{"week":2}]}""")
        assertEquals(0, roomsForWeek(batch.getJSONObject("batch"), 4).length())
        assertFalse(roomSnapshotNeedsSync(batch, "秋季"))
        assertFalse(roomSnapshotNeedsSync(batch, null))
        assertTrue(roomSnapshotNeedsSync(batch, "春季"))
        batch.getJSONObject("batch").remove("term")
        assertTrue(roomSnapshotNeedsSync(batch, "秋季"))
        assertTrue(roomSnapshotNeedsSync(schoolResponse("rooms", "null"), null))
    }

    @Test fun dailyRoomCheckUsesBeijingFiveNotEveryVisit() {
        fun day(t: String) = academicDay(java.time.Instant.parse(t))
        assertEquals(day("2026-12-24T21:00:00Z"), day("2026-12-25T20:59:59Z"))
        assertNotEquals(day("2026-12-25T20:59:59Z"), day("2026-12-25T21:00:00Z"))
    }

    @Test fun handlesDifferentSchoolShapes() {
        assertEquals(1, schoolResponse("exams", """[{"scope":"秋季","data":{}}]""").getJSONArray("items").length())
        assertEquals(0, schoolResponse("scores", "[]").getJSONArray("items").length())
        assertTrue(schoolResponse("rooms?week=2", "null").isNull("batch"))
        val rooms = schoolResponse("rooms?week=2", """{"first_week":2,"last_week":4,"rooms":[]}""")
        assertEquals(2, rooms.getJSONObject("batch").getInt("first_week"))
        assertTrue(runCatching { schoolResponse("exams", "{}") }.isFailure)
        assertTrue(runCatching { schoolResponse("rooms?week=1", "[]") }.isFailure)
    }
}
