package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class DeviceSessionTest {
    @Test fun schoolLoginTimeoutAndFailureExplainHowToRetryOnYourComputer() {
        val timeouts = listOf("login_page_timeout", "login_controls_timeout", "login_unconfirmed")
        for (reason in timeouts + listOf("login_form_unavailable", "browser_closed", "cookie_clear_failed",
            "controls", "mfa_controls", "login_target_unavailable", "portal_callback_404", "verification",
            "identity_unavailable", "trust_not_confirmed", "login_controls_changed", "login_failed", "")) {
            val message = requireNotNull(loginFailureForState("failed", false, reason))
            if (reason in timeouts) assertTrue(message.contains("超时"))
            assertTrue(message.contains("自己的电脑上重新登录学校教务处网站"))
            assertTrue(message.contains("如出现滑块验证码，请完成验证"))
            assertTrue(message.contains("门户首页 → 用户名 → 统一身份认证设置 → 账号安全 → 可信浏览器"))
            assertTrue(message.contains("删除「unkonw Chrome」"))
            assertTrue(message.indexOf("回到 App 重试") > message.indexOf("unkonw Chrome"))
            assertNull(loginFailureForState("schedule_failed", true, reason))
            assertFalse(loginFailureForState("failed", false, reason, signingIn = false).orEmpty().contains("可信浏览器"))
            assertFalse(schoolSyncFailure(reason).orEmpty().contains("滑块"))
        }
        for (reason in listOf("timeout", "queue_timeout", "code_rejected", "school_network_timeout",
            "school_tls_error", "identity_mismatch", "identity_inactive", "school_paused", "cancelled")) {
            val message = loginFailureForState("failed", false, reason).orEmpty()
            assertFalse(message.contains("滑块") || message.contains("可信浏览器"))
        }
    }

    @Test fun onlyConfirmedCleanupReportsClearedCookies() {
        assertTrue(schoolLoginFailure("login_form_unavailable")!!.contains("已清除本次登录的 Cookie"))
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

    @Test fun portalIdentityErrorsExplainWhyPersonalDataCannotBeOpened() {
        val unavailable = requireNotNull(schoolLoginFailure("identity_unavailable"))
        assertTrue(unavailable.contains("确认门户登录"))
        assertFalse(unavailable.contains("核对学号"))
        assertFalse(unavailable.contains("课表"))
        assertTrue(requireNotNull(schoolLoginFailure("identity_mismatch")).contains("学号不一致"))
        assertTrue(requireNotNull(schoolLoginFailure("identity_inactive")).contains("已停用"))
    }

    @Test fun unverifiedIdentityIsNotAScheduleProblem() {
        val unavailable = schoolLoginFailure("identity_unavailable")
        assertEquals(unavailable, loginFailureForState("schedule_failed", false, "jwts_check_student_page"))
        assertEquals(unavailable, loginFailureForState("ready", false, ""))
        assertEquals(schoolLoginFailure("identity_mismatch"),
            loginFailureForState("schedule_failed", false, "identity_mismatch"))
        for (reason in listOf("identity_mismatch", "identity_inactive")) {
            assertEquals(schoolLoginFailure(reason), loginFailureForState("schedule_failed", true, reason))
        }
        assertNull(loginFailureForState("portal", false, ""))
        assertNull(loginFailureForState("schedule_failed", true, "browser_closed"))
        assertNull(loginFailureForState("schedule_failed", true, "no_schedule"))
    }

    @Test fun schoolSyncFailuresKeepTheAppSession() {
        for (reason in listOf("verification", "controls", "portal_callback_404", "trust_not_confirmed", "")) {
            // 刷新失败时保留当前栏目，重试不应改为重新登录。
            assertNull(loginFailureForState("failed", false, reason, signingIn = false))
        }
        for (reason in listOf("jwts_browser_error", "school_https_warning", "school_tls_error",
            "jwts_connection_reset", "jwts_connection_closed", "jwts_connection_refused",
            "school_network_timeout", "school_dns_error", "school_proxy_error")) {
            val message = requireNotNull(schoolSyncFailure(reason))
            assertTrue(message.contains("已登录"))
            assertFalse(message.contains("重新登录"))
            assertFalse(message.contains("课表"))
            assertEquals(message, scheduleNotice(reason, false))
            assertTrue(scheduleNotice(reason, true).contains("上次"))
        }
        assertNull(schoolSyncFailure("identity_inactive"))
    }

    @Test fun portalLoginDoesNotWaitForTheProfileOrSchedule() {
        assertNull(loginFailureForState("portal", true, ""))
        assertTrue(canExchange("portal", true))
        assertNull(loginFailureForState("schedule_failed", true, "profile_unavailable"))
        assertTrue(canExchange("schedule_failed", true))
        assertEquals("已登录，个人资料暂时无法同步。", scheduleNotice("profile_unavailable", false))
        assertTrue(scheduleNotice("profile_unavailable", true).contains("上次"))
        assertFalse(canExchange("portal", false))
    }

    @Test fun missingScheduleAndFailedRefreshAreDifferentEvenWithAnOlderCopy() {
        assertEquals("暂无课表", scheduleNotice("no_schedule", false))
        assertEquals("课表暂时无法更新，请稍后重试。", scheduleNotice("timeout", false))
        assertTrue(scheduleNotice("no_schedule", true).contains("上次"))
        assertTrue(scheduleNotice("timeout", true).contains("上次"))
        assertFalse(scheduleNotice("timeout", true).contains("暂无课表"))
    }

    @Test fun aVerifiedWeekWithNoLessonsIsStillAWeek() {
        val week = parseWeeks("""[{"scope":"秋季","key":"第1周","checkedAt":"2026-09-01T12:00:00+08:00",
            "data":{"term":"秋季","week":"第1周","entries":[]}}]""", "秋季").single()
        assertEquals(1, week.number)
        assertTrue(week.lessons.isEmpty())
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
        assertFalse(canExchange("ready", false))
        assertTrue(canExchange("ready", true))
        assertFalse(canExchange("failed", true))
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
