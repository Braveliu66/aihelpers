package cn.youpu.admin

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResourcesTest {
    private fun sample() = JSONObject("""{"sampled_at":1704067200,"scope":"container","cpu_percent":12.5,
        "memory_used_bytes":1610612736,"memory_total_bytes":4294967296,
        "disk_used_bytes":2147483648,"disk_total_bytes":8589934592,"api_memory_bytes":52428800,
        "uptime_seconds":90120,"pool_size":8,"pool_idle":3}""")

    @Test fun resourceEntryRequiresLiveSuperAdmin() {
        val granted = Queue().update(JSONObject("""{"role":"super_admin","items":[]}"""))
        assertTrue(granted.canViewResources(true))
        assertFalse(granted.canViewResources(false))
        assertFalse(granted.update(JSONObject("""{"role":"admin","items":[]}""")).canViewResources(true))
        assertFalse(granted.update(JSONObject("""{"items":[]}""")).canViewResources(true))
    }

    @Test fun snapshotUsesServerTimeAndShowsTheActualPoolNotItsLimit() {
        val s = ResourceSnapshot(sample())
        assertEquals("01-01 08:00:00", s.sampledAt)
        assertTrue(s.container)
        assertEquals(12.5, s.cpu)
        assertEquals(37.5, s.memory?.percent)
        assertEquals("1.5 GiB / 4.0 GiB", s.memory?.label)
        assertEquals(25.0, s.disk?.percent)
        assertEquals("50.0 MiB", s.apiMemory)
        assertEquals("1 天 1 小时", s.uptime)
        assertEquals("使用 5 · 空闲 3", s.pool)
    }

    @Test fun missingOrInvalidReadingsAreNotTreatedAsZero() {
        val partial = sample().put("scope","host").put("cpu_percent", JSONObject.NULL)
            .put("memory_total_bytes",0).put("disk_used_bytes",-1)
            .put("pool_idle",9).put("uptime_seconds",0)
        partial.remove("api_memory_bytes")
        val s = ResourceSnapshot(partial)
        assertFalse(s.container)
        assertNull(s.cpu)
        assertNull(s.memory)
        assertNull(s.disk)
        assertNull(s.pool)
        assertNull(s.apiMemory)
        assertEquals("0 秒", s.uptime)
        assertEquals(0.0, ResourceSnapshot(sample().put("cpu_percent",0)).cpu)
        assertThrows(IllegalArgumentException::class.java) { ResourceSnapshot(sample().put("scope","unknown")) }
    }
}
