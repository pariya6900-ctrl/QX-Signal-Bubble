package com.example.ui.main

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import com.example.data.BubbleStateHolder
import com.example.data.ScreenCaptureStore
import com.example.data.ScreenConsentStatus
import com.example.model.SignalResult
import com.example.model.TradingPair
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PermissionUiState(
    val hasOverlayPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val overlayPromptMessage: String? = null,
)

class MainViewModel : ViewModel() {
    val selectedPair: StateFlow<TradingPair> = BubbleStateHolder.selectedPair
    val isServiceRunning: StateFlow<Boolean> = BubbleStateHolder.isServiceRunning
    val lastSignal: StateFlow<SignalResult?> = BubbleStateHolder.lastSignal
    val screenConsentStatus: StateFlow<ScreenConsentStatus> = ScreenCaptureStore.consentStatus

    private val _permissions = MutableStateFlow(PermissionUiState())
    val permissions: StateFlow<PermissionUiState> = _permissions.asStateFlow()

    fun refreshPermissions(context: Context) {
        val overlayGranted = Settings.canDrawOverlays(context)
        val notificationGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        _permissions.update { current ->
            current.copy(
                hasOverlayPermission = overlayGranted,
                hasNotificationPermission = notificationGranted,
                overlayPromptMessage = if (overlayGranted) null else current.overlayPromptMessage,
            )
        }

        if (!overlayGranted && BubbleStateHolder.isServiceRunning.value) {
            BubbleStateHolder.setServiceRunning(false)
        }
    }

    fun selectPair(pair: TradingPair) {
        BubbleStateHolder.selectPair(pair)
    }

    fun setOverlayPromptMessage(message: String?) {
        _permissions.update { it.copy(overlayPromptMessage = message) }
    }
}
