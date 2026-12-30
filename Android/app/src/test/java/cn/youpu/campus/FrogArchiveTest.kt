package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class FrogArchiveTest {
    @Test fun pathsAndMarkdownRespectExportBoundary() {
        assertEquals("原件",archiveName(".."))
        assertFalse(archiveName("../a\\b.txt").any { it == '/' || it == '\\' })
        val item = ExportItem.Growth(GrowthRecord(title="实习记录",proof="证明.pdf",hash="hidden-hash"))
        val body = privateText(listOf(item)) { null }
        assertTrue(body.contains("实习记录"))
        assertTrue(body.contains("证明.pdf"))
        assertFalse(body.contains("hidden-hash"))
    }
}
