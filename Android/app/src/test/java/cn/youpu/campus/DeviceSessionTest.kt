package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class DeviceSessionTest {
    @Test fun onlyConfirmedCleanupReportsClearedCookies() {
        assertEquals("校方登录页异常，已清除本次登录的 Cookie，请重新登录。", schoolLoginFailure("login_form_unavailable"))
        assertTrue(schoolLoginFailure("cookie_clear_failed")!!.contains("未能清除"))
        for (reason in listOf("browser_closed", "login_page_timeout", "login_controls_timeout")) {
            val message = requireNotNull(schoolLoginFailure(reason))
            assertTrue(message.contains("重新登录"))
            assertFalse(message.contains("已清除"))
        }
        assertNull(schoolLoginFailure("code_rejected"))
        assertNull(schoolLoginFailure("queue_timeout"))
    }

    @Test fun schoolProgressDoesNotEchoUnknownValues() {
        assertTrue(loginProgress("homepage").contains("官网"))
        assertTrue(loginProgress("form").contains("登录框"))
        assertFalse(loginProgress("unexpected").contains("unexpected"))
    }

    @Test fun storedWeekUsesSchoolDatesAndSurvivesMissingWeek() {
        val weeks = listOf(Week(9,"term","",emptyList(),listOf("12/30")),
            Week(10,"term","",emptyList(),listOf("01/02")))
        assertEquals(10, savedWeek(weeks,"01/02",9))
        assertEquals(9, savedWeek(weeks,"02/10",9))
        assertEquals(9, savedWeek(weeks,"02/10",11))
    }

    private val account = Account("short", "c", "long", 200, false)
    private val student = Account("short", "s", "long", 200, true, readOwner("school", "1000"))

    @Test fun onlyCurrentDeviceOwnerBeforeAnnualDeadlineMayRefresh() {
        assertTrue(account.canUse(readOwner("account", "c"), 199))
        assertFalse(account.canUse(readOwner("account", "c"), 200))
        assertFalse(account.canUse(readOwner("account", "d"), 100))
        assertFalse(student.canUse(readOwner("account", "s"), 100))
        assertTrue(student.canUse(readOwner("school", "1000"), 100))
    }

    @Test fun automaticLoginRequiresTheSameSchoolIdentity() {
        assertFalse(account.matchesSchool("1000"))
        assertFalse(student.matchesSchool("1001"))
        assertTrue(student.matchesSchool("1000"))
        assertFalse(student.toString().contains("long"))
    }

    @Test fun onlyVerifiedIdentitiesCanOpenAppWithoutAClassSchedule() {
        assertFalse(canExchange("portal", false))
        assertTrue(canExchange("portal", true))
        assertFalse(canExchange("schedule_failed", false))
        assertTrue(canExchange("schedule_failed", true))
        assertTrue(canExchange("ready", false))
    }

    @Test fun refreshingNeverRenewsTheAnnualDeadlineOrChangesIdentity() {
        val renewed = student.rotated(Account("new", "s", "next", 200, true))
        assertTrue(renewed.matchesSchool("1000"))
        assertEquals("next", renewed.refreshToken)
        assertThrows(IllegalArgumentException::class.java) {
            student.rotated(Account("new", "s", "next", 201, true))
        }
        assertThrows(IllegalArgumentException::class.java) {
            student.rotated(Account("new", "z", "next", 200, true))
        }
    }
}
