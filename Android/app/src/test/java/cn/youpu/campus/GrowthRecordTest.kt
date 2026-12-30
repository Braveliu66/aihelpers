package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class GrowthRecordTest {
    @Test fun proofIsNeverIncludedAndSelectionCanBeRevoked() {
        val record = GrowthRecord(title="校级奖项",role="队长",proof="private.jpg",hash="private-hash")
        assertEquals(record,GrowthRecord.decode(record.encode()))
        assertEquals("",growthMaterial(listOf(record)))
        val text = growthMaterial(listOf(record.copy(allow=true)))
        assertTrue(text.contains("队长"))
        assertTrue(text.contains("未核验"))
        assertFalse(text.contains("private"))
    }
}
