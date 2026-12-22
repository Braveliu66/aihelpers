package cn.aihelper.campus

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.LifecycleResumeEffect

class MainActivity : ComponentActivity() {
    private fun canConnect() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(0, 0xff132f34.toInt()))
        val prefs = getSharedPreferences("server", MODE_PRIVATE)
        setContent {
            val model: CampusModel = viewModel()
            var host by remember { mutableStateOf(prefs.getString("host", "127.0.0.1")!!) }
            var allowed by remember { mutableStateOf(canConnect()) }
            var asked by rememberSaveable { mutableStateOf(false) }
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                allowed = it
                asked = true
            }
            LifecycleResumeEffect(Unit) {
                allowed = canConnect()
                onPauseOrDispose { }
            }
            LaunchedEffect(host, allowed) {
                if (allowed) model.refresh(host)
            }
            MaterialTheme(colorScheme = lightColorScheme(primary = Teal)) {
                CampusScreen(model, host, allowed, asked, onPermission = {
                    if (Build.VERSION.SDK_INT >= 37) permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                }, onHost = {
                    prefs.edit().putString("host", it).apply()
                    if (host == it && allowed) model.refresh(host)
                    host = it
                })
            }
        }
    }
}
