package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.BubbleStateHolder
import com.example.data.ScreenCaptureStore
import com.example.service.FloatingBubbleService
import com.example.ui.main.MainScreen
import com.example.ui.main.MainViewModel
import com.example.ui.theme.QXSignalBubbleTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            val context = LocalContext.current
            val lifecycleOwner = LocalLifecycleOwner.current
            viewModel.initPreferences(context)

            val isServiceRunning by viewModel.isServiceRunning.collectAsStateWithLifecycle()
            val isAutoModeEnabled by viewModel.isAutoModeEnabled.collectAsStateWithLifecycle()
            val isVoiceEnabled by viewModel.isVoiceEnabled.collectAsStateWithLifecycle()
            val autoTimeframe by viewModel.autoTimeframe.collectAsStateWithLifecycle()
            val isGeminiEnabled by viewModel.isGeminiEnabled.collectAsStateWithLifecycle()
            val hasGeminiApiKey by viewModel.hasGeminiApiKey.collectAsStateWithLifecycle()
            val geminiMaskedKey by viewModel.geminiMaskedKey.collectAsStateWithLifecycle()
            val geminiStatusText by viewModel.geminiStatusText.collectAsStateWithLifecycle()
            val isOpenRouterEnabled by viewModel.isOpenRouterEnabled.collectAsStateWithLifecycle()
            val hasOpenRouterApiKey by viewModel.hasOpenRouterApiKey.collectAsStateWithLifecycle()
            val openRouterMaskedKey by viewModel.openRouterMaskedKey.collectAsStateWithLifecycle()
            val openRouterStatusText by viewModel.openRouterStatusText.collectAsStateWithLifecycle()
            val permissions by viewModel.permissions.collectAsStateWithLifecycle()
            val screenConsentStatus by viewModel.screenConsentStatus.collectAsStateWithLifecycle()
            val lastSignal by viewModel.lastSignal.collectAsStateWithLifecycle()
            val historyEntries by viewModel.historyEntries.collectAsStateWithLifecycle()
            val pairWinRates by viewModel.pairWinRates.collectAsStateWithLifecycle()

            var startServiceAfterProjection by remember { mutableStateOf(false) }

            val mediaProjectionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                val data = result.data
                if (result.resultCode == Activity.RESULT_OK && data != null) {
                    ScreenCaptureStore.setConsentGranted(result.resultCode, data)
                } else {
                    ScreenCaptureStore.setConsentDenied()
                }
                val shouldStart = startServiceAfterProjection
                startServiceAfterProjection = false
                if (shouldStart && Settings.canDrawOverlays(context)) {
                    FloatingBubbleService.start(context)
                } else if (
                    result.resultCode == Activity.RESULT_OK &&
                    data != null &&
                    BubbleStateHolder.isServiceRunning.value &&
                    Settings.canDrawOverlays(context)
                ) {
                    FloatingBubbleService.initProjection(context)
                }
            }

            fun requestMediaProjectionConsent(startBubbleAfter: Boolean) {
                val manager = context.getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                if (manager == null) {
                    ScreenCaptureStore.setConsentDenied()
                    if (startBubbleAfter && Settings.canDrawOverlays(context)) {
                        FloatingBubbleService.start(context)
                    }
                    return
                }
                startServiceAfterProjection = startBubbleAfter
                mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
            }

            fun startBubbleOrPromptProjection() {
                if (!Settings.canDrawOverlays(context)) return
                if (!ScreenCaptureStore.hasReadyCapture() && !ScreenCaptureStore.hasPromptedOnceInSession) {
                    requestMediaProjectionConsent(startBubbleAfter = true)
                } else {
                    FloatingBubbleService.start(context)
                }
            }

            val notificationLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) {
                viewModel.refreshPermissions(context)
                startBubbleOrPromptProjection()
            }

            val notificationOnlyLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) {
                viewModel.refreshPermissions(context)
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        viewModel.refreshPermissions(context)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                viewModel.refreshPermissions(context)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            QXSignalBubbleTheme {
                MainScreen(
                    isServiceRunning = isServiceRunning,
                    isAutoModeEnabled = isAutoModeEnabled,
                    isVoiceEnabled = isVoiceEnabled,
                    selectedTimeframe = autoTimeframe,
                    isGeminiEnabled = isGeminiEnabled,
                    hasGeminiApiKey = hasGeminiApiKey,
                    geminiMaskedKey = geminiMaskedKey,
                    geminiStatusText = geminiStatusText,
                    isOpenRouterEnabled = isOpenRouterEnabled,
                    hasOpenRouterApiKey = hasOpenRouterApiKey,
                    openRouterMaskedKey = openRouterMaskedKey,
                    openRouterStatusText = openRouterStatusText,
                    permissions = permissions,
                    screenConsentStatus = screenConsentStatus,
                    lastSignal = lastSignal,
                    historyEntries = historyEntries,
                    pairWinRates = pairWinRates,
                    onStartBubbleClick = {
                        if (!Settings.canDrawOverlays(context)) {
                            viewModel.setOverlayPromptMessage(
                                "Display over other apps permission is missing. Enable QX Signal Bubble in Settings to show the floating bubble.",
                            )
                            openOverlaySettings(context)
                        } else if (
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            !permissions.hasNotificationPermission
                        ) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            startBubbleOrPromptProjection()
                        }
                    },
                    onStopBubbleClick = {
                        FloatingBubbleService.stop(context)
                    },
                    onGrantOverlayPermissionClick = {
                        openOverlaySettings(context)
                    },
                    onRequestNotificationPermissionClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationOnlyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onRequestScreenCaptureClick = {
                        requestMediaProjectionConsent(startBubbleAfter = false)
                    },
                    onToggleAutoMode = { enabled ->
                        viewModel.setAutoModeEnabled(enabled)
                    },
                    onToggleVoice = { enabled ->
                        viewModel.setVoiceEnabled(enabled)
                    },
                    onSelectTimeframe = { tf ->
                        viewModel.setAutoTimeframe(context, tf)
                    },
                    onToggleGemini = { enabled ->
                        viewModel.setGeminiEnabled(context, enabled)
                    },
                    onSaveGeminiKey = { rawKey ->
                        viewModel.saveGeminiApiKey(context, rawKey)
                    },
                    onClearGeminiKey = {
                        viewModel.clearGeminiApiKey(context)
                    },
                    onToggleOpenRouter = { enabled ->
                        viewModel.setOpenRouterEnabled(context, enabled)
                    },
                    onSaveOpenRouterKey = { rawKey ->
                        viewModel.saveOpenRouterApiKey(context, rawKey)
                    },
                    onClearOpenRouterKey = {
                        viewModel.clearOpenRouterApiKey(context)
                    },
                    onMarkHistoryOutcome = { entryId, outcome ->
                        viewModel.markHistoryOutcome(context, entryId, outcome)
                    },
                )
            }
        }
    }

    private fun openOverlaySettings(context: Context) {
        val packageIntent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        try {
            context.startActivity(packageIntent)
        } catch (_: Exception) {
            val fallbackIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            context.startActivity(fallbackIntent)
        }
    }
}
