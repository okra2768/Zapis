package com.example.callmemorecorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

data class PeerInfo(
    val name: String?,
    val phoneNumber: String?
) {
    fun displayTitle(): String = when {
        !name.isNullOrBlank() && !phoneNumber.isNullOrBlank() -> "$name ($phoneNumber)"
        !name.isNullOrBlank() -> name
        !phoneNumber.isNullOrBlank() -> phoneNumber
        else -> "Неизвестный собеседник"
    }
}

object ContactResolver {

    fun resolveForActiveCall(context: Context, fallbackNumber: String? = null): PeerInfo {
        val number = fallbackNumber?.takeIf { it.isNotBlank() }
            ?: queryLatestCallLogNumber(context)
        val name = number?.let { queryContactName(context, it) }
        return PeerInfo(name = name, phoneNumber = number)
    }

    fun queryLatestCallLogNumber(context: Context): String? {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CALL_LOG
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null

        val projection = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE)
        return try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                    if (idx >= 0) cursor.getString(idx)?.trim()?.ifBlank { null } else null
                } else {
                    null
                }
            }
        } catch (_: SecurityException) {
            null
        }
    }

    fun queryContactName(context: Context, phoneNumber: String): String? {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null

        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber)
        )
        val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
        return try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.trim()?.ifBlank { null } else null
                } else {
                    null
                }
            }
        } catch (_: SecurityException) {
            null
        }
    }
}
