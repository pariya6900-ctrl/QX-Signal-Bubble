package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Color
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

            val selectedPair by viewModel.selectedPair.collectAsStateWithLifecycle()
            val isServiceRunning by viewModel.isServiceRunning.collectAsStateWithLifecycle()
            val permissions by viewModel.permissions.collectAsStateWithLifecycle()
            val lastSignal by viewModel.lastSignal.collectAsStateWithLifecycle()

            val notificationLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) {
                viewModel.refreshPermissions(context)
                if (Settings.canDrawOverlays(context)) {
                    FloatingBubbleService.start(context)
                }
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
                    selectedPair = selectedPair,
                    isServiceRunning = isServiceRunning,
                    permissions = permissions,
                    lastSignal = lastSignal,
                    onSelectPair = { pair -> viewModel.selectPair(pair) },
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
                            FloatingBubbleService.start(context)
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
