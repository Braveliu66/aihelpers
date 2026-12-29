package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TeamsTest {
    @Test fun onlyHallPagesCanBeRevalidatedInMemory(){
        val first=TeamFilter().path(0,100)
        assertTrue(first.contains("view=home"))
        assertEquals("teams",contentModule(first))
        assertTrue(memoryOnly(first))
        val path=TeamFilter(kind="运动",query="A&B",hours=24,full=true).path(20,100)
        assertTrue(path.contains("q=A%26B"))
        assertTrue(path.contains("until=86500&full=true&offset=20"))
        assertEquals("teams",contentModule(path))
        assertTrue(memoryOnly(path))
        for(privatePath in listOf("teams?id=a&view=chat","teams?view=mine","teams?view=alerts","teams?view=setup")){
            assertNull(contentModule(privatePath))
        }
    }
    @Test fun backfillAndLiveUpdatesDoNotDuplicatePosts(){
        fun post(seq:Long) = JSONObject().put("seq",seq)
        val result=mergeTeamPosts(listOf(post(4),post(5)),listOf(post(3),post(4),post(6)))
        assertEquals(listOf(3L,4L,5L,6L),result.map{it.getLong("seq")})
    }
    @Test fun eventsAndAlertsAreIndependentOfFriendship(){
        val live=LiveUpdates("test")
        live.accept("teams")
        assertEquals(1,live.revision("teams"))
        assertEquals(0,live.revision("friendship"))
        assertEquals("互动",messageCategory("teams"))
    }
}
