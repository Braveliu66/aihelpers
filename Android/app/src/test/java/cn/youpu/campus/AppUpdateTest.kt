package cn.youpu.campus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class AppUpdateTest {
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private fun manifest() = JSONObject().put("package","cn.youpu.campus.student")
        .put("version","0.31").put("versionCode",31).put("size",3).put("sha256",hash)
        .put("notes","更新说明")

    @Test fun onlyFixedStudentPathIsAccepted() {
        val found = studentRelease(manifest().put("url","https://example.invalid/evil.apk").toString())
        assertEquals("WenXiaoDong-0.31.apk",found.fileName)
        assertEquals("更新说明",found.notes)
        for ((field,value) in listOf("package" to "admin","version" to "2.1/other","versionCode" to 0,
            "size" to -1L,"size" to 300000000L,"sha256" to "broken")) {
            assertThrows(IllegalArgumentException::class.java) { studentRelease(manifest().put(field,value).toString()) }
        }
    }

    @Test fun equalOlderOrDismissedUpdatesStayQuiet() {
        val next = studentRelease(manifest().toString())
        assertTrue(next.shouldNotify(30,29))
        assertFalse(next.shouldNotify(31,0))
        assertFalse(next.shouldNotify(32,0))
        assertFalse(next.shouldNotify(30,31))
    }

    @Test fun rejectsTruncatedExtraOrCorruptBytesBeforeInstall() {
        val next = studentRelease(manifest().toString())
        for (wrong in listOf("ab","abcd","abd")) {
            assertThrows(IllegalArgumentException::class.java) {
                next.copyVerified(wrong.byteInputStream(),ByteArrayOutputStream()) {}
            }
        }
        val out = ByteArrayOutputStream()
        var completed = 0
        next.copyVerified("abc".byteInputStream(),out) { completed=it }
        assertEquals("abc",out.toString())
        assertEquals(100,completed)
    }

    @Test fun autoChecksAreThrottled() {
        val now = 1800000000000L
        assertTrue(checkUpdateDue(now,0))
        assertFalse(checkUpdateDue(now,now-60000))
        assertTrue(checkUpdateDue(now,now-86400000))
        assertTrue(checkUpdateDue(now,now+1))
        assertFalse(checkUpdateDue(now,now-60000,failed=true))
        assertTrue(checkUpdateDue(now,now-1800000,failed=true))
    }
}
