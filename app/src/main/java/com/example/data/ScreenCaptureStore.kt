package com.example.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.ScreenCaptureConsentActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

enum class ScreenConsentStatus {
    NOT_REQUESTED,
    GRANTED,
    DENIED,
    NEEDS_REFRESH,
}

data class ScreenCaptureToken(
    val resultCode: Int,
    val data: Intent,
)

object ScreenCaptureStore {
    private var resultCode: Int = Activity.RESULT_CANCELED
    private var consentData: Intent? = null
    private var pendingConsentDeferred: CompletableDeferred<Boolean>? = null

    private val _consentStatus = MutableStateFlow(ScreenConsentStatus.NOT_REQUESTED)
    val consentStatus: StateFlow<ScreenConsentStatus> = _consentStatus.asStateFlow()

    var hasPromptedOnceInSession: Boolean = false
        private set

    fun setConsentGranted(code: Int, data: Intent) {
        hasPromptedOnceInSession = true
        resultCode = code
        consentData = Intent(data)
        _consentStatus.value = ScreenConsentStatus.GRANTED
        pendingConsentDeferred?.complete(true)
        pendingConsentDeferred = null
    }

    fun setConsentDenied() {
        hasPromptedOnceInSession = true
        resultCode = Activity.RESULT_CANCELED
        consentData = null
        _consentStatus.value = ScreenConsentStatus.DENIED
        pendingConsentDeferred?.complete(false)
        pendingConsentDeferred = null
    }

    fun hasValidToken(): Boolean = resultCode == Activity.RESULT_OK && consentData != null

    fun peekToken(): ScreenCaptureToken? {
        val data = consentData ?: return null
        if (resultCode != Activity.RESULT_OK) return null
        return ScreenCaptureToken(resultCode, Intent(data))
    }

    fun onProjectionConsumed() {
        // Android 14+ (API 34+) tokens are invalidated after a single MediaProjection / VirtualDisplay session
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            resultCode = Activity.RESULT_CANCELED
            consentData = null
            _consentStatus.value = ScreenConsentStatus.NEEDS_REFRESH
        }
    }

    fun invalidateToken(markNeedsRefresh: Boolean = true) {
        resultCode = Activity.RESULT_CANCELED
        consentData = null
        _consentStatus.value = if (markNeedsRefresh) {
            ScreenConsentStatus.NEEDS_REFRESH
        } else {
            ScreenConsentStatus.DENIED
        }
    }

    suspend fun requestFreshConsentViaTrampoline(context: Context): Boolean {
        pendingConsentDeferred?.cancel()
        val deferred = CompletableDeferred<Boolean>()
        pendingConsentDeferred = deferred

        val intent = Intent(context, ScreenCaptureConsentActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            )
        }
        return try {
            context.startActivity(intent)
            withTimeoutOrNull(30_000L) {
                deferred.await()
            } ?: run {
                pendingConsentDeferred = null
                false
            }
        } catch (_: Exception) {
            pendingConsentDeferred = null
            false
        }
    }
}
