package cn.youpu.campus

import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantRenderTest {
    @Test fun attachmentLimitIsInBytesAndOnlyAcceptsNonemptyUtf8() {
        assertEquals("问小懂",readChatAttachment("\uFEFF问小懂".byteInputStream()))
        assertEquals(65536,readChatAttachment("a".repeat(65536).byteInputStream()).length)
        for (input in listOf("一".repeat(22000).toByteArray(),byteArrayOf(65,0),byteArrayOf(-1),byteArrayOf(32))) {
            assertTrue(runCatching { readChatAttachment(input.inputStream()) }.isFailure)
        }
    }

    @Test fun formulasStayLocalAndDoNotConsumeCurrencyOrUnknownCommands() {
        assertEquals("πr² + √(x₁)",formulaText("\\pi r^{2} + \\sqrt{x_1}"))
        assertEquals("(a+b) / (c)",formulaText("\\frac{a+b}{c}"))
        assertEquals("\\custom{a}",formulaText("\\custom{a}"))
        assertEquals(listOf("x^2"),inlineFormula.findAll("预算 \$12 到 \$30，面积 \$x^2\$。").map { it.groupValues[1] }.toList())
        assertNull(inlineFormula.find("\$\$x^2\$\$"))
    }

    @Test fun streamedMarkdownUsesTheSameBlocksAsHistory() {
        val text = "## 进展\n\n**高数**提升了\n\n- 微积分\n- 代数\n\n|课|分|\n|---|---|\n|英语|88|\n\n~~~kt\nval x = 3"
        val partial = replyBlocks(text)
        assertTrue(partial[0] is Heading)
        assertTrue(partial[1].firstChild is StrongEmphasis)
        assertTrue(partial[2] is BulletList)
        assertTrue(partial[3] is TableBlock)
        val completed = replyBlocks("$text\n~~~")
        assertEquals((partial.last() as FencedCodeBlock).literal,(completed.last() as FencedCodeBlock).literal)
    }

    @Test fun diagramsAreSmallAndDoNotInterpretCode() {
        assertEquals(listOf("读题","列式","验算"),flowSteps("flow","读题\n列式\n验算\n"))
        assertNull(flowSteps("kt","val a = 2\nreturn a"))
        assertNull(flowSteps("flow","只有一步"))
        assertNull(flowSteps("flow","a\n".repeat(100)))
    }

    @Test fun picturesRequireAnExplicitPublicDestination() {
        assertTrue(replyImageUrl("https://example.org/map.png"))
        for (url in listOf("file:///data/a","http://example.org/a","https://a@example.org/a",
            "https://localhost/a","https://127.0.0.1/a","https://[::1]/a","https://intranet/a","https://example.org:444/a"))
            assertFalse(url,replyImageUrl(url))
    }

    @Test fun graphicUsesOnlyVerifiedPointsAndNeverInventsMissingRanks() {
        fun row(term: String, rank: Int) = JSONObject("""{"scope":"semester","data":{"from":"$term","rank":[$rank,120],"average_text":"85.40"}}""")
        val rows = listOf(row("2025秋季",7),row("2024秋季",25),row("2025春季",0))
        val chart = gpaOverview(rows,"排名变化",null,emptyList()).chart!!
        assertEquals(listOf("2024秋季","2025春季","2025秋季"),chart.points.map { it.label })
        assertEquals(listOf(25,null,7),chart.points.map { it.rank })
        assertEquals("85.4",chart.points.first().average)
        assertNull(gpaOverview(rows,"排名变化",null,listOf("2025秋季")).chart)
        assertNull(gpaOverview(rows,"排名变化",null,listOf("2023秋季")).chart)
    }
}
