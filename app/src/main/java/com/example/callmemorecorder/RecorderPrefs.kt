package com.example.callmemorecorder

import android.content.Context

object RecorderPrefs {
    private const val PREFS_NAME = "recorder_prefs"
    private const val KEY_AUTO_RECORD_ALL = "auto_record_all"

    fun isAutoRecordAllEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_RECORD_ALL, true)

    fun setAutoRecordAllEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_RECORD_ALL, enabled)
            .apply()
    }
}
