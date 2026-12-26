package com.example.ui.main

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import com.example.data.BubbleStateHolder
import com.example.data.PairWinRateStat
import com.example.data.ScreenCaptureStore
import com.example.data.ScreenConsentStatus
import com.example.data.SignalHistoryEntry
import com.example.data.SignalOutcomeMark
import com.example.model.CandleTimeframe
import com.example.model.SignalResult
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
    val isServiceRunning: StateFlow<Boolean> = BubbleStateHolder.isServiceRunning
    val isAutoModeEnabled: StateFlow<Boolean> = BubbleStateHolder.isAutoModeEnabled
    val isVoiceEnabled: StateFlow<Boolean> = BubbleStateHolder.isVoiceEnabled
    val autoTimeframe: StateFlow<CandleTimeframe> = BubbleStateHolder.autoTimeframe
    val isGeminiEnabled: StateFlow<Boolean> = BubbleStateHolder.isGeminiEnabled
    val hasGeminiApiKey: StateFlow<Boolean> = BubbleStateHolder.hasGeminiApiKey
    val geminiMaskedKey: StateFlow<String?> = BubbleStateHolder.geminiMaskedKey
    val geminiStatusText: StateFlow<String> = BubbleStateHolder.geminiStatusText
    val isOpenRouterEnabled: StateFlow<Boolean> = BubbleStateHolder.isOpenRouterEnabled
    val hasOpenRouterApiKey: StateFlow<Boolean> = BubbleStateHolder.hasOpenRouterApiKey
    val openRouterMaskedKey: StateFlow<String?> = BubbleStateHolder.openRouterMaskedKey
    val openRouterStatusText: StateFlow<String> = BubbleStateHolder.openRouterStatusText
    val lastSignal: StateFlow<SignalResult?> = BubbleStateHolder.lastSignal
    val historyEntries: StateFlow<List<SignalHistoryEntry>> = BubbleStateHolder.historyEntries
    val pairWinRates: StateFlow<List<PairWinRateStat>> = BubbleStateHolder.pairWinRates
    val screenConsentStatus: StateFlow<ScreenConsentStatus> = ScreenCaptureStore.consentStatus

    private val _permissions = MutableStateFlow(PermissionUiState())
    val permissions: StateFlow<PermissionUiState> = _permissions.asStateFlow()

    fun initPreferences(context: Context) {
        BubbleStateHolder.loadPersistedPreferences(context)
    }

    fun setAutoModeEnabled(enabled: Boolean) {
        BubbleStateHolder.setAutoModeEnabled(enabled)
    }

    fun setVoiceEnabled(enabled: Boolean) {
        BubbleStateHolder.setVoiceEnabled(enabled)
    }

    fun setAutoTimeframe(context: Context, timeframe: CandleTimeframe) {
        BubbleStateHolder.setAutoTimeframe(timeframe, context = context)
    }

    fun setGeminiEnabled(context: Context, enabled: Boolean) {
        BubbleStateHolder.setGeminiEnabled(context, enabled)
    }

    fun saveGeminiApiKey(context: Context, rawKey: String): Boolean {
        return BubbleStateHolder.saveGeminiApiKey(context, rawKey)
    }

    fun clearGeminiApiKey(context: Context) {
        BubbleStateHolder.clearGeminiApiKey(context)
    }

    fun setOpenRouterEnabled(context: Context, enabled: Boolean) {
        BubbleStateHolder.setOpenRouterEnabled(context, enabled)
    }

    fun saveOpenRouterApiKey(context: Context, rawKey: String): Boolean {
        return BubbleStateHolder.saveOpenRouterApiKey(context, rawKey)
    }

    fun clearOpenRouterApiKey(context: Context) {
        BubbleStateHolder.clearOpenRouterApiKey(context)
    }

    fun markHistoryOutcome(context: Context, entryId: String, outcome: SignalOutcomeMark) {
        BubbleStateHolder.markHistoryOutcome(context, entryId, outcome)
    }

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

    fun setOverlayPromptMessage(message: String?) {
        _permissions.update { it.copy(overlayPromptMessage = message) }
    }
}
