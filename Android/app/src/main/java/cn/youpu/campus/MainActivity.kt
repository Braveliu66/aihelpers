package cn.youpu.campus

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val model by viewModels<CampusModel>()
    internal val dailyLink = mutableStateOf(false)
    internal val friendLink = mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dailyLink.value = intent.action == OPEN_DAILY
        friendLink.value = intent.action == OPEN_FRIENDS
    }
    override fun onStart() {
        super.onStart()
        model.visibility(true)
    }
    override fun onStop() {
        model.visibility(false)
        super.onStop()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dailyLink.value = savedInstanceState == null && intent.action == OPEN_DAILY
        friendLink.value = savedInstanceState == null && intent.action == OPEN_FRIENDS
        enableEdgeToEdge()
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
                    CampusScreen(model)
                }
            }
        }
    }
}
