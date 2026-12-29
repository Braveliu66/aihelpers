package cn.youpu.admin

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ReportsTest {
    private val id = UUID.randomUUID().toString()
    private fun row(kind: String) = JSONObject("""{"kind":"$kind","id":"$id","version":"v1","reason":"不实",
        "title":"举报","created":100,"state":"pending"}""")

    @Test fun friendshipAppealsRequireCurrentEvidenceAndPublicReply() {
        val row = row("friendship").put("state","appeal").put("evidence","举证内容")
            .put("appeal","补充说明").put("reply","此前答复")
        val report = Report(row)
        assertTrue(report.isAppeal)
        assertNull(report.evidence)
        assertEquals("reports?kind=friendship&id=$id", report.detailPath())
        assertThrows(IllegalArgumentException::class.java) { report.resolution("已复查", "公开回复") }
        val current = report.detail(JSONObject().append("items", row))
        assertEquals("举证内容", current.evidence)
        assertEquals("补充说明", current.appeal)
        assertEquals("此前答复", current.reply)
        for (reply in listOf("", " \n", "字".repeat(151), "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java) { current.resolution("已核实", reply) }
        }
        val body = current.resolution(" 已核实 ", " 已复查 ")
        assertEquals("已复查", body.getString("reply"))
        assertEquals("已核实", body.getString("reason"))
        assertFalse(body.has("evidence"))
        assertEquals(409, assertThrows(ResponseError::class.java) {
            report.detail(JSONObject().append("items", row.put("version","v2")))
        }.status)
        assertEquals(409, assertThrows(ResponseError::class.java) {
            report.detail(JSONObject("""{"items":[]}"""))
        }.status)
    }

    @Test fun reportsKeepPostRemovalSeparateFromResolution() {
        assertEquals("reports?page=1", reportsPath("", 1))
        for (kind in listOf("event","team","experience","share","market","friendship","errand")) {
            assertEquals("reports?page=2&kind=$kind", reportsPath(kind, 2))
        }
        val errand = Report(row("errand").put("post", row("errand").put("summary", "代购")))
        assertEquals("任务委托", reportKinds[errand.item.kind])
        assertEquals("任务委托", postKinds[errand.post?.item?.kind])
        assertFalse(errand.resolution("已处理", "").has("reply"))
        assertThrows(IllegalArgumentException::class.java) { reportsPath("profile", 2) }
        val post = row("story").put("id", UUID.randomUUID().toString()).put("summary","经验分享")
        val report = Report(row("experience").put("post",post))
        assertEquals(post.getString("id"), report.post?.item?.id)
        val body = report.resolution("已核实", "")
        assertEquals(setOf("kind","id","version","reason"), body.keys().asSequence().toSet())
        assertEquals(id, body.getString("id"))
        assertEquals("v1", body.getString("version"))
        assertThrows(IllegalArgumentException::class.java) { report.resolution("  ", "") }
        assertNull(Report(row("share").put("post", JSONObject.NULL)).post)
    }
}
