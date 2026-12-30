package cn.youpu.campus

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

// 只允许独立安装的调试包。使用临时账号和内存 ZIP，不操作真实登录态、系统权限或付费接口。
class FrogAgentProbe : Instrumentation() {
    private var verifyUpdate = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        verifyUpdate = arguments?.getString("verifyUpdate") == "1"
        start()
    }
    override fun onStart() {
        val failure = runCatching {
            check(BuildConfig.DEBUG && targetContext.packageName == "cn.youpu.campus.student.frogtest")
            runBlocking {
                // 显式选择后仅下载公开正式包，验证安装器可读的 URI，不请求授权、不安装。
                if (verifyUpdate) {
                    val release = studentRelease(fetchStudentRelease())
                    check(release.code == BuildConfig.VERSION_CODE)
                    val uri = release.download(targetContext) {}
                    val resolver = targetContext.contentResolver
                    check(resolver.openFileDescriptor(uri,"r")?.use { it.statSize } == release.size)
                    check(resolver.delete(uri,null,null) == 1)
                }
                val owner = "fixture-" + UUID.randomUUID()
                val api = AssistantConfig(DEEPSEEK,FLASH,"mock-only")
                val ledger = ModelLedger(targetContext,owner)
                val chat = "今天有什么课"
                val body = assistantBody(api,emptyList(),chat,Thinking.AUTO,false)
                try {
                    ledger.saveQuota("",JSONObject().put("calls",1))
                    val attempts = List(2) { async {
                        try { ledger.begin("对话",api,body) } catch (_: ModelError) { null }
                    } }.awaitAll()
                    val id = attempts.filterNotNull().single()
                    var requests = 0
                    val reply = chatWithTools(body,chat,LocalDate.now(beijing),null,{
                        requests++
                        ModelReply(Answer("模拟模型返回",tokens=55,inputTokens=40,outputTokens=15),emptyList())
                    },fastSources=setOf(CampusSource.SCHEDULE)) { CampusAnswer("示例课") }
                    check(requests == 1 && reply.answer.text == "模拟模型返回")
                    ledger.foreground(id,api,reply.answer)
                    check(usageReport(ModelLedger(targetContext,owner).snapshot(),null).total.tokens == 55L)
                    val journal = JournalSession(targetContext,owner) { true }
                    try {
                        val original = "fixture only".toByteArray()
                        val hash = copyLibraryFile(original.inputStream(),ByteArrayOutputStream())
                        val record = GrowthRecord(title="虚构实习",allow=true,proof="proof.pdf",hash=hash)
                        val files = record.files(targetContext,owner)
                        files.receive(record.proof,hash,original.size.toLong(),original.inputStream())
                        journal.read { putPlanning(record.key,record.encode()) }
                        check(journal.read { growthRecords().single() } == record)
                        val buffer = ByteArrayOutputStream()
                        check(journal.writeArchive(targetContext,listOf(ExportItem.Growth(record)),{ true }) { buffer } == 0)
                        ZipInputStream(buffer.toByteArray().inputStream()).use { zip ->
                            check(zip.nextEntry.name.endsWith(".md"))
                            check(zip.readBytes().decodeToString().contains(record.title))
                            check(zip.nextEntry.name.endsWith("proof.pdf"))
                            check(zip.readBytes().contentEquals(original))
                            check(zip.nextEntry.name == "说明.md")
                            check(zip.nextEntry.name == "manifest.json")
                        }
                        check(runCatching { journal.writeArchive(targetContext,listOf(ExportItem.Growth(record)),{ false }) { buffer } }.isFailure)
                        files.removeProof(hash)
                        check(journal.writeArchive(targetContext,listOf(ExportItem.Growth(record)),{ true }) { ByteArrayOutputStream() } == 1)
                        journal.read { clearPlanning(record.key); check(growthRecords().isEmpty()) }
                    } finally { journal.close() }
                } finally { EncryptedFile(targetContext,"agent-cost-$owner").forget() }
            }
        }.exceptionOrNull()
        val line = failure?.stackTrace?.firstOrNull { it.fileName == "FrogAgentProbe.kt" }?.lineNumber
        val message = if (failure == null) "FROG_AGENT_OK model quota archive growth"
            else "FROG_AGENT_FAILED " + failure.javaClass.simpleName + " line " + line
        finish(if (failure == null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString(REPORT_KEY_STREAMRESULT,"\n$message\n") })
    }
}
