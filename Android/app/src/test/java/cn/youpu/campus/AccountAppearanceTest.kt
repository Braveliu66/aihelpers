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

    @Test fun localDraftIsNotPublicBeforeConfirmationAndApproval() {
        val local = AccountAppearance("本机", "data:image/jpeg;base64,/9j/2Q==")
        val first = publicProfile(AccountAppearance("校园同学").encode(),local)
        assertEquals(local, first.editor)
        assertEquals("校园同学", first.approved.nickname)
        assertNull(first.version)
        assertTrue(first.submission(local).has("avatar"))
        val pending = local.encode().put("version","2").put("state","pending").put("reason","")
        val old = local.copy(nickname="公开")
        val result = publicProfile(old.encode().put("version","1").put("draft",pending),AccountAppearance())
        assertEquals("公开", result.approved.nickname)
        assertEquals("本机", result.editor.nickname)
        assertEquals("2", result.submission(local).getString("version"))
        assertFalse(result.submission(local).has("avatar"))
        assertEquals("",result.submission(local.copy(avatar="")).getString("avatar"))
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
