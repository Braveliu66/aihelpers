package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class KnowledgeTest {
    @Test fun directoryNeverContainsExtractedTextOrDeviceState() {
        val item = KnowledgeItem(kind = "file", title = "课件", fileName = "讲义.pdf", size = 456,
            sha256 = "a".repeat(64), revision = 12, local = true, snippet = "只在设备", page = 7)
        val wire = item.change()
        assertEquals(12L, wire.getLong("base"))
        assertFalse(wire.toString().contains("只在设备"))
        assertEquals(setOf("kind","title","note","url","tags","favorite","deleted","base","size","sha256","fileName"),
            wire.keys().asSequence().toSet())
        val synced = knowledgeItem(wire.removeBase(item.id, 13))
        assertFalse(synced.local)
        assertEquals(item.fileName, synced.fileName)
    }

    private fun org.json.JSONObject.removeBase(id: String, revision: Long) = apply {
        remove("base")
        put("id", id).put("revision", revision).put("hasFile", false)
    }

    @Test fun chineseAndLatinSearchLocatesTheCorrectPage() {
        val doc = KnowledgeItem(title = "周二", tags = "数学")
        val query = searchTerms(" 数学  矩阵   riSk  ")
        val match = doc.match(query, "导论\u000c矩阵 Risk 模型")!!
        assertEquals(2, match.page)
        assertTrue(match.snippet.contains("矩阵"))
        assertNull(doc.match(query, "只有数学"))
        assertTrue("矩阵" in grams("协方差矩阵").toSet())
        assertTrue("矩" in grams("协方差矩阵").toSet())
    }

    @Test fun conflictPreservesEditsAndDeleteIntentionWithoutResurrecting() {
        val saved = KnowledgeItem(title = "旧版", revision = 12)
        val mine = saved.copy(note = "离线笔记")
        assertFalse(mine.needsCopy(mine.copy(revision = 13)))
        assertFalse(mine.needsCopy(saved))
        assertTrue(mine.needsCopy(saved.copy(deleted = true, revision = 13)))
        assertTrue(saved.copy(deleted = true).needsCopy(mine.copy(revision = 13)))
    }

    @Test fun unsafeLinksAreRejectedBeforeSaving() {
        for (link in listOf("javascript:alert(1)", "file:///tmp/data", "https://", "https://a:b@host/", "https://example.org:65536/")) {
            assertThrows(LibraryProblem::class.java) {
                KnowledgeItem(kind = "link", title = "书签", url = link).checked()
            }
        }
        KnowledgeItem(kind = "link", title = "书签", url = "https://example.org/课程?q=1").checked()
    }
}
