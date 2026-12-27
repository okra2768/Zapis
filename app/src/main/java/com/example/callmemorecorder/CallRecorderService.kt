package com.example.callmemorecorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CallRecorderService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var recordingStartMillis: Long = 0L
    private var currentPeer: PeerInfo = PeerInfo(null, null)
    private var lookupJob: Job? = null

    private var callStateTracker: CallStateTracker? = null
    private var autoRecordEnabled = true
    private var startedByCall = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        autoRecordEnabled = RecorderPrefs.isAutoRecordAllEnabled(this)

        callStateTracker = CallStateTracker(this) { phase, incomingNumber ->
            _callPhase.value = phase

            when (phase) {
                CallStateTracker.CallPhase.RINGING -> schedulePeerLookup(incomingNumber)
                CallStateTracker.CallPhase.OFFHOOK -> {
                    schedulePeerLookup(incomingNumber)
                    if (autoRecordEnabled && recorder == null) {
                        startedByCall = true
                        startRecording()
                    }
                }
                CallStateTracker.CallPhase.IDLE -> {
                    if (startedByCall && recorder != null) {
                        startedByCall = false
                        stopRecording()
                        ensureForeground("Ожидание звонков...")
                    }
                }
            }
        }
    }

    private fun schedulePeerLookup(fallbackNumber: String?) {
        lookupJob?.cancel()
        lookupJob = serviceScope.launch {
            repeat(3) { attempt ->
                val resolved = ContactResolver.resolveForActiveCall(
                    this@CallRecorderService,
                    fallbackNumber = fallbackNumber
                )
                if (resolved.phoneNumber != null || resolved.name != null) {
                    currentPeer = resolved
                    _activePeer.value = resolved
                    updateRecordingNotification()
                    return@launch
                }
                if (attempt < 2) delay(700L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        autoRecordEnabled = intent?.getBooleanExtra(
            EXTRA_AUTO_RECORD,
            RecorderPrefs.isAutoRecordAllEnabled(this)
        ) ?: RecorderPrefs.isAutoRecordAllEnabled(this)
        RecorderPrefs.setAutoRecordAllEnabled(this, autoRecordEnabled)

        when (intent?.action) {
            ACTION_WATCH_CALLS, null -> {
                ensureForeground(
                    if (autoRecordEnabled) "Автозапись всех звонков включена" else "Ожидание звонков..."
                )
                callStateTracker?.start()
            }
            ACTION_START -> {
                startedByCall = false
                callStateTracker?.start()
                startRecording()
            }
            ACTION_STOP -> {
                startedByCall = false
                stopRecording()
                if (!autoRecordEnabled) {
                    callStateTracker?.stop()
                    stopSelf()
                } else {
                    ensureForeground("Автозапись всех звонков включена")
                }
            }
        }
        return START_STICKY
    }

    private fun ensureForeground(text: String) {
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(text))
    }

    private fun updateRecordingNotification() {
        if (!_isRecording.value) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification("Запись: ${currentPeer.displayTitle()}"))
    }

    private fun startRecording() {
        if (recorder != null) return

        val dir = recordingsDir(this).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safePhone = currentPeer.phoneNumber
            ?.replace(Regex("[^+0-9]"), "")
            ?.takeIf { it.isNotEmpty() }
            ?.let { "_$it" }
            .orEmpty()

        outputFile = File(dir, "call_${stamp}${safePhone}.m4a")
        recordingStartMillis = System.currentTimeMillis()
        ensureForeground("Запись: ${currentPeer.displayTitle()}")

        recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(44100)
            setAudioEncodingBitRate(128000)
            setOutputFile(outputFile!!.absolutePath)
            prepare()
            start()
        }
        _isRecording.value = true
    }

    private fun stopRecording() {
        lookupJob?.cancel()
        val file = outputFile
        val peer = currentPeer
        val startedAt = recordingStartMillis

        recorder?.run {
            try {
                stop()
            } catch (_: RuntimeException) {
            }
            release()
        }
        recorder = null
        outputFile = null
        _isRecording.value = false

        if (file != null && file.exists() && file.length() > 0L) {
            val endedAt = System.currentTimeMillis()
            val durationMs = readDurationMs(file) ?: (endedAt - startedAt).coerceAtLeast(0L)
            serviceScope.launch {
                RecordingMetadataStore.upsert(
                    this@CallRecorderService,
                    RecordingRecord(
                        fileName = file.name,
                        contactName = peer.name,
                        phoneNumber = peer.phoneNumber,
                        createdAtMillis = startedAt,
                        endedAtMillis = endedAt,
                        durationMs = durationMs
                    )
                )
                _lastSavedFile.value = file.absolutePath
            }
        }
        currentPeer = PeerInfo(null, null)
        _activePeer.value = currentPeer
    }

    private fun readDurationMs(file: File): Long? = try {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        }
    } catch (_: Exception) {
        null
    }

    override fun onDestroy() {
        stopRecording()
        callStateTracker?.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Запись звонков",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("CallMemoRecorder")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

    companion object {
        const val ACTION_START = "com.example.callmemorecorder.START"
        const val ACTION_STOP = "com.example.callmemorecorder.STOP"
        const val ACTION_WATCH_CALLS = "com.example.callmemorecorder.WATCH_CALLS"
        const val EXTRA_AUTO_RECORD = "extra_auto_record"

        private const val CHANNEL_ID = "call_recorder_channel"
        private const val NOTIFICATION_ID = 101

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

        private val _callPhase = MutableStateFlow(CallStateTracker.CallPhase.IDLE)
        val callPhase: StateFlow<CallStateTracker.CallPhase> = _callPhase.asStateFlow()

        private val _activePeer = MutableStateFlow(PeerInfo(null, null))
        val activePeer: StateFlow<PeerInfo> = _activePeer.asStateFlow()

        private val _lastSavedFile = MutableStateFlow<String?>(null)
        val lastSavedFile: StateFlow<String?> = _lastSavedFile.asStateFlow()

        fun recordingsDir(context: Context): File =
            File(context.getExternalFilesDir(null), "recordings")
    }
}
