package com.example.callmemorecorder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecordingRecord(
    val fileName: String,
    val contactName: String?,
    val phoneNumber: String?,
    val createdAtMillis: Long,
    val endedAtMillis: Long,
    val durationMs: Long
) {
    fun file(context: Context): File = File(CallRecorderService.recordingsDir(context), fileName)

    fun displayName(): String = when {
        !contactName.isNullOrBlank() && !phoneNumber.isNullOrBlank() -> "$contactName • $phoneNumber"
        !contactName.isNullOrBlank() -> contactName
        !phoneNumber.isNullOrBlank() -> phoneNumber
        else -> fileName
    }

    fun formattedDateTime(locale: Locale = Locale.getDefault()): String {
        if (createdAtMillis <= 0L) return "Дата и время неизвестны"
        return SimpleDateFormat("dd.MM.yyyy HH:mm:ss", locale).format(Date(createdAtMillis))
    }

    fun formattedTimeRange(locale: Locale = Locale.getDefault()): String {
        if (createdAtMillis <= 0L) return "—"
        val timeFmt = SimpleDateFormat("HH:mm:ss", locale)
        val startStr = timeFmt.format(Date(createdAtMillis))
        if (endedAtMillis <= 0L || endedAtMillis < createdAtMillis) return startStr
        return "$startStr – ${timeFmt.format(Date(endedAtMillis))}"
    }
}

object RecordingMetadataStore {
    private const val META_FILE = "metadata.json"

    private fun metaFile(context: Context): File =
        File(CallRecorderService.recordingsDir(context), META_FILE)

    @Synchronized
    fun upsert(context: Context, record: RecordingRecord) {
        val dir = CallRecorderService.recordingsDir(context).apply { mkdirs() }
        val all = loadAll(context).associateBy { it.fileName }.toMutableMap()
        all[record.fileName] = record
        saveAll(File(dir, META_FILE), all.values.sortedByDescending { it.createdAtMillis })
    }

    @Synchronized
    fun remove(context: Context, fileName: String) {
        val file = metaFile(context)
        if (!file.exists()) return
        val remaining = loadAll(context).filterNot { it.fileName == fileName }
        saveAll(file, remaining)
    }

    @Synchronized
    fun loadAll(context: Context): List<RecordingRecord> {
        val file = metaFile(context)
        if (!file.exists()) return emptyList()

        return try {
            val array = JSONArray(file.readText())
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val name = obj.optString("fileName").ifBlank { continue }
                    val createdAt = obj.optLong("createdAtMillis", 0L)
                    val duration = obj.optLong("durationMs", 0L)
                    val endedAt = obj.optLong(
                        "endedAtMillis",
                        if (createdAt > 0L) createdAt + duration else 0L
                    )
                    add(
                        RecordingRecord(
                            fileName = name,
                            contactName = obj.optString("contactName").ifBlank { null },
                            phoneNumber = obj.optString("phoneNumber").ifBlank { null },
                            createdAtMillis = createdAt,
                            endedAtMillis = endedAt,
                            durationMs = duration
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAll(file: File, records: List<RecordingRecord>) {
        val array = JSONArray()
        records.forEach { r ->
            array.put(
                JSONObject().apply {
                    put("fileName", r.fileName)
                    put("contactName", r.contactName ?: "")
                    put("phoneNumber", r.phoneNumber ?: "")
                    put("createdAtMillis", r.createdAtMillis)
                    put("endedAtMillis", r.endedAtMillis)
                    put("dateTime", r.formattedDateTime(Locale.US))
                    put("durationMs", r.durationMs)
                }
            )
        }
        file.writeText(array.toString(2))
    }
}
