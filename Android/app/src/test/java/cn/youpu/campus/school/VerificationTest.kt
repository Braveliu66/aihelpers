package cn.youpu.campus.school

import org.junit.Assert.assertEquals
import org.junit.Test

class VerificationTest {
    @Test fun showMaskedDestinationOnlyForSms() {
        val hint = IdentityHint("示例同学", "130****0000")
        assertEquals("示例同学", hint.display(Method.APP))
        assertEquals("示例同学（130****0000）", hint.display(Method.SMS))
        assertEquals("示例同学", IdentityHint("示例同学", "13000000000").display(Method.SMS))
        assertEquals("示例同学", IdentityHint("示例同学", null).display(Method.SMS))
    }

    @Test fun showOnlyRecognizedMethodsOfferedThisTime() {
        assertEquals(listOf(Method.APP, Method.SMS), methodsFor(listOf("哈工大APP验证码", "短信验证码", "短信验证码")))
        assertEquals(listOf(Method.SMS), methodsFor(listOf("短信验证码")))
        assertEquals(emptyList<Method>(), methodsFor(listOf("未知方式")))
    }
}
