package cn.youpu.campus

import org.junit.Assert.*
import org.junit.Test

class MessageTest {
    @Test fun midnightAndDaytime() {
        assertTrue(quietWindow(1, 1320, 420))
        assertFalse(quietWindow(420, 1320, 420))
        assertTrue(quietWindow(601, 600, 610))
        assertFalse(quietWindow(10, 600, 600))
    }
    @Test fun mergeDoesNotResurrectDeletedOrRead() {
        val msg = AppMessage("notice:77","system","标题","正文","")
        val marked = msg.act("mark")
        assertTrue(marked.read)
        assertEquals(setOf("mark"),marked.pending)
        assertEquals(setOf("read"),marked.act("read").pending)
        val read = msg.act("read")
        assertTrue(read.merge(msg).read)
        assertFalse(read.merge(msg).favorite)
        val saved = read.act("favorite").merge(msg)
        assertTrue(saved.favorite)
        val removed = saved.act("delete").merge(msg)
        assertTrue(removed.deleted)
        assertEquals("",removed.body)
        assertEquals("",removed.title)
        assertEquals(removed,AppMessage.parse(removed.json()))
        assertFalse(msg.expired(msg.time + 89L * 86400000))
        assertTrue(msg.expired(msg.time + 91L * 86400000))
        assertFalse(saved.expired(msg.time + 400L * 86400000))
    }
    @Test fun localContentStaysLocal() {
        fun sample(type:String) = AppMessage("id",type,"title","body","target")
        assertFalse(sample("task").shared)
        assertFalse(sample("ai").shared)
        assertTrue(sample("exam").shared)
        assertTrue(sample("notice").shared)
        assertEquals(64,sample("market").key.length)
        assertNotEquals(sample("market").key,sample("exam").key)
    }
}
