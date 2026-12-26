package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantGradeAnalysisTest {
    private fun score(name: String, mark: String, credit: String = "2", term: String = "2025秋",
        kind: String = "期末", attempt: String = "", counts: String = "是"): JSONObject {
        val course = JSONObject().put("课程名称",name).put("最终成绩",mark).put("学分",credit)
            .put("补考重修标记",attempt).put("参与学分绩",counts).put("课程代码","不可外发")
        return JSONObject().put("scope",term).put("data",JSONObject().put("kind",kind+"成绩查询").put("course",course))
    }
    private fun data(vararg records: JSONObject) = JSONObject().put("items",JSONArray(records.toList()))
    private val summary = CampusQuery(CampusSource.GRADES,operation = "summary")
    private fun CampusAnswer.output() = heading + rows.joinToString { it.title + it.details }

    @Test fun usesOnlyNumericFinalMarksAndPositiveWeightsAndCountsAttempts() {
        val records = data(score("甲","90","3"),score("甲","1",kind="期中"),
            score("乙","50","1",attempt="重修"),score("丙","未公布"),score("丁","70","0"))
        val result = gradeAnalysis(records,"分析一下课程成绩和挂科重修情况",summary)!!.output()
        assertTrue(result,result.contains("均分 70.00") && result.contains("加权 80.00"))
        assertTrue(result,"不及格 1" in result && "重修 1" in result && "非百分制或缺分 1" in result)
        assertFalse("不可外发" in result || "丁" in result || "甲" in result)
    }

    @Test fun cannotBroadenAnIndividualLookupThroughAnalysisArguments() {
        val records = data(score("高等数学","86"),score("大学英语","42"))
        val broad = summary.copy(all=true,operation="trend",text="所有成绩")
        assertNull(gradeAnalysis(records,"我的数学成绩是多少？",broad))
        val math = gradeAnalysis(records,"我的数学成绩趋势",broad)!!.output()
        assertTrue(math,"86.00" in math && "42" !in math && "英语" !in math)
        assertTrue(gradeAnalysis(records,"高数平均分",broad.copy(course="英语"))!!.rows.isEmpty())
        assertTrue(gradeAnalysis(records,"物理平均分是多少",broad)!!.rows.isEmpty())
        assertTrue(gradeAnalysis(records,"遗传学平均分是多少",broad)!!.rows.isEmpty())
        assertTrue(gradeAnalysis(records,"为什么我的遗传学成绩下降了",broad.copy(course="数学"))!!.rows.isEmpty())
    }

    @Test fun filtersModelSelectedSemesterAndReportsEvidenceWithoutInferringRank() {
        val records = data(score("线性代数","90",term="2025春"),score("测试课程","100",counts="否"),
            score("高等数学","60","3"),score("大学英语","80","1"))
        val result = gradeAnalysis(records,"为什么我的排名突然下降了",summary.copy(term="2025秋"))!!.output()
        assertTrue(result,"2025秋" in result && "加权 65.00" in result && "高等数学" in result)
        assertTrue(result,"线性代数" !in result && "测试课程" !in result && "推断排名" in result)
        assertTrue(gradeAnalysis(records,"为什么我的排名下降了",summary.copy(term="2024春"))!!.rows.isEmpty())
    }

    @Test fun comparesOnlyRequestedTermsAndKeepsTermOrder() {
        val records = data(score("高等数学","75",term="2025秋"),score("高等数学","80",term="2025春"),
            score("高等数学","93",term="2024秋"),score("大学英语","97",term="2025春"))
        val result = gradeAnalysis(records,"比较2025年春季和2025秋的高数成绩",
            summary.copy(operation="compare",course="高数"))!!
        assertEquals(listOf("2025春","2025秋"),result.rows.map { it.title })
        assertTrue(result.output(),"-5.00" in result.output() && "97" !in result.output())
    }

    @Test fun doesNotInventAWeightedMeanOrAGradeForMissingMarks() {
        val records = data(score("未出","待公布"),score("等级","优秀"),score("学分缺失","85",""))
        val result = gradeAnalysis(records,"课程学分加权平均分",summary.copy(operation="weighted_average"))!!.output()
        assertTrue(result,"加权 无可用数据" in result && "非百分制或缺分 2" in result && "NaN" !in result)
    }

    @Test fun groupsAutumnThroughSummerByAcademicYear() {
        val records = data(score("课程甲","65",term="2024秋"),score("课程乙","85",term="2025春"),
            score("课程丙","90",term="2025秋"))
        val result = gradeAnalysis(records,"分学年统计课程成绩",summary.copy(scope="year"))!!
        assertEquals(listOf("2024–2025学年","2025–2026学年"),result.rows.map { it.title })
        assertTrue("均分 75.00" in result.rows.first().details)
    }

    @Test fun countDoesNotSendMarksOrNamesAndMidtermsAreOptIn() {
        val records = data(score("甲","98"),score("乙","不及格"),score("甲","45",kind="期中"))
        val counts = gradeAnalysis(records,"我挂科几门",summary.copy(operation="count"))!!.output()
        assertTrue(counts,"不及格 1 次" in counts && "甲" !in counts && "98" !in counts && "45" !in counts)
        val midterm = gradeAnalysis(records,"统计期中成绩均分",summary.copy(operation="average"))!!.output()
        assertTrue(midterm,"均分 45.00" in midterm && "98" !in midterm)
    }

    @Test fun contributionsAreWeightedAgainstPreviousGroupAndBounded() {
        val records = data(score("基准","80",term="2025春"),score("甲","50","2"),
            score("乙","100","1"),score("丙","79","1"))
        val result = gradeAnalysis(records,"分析排名下降的原因",summary.copy(operation="compare"))!!.rows.last().details
        assertTrue(result,"甲 -15.00" in result && "乙 5.00" in result && "丙" !in result)
    }

    @Test fun comparesOnlyUnambiguousRepeatCourses() {
        val records = data(score("甲","70",term="2025春"),score("甲","85"),
            score("乙","49",term="2025春"),score("乙","80"),score("乙","90",attempt="重修"))
        val result = gradeAnalysis(records,"哪门课程变化最大",summary.copy(operation="compare"))!!.rows.last().details
        assertTrue(result,"甲 15.00" in result && "乙" !in result && "不可外发" !in result)
    }
}
