package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class ExperienceTest {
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
