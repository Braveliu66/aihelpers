package cn.youpu.admin

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class FeedbackTest {
    @Test fun feedbackPagesMarkOnlyVisibleUnreadIds() {
        val newest = UUID.randomUUID().toString()
        val oldest = UUID.randomUUID().toString()
        fun row(id: String, unread: Boolean) = """{"id":"$id","category":"bug","content":"课表未更新",
            "platform":"android","version":"0.28","created":100,"unread":$unread}"""
        val page = FeedbackPage(JSONObject("""{"items":[${row(newest, true)},${row(oldest, false)}],"hasMore":true}"""))
        assertEquals(oldest, page.next)
        assertEquals("课表未更新", page.items.first().content)
        val body = page.readPayload()!!
        assertEquals(1, body.length())
        assertEquals(1, body.getJSONArray("ids").length())
        assertEquals(newest, body.getJSONArray("ids").getString(0))
        val last = FeedbackPage(JSONObject("""{"items":[${row(oldest, false)}],"hasMore":false}"""))
        assertNull(last.next)
        assertNull(last.readPayload())
    }
}
