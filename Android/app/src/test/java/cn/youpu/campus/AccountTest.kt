package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class AccountTest {
    @Test fun registrationChecksBothPasswords() {
        assertNull(accountError("小林_7", "abcdefgh", "abcdefgh"))
        assertNotNull(accountError("小林_7", "abcdefgh", "different"))
        assertNotNull(accountError("abc", "short", "short"))
        assertNotNull(accountError("abc", "        ", "        "))
    }
    @Test fun loginHasNoConfirmationAndRejectsInvalidUsernames() {
        assertNull(accountError(" User-01 ", "abcdefgh", null))
        assertNotNull(accountError("a b", "abcdefgh", null))
        assertNotNull(accountError("ab", "abcdefgh", null))
        assertNotNull(accountError("a".repeat(33), "abcdefgh", null))
    }
}
