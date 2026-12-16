package com.instant.screentranslator

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiState(
    val useGemini: Boolean,
    val apiKey: String,
    val model: String,
    val modelStatus: String = "",
    val modelReady: Boolean = false,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = SettingsRepository(application)
    private val mutableState =
        MutableStateFlow(UiState(settings.useGemini, settings.apiKey, settings.model))
    val state = mutableState.asStateFlow()
    val running = FloatingBubbleService.running

    init {
        downloadModel()
    }

    fun downloadModel() {
        viewModelScope.launch {
            mutableState.update {
                it.copy(modelStatus = "Đang chuẩn bị mô hình Anh–Việt (lần đầu cần mạng)…", modelReady = false)
            }
            try {
                OcrTranslationProcessor.downloadModel()
                mutableState.update { it.copy(modelStatus = "Mô hình dịch offline đã sẵn sàng", modelReady = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(modelStatus = "Tải mô hình thất bại: ${e.message}") }
            }
        }
    }

    fun setUseGemini(value: Boolean) {
        settings.useGemini = value
        mutableState.update { it.copy(useGemini = value) }
    }

    fun setApiKey(value: String) {
        settings.apiKey = value.trim()
        mutableState.update { it.copy(apiKey = value.trim()) }
    }

    fun setModel(value: String) {
        settings.model = value.trim()
        mutableState.update { it.copy(model = value.trim()) }
    }
}
