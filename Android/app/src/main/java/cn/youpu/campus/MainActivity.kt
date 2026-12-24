package cn.youpu.campus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val model by viewModels<CampusModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme(
                primary = Color(0xFFAFE0C8), primaryContainer = Color(0xFF273F35),
                background = Color(0xFF151B19), surface = Color(0xFF202825)
            ) else lightColorScheme(
                primary = Color(0xFF28634F), primaryContainer = Color(0xFFE1EFE6),
                background = Color(0xFFF8F7F2), onSurfaceVariant = Color(0xFF52635D),
                surface = Color.White, onSurface = Color(0xFF20332D)
            )
            MaterialTheme(colorScheme = colors) {
                Surface(color = colors.background) {
                    CampusScreen(model)
                }
            }
        }
    }
}
