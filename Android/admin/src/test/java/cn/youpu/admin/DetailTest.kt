package cn.youpu.admin

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DetailTest {
    @Test fun errandShowsOnlyPublicFieldsWithSeparateRewardAndBudget() {
        val draft = JSONObject("""{"category":"代购","title":"取文具","body":"帮买本子","area":"教学区",
            "deadline":1800000000,"instant":true,"reward":105,"budget":3500,"subject":"private"}""")
        val detail = errandDetails(draft)
        assertTrue(detail.contains("代购 · 先到先接"))
        assertTrue(detail.contains("报酬　1.05 元"))
        assertTrue(detail.contains("商品款上限　35.00 元"))
        assertFalse(detail.contains("private"))
        val group = errandDetails(draft.put("capacity",3))
        assertTrue(group.contains("招募 3 人"))
        assertTrue(group.contains("每人报酬　1.05 元"))
        assertTrue(group.contains("招满报酬总额　3.15 元"))
        assertTrue(group.contains("整单商品款上限　35.00 元"))
        val other = errandDetails(draft.put("instant",false).put("category","辅导").put("budget",0).put("reward",0))
        assertTrue(other.contains("辅导 · 发布者选人"))
        assertTrue(other.contains("无偿"))
        assertFalse(other.contains("商品款上限"))
    }
}
