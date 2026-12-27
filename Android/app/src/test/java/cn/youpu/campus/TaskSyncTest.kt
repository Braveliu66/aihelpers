package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskSyncTest {
    @Test fun activeSyncRecoversWhenServerCursorResets() {
        val state = JSONObject().put("after", 10L)
        val local = listOf(item("旧"), item("遗漏").put("id", "b"))
        mergeTaskPage(state, emptyList(), listOf(remote(local.first(), 9), remote(local.last(), 10)))
        mergeTaskPage(state, local, listOf(remote(local.first(), 1)), reset = true)
        assertEquals(1L, state.getJSONObject("base").getJSONObject("a").getLong("rev"))
        assertEquals(listOf(local.last()), taskQueue(state, local))
    }

    @Test fun olderBackupDoesNotSilentlyReplaceConfirmedContent() {
        val state = JSONObject().put("after", 10L)
        val local = listOf(item("新"))
        mergeTaskPage(state, emptyList(), listOf(remote(local.first(), 10)))
        assertTrue(mergeTaskPage(state, local, listOf(remote(item("旧"), 1)), reset = true).isEmpty())
        assertEquals("旧", state.getJSONObject("conflicts").getJSONObject("a").getString("title"))
    }

    private fun item(title: String) = JSONObject().put("title", title).put("id", "a")
    private fun remote(doc: JSONObject, rev: Long) = JSONObject().put("rev", rev).put("doc", doc)
    @Test fun reenableReconcilesEveryPageBeforeUploadingMissingItems() {
        val state = JSONObject().put("after", 9).put("uploaded", JSONObject().put("file", true))
        val old = item("旧")
        val missing = item("本机").put("id", "b")
        val deleted = item("已删除").put("id", "c")
        val local = listOf(old, missing, deleted)
        mergeTaskPage(state, emptyList(), local.mapIndexed { i, doc -> remote(doc, i + 7L) })
        beginTaskRecheck(state)
        assertEquals(0L, state.getLong("after"))
        assertFalse(state.has("uploaded"))
        val first = listOf(remote(item("新"), 8))
        val changed = mergeTaskPage(state, local, first, more = true)
        assertEquals("新", changed.single().getString("title"))
        assertTrue(taskQueue(state, listOf(missing)).isEmpty())
        val restored = JSONObject(state.toString())
        val tombstone = JSONObject().put("id","c").put("purged",true)
        val applied = mergeTaskPage(restored, local, listOf(remote(tombstone, 9)))
        assertTrue(applied.single().getBoolean("purged"))
        assertEquals(listOf(missing), taskQueue(restored, changed + missing + applied))
        assertFalse(restored.has("rechecking"))
    }

    @Test fun recheckEmptyServerKeepsLocalDeletionsAndQueuesConfirmedItems() {
        val state = JSONObject()
        val deleted = JSONObject().put("id","b").put("purged",true)
        val local = listOf(item("本机"), deleted)
        mergeTaskPage(state, emptyList(), listOf(remote(local.first(), 1), remote(deleted, 2)))
        beginTaskRecheck(state)
        mergeTaskPage(state, local, emptyList())
        assertEquals(listOf(local.first()), taskQueue(state, local))
    }

    @Test fun recheckDoesNotResurrectPurgedTasksOrOverwriteConcurrentEdits() {
        val state = JSONObject()
        val deleted = JSONObject().put("id","b").put("purged",true)
        mergeTaskPage(state, emptyList(), listOf(remote(item("旧"), 5), remote(deleted, 6)))
        beginTaskRecheck(state)
        val local = listOf(item("本机"), deleted)
        val server = listOf(remote(item("网页"), 1), remote(item("旧副本").put("id","b"), 2))
        assertTrue(mergeTaskPage(state, local, server).isEmpty())
        assertEquals(2, state.getJSONObject("conflicts").length())
        assertTrue(taskQueue(state, local).isEmpty())
    }

    @Test fun mergePreservesEditsAndConflictsAcrossPages() {
        val state = JSONObject()
        val first = remote(item("旧"), 1)
        assertEquals("旧", mergeTaskPage(state, emptyList(), listOf(first)).single().getString("title"))
        val local = item("手机修改")
        val concurrent = remote(item("网页修改"), 2)
        assertTrue(mergeTaskPage(state, listOf(local), listOf(concurrent)).isEmpty())
        assertEquals("网页修改", state.getJSONObject("conflicts").getJSONObject("a").getString("title"))
        assertTrue(taskQueue(state, listOf(local)).isEmpty())
        assertTrue(mergeTaskPage(state, listOf(local), listOf(first)).isEmpty())
        assertEquals(2L, state.getJSONObject("base").getJSONObject("a").getLong("rev"))
    }
    @Test fun safeMergeKeepsBothChangesPending() {
        val state = JSONObject()
        mergeTaskPage(state, emptyList(), listOf(remote(item("资料"), 1)))
        val merged = mergeTaskPage(state, listOf(item("资料").put("star", true)), listOf(remote(item("论文"), 2))).single()
        assertEquals("论文", merged.getString("title"))
        assertTrue(merged.getBoolean("star"))
        assertEquals(merged, taskQueue(state, listOf(merged)).single())
    }
    @Test fun remindersHonorOverrides() {
        assertEquals(listOf(30,0), taskLeads(JSONObject(), listOf(30)))
        assertEquals(emptyList<Int>(), taskLeads(JSONObject().put("alerts", JSONArray()), listOf(30)))
        val doc = JSONObject().put("alerts", JSONArray(listOf(60,15,15,-1)))
        assertEquals(listOf(60,15), taskLeads(doc, listOf(30)))
    }
    @Test fun simultaneousOppositeLinksAreIsolated() {
        val state = JSONObject()
        val local = item("手机").put("parents",JSONArray(listOf("b")))
        val cloud = item("网页").put("id","b").put("parents",JSONArray(listOf("a")))
        val unrelated = item("无关").put("id","c")
        val applied = mergeTaskPage(state,listOf(local),listOf(remote(cloud,1),remote(unrelated,2)))
        assertFalse(taskCycle(applied + local))
        assertTrue(applied.contains(unrelated))
        assertTrue(state.getJSONObject("conflicts").has("b"))
    }

    private fun withFile(id: String) = item("资料").put("id",id)
        .put("attachments",JSONArray().put(JSONObject().put("hash","file")))

    @Test fun movingLastFileReferenceQueuesAnotherUploadAfterReconnect() {
        val a = withFile("a")
        val b = withFile("b")
        val state = JSONObject().put("base",JSONObject().put("a",remote(a,1)))
        assertEquals(mapOf("file" to 1L), pendingTaskUploads(state,listOf(a)))
        state.put("uploaded",JSONObject().put("file",1L))
        assertTrue(pendingTaskUploads(state,listOf(a)).isEmpty())

        // Removing A's reference first deletes the blob before B is acknowledged.
        val local = listOf(item("资料"),b)
        val base = state.getJSONObject("base").put("a",remote(local.first(),2))
        assertTrue(pendingTaskUploads(state,local).isEmpty())
        base.put("b",remote(b,3))
        assertEquals(mapOf("file" to 3L), pendingTaskUploads(state,local))
    }

    @Test fun remoteRemovalAndReattachmentCanBeCollapsedIntoOneChange() {
        val local = listOf(withFile("a"))
        val state = JSONObject().put("uploaded",JSONObject().put("file",1L))
        mergeTaskPage(state,local,listOf(remote(withFile("a"),1)))
        // A second device removed the file at revision 2 and reattached it at 3.
        assertTrue(mergeTaskPage(state,local,listOf(remote(withFile("a"),3))).isEmpty())
        assertEquals(mapOf("file" to 3L), pendingTaskUploads(state,local))
    }

    @Test fun sharedFileIsConfirmedOnceAndLegacyBooleanDoesNotHideMissingBlob() {
        val local = listOf(withFile("b"),withFile("a"))
        val state = JSONObject().put("uploaded",JSONObject().put("file",true))
        mergeTaskPage(state,local,listOf(remote(local.last(),1),remote(local.first(),2)))
        assertEquals(mapOf("file" to 1L), pendingTaskUploads(state,local))
        state.getJSONObject("uploaded").put("file",1L)
        assertTrue(pendingTaskUploads(state,local.reversed()).isEmpty())
    }
}
