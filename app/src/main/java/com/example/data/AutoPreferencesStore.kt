package com.example.data

import android.content.Context
import com.example.model.CandleTimeframe

object AutoPreferencesStore {
    private const val PREFS_NAME = "qx_signal_bubble_prefs"
    private const val KEY_AUTO_TIMEFRAME_MINUTES = "auto_timeframe_minutes"

    fun loadTimeframe(context: Context): CandleTimeframe {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedMinutes = prefs.getInt(KEY_AUTO_TIMEFRAME_MINUTES, CandleTimeframe.DEFAULT.minutes)
        return CandleTimeframe.fromMinutes(savedMinutes)
    }

    fun saveTimeframe(context: Context, timeframe: CandleTimeframe) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_AUTO_TIMEFRAME_MINUTES, timeframe.minutes).apply()
    }
}
