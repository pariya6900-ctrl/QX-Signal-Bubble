package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.MainActivity
import com.example.R
import com.example.data.BubbleStateHolder
import com.example.data.ScreenCaptureOutcome
import com.example.data.ScreenCaptureStore
import com.example.data.ScreenCaptureToken
import com.example.domain.AutoTickAction
import com.example.domain.VoiceAnnouncementPolicy
import com.example.model.SignalResult
import com.example.ui.overlay.OverlayBubbleRoot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot
import kotlin.math.min

class FloatingBubbleService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var overlayContainer: OverlayTouchContainer? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var overlayOwners: OverlayLifecycleOwners? = null

    private var savedBubbleX = 36
    private var savedBubbleY = 260
    private var isCurrentlyExpanded = false

    // Persistent screen capture session kept alive until Stop button or system onStop()
    private val sessionLock = Any()
    private var activeProjection: MediaProjection? = null
    private var activeCallback: MediaProjection.Callback? = null
    private var activeVirtualDisplay: VirtualDisplay? = null
    private var activeImageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var currentCapWidth = 0
    private var currentCapHeight = 0
    private var currentDensityDpi = 0
    private var latestImage: Image? = null
    private val frameCounter = AtomicLong(0L)

    @Volatile
    private var pendingFrameWaiter: CompletableDeferred<Long>? = null

    @Volatile
    private var isStoppingService = false

    // Auto Mode (5s periodic chart scan) & TextToSpeech voice announcements
    private val voicePolicy = VoiceAnnouncementPolicy()
    private var voiceSpeaker: SignalVoiceSpeaker? = null
    private var autoScanJob: Job? = null
    private var geminiPrefetchJob: Job? = null
    private var autoObserversStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        BubbleStateHolder.loadPersistedPreferences(this)
        initVoiceAndObservers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBubbleService()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopAutoModeAndVoice()
            BubbleStateHolder.setServiceRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        isStoppingService = false
        initVoiceAndObservers()
        createNotificationChannel()
        startServiceForeground(includeMediaProjection = hasActiveProjectionSession())

        if (overlayContainer == null) {
            setupOverlayWindow()
        }
        BubbleStateHolder.setServiceRunning(true)

        if (!hasActiveProjectionSession() && ScreenCaptureStore.hasValidToken()) {
            val projectionManager =
                getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            if (projectionManager != null) {
                startOrReuseProjectionFromToken(projectionManager)
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampAndUpdateCurrentPosition()
        resizeProjectionIfActive()
    }

    override fun onDestroy() {
        isStoppingService = true
        stopAutoModeAndVoice()
        releaseProjectionSession(byUser = true, stopProjection = true)
        removeOverlaySafely()
        overlayOwners?.destroy()
        overlayOwners = null
        serviceScope.cancel()
        BubbleStateHolder.setServiceRunning(false)
        super.onDestroy()
    }

    private fun initVoiceAndObservers() {
        if (voiceSpeaker == null) {
            voiceSpeaker = SignalVoiceSpeaker(this)
        }
        BubbleStateHolder.setVoiceAnnouncementListener { signal, scheduledMinuteIndex, periodKey ->
            handleVoiceAnnouncement(signal, scheduledMinuteIndex, periodKey)
        }
        if (autoObserversStarted) return
        autoObserversStarted = true

        serviceScope.launch {
            BubbleStateHolder.isAutoModeEnabled.collectLatest { enabled ->
                if (enabled && !isStoppingService) {
                    startAutoScanLoop()
                } else {
                    stopAutoScanLoop()
                }
            }
        }
        serviceScope.launch {
            BubbleStateHolder.isVoiceEnabled.collectLatest { enabled ->
                if (!enabled) {
                    voiceSpeaker?.stop()
                }
            }
        }
    }

    private fun handleVoiceAnnouncement(
        signal: SignalResult,
        scheduledMinuteIndex: Long?,
        periodKey: String?,
    ) {
        if (isStoppingService || !BubbleStateHolder.isVoiceEnabled.value) return
        val phrase = if (scheduledMinuteIndex != null) {
            voicePolicy.evaluateScheduledCandle(
                signal = signal,
                minuteIndex = scheduledMinuteIndex,
                periodKey = periodKey ?: "1m:$scheduledMinuteIndex",
            )
        } else {
            voicePolicy.evaluate(signal)
        } ?: return
        voiceSpeaker?.speak(phrase)
    }

    private fun startAutoScanLoop() {
        if (autoScanJob?.isActive == true) return
        autoScanJob = serviceScope.launch {
            while (isActive && !isStoppingService && BubbleStateHolder.isAutoModeEnabled.value) {
                val now = System.currentTimeMillis()

                // Fire at most one non-blocking AI vision pre-fetch per candle (~50% mark)
                if (BubbleStateHolder.isServiceRunning.value && BubbleStateHolder.isAnyAiReady()) {
                    val geminiPeriodStart = BubbleStateHolder.autoScheduler.shouldTriggerGeminiNow(now)
                    if (geminiPeriodStart != null && geminiPrefetchJob?.isActive != true) {
                        val tf = BubbleStateHolder.autoScheduler.currentTimeframe()
                        val captureOutcome = captureSingleScreenFrame(
                            allowConsentPrompt = false,
                            hideOverlay = isCurrentlyExpanded,
                        )
                        if (captureOutcome is ScreenCaptureOutcome.Captured) {
                            geminiPrefetchJob = serviceScope.launch(Dispatchers.IO) {
                                BubbleStateHolder.fetchAndCacheGeminiOpinion(
                                    context = this@FloatingBubbleService,
                                    periodStartMillis = geminiPeriodStart,
                                    timeframe = tf,
                                    bitmap = captureOutcome.bitmap,
                                )
                            }
                        }
                    }
                }

                val nowAfterPrefetch = System.currentTimeMillis()
                val action = BubbleStateHolder.autoScheduler.nextAction(nowAfterPrefetch)
                BubbleStateHolder.updateAutoCountdown(nowAfterPrefetch)

                when (action) {
                    is AutoTickAction.FireFinalSignal -> {
                        if (BubbleStateHolder.isServiceRunning.value) {
                            BubbleStateHolder.runAutoFinalSignalCycle(
                                periodStartMillis = action.periodStartMillis,
                                timeframe = action.timeframe,
                                captureScreenFrame = {
                                    captureSingleScreenFrame(
                                        allowConsentPrompt = false,
                                        hideOverlay = isCurrentlyExpanded,
                                    )
                                },
                                historyContext = this@FloatingBubbleService,
                            )
                        }
                        val afterFire = System.currentTimeMillis()
                        BubbleStateHolder.updateAutoCountdown(afterFire)
                        delay(500L)
                    }

                    is AutoTickAction.SilentWatch -> {
                        val startedAt = System.currentTimeMillis()
                        if (BubbleStateHolder.isServiceRunning.value) {
                            BubbleStateHolder.runAutoWatchCycle(
                                captureScreenFrame = {
                                    captureSingleScreenFrame(
                                        allowConsentPrompt = false,
                                        hideOverlay = isCurrentlyExpanded,
                                    )
                                },
                            )
                        }
                        val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                        delay((action.nextDelayMs - elapsed).coerceAtLeast(50L))
                    }

                    is AutoTickAction.Wait -> {
                        delay(action.nextDelayMs)
                    }
                }
            }
        }
    }

    private fun stopAutoScanLoop() {
        autoScanJob?.cancel()
        autoScanJob = null
        geminiPrefetchJob?.cancel()
        geminiPrefetchJob = null
    }

    private fun stopAutoModeAndVoice() {
        stopAutoScanLoop()
        BubbleStateHolder.setVoiceAnnouncementListener(null)
        voicePolicy.reset()
        voiceSpeaker?.shutdown()
        voiceSpeaker = null
    }

    private fun startServiceForeground(includeMediaProjection: Boolean) {
        val notification = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgsType = if (includeMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopBubbleService() {
        isStoppingService = true
        stopAutoModeAndVoice()
        BubbleStateHolder.setServiceRunning(false)
        releaseProjectionSession(byUser = true, stopProjection = true)
        removeOverlaySafely()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupOverlayWindow() {
        val density = resources.displayMetrics.density
        val initialBubbleSizePx = (70f * density).toInt()
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        savedBubbleX = (screenWidth - initialBubbleSizePx - (16 * density).toInt()).coerceAtLeast(0)
        savedBubbleY = (screenHeight / 3).coerceAtLeast((48 * density).toInt())

        val owners = OverlayLifecycleOwners().also {
            it.createAndResume()
        }
        overlayOwners = owners

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            COLLAPSED_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedBubbleX
            y = savedBubbleY
        }
        layoutParams = params

        val container = OverlayTouchContainer(
            context = this,
            isExpandedProvider = { isCurrentlyExpanded },
            onDragDelta = { startX, startY, dx, dy ->
                val lp = layoutParams ?: return@OverlayTouchContainer
                val maxW = resources.displayMetrics.widthPixels
                val maxH = resources.displayMetrics.heightPixels
                val viewW = overlayContainer?.width?.takeIf { it > 0 } ?: (70 * density).toInt()
                val viewH = overlayContainer?.height?.takeIf { it > 0 } ?: (70 * density).toInt()
                lp.x = (startX + dx.toInt()).coerceIn(0, (maxW - viewW).coerceAtLeast(0))
                lp.y = (startY + dy.toInt()).coerceIn(0, (maxH - viewH).coerceAtLeast(0))
                if (!isCurrentlyExpanded) {
                    savedBubbleX = lp.x
                    savedBubbleY = lp.y
                }
                updateLayoutSafely()
            },
            getLayoutPosition = {
                val lp = layoutParams
                (lp?.x ?: 0) to (lp?.y ?: 0)
            },
            onOutsideTap = {
                if (isCurrentlyExpanded) {
                    BubbleStateHolder.setExpanded(false)
                }
            },
        )

        container.setViewTreeLifecycleOwner(owners)
        container.setViewTreeViewModelStoreOwner(owners)
        container.setViewTreeSavedStateRegistryOwner(owners)

        val composeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owners)
            setViewTreeViewModelStoreOwner(owners)
            setViewTreeSavedStateRegistryOwner(owners)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val isExpanded by BubbleStateHolder.isExpanded.collectAsStateWithLifecycle()
                val scanState by BubbleStateHolder.scanState.collectAsStateWithLifecycle()
                val lastSignal by BubbleStateHolder.lastSignal.collectAsStateWithLifecycle()
                val isAutoModeEnabled by BubbleStateHolder.isAutoModeEnabled.collectAsStateWithLifecycle()
                val isVoiceEnabled by BubbleStateHolder.isVoiceEnabled.collectAsStateWithLifecycle()
                val autoTimeframe by BubbleStateHolder.autoTimeframe.collectAsStateWithLifecycle()
                val autoCountdown by BubbleStateHolder.autoCountdown.collectAsStateWithLifecycle()
                val isGeminiEnabled by BubbleStateHolder.isGeminiEnabled.collectAsStateWithLifecycle()
                val geminiStatusText by BubbleStateHolder.geminiStatusText.collectAsStateWithLifecycle()
                val indicatorSummary by BubbleStateHolder.indicatorSummary.collectAsStateWithLifecycle()

                OverlayBubbleRoot(
                    isExpanded = isExpanded,
                    scanState = scanState,
                    lastSignal = lastSignal,
                    isAutoModeEnabled = isAutoModeEnabled,
                    isVoiceEnabled = isVoiceEnabled,
                    selectedTimeframe = autoTimeframe,
                    autoCountdown = autoCountdown,
                    isGeminiEnabled = isGeminiEnabled,
                    geminiStatusText = geminiStatusText,
                    indicatorSummary = indicatorSummary,
                    onBubbleTap = { BubbleStateHolder.setExpanded(true) },
                    onMinimize = { BubbleStateHolder.setExpanded(false) },
                    onCloseService = { stopBubbleService() },
                    onToggleAutoMode = {
                        BubbleStateHolder.setAutoModeEnabled(!isAutoModeEnabled)
                    },
                    onToggleVoice = {
                        BubbleStateHolder.setVoiceEnabled(!isVoiceEnabled)
                    },
                    onSelectTimeframe = { tf ->
                        BubbleStateHolder.setAutoTimeframe(tf, context = this@FloatingBubbleService)
                    },
                    onPredict = {
                        BubbleStateHolder.triggerPredict(
                            scope = serviceScope,
                            captureScreenFrame = {
                                captureSingleScreenFrame(
                                    allowConsentPrompt = true,
                                    hideOverlay = true,
                                )
                            },
                            geminiContext = this@FloatingBubbleService,
                        )
                    },
                )
            }
        }

        container.addView(composeView)
        overlayContainer = container

        try {
            windowManager.addView(container, params)
        } catch (_: Exception) {
            BubbleStateHolder.setServiceRunning(false)
            stopSelf()
            return
        }

        serviceScope.launch {
            BubbleStateHolder.isExpanded.collectLatest { expanded ->
                updateExpandedWindowMode(expanded)
            }
        }
    }

    private sealed interface SessionStartResult {
        data object Ready : SessionStartResult
        data object NeedsConsent : SessionStartResult
        data class Failed(val reason: String) : SessionStartResult
    }

    private fun hasActiveProjectionSession(): Boolean = synchronized(sessionLock) {
        activeProjection != null && activeVirtualDisplay != null && activeImageReader != null
    }

    /**
     * Reuses the persistent MediaProjection + VirtualDisplay + ImageReader session.
     * Requests screen capture permission ONLY when no active projection exists or after
     * the system stopped it via MediaProjection.Callback.onStop().
     */
    private suspend fun captureSingleScreenFrame(
        allowConsentPrompt: Boolean = true,
        hideOverlay: Boolean = true,
    ): ScreenCaptureOutcome =
        withContext(Dispatchers.Main.immediate) {
            val projectionManager =
                getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                    ?: return@withContext ScreenCaptureOutcome.Failed("MediaProjection unavailable")

            if (!hasActiveProjectionSession()) {
                if (!allowConsentPrompt && !ScreenCaptureStore.hasValidToken()) {
                    return@withContext ScreenCaptureOutcome.Failed("projection inactive")
                }
            }

            if (hideOverlay) {
                setOverlayHiddenForCapture(true)
            }
            try {
                if (!hasActiveProjectionSession()) {
                    var startResult = startOrReuseProjectionFromToken(projectionManager)
                    if (startResult is SessionStartResult.NeedsConsent) {
                        if (!allowConsentPrompt) {
                            return@withContext ScreenCaptureOutcome.Failed("projection inactive")
                        }
                        val granted = ScreenCaptureStore.requestFreshConsentViaTrampoline(
                            this@FloatingBubbleService,
                        )
                        if (!granted) {
                            return@withContext ScreenCaptureOutcome.Failed("permission denied")
                        }
                        startResult = startOrReuseProjectionFromToken(projectionManager)
                    }
                    when (startResult) {
                        is SessionStartResult.Ready -> Unit
                        is SessionStartResult.NeedsConsent -> {
                            return@withContext ScreenCaptureOutcome.Failed("capture rejected by system")
                        }
                        is SessionStartResult.Failed -> {
                            return@withContext ScreenCaptureOutcome.Failed(startResult.reason)
                        }
                    }
                } else {
                    resizeProjectionIfActive()
                }

                // Wait for compositor to render the underlying chart cleanly when the overlay was hidden
                val beforeSeq = if (hideOverlay) {
                    val seq = frameCounter.get()
                    delay(220L)
                    seq
                } else {
                    0L
                }

                val bitmap = grabLatestNonBlankBitmap(afterSeq = beforeSeq)
                if (bitmap != null) {
                    ScreenCaptureOutcome.Captured(bitmap)
                } else {
                    ScreenCaptureOutcome.Failed("capture failed (timeout waiting for frame)")
                }
            } finally {
                if (hideOverlay) {
                    setOverlayHiddenForCapture(false)
                }
            }
        }

    /**
     * Starts a single continuous MediaProjection + VirtualDisplay + ImageReader session from
     * a pending consent token, upgrading the foreground service to mediaProjection first as
     * required on Android 14+.
     */
    private fun startOrReuseProjectionFromToken(
        projectionManager: MediaProjectionManager,
    ): SessionStartResult {
        if (hasActiveProjectionSession()) {
            resizeProjectionIfActive()
            return SessionStartResult.Ready
        }

        val token: ScreenCaptureToken = ScreenCaptureStore.peekToken()
            ?: return SessionStartResult.NeedsConsent

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                startServiceForeground(includeMediaProjection = true)
            } catch (_: SecurityException) {
                ScreenCaptureStore.invalidateToken(markNeedsRefresh = true)
                return SessionStartResult.NeedsConsent
            }
        }

        val projection = try {
            projectionManager.getMediaProjection(token.resultCode, token.data)
        } catch (_: SecurityException) {
            downgradeForegroundIfIdle()
            ScreenCaptureStore.invalidateToken(markNeedsRefresh = true)
            return SessionStartResult.NeedsConsent
        } catch (_: IllegalStateException) {
            downgradeForegroundIfIdle()
            ScreenCaptureStore.invalidateToken(markNeedsRefresh = true)
            return SessionStartResult.NeedsConsent
        }

        if (projection == null) {
            downgradeForegroundIfIdle()
            ScreenCaptureStore.invalidateToken(markNeedsRefresh = true)
            return SessionStartResult.NeedsConsent
        }

        val thread = HandlerThread("qx_screen_capture").apply { start() }
        val handler = Handler(thread.looper)
        val (capWidth, capHeight, densityDpi) = getCaptureDimensions()
        var reader: ImageReader? = null
        var callback: MediaProjection.Callback? = null
        var virtualDisplay: VirtualDisplay? = null

        return try {
            reader = ImageReader.newInstance(capWidth, capHeight, PixelFormat.RGBA_8888, 3)

            // Register callback BEFORE createVirtualDisplay (required on Android 14+)
            callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    val isCurrent = synchronized(sessionLock) {
                        activeProjection === projection
                    }
                    if (isCurrent) {
                        releaseProjectionSession(byUser = false, stopProjection = false)
                        serviceScope.launch(Dispatchers.Main.immediate) {
                            if (BubbleStateHolder.isServiceRunning.value && !isStoppingService) {
                                try {
                                    startServiceForeground(includeMediaProjection = false)
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                }
            }
            projection.registerCallback(callback, handler)

            synchronized(sessionLock) {
                activeProjection = projection
                activeCallback = callback
                activeImageReader = reader
                captureThread = thread
                captureHandler = handler
                currentCapWidth = capWidth
                currentCapHeight = capHeight
                currentDensityDpi = densityDpi
                frameCounter.set(0L)
            }

            attachContinuousFrameListener(reader, handler)

            virtualDisplay = projection.createVirtualDisplay(
                "QXChartCapture",
                capWidth,
                capHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )

            if (virtualDisplay == null) {
                releaseProjectionSession(byUser = false, stopProjection = true)
                downgradeForegroundIfIdle()
                return SessionStartResult.Failed("failed to create virtual display")
            }

            synchronized(sessionLock) {
                activeVirtualDisplay = virtualDisplay
            }
            ScreenCaptureStore.setProjectionActive()
            SessionStartResult.Ready
        } catch (_: SecurityException) {
            releasePartialSetup(projection, callback, virtualDisplay, reader, thread)
            downgradeForegroundIfIdle()
            ScreenCaptureStore.invalidateToken(markNeedsRefresh = true)
            SessionStartResult.NeedsConsent
        } catch (e: Exception) {
            releasePartialSetup(projection, callback, virtualDisplay, reader, thread)
            downgradeForegroundIfIdle()
            ScreenCaptureStore.invalidateToken(markNeedsRefresh = true)
            SessionStartResult.Failed("capture failed (${e.javaClass.simpleName})")
        }
    }

    private fun releasePartialSetup(
        projection: MediaProjection?,
        callback: MediaProjection.Callback?,
        virtualDisplay: VirtualDisplay?,
        reader: ImageReader?,
        thread: HandlerThread?,
    ) {
        synchronized(sessionLock) {
            if (activeProjection === projection) {
                activeProjection = null
                activeCallback = null
                activeVirtualDisplay = null
                activeImageReader = null
                captureThread = null
                captureHandler = null
                currentCapWidth = 0
                currentCapHeight = 0
                currentDensityDpi = 0
                try {
                    latestImage?.close()
                } catch (_: Exception) {
                }
                latestImage = null
            }
        }
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        try {
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
        } catch (_: Exception) {
        }
        try {
            if (callback != null) {
                projection?.unregisterCallback(callback)
            }
            projection?.stop()
        } catch (_: Exception) {
        }
        try {
            thread?.quitSafely()
        } catch (_: Exception) {
        }
    }

    private fun downgradeForegroundIfIdle() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !hasActiveProjectionSession() &&
            !isStoppingService
        ) {
            try {
                startServiceForeground(includeMediaProjection = false)
            } catch (_: Exception) {
            }
        }
    }

    private fun resizeProjectionIfActive() {
        val (newW, newH, newDpi) = getCaptureDimensions()
        val oldReaderToClose: ImageReader?
        val oldImageToClose: Image?

        var resizeFailed = false
        synchronized(sessionLock) {
            val vd = activeVirtualDisplay ?: return
            val handler = captureHandler ?: return
            if (activeProjection == null) return
            if (currentCapWidth == newW && currentCapHeight == newH && activeImageReader != null) {
                return
            }

            val newReader = try {
                ImageReader.newInstance(newW, newH, PixelFormat.RGBA_8888, 3)
            } catch (_: Exception) {
                return
            }

            oldReaderToClose = activeImageReader
            oldImageToClose = latestImage
            latestImage = null
            activeImageReader = newReader
            currentCapWidth = newW
            currentCapHeight = newH
            currentDensityDpi = newDpi
            attachContinuousFrameListener(newReader, handler)

            try {
                vd.resize(newW, newH, newDpi)
                vd.setSurface(newReader.surface)
            } catch (_: Exception) {
                resizeFailed = true
            }
        }

        try {
            oldImageToClose?.close()
        } catch (_: Exception) {
        }
        try {
            oldReaderToClose?.setOnImageAvailableListener(null, null)
            oldReaderToClose?.close()
        } catch (_: Exception) {
        }

        if (resizeFailed) {
            releaseProjectionSession(byUser = false, stopProjection = true)
            downgradeForegroundIfIdle()
        }
    }

    private fun attachContinuousFrameListener(reader: ImageReader, handler: Handler) {
        reader.setOnImageAvailableListener({ ir ->
            val img = try {
                ir.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            var seq = 0L
            var kept = false
            synchronized(sessionLock) {
                if (activeImageReader === ir) {
                    val previous = latestImage
                    latestImage = img
                    kept = true
                    try {
                        previous?.close()
                    } catch (_: Exception) {
                    }
                    seq = frameCounter.incrementAndGet()
                }
            }

            if (!kept) {
                try {
                    img.close()
                } catch (_: Exception) {
                }
                return@setOnImageAvailableListener
            }

            pendingFrameWaiter?.complete(seq)
        }, handler)
    }

    private suspend fun grabLatestNonBlankBitmap(afterSeq: Long): Bitmap? {
        var targetSeq = afterSeq
        if (frameCounter.get() <= targetSeq) {
            awaitNextFrame(targetSeq, timeoutMs = 700L)
        }

        var attempt = 0
        while (attempt < 3) {
            val bitmap = copyLatestImageToBitmap()
            if (bitmap != null && !isMostlyBlankFrame(bitmap)) {
                return bitmap
            }
            bitmap?.recycle()
            if (attempt < 2) {
                targetSeq = frameCounter.get()
                val newSeq = awaitNextFrame(targetSeq, timeoutMs = 600L)
                if (newSeq == null && !hasActiveProjectionSession()) {
                    return null
                }
            }
            attempt++
        }
        return null
    }

    private suspend fun awaitNextFrame(afterSeq: Long, timeoutMs: Long): Long? {
        val waiter = CompletableDeferred<Long>()
        pendingFrameWaiter = waiter
        return try {
            if (frameCounter.get() > afterSeq) {
                frameCounter.get()
            } else {
                withTimeoutOrNull(timeoutMs) {
                    waiter.await()
                }
            }
        } finally {
            if (pendingFrameWaiter === waiter) {
                pendingFrameWaiter = null
            }
        }
    }

    private fun copyLatestImageToBitmap(): Bitmap? {
        synchronized(sessionLock) {
            var img = latestImage
            if (img == null) {
                val reader = activeImageReader ?: return null
                img = try {
                    reader.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return null
                latestImage = img
                frameCounter.incrementAndGet()
            }

            return try {
                val planes = img.planes
                if (planes.isEmpty()) return null
                val plane = planes[0]
                val buffer = plane.buffer
                buffer.rewind()
                if (!buffer.hasRemaining()) return null

                val targetWidth = img.width
                val targetHeight = img.height
                if (targetWidth <= 0 || targetHeight <= 0) return null

                val pixelStride = plane.pixelStride.coerceAtLeast(4)
                val rowStride = plane.rowStride
                val rowPadding = (rowStride - pixelStride * targetWidth).coerceAtLeast(0)
                val paddedWidth = targetWidth + (rowPadding / pixelStride)

                val rawBitmap = Bitmap.createBitmap(
                    paddedWidth,
                    targetHeight,
                    Bitmap.Config.ARGB_8888,
                )
                rawBitmap.copyPixelsFromBuffer(buffer)

                if (paddedWidth != targetWidth) {
                    val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, targetWidth, targetHeight)
                    rawBitmap.recycle()
                    cropped
                } else {
                    rawBitmap
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun releaseProjectionSession(byUser: Boolean, stopProjection: Boolean) {
        val proj: MediaProjection?
        val cb: MediaProjection.Callback?
        val vd: VirtualDisplay?
        val reader: ImageReader?
        val img: Image?
        val thread: HandlerThread?

        synchronized(sessionLock) {
            proj = activeProjection
            cb = activeCallback
            vd = activeVirtualDisplay
            reader = activeImageReader
            img = latestImage
            thread = captureThread

            activeProjection = null
            activeCallback = null
            activeVirtualDisplay = null
            activeImageReader = null
            latestImage = null
            captureThread = null
            captureHandler = null
            currentCapWidth = 0
            currentCapHeight = 0
            currentDensityDpi = 0
            pendingFrameWaiter?.cancel()
            pendingFrameWaiter = null
        }

        try {
            img?.close()
        } catch (_: Exception) {
        }
        try {
            vd?.release()
        } catch (_: Exception) {
        }
        try {
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
        } catch (_: Exception) {
        }
        try {
            if (cb != null) {
                proj?.unregisterCallback(cb)
            }
            if (stopProjection) {
                proj?.stop()
            }
        } catch (_: Exception) {
        }
        try {
            thread?.quitSafely()
        } catch (_: Exception) {
        }

        ScreenCaptureStore.onProjectionStopped(byUser = byUser)
    }

    private fun isMostlyBlankFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        val stepX = (w / 8).coerceAtLeast(1)
        val stepY = (h / 8).coerceAtLeast(1)
        for (y in stepY / 2 until h step stepY) {
            for (x in stepX / 2 until w step stepX) {
                val px = bitmap.getPixel(x, y)
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                if (r > 6 || g > 6 || b > 6) return false
            }
        }
        return true
    }

    private fun getCaptureDimensions(): Triple<Int, Int, Int> {
        val metrics = resources.displayMetrics
        val rawW = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.width()
        } else {
            metrics.widthPixels
        }.coerceAtLeast(360)
        val rawH = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.height()
        } else {
            metrics.heightPixels
        }.coerceAtLeast(640)

        // Keep up to 1080px width for crisp OCR of top pair label + accurate candle edges
        val capW = min(rawW, 1080)
        val capH = ((rawH.toLong() * capW.toLong()) / rawW.toLong()).toInt().coerceAtLeast(320)
        return Triple(capW, capH, metrics.densityDpi)
    }

    private fun setOverlayHiddenForCapture(hidden: Boolean) {
        val container = overlayContainer ?: return
        val lp = layoutParams ?: return
        container.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        lp.alpha = if (hidden) 0f else 1f
        updateLayoutSafely()
    }

    private fun updateExpandedWindowMode(expanded: Boolean) {
        if (isCurrentlyExpanded == expanded) return
        isCurrentlyExpanded = expanded
        val lp = layoutParams ?: return
        val density = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels

        if (expanded) {
            lp.flags = EXPANDED_FLAGS
            val cardWidthPx = (300 * density).toInt()
            val estCardHeightPx = (420 * density).toInt()
            val marginPx = (12 * density).toInt()
            val maxX = (screenW - cardWidthPx - marginPx).coerceAtLeast(marginPx)
            val maxY = (screenH - estCardHeightPx - marginPx).coerceAtLeast((36 * density).toInt())
            lp.x = savedBubbleX.coerceIn(marginPx, maxX)
            lp.y = savedBubbleY.coerceIn((36 * density).toInt(), maxY)
        } else {
            lp.flags = COLLAPSED_FLAGS
            val bubbleSizePx = (70 * density).toInt()
            lp.x = savedBubbleX.coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
            lp.y = savedBubbleY.coerceIn(0, (screenH - bubbleSizePx).coerceAtLeast(0))
        }
        updateLayoutSafely()
    }

    private fun clampAndUpdateCurrentPosition() {
        val lp = layoutParams ?: return
        val container = overlayContainer ?: return
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val viewW = container.width.coerceAtLeast(1)
        val viewH = container.height.coerceAtLeast(1)
        lp.x = lp.x.coerceIn(0, (screenW - viewW).coerceAtLeast(0))
        lp.y = lp.y.coerceIn(0, (screenH - viewH).coerceAtLeast(0))
        if (!isCurrentlyExpanded) {
            savedBubbleX = lp.x
            savedBubbleY = lp.y
        }
        updateLayoutSafely()
    }

    private fun updateLayoutSafely() {
        val container = overlayContainer ?: return
        val lp = layoutParams ?: return
        if (!Settings.canDrawOverlays(this)) {
            stopBubbleService()
            return
        }
        try {
            if (container.isAttachedToWindow) {
                windowManager.updateViewLayout(container, lp)
            }
        } catch (_: SecurityException) {
            stopBubbleService()
        } catch (_: IllegalArgumentException) {
            // View was detached concurrently
        }
    }

    private fun removeOverlaySafely() {
        val container = overlayContainer ?: return
        overlayContainer = null
        try {
            if (container.isAttachedToWindow) {
                windowManager.removeViewImmediate(container)
            }
        } catch (_: Exception) {
            // Safe cleanup if window token already invalidated
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_text)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, FloatingBubbleService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bubble_notify)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPendingIntent)
            .addAction(
                R.drawable.ic_bubble_notify,
                getString(R.string.notification_stop_action),
                stopPendingIntent,
            )
            .build()
    }

    companion object {
        const val ACTION_START = "com.example.action.START_BUBBLE"
        const val ACTION_INIT_PROJECTION = "com.example.action.INIT_PROJECTION"
        const val ACTION_STOP = "com.example.action.STOP_BUBBLE"
        private const val CHANNEL_ID = "qx_bubble_channel"
        private const val NOTIFICATION_ID = 4109

        private const val COLLAPSED_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        private const val EXPANDED_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        fun start(context: Context) {
            val intent = Intent(context, FloatingBubbleService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun initProjection(context: Context) {
            val intent = Intent(context, FloatingBubbleService::class.java).apply {
                action = ACTION_INIT_PROJECTION
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingBubbleService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}

private class OverlayLifecycleOwners :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val viewModelStore = ViewModelStore()

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun createAndResume() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun destroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        viewModelStore.clear()
    }
}

private class OverlayTouchContainer(
    context: Context,
    private val isExpandedProvider: () -> Boolean,
    private val onDragDelta: (startX: Int, startY: Int, dx: Float, dy: Float) -> Unit,
    private val getLayoutPosition: () -> Pair<Int, Int>,
    private val onOutsideTap: () -> Unit,
) : FrameLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = context.resources.displayMetrics.density

    private var downRawX = 0f
    private var downRawY = 0f
    private var startParamX = 0
    private var startParamY = 0
    private var isDragging = false
    private var trackingDragCandidate = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            if (!isDragging && isExpandedProvider()) {
                onOutsideTap()
            }
            return false
        }

        val expanded = isExpandedProvider()

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                val pos = getLayoutPosition()
                startParamX = pos.first
                startParamY = pos.second
                isDragging = false

                trackingDragCandidate = if (!expanded) {
                    true
                } else {
                    val headerH = 50f * density
                    val rightButtonsW = 92f * density
                    ev.y <= headerH && ev.x < (width - rightButtonsW)
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                if (!trackingDragCandidate) {
                    return super.dispatchTouchEvent(ev)
                }
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!isDragging && hypot(dx, dy) > touchSlop) {
                    isDragging = true
                    val cancelEvent = MotionEvent.obtain(ev).apply {
                        action = MotionEvent.ACTION_CANCEL
                    }
                    super.dispatchTouchEvent(cancelEvent)
                    cancelEvent.recycle()
                }
                if (isDragging) {
                    onDragDelta(startParamX, startParamY, dx, dy)
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = isDragging
                isDragging = false
                trackingDragCandidate = false
                if (wasDragging) {
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}
