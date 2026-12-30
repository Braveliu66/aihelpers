package cn.youpu.admin

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResourcesTest {
    @Test fun chartUsesRealTimesAndNeverBridgesMissingSamples() {
        val chart = Trend(1000, MonitorRange.LIVE, listOf(
            399L to 10.0, 400L to 0.0, 415L to 12.5, 430L to null,
            445L to 28.0, 985L to 1.0, 1000L to 2.0, 1015L to 27.0))
        assertEquals(listOf(2,1,2), chart.segments.map { it.size })
        assertEquals(0.0, chart.segments.first().first().second, 0.0)
        assertEquals(0f, chart.x(400), 0f)
        assertEquals(0.5f, chart.x(700), 0f)
        assertEquals(1f, chart.x(1000), 0f)
        assertEquals(28.0, chart.peak)
        assertNull(Trend(1000, MonitorRange.LIVE, listOf(1000L to null)).peak)
    }

    private fun overview() = JSONObject("""{
        "sampled_at":1704067200,"range":"day","step_seconds":300,
        "host":{"sampled_at":1704067185,"cpu_percent":100,"memory_used_bytes":1024,
        "memory_total_bytes":4096,"uptime_seconds":3601,"rx_bps":3072,"tx_bps":null,
        "drives":[{"name":"C:","used_bytes":100,"total_bytes":500}]},
        "containers_at":1704067170,"containers":[{"name":"appa","state":"running",
        "cpu_percent":160.5,"memory_bytes":2048,"restarts":2}],
        "service":{"cpu_percent":135.7,"memory_bytes":512,"pool_size":8,"pool_idle":3},
        "history":[{"at":1704066900,"host_cpu":75,"docker_cpu":150,"pool_used":4.5},
            {"at":1704067200,"host_cpu":103,"docker_cpu":140,"pool_used":5}]
    }""")

    @Test fun distinctHostDockerAndServiceUnits() {
        val page=ResourceOverview(overview(), MonitorRange.DAY)
        val host=page.host!!
        assertEquals(25.0, host.memory?.percent)
        assertEquals("3.0 KiB/s", host.rx)
        assertNull(host.tx)
        assertEquals("C:", host.drives.single().first)
        assertEquals(20.0, host.drives.single().second?.percent)
        assertEquals("160.5%", page.containers.single().cpu)
        assertEquals("135.7%", page.service?.cpu)
        assertEquals("使用 5 · 空闲 3", page.service?.pool)
        assertEquals(75.0, page.chart(Metric.HOST_CPU).peak)
        assertEquals(150.0, page.chart(Metric.DOCKER_CPU).peak)
        assertEquals(4.5, page.chart(Metric.POOL).segments.first().first().second, 0.0)
        assertThrows(IllegalArgumentException::class.java) { ResourceOverview(overview(),MonitorRange.WEEK) }
    }

    @Test fun stoppedCollectorClearsCurrentValuesButKeepsHistory() {
        val page=ResourceOverview(overview().put("sampled_at",1704067320), MonitorRange.DAY)
        assertNull(page.host)
        assertTrue(page.containers.isEmpty())
        assertNotNull(page.service)
        assertNotNull(page.chart(Metric.HOST_CPU).peak)
    }

    @Test fun windowsClockMayLeadTheApiByFiveSeconds() {
        val row=overview().put("containers_at",1704067205)
        row.getJSONObject("host").put("sampled_at",1704067205)
        val page=ResourceOverview(row,MonitorRange.DAY)
        assertNotNull(page.host)
        assertEquals(1,page.containers.size)
        row.getJSONObject("host").put("sampled_at",1704067206)
        assertNull(ResourceOverview(row,MonitorRange.DAY).host)
    }

    @Test fun onlyLiveDockerCurvesBridgeTheExpectedFifteenSecondHole() {
        val row=overview().put("range","live").put("step_seconds",15)
        val history=org.json.JSONArray()
        listOf(95,80,65,20).forEach { offset ->
            val point=JSONObject().put("at",1704067200-offset)
            if (offset!=80) point.put("docker_cpu",15.0).put("docker_memory",2048).put("host_cpu",32.0)
            history.put(point)
        }
        val page=ResourceOverview(row.put("history",history),MonitorRange.LIVE)
        for (metric in listOf(Metric.DOCKER_CPU,Metric.DOCKER_MEMORY)) {
            assertEquals(listOf(2,1),page.chart(metric).segments.map { it.size })
        }
        assertEquals(listOf(1,1,1),page.chart(Metric.HOST_CPU).segments.map { it.size })
    }

    @Test fun onlyNotFoundFallsBackToPreviousApi() {
        val paths=mutableListOf<String>()
        val payload = runBlocking {
            loadResources(MonitorRange.LIVE) {
                paths += it
                if (it!="resources") throw ResponseError(404)
                sample()
            }
        }
        assertTrue(payload is ResourceSnapshot)
        assertEquals(listOf("resources/overview?range=live","resources"), paths)
        for (status in listOf(401,403,503)) {
            paths.clear()
            val error=assertThrows(ResponseError::class.java) {
                runBlocking { loadResources(MonitorRange.DAY) { paths+=it; throw ResponseError(status) } }
            }
            assertEquals(status,error.status)
            assertEquals(listOf("resources/overview?range=day"), paths)
        }
    }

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
