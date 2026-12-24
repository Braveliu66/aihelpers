package cn.youpu.campus

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

class CampusModel(app: Application) : AndroidViewModel(app) {
    private val api = CampusApi(app.assets)
    var account by mutableStateOf<Account?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var lastCheck by mutableStateOf<String?>(null)
        private set
    private var expiry: Job? = null
    private var job: Job? = null

    private fun clear() {
        account = null
        lastCheck = null
        expiry?.cancel()
    }

    private fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                error = when (e.status) {
                    400 -> "用户名需 3–32 位，密码需 8–128 位。"
                    401 -> if (account == null) "用户名或密码错误" else {
                        clear()
                        "登录已过期，请重新登录。"
                    }
                    409 -> "用户名已存在，换一个或直接登录。"
                    429 -> "请求过于频繁，请稍后重试。"
                    503 -> "服务暂不可用，请检查电脑上的服务配置。"
                    else -> "服务暂时异常，请稍后重试。"
                }
            } catch (_: SSLException) {
                error = "无法验证服务证书，请核对调试包与电脑服务。"
            } catch (_: IOException) {
                error = "连接失败，请确认手机已连接电脑热点，且服务已启动。"
            } catch (_: Exception) {
                error = "无法读取服务返回的资料。"
            } finally {
                busy = false
            }
        }
    }

    fun enter(name: String, password: String, register: Boolean) = run {
        val session = api.enter(name, password, register)
        account = session
        val deadline = SystemClock.elapsedRealtime() + 900000L
        expiry = viewModelScope.launch {
            while (SystemClock.elapsedRealtime() < deadline) delay(1000)
            job?.cancel()
            clear()
            error = "登录已过期，请重新登录。"
        }
        loadProfile(session)
    }

    private suspend fun loadProfile(session: Account) {
        api.profile(session)
        lastCheck = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    fun refresh() = run { account?.let { loadProfile(it) } }
    fun logout() = run {
        val session = account ?: return@run
        try { api.logout(session) } finally { clear() }
    }
}
