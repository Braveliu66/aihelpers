package cn.aihelper.campus

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.net.ssl.SSLException

class CampusModel : ViewModel() {
    var feed by mutableStateOf<Feed?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    private var request: Job? = null

    fun refresh(host: String) {
        request?.cancel()
        request = viewModelScope.launch {
            loading = true
            problem = null
            try {
                val data = campusApi(host).feed()
                for (section in listOf(data.notices, data.lectures)) {
                    require(section.status in listOf("disabled", "pending", "current", "failed"))
                    require(section.items.all { isArticle(it.url) && it.title.isNotBlank() && it.published_on.isNotBlank() })
                }
                feed = data
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                feed = null
                problem = when (ex) {
                    is SSLException -> "无法验证电脑证书，请检查地址和调试包。"
                    else -> "请确认电脑服务已启动，手机与电脑在同一网络。"
                }
            } finally {
                loading = false
            }
        }
    }
}
