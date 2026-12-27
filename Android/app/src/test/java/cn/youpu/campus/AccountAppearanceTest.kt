package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountAppearanceTest {
    @Test fun localOnlyAndSeparatedByAccount() {
        assertNull(appearanceFile(GUEST))
        assertNull(appearanceFile(previewOwner))
        assertNotNull(appearanceFile("a"))
        assertNotEquals(appearanceFile("a"),appearanceFile("b"))
    }

    @Test fun optionalFieldsRoundTripWithoutLoginNames() {
        val photo = "data:image/jpeg;base64,/9j/2Q=="
        val profile = AccountAppearance("小禾",photo)
        for (value in listOf(profile,profile.copy(avatar=""),profile.copy(nickname=""),AccountAppearance())) {
            val json = value.encode()
            assertEquals(2,json.length())
            assertEquals(value,readAppearance(JSONObject(json.toString())))
        }
        assertEquals(AccountAppearance(),readAppearance(null))
        assertFalse(profile.toString().contains("小禾"))
        assertFalse(profile.toString().contains(photo))
    }

    @Test fun rejectLongNamesControlsInvalidImagesAndExternalReferences() {
        assertTrue(validAccountNickname(""))
        assertTrue(validAccountNickname("蛙".repeat(20)))
        assertFalse(validAccountNickname("多".repeat(21)))
        assertFalse(validAccountNickname("跨\n行"))
        assertFalse(validAccountNickname("abc\u202E123"))
        for (uri in listOf("content://local","https://example.org/avatar","data:image/jpeg;base64," + "X".repeat(32768))) {
            assertThrows(IllegalArgumentException::class.java) { AccountAppearance("小禾",uri).encode() }
        }
    }
}
