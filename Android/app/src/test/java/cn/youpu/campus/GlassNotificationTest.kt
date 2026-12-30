package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class GlassNotificationTest {
    private val chat = AppMessage("teams:3","teams","羽毛球","有一条新消息","临时组队:abc/chat",1000)
    @Test fun groupByThreadAndNeverRedirectSummariesToTheFirstMessage() {
        val later = chat.copy(id="teams:4", time=2000)
        val other = later.copy(id="teams:5",target="临时组队:other/chat")
        assertEquals(2,listOf(chat,later,other).groupBy { it.alertGroup() }.size)
        assertEquals(later.id, alertDestination(listOf(chat,later)))
        assertEquals("", alertDestination(listOf(chat,other)))
    }
    @Test fun deferredUnreadIsRecoverableButNoResurrectionAfterReadOrDeletion() {
        val held = chat.copy(deferred=true,sourceId="108",unreadCount=4)
        assertTrue(held.erased().sourceId.isEmpty())
        assertTrue(held.shouldRecover(2000))
        assertFalse(held.act("read").shouldRecover(2000))
        assertFalse(held.erased().shouldRecover(2000))
        assertFalse(chat.shouldRecover(2000))
        assertFalse(held.shouldRecover(1000+1000L*60*60*24*91))
        assertEquals(held,AppMessage.parse(held.json()))
    }
    @Test fun notificationTextAvoidsPrivateCredentials() {
        assertEquals("有新消息",safePreview("验证码 123456"))
        assertEquals("有新消息",safePreview("API Key xxxx"))
        assertEquals("老师 明天上课",safePreview("老师\n明天上课"))
    }
    @Test fun delayedCourseReminderUsesActualMinutesLeft() {
        assertEquals("15 分钟后上课",courseAlertTitle(900_000,1))
        assertEquals("3 分钟后上课",courseAlertTitle(900_000,759_000))
        assertEquals("现在上课",courseAlertTitle(900_000,900_000))
    }
    @Test fun showOnlyGradeCountsButIncludeArticleHeadlines() {
        val grade=chat.copy(type="grade",body="新增 2 条，更新 0 条。请在教务页查看。")
        assertEquals("新增 2 条",grade.alertSummary())
        assertEquals("请在教务页查看",grade.copy(body="示例课程 99 分").alertSummary())
        assertEquals("新增资讯 · 图书馆开放时间",chat.copy(type="notice",title="校园通知",
            body="新增资讯 · 图书馆开放时间").alertSummary())
    }
}
