package com.instant.screentranslator

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) {
                ContextCompat.startForegroundService(
                    this, FloatingBubbleService.intent(this, result.resultCode, data)
                )
                moveTaskToBack(true)
            }
        }

    private val notificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { requestCapture() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                val running by viewModel.running.collectAsStateWithLifecycle()
                MainScreen(state, running, viewModel, ::enableBubble) {
                    stopService(Intent(this, FloatingBubbleService::class.java))
                }
            }
        }
    }

    private fun enableBubble() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        } else if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestCapture()
        }
    }

    private fun requestCapture() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        captureLauncher.launch(
            if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
        )
    }
}

@Composable
private fun MainScreen(
    state: UiState,
    running: Boolean,
    viewModel: MainViewModel,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Dịch màn hình Anh → Việt", style = MaterialTheme.typography.headlineSmall)
            Text(state.modelStatus)
            if (!state.modelReady) {
                OutlinedButton(onClick = viewModel::downloadModel) { Text("Tải lại mô hình") }
            }
            Button(onClick = if (running) onStop else onStart, modifier = Modifier.fillMaxWidth()) {
                Text(if (running) "Tắt bong bóng" else "Bật bong bóng dịch")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Dịch bằng Gemini (cần mạng)", Modifier.weight(1f))
                Switch(checked = state.useGemini, onCheckedChange = viewModel::setUseGemini)
            }
            if (state.useGemini) {
                OutlinedTextField(
                    state.apiKey, viewModel::setApiKey, Modifier.fillMaxWidth(),
                    label = { Text("Gemini API key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
                OutlinedTextField(
                    state.model, viewModel::setModel, Modifier.fillMaxWidth(),
                    label = { Text("Tên model") },
                    singleLine = true,
                )
                Text("Chữ trên màn hình sẽ được gửi tới Google.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
