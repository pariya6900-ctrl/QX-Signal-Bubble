package com.example.data

import android.app.Activity
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private val _consentStatus = MutableStateFlow(ScreenConsentStatus.NOT_REQUESTED)
    val consentStatus: StateFlow<ScreenConsentStatus> = _consentStatus.asStateFlow()

    var hasPromptedOnceInSession: Boolean = false
        private set

    fun setConsentGranted(code: Int, data: Intent) {
        hasPromptedOnceInSession = true
        resultCode = code
        consentData = Intent(data)
        _consentStatus.value = ScreenConsentStatus.GRANTED
    }

    fun setConsentDenied() {
        hasPromptedOnceInSession = true
        resultCode = Activity.RESULT_CANCELED
        consentData = null
        _consentStatus.value = ScreenConsentStatus.DENIED
    }

    fun hasValidToken(): Boolean = resultCode == Activity.RESULT_OK && consentData != null

    fun peekToken(): ScreenCaptureToken? {
        val data = consentData ?: return null
        if (resultCode != Activity.RESULT_OK) return null
        return ScreenCaptureToken(resultCode, Intent(data))
    }

    fun onProjectionConsumed() {
        // Android 14+ (API 34+) enforces single-use MediaProjection consent tokens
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
}
