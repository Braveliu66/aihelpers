package cn.youpu.campus

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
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
    private var verifyUi = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        verifyUpdate = arguments?.getString("verifyUpdate") == "1"
        verifyUi = arguments?.getString("verifyUi") == "1"
        start()
    }
    override fun onStart() {
        val failure = runCatching {
            check(BuildConfig.DEBUG && targetContext.packageName == "cn.youpu.campus.student.frogtest")
            if (verifyUi) checkReplyScreen()
            runBlocking {
                checkAndroidCompatibility()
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
        val message = if (failure == null) "FROG_AGENT_OK model quota archive growth reply feed gpa" + if (verifyUi) " compose key" else ""
            else "FROG_AGENT_FAILED " + generateSequence(failure) { it.cause }.last().javaClass.simpleName + " line " + line
        finish(if (failure == null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString(REPORT_KEY_STREAMRESULT,"\n$message\n") })
    }

    // 在 ART 上执行。桌面 JVM 对正则字面量和时间偏移的接受范围与旧版 Android 不同。
    private suspend fun checkAndroidCompatibility() {
        val stream = "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\ndata: [DONE]\n\n"
        val response = readModelReply(stream.reader().buffered(),false) { check(replyBlocks(it).isNotEmpty()) }
        check(replyBlocks(response.answer.text).size == 1)
        check(readChatAttachment("示例附件".byteInputStream()) == "示例附件")
        check(formulaText("x^{12} + \\frac{3}{4} + \\sqrt{x_1}") == "x¹² + (3) / (4) + √(x₁)")

        val time = "2026-12-31T16:00:00.123456+00:00"
        val item = JSONObject("""{"id":"fixture","revision":1,"title":"示例实习","channel":"internship",
            "publishedAt":"$time","activeUntil":"2099-01-01T00:00:00+08:00","link":"","facts":{}}""")
        check(Article(item).date == LocalDate.of(2027,1,1))
        val jobs = assistantFeedAnswer(CampusSource.JOBS,"","校招",true,{ true },{ null }) {
            JSONObject().put("items",org.json.JSONArray().put(item))
        }
        check(jobs.rows.single().title == "示例实习")
        val gpa = JSONObject("""{"scope":"cumulative","checkedAt":"$time","data":{"average_text":"85"}}""")
        check(gpaHistory(listOf(gpa)).single().instant.toString() == "2026-12-31T16:00:00.123456Z")
    }

    private fun checkReplyScreen() {
        val activity = startActivitySync(Intent(targetContext,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val editor = ApiEditor(null,true)
            val sample = "fixture-only-" + "abc-DEF.123".repeat(16)
            // 只传入合成文本，真机测试不读取或改写系统剪贴板。
            val clips = listOf("\uFEFF$sample\u200B","one\ntwo",null).iterator()
            val readClip: (android.content.Context) -> String? = {
                if (!clips.hasNext()) throw SecurityException()
                clips.next()
            }
            runOnMainSync {
                activity.setContent {
                    MintTheme {
                        Column {
                            AssistantReply("模拟流式回复",streaming = true)
                            AssistantReply("## 历史回答\n\n~~~math\nx^{12} + \\sqrt{x_1}\n~~~")
                            ModelKeyField(editor.secret,"API Key",readClip) { editor.secret = it }
                        }
                    }
                }
            }
            for (expected in listOf("模拟流式回复","历史回答","x¹² + √(x₁)")) {
                previewNode { it.packageName == targetContext.packageName && it.text?.toString() == expected }
            }
            fun paste() {
                var button = previewNode { it.packageName == targetContext.packageName && it.text?.toString() == "粘贴" }
                while (!button.isClickable) button = checkNotNull(button.parent)
                check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                waitForIdleSync()
            }
            paste()
            previewNode { it.packageName == targetContext.packageName && it.isPassword }
            check(editor.build()?.secret == sample)
            for (warning in listOf("请输入单行密钥","未读到剪贴板文字","未读到剪贴板文字")) {
                paste()
                previewNode { it.packageName == targetContext.packageName && it.text?.startsWith(warning) == true }
                check(editor.secret == sample)
            }
            val field = previewNode { it.packageName == targetContext.packageName && it.isPassword && it.isEditable }
            val input = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"\u200Bfixture-typing\uFEFF")
            }
            check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,input))
            waitForIdleSync()
            check(editor.build()?.secret == "fixture-typing")
        } finally {
            runOnMainSync { activity.finish() }
        }
    }
}
