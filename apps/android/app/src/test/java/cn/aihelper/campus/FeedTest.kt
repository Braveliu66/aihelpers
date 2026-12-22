package cn.aihelper.campus

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class FeedTest {
    @Test fun privateHostsOnly() {
        listOf("127.0.0.1", "192.168.0.1", "10.0.0.1", "172.31.255.254").forEach {
            assertTrue(isLocalHost(it))
        }
        listOf("8.8.8.8", "10.0.0.300", "localhost", "172.32.1.2", "10.0.0.1@outside.example").forEach {
            assertFalse(isLocalHost(it))
        }
    }

    @Test fun onlyOfficialArticlesOpen() {
        assertTrue(isArticle("https://today.hitwh.edu.cn/2026/1022/c1024a123/page.htm"))
        assertFalse(isArticle("https://today.hitwh.edu.cn.fake.example/2026/1022/c1024a123/page.htm"))
        assertFalse(isArticle("javascript:alert(1)"))
    }

    @Test fun matchesContract() {
        val feed = Gson().fromJson(java.io.File("../../../contracts/openapi/feed.json").readText(), Feed::class.java)
        assertEquals("通知示例", feed.notices.items.single().title)
        assertEquals("disabled", feed.lectures.status)
        assertEquals("2026-10-22", feed.notices.items.single().published_on)
    }
}
