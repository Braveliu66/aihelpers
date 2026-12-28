package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class ExperienceTest {
    @Test fun publisherIsExplicitAndEditingKeepsTheOriginalOrganization() {
        val draft = ExperienceDraft("story")
        assertFalse(draft.json().has("orgId"))
        draft.orgId = "test-org"
        val org = draft.json().put("id","test-post")
        assertEquals("test-org", ExperienceDraft("story",org).json().getString("orgId"))
        draft.orgId = ""
        assertFalse(draft.json().has("orgId"))
        assertFalse(ExperienceDraft("help").json().has("orgId"))
    }

    @Test fun refreshKeepsUnchangedRowsAndDropsDeletedOnes() {
        fun row(id: String, title: String) = org.json.JSONObject().put("id",id).put("title",title)
        val old = listOf(row("1","旧"),row("2","保留"),row("3","删除"))
        val fresh = listOf(row("2","保留"),row("1","新"))
        val result = experienceRows(old,fresh)
        assertEquals(2,result.size)
        assertSame(old[1],result[0])
        assertSame(fresh[1],result[1])
    }

    @Test fun scopesAndFiltersAreIndependent() {
        val story = ExperienceFilter("story", query = "c++", categories = setOf("升学", "其他"), scope = "college")
        assertTrue(story.path(20).contains("q=c%2B%2B"))
        assertTrue(story.path(20).contains("offset=20"))
        assertTrue(story.path(20).contains("scope=college"))
        assertFalse(ExperienceFilter("help").path(0).contains("college"))
    }
    @Test fun conversionButtonSurvivesDismissal() {
        assertEquals("转为经验帖", conversionLabel(true, true, ""))
        assertNull(conversionLabel(false, true, ""))
        assertNull(conversionLabel(true, false, ""))
        assertEquals("修改后重提", conversionLabel(true, true, "returned"))
        assertEquals("保存最新讨论", conversionLabel(true, true, "approved"))
    }
}
