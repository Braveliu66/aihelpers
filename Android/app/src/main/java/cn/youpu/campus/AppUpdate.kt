package cn.youpu.campus

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CancellationException
import android.provider.Settings
import kotlinx.coroutines.launch


private const val GROUP = "665213616"
internal fun checkUpdateDue(now: Long, last: Long, failed: Boolean = false) =
    last <= 0L || now < last || now-last >= (if (failed) 1_800_000L else 86_400_000L)

internal class AppUpdates(context: Context) {
    private val prefs = context.getSharedPreferences("student-releases",Context.MODE_PRIVATE)
    var latest by mutableStateOf(runCatching { studentRelease(prefs.getString("manifest",null).orEmpty()) }.getOrNull())
        private set
    private var dismissed by mutableStateOf(prefs.getInt("dismissed",0))
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var dialog by mutableStateOf(false)
    val prompt get() = latest?.takeIf { it.shouldNotify(BuildConfig.VERSION_CODE,dismissed) }
    fun dismissVersion() {
        dismissed = latest?.code ?: return
        prefs.edit().putInt("dismissed",dismissed).apply()
    }

    suspend fun check(manual: Boolean) {
        if (manual) dialog = true
        if (busy) return
        val now = System.currentTimeMillis()
        if (!manual && !checkUpdateDue(now,prefs.getLong("checked",0),prefs.getBoolean("failed",false))) return
        busy = true
        failed = false
        try {
            val raw = fetchStudentRelease()
            latest = studentRelease(raw)
            prefs.edit().putString("manifest",raw).putLong("checked",now).putBoolean("failed",false).apply()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            failed = true
            // 请求失败后半小时再尝试自动检查，手动重试始终可用。
            prefs.edit().putLong("checked",now).putBoolean("failed",true).apply()
        } finally { busy = false }
    }
}

@Composable
internal fun ObserveAppUpdates(state: AppUpdates, automatic: Boolean) {
    val scope = rememberCoroutineScope()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    LaunchedEffect(state,automatic,resumed) {
        if (automatic && resumed && !state.dialog) state.check(false)
    }
    if (!state.dialog) return
    val release = state.latest
    if (!state.busy && !state.failed && release != null && release.code > BuildConfig.VERSION_CODE) {
        DownloadDialog(release,resumed) { state.dialog=false }
        return
    }
    val error = state.failed || release == null
    AlertDialog(onDismissRequest = { state.dialog=false }, title = {
        Text(when {
            state.busy -> "正在检查更新…"
            error -> "暂时无法检查更新"
            else -> "当前已是最新版本"
        })
    }, text = {
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("问小懂 Android · 当前版本 " + BuildConfig.VERSION_NAME)
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (error) Text("无法连接更新服务器，请检查网络后重试。")
        }
    },confirmButton = {
        if (error && !state.busy) TextButton({ scope.launch { state.check(true) } }) { Text("重试") }
        else TextButton({ state.dialog=false }) { Text("知道了") }
    },dismissButton = {
        if (error && !state.busy) TextButton({ state.dialog=false }) { Text("关闭") }
    })
}

@Composable
private fun DownloadDialog(release: StudentRelease, resumed: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableIntStateOf(-1) }
    var ready by remember { mutableStateOf<Uri?>(null) }
    var error by remember { mutableStateOf("") }
    val allowed = resumed && context.packageManager.canRequestPackageInstalls()
    val downloading = progress >= 0 && ready == null
    AlertDialog(onDismissRequest=close,title={ Text("更新到问小懂 " + release.version) },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("当前 " + BuildConfig.VERSION_NAME + " · 安装包 %.1f MB".format(release.size / 1048576.0))
                if (release.notes.isNotBlank()) Text(release.notes)
                when {
                    downloading -> {
                        LinearProgressIndicator(progress={ progress / 100f },modifier=Modifier.fillMaxWidth())
                        Text(if (progress == 100) "正在校验安装包…" else "正在下载 $progress%")
                    }
                    ready == null -> Text("从问小懂服务器下载，校验通过后由你确认安装。")
                    !allowed -> Text("安装包已校验。请允许问小懂安装应用，返回后点击安装。")
                    else -> Text("安装包已校验，可直接覆盖安装。")
                }
                if (error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            if (!downloading) TextButton({
                error = ""
                val uri = ready
                if (uri == null) {
                    progress = 0
                    scope.launch {
                        try {
                            ready = release.download(context) { progress = it }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            progress = -1
                            error = "下载或校验失败，请检查网络和可用空间后重试。"
                        }
                    }
                } else try {
                    if (!allowed) context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.packageName)))
                    else context.startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri,"application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (_: Exception) { error = "无法启动系统安装，请检查设备的安装限制。" }
            }) { Text(when {
                ready == null -> if (error.isEmpty()) "立即下载" else "重新下载"
                !allowed -> "去授权"
                else -> "安装更新"
            }) }
        },dismissButton={ TextButton(close) { Text(if (downloading) "取消下载" else "关闭") } })
}

@Composable
internal fun AppUpdateRow(state: AppUpdates) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().mintPress().clickable { scope.launch { state.check(true) } }
        .heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically) {
        Glyph(R.drawable.mint_cloud,tint=colors.primary,size=20)
        Text("检查更新",Modifier.weight(1f).padding(start=12.dp))
        Text(when {
            state.busy -> "正在检查…"
            state.prompt != null -> "新版本 " + state.prompt?.version
            else -> "当前版本 " + BuildConfig.VERSION_NAME
        },style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant)
        Glyph(R.drawable.mint_chevron_right,tint=colors.onSurfaceVariant,size=16)
    }
}

@Composable
internal fun CommunityFooter() {
    val context = LocalContext.current
    TextButton({
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("问小懂交流群",GROUP))
        Toast.makeText(context,"已复制交流群号",Toast.LENGTH_SHORT).show()
    },Modifier.fillMaxWidth()) {
        Text("交流群：$GROUP",fontWeight=FontWeight.Medium)
        Spacer(Modifier.width(8.dp))
        Text("复制",style=MaterialTheme.typography.bodySmall)
    }
}
