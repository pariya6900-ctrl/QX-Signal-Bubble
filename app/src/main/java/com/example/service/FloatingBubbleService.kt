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
import com.example.ui.overlay.OverlayBubbleRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBubbleService()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            BubbleStateHolder.setServiceRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        startServiceForeground(includeMediaProjection = false)

        if (overlayContainer == null) {
            setupOverlayWindow()
        }
        BubbleStateHolder.setServiceRunning(true)
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampAndUpdateCurrentPosition()
    }

    override fun onDestroy() {
        removeOverlaySafely()
        overlayOwners?.destroy()
        overlayOwners = null
        serviceScope.cancel()
        BubbleStateHolder.setServiceRunning(false)
        super.onDestroy()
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
        BubbleStateHolder.setServiceRunning(false)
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

                OverlayBubbleRoot(
                    isExpanded = isExpanded,
                    scanState = scanState,
                    lastSignal = lastSignal,
                    onBubbleTap = { BubbleStateHolder.setExpanded(true) },
                    onMinimize = { BubbleStateHolder.setExpanded(false) },
                    onCloseService = { stopBubbleService() },
                    onPredict = {
                        BubbleStateHolder.triggerPredict(
                            scope = serviceScope,
                            captureScreenFrame = { captureSingleScreenFrame() },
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

    /**
     * Ensures valid MediaProjection consent (requesting fresh consent via transparent trampoline if
     * missing or already consumed on Android 14+), hides the overlay card during capture, captures
     * a single non-blank frame, stops the projection cleanly, and restores the overlay.
     */
    private suspend fun captureSingleScreenFrame(): ScreenCaptureOutcome =
        withContext(Dispatchers.Main.immediate) {
            val projectionManager =
                getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                    ?: return@withContext ScreenCaptureOutcome.Failed("MediaProjection unavailable")

            setOverlayHiddenForCapture(true)
            try {
                var token = ScreenCaptureStore.peekToken()
                if (token == null) {
                    val granted = ScreenCaptureStore.requestFreshConsentViaTrampoline(this@FloatingBubbleService)
                    if (!granted) {
                        return@withContext ScreenCaptureOutcome.Failed("permission denied")
                    }
                    token = ScreenCaptureStore.peekToken()
                        ?: return@withContext ScreenCaptureOutcome.Failed("permission denied")
                }

                // Wait for compositor to render the underlying chart cleanly without the floating card
                delay(240L)

                val firstAttempt = attemptSingleFrameCapture(projectionManager, token)
                if (firstAttempt is SingleCaptureResult.Success) {
                    return@withContext ScreenCaptureOutcome.Captured(firstAttempt.bitmap)
                }

                // If Android 14+ invalidated/consumed the token, automatically request fresh consent once
                if (firstAttempt is SingleCaptureResult.TokenRejected) {
                    ScreenCaptureStore.invalidateToken(markNeedsRefresh = true)
                    val reGranted = ScreenCaptureStore.requestFreshConsentViaTrampoline(this@FloatingBubbleService)
                    if (!reGranted) {
                        return@withContext ScreenCaptureOutcome.Failed("permission denied")
                    }
                    val freshToken = ScreenCaptureStore.peekToken()
                        ?: return@withContext ScreenCaptureOutcome.Failed("permission denied")

                    delay(240L)
                    return@withContext when (val retry = attemptSingleFrameCapture(projectionManager, freshToken)) {
                        is SingleCaptureResult.Success -> ScreenCaptureOutcome.Captured(retry.bitmap)
                        is SingleCaptureResult.TokenRejected -> ScreenCaptureOutcome.Failed("capture rejected by system")
                        is SingleCaptureResult.Failed -> ScreenCaptureOutcome.Failed(retry.reason)
                    }
                }

                val reason = (firstAttempt as SingleCaptureResult.Failed).reason
                ScreenCaptureOutcome.Failed(reason)
            } finally {
                setOverlayHiddenForCapture(false)
            }
        }

    private sealed interface SingleCaptureResult {
        data class Success(val bitmap: Bitmap) : SingleCaptureResult
        data object TokenRejected : SingleCaptureResult
        data class Failed(val reason: String) : SingleCaptureResult
    }

    private suspend fun attemptSingleFrameCapture(
        projectionManager: MediaProjectionManager,
        token: ScreenCaptureToken,
    ): SingleCaptureResult {
        var projection: MediaProjection? = null
        var virtualDisplay: VirtualDisplay? = null
        var imageReader: ImageReader? = null
        var projectionCallback: MediaProjection.Callback? = null
        val captureThread = HandlerThread("qx_screen_capture").apply { start() }
        val captureHandler = Handler(captureThread.looper)

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    startServiceForeground(includeMediaProjection = true)
                } catch (_: SecurityException) {
                    return SingleCaptureResult.TokenRejected
                }
            }

            projection = try {
                projectionManager.getMediaProjection(token.resultCode, token.data)
            } catch (_: SecurityException) {
                return SingleCaptureResult.TokenRejected
            } catch (_: IllegalStateException) {
                return SingleCaptureResult.TokenRejected
            }

            if (projection == null) {
                return SingleCaptureResult.TokenRejected
            }

            val (capWidth, capHeight, densityDpi) = getCaptureDimensions()
            imageReader = ImageReader.newInstance(
                capWidth,
                capHeight,
                PixelFormat.RGBA_8888,
                3,
            )

            // Register callback BEFORE createVirtualDisplay (required on Android 14+)
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    // Clean shutdown hook
                }
            }
            projectionCallback = callback
            projection.registerCallback(callback, captureHandler)

            virtualDisplay = try {
                projection.createVirtualDisplay(
                    "QXChartCapture",
                    capWidth,
                    capHeight,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.surface,
                    null,
                    captureHandler,
                )
            } catch (_: SecurityException) {
                return SingleCaptureResult.TokenRejected
            }

            val captured = withTimeoutOrNull(2600L) {
                awaitSingleBitmap(imageReader, captureHandler, capWidth, capHeight)
            }

            if (captured != null) {
                SingleCaptureResult.Success(captured)
            } else {
                SingleCaptureResult.Failed("capture failed (timeout waiting for frame)")
            }
        } catch (e: SecurityException) {
            SingleCaptureResult.TokenRejected
        } catch (e: Exception) {
            SingleCaptureResult.Failed("capture failed (${e.javaClass.simpleName})")
        } finally {
            try {
                virtualDisplay?.release()
            } catch (_: Exception) {
            }
            try {
                imageReader?.setOnImageAvailableListener(null, null)
                imageReader?.close()
            } catch (_: Exception) {
            }
            try {
                projectionCallback?.let { projection?.unregisterCallback(it) }
                projection?.stop()
            } catch (_: Exception) {
            }
            captureThread.quitSafely()
            ScreenCaptureStore.onProjectionConsumed()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    startServiceForeground(includeMediaProjection = false)
                } catch (_: Exception) {
                }
            }
        }
    }

    private suspend fun awaitSingleBitmap(
        imageReader: ImageReader,
        handler: Handler,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? = suspendCancellableCoroutine { cont ->
        val completed = AtomicBoolean(false)
        val blankRetries = AtomicInteger(0)

        imageReader.setOnImageAvailableListener({ reader ->
            if (completed.get()) return@setOnImageAvailableListener
            val image = try {
                reader.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            try {
                val planes = image.planes
                if (planes.isEmpty()) {
                    image.close()
                    return@setOnImageAvailableListener
                }
                val plane = planes[0]
                val buffer = plane.buffer
                buffer.rewind()
                if (!buffer.hasRemaining()) {
                    image.close()
                    return@setOnImageAvailableListener
                }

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
                image.close()

                val finalBitmap = if (paddedWidth != targetWidth) {
                    val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, targetWidth, targetHeight)
                    rawBitmap.recycle()
                    cropped
                } else {
                    rawBitmap
                }

                // Skip up to 2 all-black/empty initial compositor frames if surface isn't ready yet
                if (isMostlyBlankFrame(finalBitmap) && blankRetries.incrementAndGet() <= 2) {
                    finalBitmap.recycle()
                    return@setOnImageAvailableListener
                }

                if (completed.compareAndSet(false, true)) {
                    if (cont.isActive) cont.resume(finalBitmap) else finalBitmap.recycle()
                } else {
                    finalBitmap.recycle()
                }
            } catch (_: Exception) {
                try {
                    image.close()
                } catch (_: Exception) {
                }
            }
        }, handler)

        cont.invokeOnCancellation {
            completed.set(true)
            try {
                imageReader.setOnImageAvailableListener(null, null)
            } catch (_: Exception) {
            }
        }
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
