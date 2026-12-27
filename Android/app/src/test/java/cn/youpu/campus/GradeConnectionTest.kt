package cn.youpu.campus

import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class GradeConnectionTest {
    private val saved = JSONObject().put("items",JSONArray().put(JSONObject().put("checkedAt","2026-10-01T00:00:00Z")))
        .put("savedDay","2026-10-01")

    @Test fun authorizedGpaQuestionUsesOnlyThisAccountsSnapshotAndOneModelAnswer() = runBlocking {
        val question = "我的学分绩多少"
        val day = java.time.LocalDate.parse("2026-12-28")
        val data = JSONObject("""{"items":[{"scope":"cumulative","checkedAt":"2026-10-01T00:00:00Z",
            "data":{"average_text":"83.5","rank":[12,100]}}]}""")
        val body = assistantBody(AssistantConfig(DEEPSEEK,FLASH,"test-key"),emptyList(),question,Thinking.AUTO,false)
        var modelCalls = 0
        var authorized = false
        val answer = chatWithTools(body,question,day,null,{ payload ->
            modelCalls++
            val messages = payload.getJSONArray("messages").toString()
            assertTrue("83.5" in messages && "未核实最新" in messages && "2026-10-01" in messages)
            ModelReply(Answer("上次记录为 83.5"),emptyList())
        },prepare = { authorized = it.single().source == CampusSource.GPA },fastSources = setOf(CampusSource.GPA)) { query ->
            assertTrue(authorized)
            val local = academicSnapshot(data,question,true) { error("unexpected gateway fetch") }
            val result = academicAnswer(query.source,local.data,question,day.atStartOfDay(),false,query=query)
            result.copy(heading = local.notice + " · " + result.heading)
        }
        assertEquals(1,modelCalls)
        assertTrue("本机记录" in answer.detail)
    }

    @Test fun cachedGradesWinWithoutContactingGatewayEvenWhenOverdue() = runBlocking {
        val result = academicSnapshot(saved,"我的学分绩是多少",true) { error("should read this account's local record") }
        assertSame(saved,result.data)
        assertTrue(result.notice.contains("本机"))
        assertTrue(result.notice.contains("未核实最新"))
    }

    @Test fun priorRoomBatchAndExamRecordsAreAvailableWithoutGateway() = runBlocking {
        val rooms = JSONObject().put("batch",JSONObject().put("term","2026秋").put("rooms",JSONArray().put(JSONObject())))
        for (local in listOf(rooms,saved)) {
            val result = academicSnapshot(local,"今天有哪些安排",true) { error("unnecessary network request") }
            assertSame(local,result.data)
            assertTrue(result.notice.contains("本机"))
        }
    }

    @Test fun explicitRefreshCanUseOldCopyOnlyOnTransientFailure() = runBlocking {
        val offline = academicSnapshot(saved,"刷新我的学分绩",false) { throw EOFException() }
        assertSame(saved,offline.data)
        assertTrue(offline.notice.contains("未核实最新"))
        val fresh = JSONObject()
        assertSame(fresh,academicSnapshot(saved,"查最新成绩",true) { fresh }.data)
        for (failure in listOf(ApiError(401),ApiError(403),SSLPeerUnverifiedException("host"),CancellationException())) {
            assertSame(failure,runCatching { academicSnapshot(saved,"刷新",false) { throw failure } }.exceptionOrNull())
        }
    }

    @Test fun missingOrEmptyLocalRecordNeedsAnActualRead() = runBlocking {
        val historyOnly = JSONObject().put("savedCumulative",JSONArray().put(JSONObject()))
        assertSame(saved,academicSnapshot(historyOnly,"我的学分绩多少",false) { saved }.data)
        assertSame(historyOnly,academicSnapshot(historyOnly,"查看累计历史",true) { error("history is available") }.data)
        for (local in listOf(null,JSONObject().put("items",JSONArray()))) {
            assertSame(saved,academicSnapshot(local,"成绩",false) { saved }.data)
            val failure = EOFException()
            assertSame(failure,runCatching { academicSnapshot(local,"查成绩",true) { throw failure } }.exceptionOrNull())
        }
    }

    @Test fun pairedGatewayClosedDuringHandshakeThenRecovered() = runBlocking {
        var attempts = 0
        val snapshot = readSchoolSnapshot("gpa") {
            attempts++
            if (attempts == 1) throw SSLHandshakeException("connection closed").apply { initCause(EOFException()) }
            "available"
        }
        assertEquals("available",snapshot)
        assertEquals(2,attempts)
    }

    @Test fun persistentConnectionFailureStopsAfterOneRetry() = runBlocking {
        var attempts = 0
        val result = runCatching { readSchoolSnapshot("scores") {
            attempts++
            throw SocketException("reset")
        } }
        assertTrue(result.exceptionOrNull() is SocketException)
        assertEquals(2,attempts)
    }

    @Test fun noRetryOnAuthTrustCancellationOrUnrelatedSection() = runBlocking {
        for (error in listOf(ApiError(401),ApiError(403),ApiError(429),IOException("local"),
            SSLPeerUnverifiedException("host"),SSLHandshakeException("bad chain").apply {
                initCause(CertificateException("expired"))
            },CancellationException())) {
            var calls = 0
            assertSame(error,runCatching { readSchoolSnapshot("gpa") { calls++; throw error } }.exceptionOrNull())
            assertEquals(1,calls)
        }
        var otherCalls = 0
        runCatching { readSchoolSnapshot("jobs") { otherCalls++; throw EOFException() } }
        assertEquals(1,otherCalls)
    }

    @Test fun cancellationDuringBackoffStopsRetry() = runBlocking {
        var attempts = 0
        val first = CompletableDeferred<Unit>()
        val job = launch { readSchoolSnapshot("scores") {
            attempts++
            first.complete(Unit)
            throw EOFException()
        } }
        first.await()
        job.cancelAndJoin()
        assertEquals(1,attempts)
    }
}
