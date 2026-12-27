package com.example.callmemorecorder

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!RecorderPrefs.isAutoRecordAllEnabled(context)) return

        val hasMic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val hasPhone = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        if (hasMic && hasPhone) {
            val serviceIntent = Intent(context, CallRecorderService::class.java).apply {
                action = CallRecorderService.ACTION_WATCH_CALLS
                putExtra(CallRecorderService.EXTRA_AUTO_RECORD, true)
            }
            ContextCompat.startForegroundService(context, serviceIntent)
        }
    }
}
