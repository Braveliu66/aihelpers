package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class ServiceNoticeTest {
    private val plan=AppMessage("notice:1","system","【服务器迁移】周六凌晨","预计 30 分钟","",1_000)
    private val restored=plan.copy(id="notice:2",title="【服务已恢复】可以正常使用",time=2_000)

    @Test fun onlyAdministratorServiceHeadingsCanShowBanners() {
        assertEquals("服务器迁移",plan.servicePhase())
        assertEquals("服务器升级",plan.copy(title="服务器升级").servicePhase())
        assertEquals("维护中",plan.copy(title="【维护中】请稍候").servicePhase())
        assertNull(plan.copy(id="activity:1").servicePhase())
        assertNull(plan.copy(type="market").servicePhase())
        assertNull(plan.copy(target="collector").servicePhase())
        assertNull(plan.copy(title="普通通知",body=plan.title).servicePhase())
        assertNotEquals(plan.alertGroup(),plan.copy(title="普通通知").alertGroup())
    }

    @Test fun newerStatusNeverRevivesOldMaintenance() {
        val latest=latestServiceNotice(listOf(restored,plan),null)
        assertEquals(restored.id,latest?.id)
        assertEquals(latest,latestServiceNotice(listOf(plan),latest))
        assertEquals(latest,latestServiceNotice(emptyList(),latest))
        assertEquals(latest,latestServiceNotice(listOf(plan,restored.copy(read=true)),null))
        assertFalse(plan.showServiceNotice(latest,3_000))
        assertTrue(restored.showServiceNotice(latest,3_000))
        assertFalse(restored.act("read").showServiceNotice(latest,3_000))
        assertFalse(restored.erased().showServiceNotice(latest,3_000))
        assertFalse(restored.copy(favorite=true).showServiceNotice(latest,2_000+86_400_000))
        assertFalse(plan.showServiceNotice(latestServiceNotice(listOf(plan),null),1_000+7*86_400_000L))
    }

    @Test fun delayedNoticeRequiresFreshAdministratorSync() {
        val waiting=plan.copy(deferred=true)
        assertFalse(waiting.shouldRecover(2_000,noticesChecked=false))
        assertTrue(waiting.shouldRecover(2_000,noticesChecked=true))
        assertTrue(waiting.copy(id="task:1",type="task").shouldRecover(2_000,noticesChecked=false))
    }
}
