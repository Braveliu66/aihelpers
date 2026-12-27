package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class CompanionLookTest {
    @Test fun legacyWardrobeIsPreservedAcrossCompanions() {
        val frog = decodeLook("1,2,3,4")
        assertEquals(FrogLook(1,2,3,4,FrogStyle.Classic),frog)
        val duo = frog.copy(style = FrogStyle.Duo).decorate(2)
        assertEquals(duo,decodeLook(duo.encode()))
        val solo = decodeLook(duo.encode()).copy(style = FrogStyle.Solo).decorate(1)
        assertEquals(1,solo.decoration)
        val restored = decodeLook(solo.encode()).copy(style = FrogStyle.Classic)
        assertEquals(2,restored.copy(style = FrogStyle.Duo).decoration)
        assertEquals(frog.copy(solo = 1, duo = 2),restored)
    }

    @Test fun invalidSelectionDoesNotDiscardValidClothes() {
        assertEquals(FrogLook(),decodeLook(null))
        assertEquals(FrogStyle.Solo,decodeLook(null).style)
        assertEquals(FrogLook(outfit = 2),decodeLook("-1,?,2,8,99,88"))
    }

    @Test fun feedbackUsesExplicitPhrasesOnly() {
        assertEquals(CompanionScene.Listen,replyScene("不用讲解，听我说就好"))
        assertEquals(CompanionScene.Explain,replyScene("请讲解这道题"))
        assertEquals(CompanionScene.Celebrate,replyScene("我完成了今天的任务！"))
        assertEquals(CompanionScene.Rest,replyScene("我想休息一下"))
        assertEquals(CompanionScene.Reply,replyScene("没完成今天的任务"))
        assertEquals(CompanionScene.Reply,replyScene("我完成了吗？"))
    }
}
