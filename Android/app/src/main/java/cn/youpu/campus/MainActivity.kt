package cn.youpu.campus

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model by viewModels<CampusModel>()
    private val pairing = mutableStateOf(if (BuildConfig.PAIRED_API) "正在检查本机配对…" else null)
    internal val dailyLink = mutableStateOf(false)
    internal val friendLink = mutableStateOf(false)
    internal val messageLink = mutableStateOf<Pair<String,String>?>(null)
    private fun messageTarget(intent: Intent): Pair<String,String>? {
        if (intent.action != OPEN_MESSAGE) return null
        val owner = intent.getStringExtra("messageOwner") ?: return null
        return owner to (intent.getStringExtra("messageId") ?: "")
    }
    internal val marketLink = mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        messageLink.value = messageTarget(intent)
        dailyLink.value = intent.action == OPEN_DAILY
        friendLink.value = intent.action == OPEN_FRIENDS
        marketLink.value = intent.getStringExtra("marketOwner")?.takeIf { intent.action == OPEN_MARKET }
    }
    override fun onStart() {
        super.onStart()
        if (pairing.value == null) model.visibility(true)
    }
    override fun onStop() {
        if (pairing.value == null) model.visibility(false)
        super.onStop()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) messageLink.value = messageTarget(intent)
        dailyLink.value = savedInstanceState == null && intent.action == OPEN_DAILY
        friendLink.value = savedInstanceState == null && intent.action == OPEN_FRIENDS
        if (savedInstanceState == null && intent.action == OPEN_MARKET)
            marketLink.value = intent.getStringExtra("marketOwner")
        enableEdgeToEdge()
        if (BuildConfig.PAIRED_API) lifecycleScope.launch {
            val check = intent.getBooleanExtra("youpuCheck", false)
            pairing.value = withContext(Dispatchers.IO) { checkPairing(check) }
            if (pairing.value == null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) model.visibility(true)
        }
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme(
                primary = Color(0xFFAFE0C8), primaryContainer = Color(0xFF273F35),
                background = Color(0xFF151B19), surface = Color(0xFF202825)
            ) else lightColorScheme(
                primary = Color(0xFF347A29), primaryContainer = Color(0xFFE1F2D4),
                background = Color(0xFFF3F5EF), onSurfaceVariant = Color(0xFF52635D),
                surfaceVariant = Color(0xFFF0F3E8), surface = Color.White, onSurface = Color(0xFF22311E)
            )
            MaterialTheme(colorScheme = colors) {
                Surface(color = colors.background) {
                    val message = pairing.value
                    if (message == null) CampusScreen(model)
                    else Box(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp), contentAlignment = Alignment.Center) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(applicationInfo.loadLabel(packageManager).toString(),
                                style = MaterialTheme.typography.headlineSmall, color = colors.primary)
                            Text(message, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }

    // 调试脚本只探测匿名健康接口。探测页不创建账号模型，也不执行登录或同步。
    private fun checkPairing(check: Boolean): String? {
        val started = android.os.SystemClock.elapsedRealtime()
        val result = try {
            val transport = CampusTransport.load(application)
            if (!check) return null
            val conn = transport.open("health")
            try {
                val code = conn.responseCode
                if (code in 200..299) "OK ${android.os.SystemClock.elapsedRealtime() - started}ms" else "ERROR HTTP$code"
            } finally { conn.disconnect() }
        } catch (e: Exception) {
            if (!check) return "请用 USB 连接电脑，完成手机配对后重新打开问小懂。已有配对失效时，请在电脑上重新配对。"
            val causes = generateSequence<Throwable>(e) { it.cause }.take(10).joinToString(" -> ") { cause ->
                // 仅保留握手诊断，去掉地址、文件路径、证书主体与长标识符。
                val reason = cause.message.orEmpty().lineSequence().first().substringBefore("CN=")
                    .replace(Regex("""\S*[./@=\\]\S*|\b[0-9a-fA-F]{6,}\b|0x[0-9a-fA-F]+|\S{48,}"""), "*").take(160)
                "${cause.javaClass.simpleName} $reason"
            }
            "ERROR $causes"
        }
        noBackupFilesDir.resolve("health.txt").writeText(result)
        return if (result.startsWith("OK ")) "已连接电脑服务。请重新打开问小懂。" else "连接失败，请在电脑上检查配对和服务状态。"
    }
}
