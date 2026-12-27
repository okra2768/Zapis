package com.example.callmemorecorder

import android.content.Context
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi

class CallStateTracker(
    private val context: Context,
    private val onStateChanged: (phase: CallPhase, incomingNumber: String?) -> Unit
) {
    enum class CallPhase { IDLE, RINGING, OFFHOOK }

    private val telephonyManager =
        context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager

    private var api31Callback: TelephonyCallback? = null
    private var legacyListener: PhoneStateListener? = null
    private var isRegistered = false

    fun start() {
        if (isRegistered) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = createApi31Callback()
            api31Callback = cb
            telephonyManager.registerTelephonyCallback(context.mainExecutor, cb)
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    onStateChanged(mapState(state), phoneNumber)
                }
            }
            legacyListener = listener
            @Suppress("DEPRECATION")
            telephonyManager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
        }
        isRegistered = true
    }

    fun stop() {
        if (!isRegistered) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            api31Callback?.let { telephonyManager.unregisterTelephonyCallback(it) }
            api31Callback = null
        } else {
            @Suppress("DEPRECATION")
            legacyListener?.let {
                telephonyManager.listen(it, PhoneStateListener.LISTEN_NONE)
            }
            legacyListener = null
        }
        isRegistered = false
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun createApi31Callback(): TelephonyCallback =
        object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                onStateChanged(mapState(state), null)
            }
        }

    private fun mapState(state: Int): CallPhase = when (state) {
        TelephonyManager.CALL_STATE_RINGING -> CallPhase.RINGING
        TelephonyManager.CALL_STATE_OFFHOOK -> CallPhase.OFFHOOK
        else -> CallPhase.IDLE
    }
}
