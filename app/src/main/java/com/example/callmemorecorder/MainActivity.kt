package com.example.callmemorecorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private sealed class ListRow {
    data class DayHeader(val title: String) : ListRow()
    data class RecordItem(val record: RecordingRecord) : ListRow()
}

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var callStateText: TextView
    private lateinit var peerText: TextView
    private lateinit var toggleRecordButton: Button
    private lateinit var stopPlaybackButton: Button
    private lateinit var autoRecordSwitch: MaterialSwitch
    private lateinit var recordingsListView: ListView

    private val rows = mutableListOf<ListRow>()
    private lateinit var adapter: ArrayAdapter<ListRow>

    private var mediaPlayer: MediaPlayer? = null
    private var playingFileName: String? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true
        val phoneGranted = grants[Manifest.permission.READ_PHONE_STATE] == true
        if (micGranted && phoneGranted) {
            startWatchingCalls(RecorderPrefs.isAutoRecordAllEnabled(this))
        } else {
            statusText.text = "Нужны разрешения на микрофон, контакты и журнал звонков"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        statusText = TextView(this).apply {
            text = "Инициализация..."
            textSize = 18f
        }
        callStateText = TextView(this).apply {
            text = "Линия: свободна"
            textSize = 14f
        }
        peerText = TextView(this).apply {
            text = "Собеседник: —"
            textSize = 14f
        }
        autoRecordSwitch = MaterialSwitch(this).apply {
            text = "Автозапись всех звонков"
            isChecked = RecorderPrefs.isAutoRecordAllEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, isChecked ->
                RecorderPrefs.setAutoRecordAllEnabled(this@MainActivity, isChecked)
                startWatchingCalls(isChecked)
            }
        }
        toggleRecordButton = Button(this).apply {
            text = "Начать запись"
            setOnClickListener {
                if (CallRecorderService.isRecording.value) stopManualRecording() else startManualRecording()
            }
        }
        stopPlaybackButton = Button(this).apply {
            text = "Остановить воспроизведение"
            isEnabled = false
            setOnClickListener { stopPlayback() }
        }

        adapter = object : ArrayAdapter<ListRow>(this, 0, rows) {
            override fun getViewTypeCount(): Int = 2
            override fun getItemViewType(position: Int): Int = when (getItem(position)) {
                is ListRow.DayHeader -> 0
                else -> 1
            }

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                return when (val item = getItem(position)!!) {
                    is ListRow.DayHeader -> {
                        val tv = (convertView as? TextView) ?: TextView(context).apply {
                            setPadding(24, 28, 24, 8)
                            textSize = 15f
                            setTypeface(typeface, Typeface.BOLD)
                        }
                        tv.text = item.title
                        tv
                    }
                    is ListRow.RecordItem -> {
                        val rec = item.record
                        val view = convertView ?: layoutInflater.inflate(
                            android.R.layout.simple_list_item_2,
                            parent,
                            false
                        )
                        val title = view.findViewById<TextView>(android.R.id.text1)
                        val subtitle = view.findViewById<TextView>(android.R.id.text2)

                        val mark = if (rec.fileName == playingFileName) "▶ " else ""
                        title.text = "$mark${rec.displayName()}"

                        val sec = rec.durationMs / 1000L
                        val durStr = String.format(Locale.US, "%02d:%02d", sec / 60L, sec % 60L)
                        subtitle.text = "${rec.formattedTimeRange()} • $durStr • удержание — удалить"
                        view
                    }
                }
            }
        }

        recordingsListView = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                val item = rows.getOrNull(position) as? ListRow.RecordItem ?: return@setOnItemClickListener
                if (playingFileName == item.record.fileName) stopPlayback() else playRecord(item.record)
            }
            setOnItemLongClickListener { _, _, position, _ ->
                val item = rows.getOrNull(position) as? ListRow.RecordItem ?: return@setOnItemLongClickListener false
                deleteRecord(item.record)
                true
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
            addView(statusText)
            addView(callStateText)
            addView(peerText)
            addView(autoRecordSwitch)
            addView(toggleRecordButton)
            addView(stopPlaybackButton)
            addView(recordingsListView)
        }
        setContentView(root)

        observeServiceState()
        ensurePermissionsAndBootstrap()
        refreshRecordings()
    }

    override fun onResume() {
        super.onResume()
        refreshRecordings()
    }

    override fun onStop() {
        stopPlayback()
        super.onStop()
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    CallRecorderService.isRecording.collect { recording ->
                        toggleRecordButton.text =
                            if (recording) "Остановить запись" else "Начать запись"
                        statusText.text =
                            if (recording) "Запись активна..." else "Автозапись готова"
                    }
                }
                launch {
                    CallRecorderService.callPhase.collect { phase ->
                        callStateText.text = when (phase) {
                            CallStateTracker.CallPhase.IDLE -> "Линия: свободна"
                            CallStateTracker.CallPhase.RINGING -> "Линия: входящий вызов"
                            CallStateTracker.CallPhase.OFFHOOK -> "Линия: активный разговор"
                        }
                    }
                }
                launch {
                    CallRecorderService.activePeer.collect { peer ->
                        peerText.text = "Собеседник: ${peer.displayTitle()}"
                    }
                }
                launch {
                    CallRecorderService.lastSavedFile.collect { path ->
                        if (path != null) refreshRecordings()
                    }
                }
            }
        }
    }

    private fun ensurePermissionsAndBootstrap() {
        val needed = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startWatchingCalls(RecorderPrefs.isAutoRecordAllEnabled(this))
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startWatchingCalls(autoRecord: Boolean) {
        val intent = Intent(this, CallRecorderService::class.java).apply {
            action = CallRecorderService.ACTION_WATCH_CALLS
            putExtra(CallRecorderService.EXTRA_AUTO_RECORD, autoRecord)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun startManualRecording() {
        val intent = Intent(this, CallRecorderService::class.java).apply {
            action = CallRecorderService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopManualRecording() {
        val intent = Intent(this, CallRecorderService::class.java).apply {
            action = CallRecorderService.ACTION_STOP
        }
        startService(intent)
    }

    private fun refreshRecordings() {
        val dir = CallRecorderService.recordingsDir(this)
        val existingFiles = dir.listFiles { f -> f.isFile && f.extension == "m4a" }
