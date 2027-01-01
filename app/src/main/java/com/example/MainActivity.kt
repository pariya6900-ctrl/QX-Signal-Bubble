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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.CandlestickChart
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.example.ui.theme.QxAmber
import com.example.ui.theme.QxBorderSubtle
import com.example.ui.theme.QxCyan
import com.example.ui.theme.QxNavyDeep
import com.example.ui.theme.QxNavySurface
import com.example.ui.theme.QxTextMuted
import com.example.ui.theme.QxTextPrimary
import com.example.ui.tradingview.TradingViewScreen
import com.example.ui.tradingview.TradingViewViewModel

private enum class AppTab {
    QX_BUBBLE,
    TRADING_VIEW,
}

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val tradingViewModel: TradingViewViewModel by viewModels()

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
            val permissions by viewModel.permissions.collectAsStateWithLifecycle()
            val screenConsentStatus by viewModel.screenConsentStatus.collectAsStateWithLifecycle()
            val lastSignal by viewModel.lastSignal.collectAsStateWithLifecycle()
            val historyEntries by viewModel.historyEntries.collectAsStateWithLifecycle()
            val pairWinRates by viewModel.pairWinRates.collectAsStateWithLifecycle()

            val tvUiState by tradingViewModel.uiState.collectAsStateWithLifecycle()

            var selectedTab by rememberSaveable { mutableStateOf(AppTab.QX_BUBBLE) }
            var startServiceAfterProjection by remember { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                tradingViewModel.checkOverduePendingSignals(context)
            }

            LaunchedEffect(selectedTab) {
                if (selectedTab == AppTab.TRADING_VIEW) {
                    tradingViewModel.checkOverduePendingSignals(context)
                }
            }

            BackHandler(enabled = selectedTab == AppTab.TRADING_VIEW) {
                selectedTab = AppTab.QX_BUBBLE
            }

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
                        tradingViewModel.checkOverduePendingSignals(context)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                viewModel.refreshPermissions(context)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            QXSignalBubbleTheme {
                Scaffold(
                    containerColor = QxNavyDeep,
                    contentWindowInsets = WindowInsets.statusBars,
                    bottomBar = {
                        androidx.compose.foundation.layout.Column {
                            HorizontalDivider(color = QxBorderSubtle, thickness = 1.dp)
                            NavigationBar(
                                containerColor = QxNavySurface,
                                tonalElevation = 0.dp,
                                windowInsets = WindowInsets.navigationBars,
                            ) {
                                val qxSelected = selectedTab == AppTab.QX_BUBBLE
                                NavigationBarItem(
                                    selected = qxSelected,
                                    onClick = { selectedTab = AppTab.QX_BUBBLE },
                                    modifier = Modifier.testTag("tab_qx_bubble"),
                                    icon = {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ShowChart,
                                            contentDescription = "QX বাবল",
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = "QX বাবল",
                                            fontSize = 11.sp,
                                            fontWeight = if (qxSelected) FontWeight.Bold else FontWeight.Medium,
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = QxCyan,
                                        selectedTextColor = QxCyan,
                                        indicatorColor = QxCyan.copy(alpha = 0.16f),
                                        unselectedIconColor = QxTextMuted,
                                        unselectedTextColor = QxTextMuted,
                                    ),
                                )

                                val tvSelected = selectedTab == AppTab.TRADING_VIEW
                                NavigationBarItem(
                                    selected = tvSelected,
                                    onClick = { selectedTab = AppTab.TRADING_VIEW },
                                    modifier = Modifier.testTag("tab_trading_view"),
                                    icon = {
                                        Icon(
                                            imageVector = Icons.Rounded.CandlestickChart,
                                            contentDescription = "ট্রেডিংভিউ",
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = "ট্রেডিংভিউ",
                                            fontSize = 11.sp,
                                            fontWeight = if (tvSelected) FontWeight.Bold else FontWeight.Medium,
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = QxAmber,
                                        selectedTextColor = QxAmber,
                                        indicatorColor = QxAmber.copy(alpha = 0.18f),
                                        unselectedIconColor = QxTextMuted,
                                        unselectedTextColor = QxTextMuted,
                                    ),
                                )
                            }
                        }
                    },
                ) { outerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(outerPadding),
                    ) {
                        when (selectedTab) {
                            AppTab.QX_BUBBLE -> {
                                MainScreen(
                                    isServiceRunning = isServiceRunning,
                                    isAutoModeEnabled = isAutoModeEnabled,
                                    isVoiceEnabled = isVoiceEnabled,
                                    selectedTimeframe = autoTimeframe,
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
                                    onMarkHistoryOutcome = { entryId, outcome ->
                                        viewModel.markHistoryOutcome(context, entryId, outcome)
                                    },
                                    onRetryTradingViewResult = { entryId ->
                                        tradingViewModel.retryPendingResult(context, entryId)
                                    },
                                    contentWindowInsets = WindowInsets(0),
                                )
                            }

                            AppTab.TRADING_VIEW -> {
                                TradingViewScreen(
                                    uiState = tvUiState,
                                    historyEntries = historyEntries,
                                    onSelectPair = tradingViewModel::selectPair,
                                    onSelectTimeframe = tradingViewModel::selectTimeframe,
                                    onAnalyzeClick = { tradingViewModel.analyze(context) },
                                    onChartError = tradingViewModel::onChartLoadError,
                                    onClearChartError = tradingViewModel::clearChartLoadError,
                                    onDismissResultBanner = tradingViewModel::dismissResultBanner,
                                    onRetryPendingResult = { entryId ->
                                        tradingViewModel.retryPendingResult(context, entryId)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            tradingViewModel.disposeVoiceSpeaker()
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
