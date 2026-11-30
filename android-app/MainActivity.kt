package com.aly.digitallock

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.*
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.*

class MainActivity : Activity() {
    private val sppUuid: UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    // Must match AUTH_KEY and ALARM_KEY in ATmega32 main.c
    private val authKey = "V9#kP2!mX8@qL5%zR7&wT4*N"
    private val alarmKey = "L4@nB7!pQ1#vM6&xZ3*K8%H"

    private val reqAdminAuth = 200
    private val maxVoiceTrials = 10

    private var socket: BluetoothSocket? = null
    private var readerThread: Thread? = null
    private var tts: TextToSpeech? = null
    private var isRecording = false
    private var isAppApproved = false
    private var isAlarmActive = false
    private var isAdminUnlocked = false

    // Biometric enrollment state (3 samples averaged into 1 master voiceprint)
    private val requiredEnrollSamples = 3
    private val enrollSamples = mutableListOf<DoubleArray>()
    private var masterVoiceprint: DoubleArray? = null
    private var similarityThreshold = 0.88
    private var failedVoiceAttempts = 0

    private lateinit var status: TextView
    private lateinit var deviceSpinner: Spinner
    private lateinit var logView: TextView
    private lateinit var connectButton: Button
    private lateinit var refreshButton: Button
    private lateinit var adminToggleButton: Button
    private lateinit var enrollContainer: LinearLayout
    private lateinit var enrollStatusText: TextView
    private lateinit var enrollButton: Button
    private lateinit var resetEnrollButton: Button
    private lateinit var thresholdLabel: TextView
    private lateinit var thresholdSlider: SeekBar
    private lateinit var voiceTrialsText: TextView
    private lateinit var verifyVoiceButton: Button
    private lateinit var triggerAlarmButton: Button

    private var pairedDevices: List<BluetoothDevice> = emptyList()
    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        BluetoothAdapter.getDefaultAdapter()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initTts()
        loadSavedState()
        buildUi()
        requestNeededPermissions()
    }

    private fun initTts() {
        tts = TextToSpeech(this) { initStatus ->
            if (initStatus == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
            }
        }
    }

    private fun speak(phrase: String) {
        tts?.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "BIOMETRIC_LOCK_TTS")
    }

    /* ================= STORAGE & STATE ================= */

    private fun loadSavedState() {
        val prefs = getSharedPreferences("BiometricVoicePrefs", Context.MODE_PRIVATE)
        failedVoiceAttempts = prefs.getInt("failed_voice_attempts", 0)
        val raw = prefs.getString("master_voiceprint", null) ?: return
        val parts = raw.split(",").mapNotNull { it.toDoubleOrNull() }
        if (parts.size == VoiceBiometrics.FEATURE_DIM) {
            masterVoiceprint = parts.toDoubleArray()
        }
    }

    private fun saveMasterVoiceprint(vector: DoubleArray) {
        masterVoiceprint = vector
        getSharedPreferences("BiometricVoicePrefs", Context.MODE_PRIVATE)
            .edit()
            .putString("master_voiceprint", vector.joinToString(","))
            .apply()
    }

    private fun saveFailedVoiceAttempts(count: Int) {
        failedVoiceAttempts = count
        getSharedPreferences("BiometricVoicePrefs", Context.MODE_PRIVATE)
            .edit()
            .putInt("failed_voice_attempts", count)
            .apply()
        updateVoiceTrialsUi()
    }

    private fun clearVoiceprint() {
        enrollSamples.clear()
        masterVoiceprint = null
        getSharedPreferences("BiometricVoicePrefs", Context.MODE_PRIVATE)
            .edit()
            .remove("master_voiceprint")
            .apply()
        updateEnrollmentUi()
        appendLog("Cleared saved voiceprint.")
    }

    private fun updateVoiceTrialsUi() {
        val remaining = (maxVoiceTrials - failedVoiceAttempts).coerceAtLeast(0)
        voiceTrialsText.text = "Voice Attempts Remaining: $remaining / $maxVoiceTrials"
        voiceTrialsText.setTextColor(
            if (remaining <= 3) 0xFFFCA5A5.toInt() else 0xFF9CA3AF.toInt()
        )
    }

    private fun updateEnrollmentUi() {
        if (masterVoiceprint != null) {
            enrollStatusText.text = "●  Voiceprint Enrolled (Locked)"
            enrollStatusText.setTextColor(0xFF86EFAC.toInt())
            enrollButton.text = "Re-enroll Voice (0/$requiredEnrollSamples)"
        } else {
            enrollStatusText.text =
                "●  Not Enrolled (${enrollSamples.size}/$requiredEnrollSamples samples)"
            enrollStatusText.setTextColor(0xFFFCD34D.toInt())
            enrollButton.text =
                "Record Sample (${enrollSamples.size}/$requiredEnrollSamples)"
        }

        val connected = (socket?.isConnected == true)
        verifyVoiceButton.isEnabled =
            (connected && isAppApproved && !isAlarmActive && masterVoiceprint != null && !isRecording)
        triggerAlarmButton.isEnabled = (connected && !isAlarmActive)
        updateVoiceTrialsUi()
    }

    /* ================= ADMIN DEVICE LOCK GATE ================= */

    private fun handleAdminGateTap() {
        if (isAdminUnlocked) {
            isAdminUnlocked = false
            enrollContainer.visibility = View.GONE
            adminToggleButton.text = "Unlock Voice Enrollment (Admin)"
            appendLog("Voice enrollment locked.")
            return
        }

        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isDeviceSecure) {
            @Suppress("DEPRECATION")
            val intent: Intent? = km.createConfirmDeviceCredentialIntent(
                "Admin Verification",
                "Verify fingerprint or screen lock to manage voiceprint"
            )
            if (intent != null) {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, reqAdminAuth)
                return
            }
        }

        // Fallback if device has no screen lock configured
        unlockAdminPanel()
        appendLog("Warning: No phone screen lock set; enrollment opened directly.")
    }

    private fun unlockAdminPanel() {
        isAdminUnlocked = true
        enrollContainer.visibility = View.VISIBLE
        adminToggleButton.text = "Lock Voice Enrollment"
        appendLog("Admin verified. Voice enrollment unlocked.")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqAdminAuth) {
            if (resultCode == RESULT_OK) {
                unlockAdminPanel()
            } else {
                appendLog("Admin authentication canceled.")
            }
        }
    }

    /* ================= AUDIO RECORDING & BIOMETRICS ================= */

    @SuppressLint("MissingPermission")
    private fun captureAndExtractVoiceprint(
        actionLabel: String,
        onSuccess: (DoubleArray) -> Unit
    ) {
        if (!hasAudioPermission()) {
            requestNeededPermissions()
            return
        }
        if (isRecording) return

        isRecording = true
        enrollButton.isEnabled = false
        verifyVoiceButton.isEnabled = false
        appendLog("[$actionLabel] Listening for 2.5 seconds — speak naturally now...")

        thread {
            val sampleRate = 16000
            val durationSeconds = 2.5
            val totalSamples = (sampleRate * durationSeconds).toInt()
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = maxOf(minBuffer, 4096)

            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    runOnUiThread {
                        appendLog("Mic initialization failed.")
                        finishRecordingUi()
                    }
                    return@thread
                }

                val pcmData = ShortArray(totalSamples)
                recorder.startRecording()

                var offset = 0
                while (offset < totalSamples) {
                    val read = recorder.read(pcmData, offset, totalSamples - offset)
                    if (read <= 0) break
                    offset += read
                }

                recorder.stop()

                val vector = VoiceBiometrics.extractVoiceprint(pcmData, sampleRate)
                runOnUiThread {
                    finishRecordingUi()
                    if (vector == null) {
                        appendLog("No clear voice detected. Speak louder and try again.")
                        speak("No voice detected. Try again.")
                    } else {
                        onSuccess(vector)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    appendLog("Audio capture error: ${e.message}")
                    finishRecordingUi()
                }
            } finally {
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun finishRecordingUi() {
        isRecording = false
        enrollButton.isEnabled = true
        updateEnrollmentUi()
    }

    private fun handleEnrollTap() {
        if (masterVoiceprint != null && enrollSamples.isEmpty()) {
            masterVoiceprint = null
            updateEnrollmentUi()
        }

        val step = enrollSamples.size + 1
        captureAndExtractVoiceprint("Enroll $step/$requiredEnrollSamples") { vector ->
            enrollSamples.add(vector)
            if (enrollSamples.size < requiredEnrollSamples) {
                val left = requiredEnrollSamples - enrollSamples.size
                appendLog("Sample $step captured! Record $left more sample(s).")
                speak("Sample $step saved")
                updateEnrollmentUi()
            } else {
                val averaged = VoiceBiometrics.averageAndNormalize(enrollSamples)
                enrollSamples.clear()
                saveMasterVoiceprint(averaged)
                saveFailedVoiceAttempts(0)
                updateEnrollmentUi()
                appendLog("Voiceprint enrollment complete!")
                speak("Your voiceprint is enrolled")
            }
        }
    }

    private fun handleVerifyTap() {
        val enrolled = masterVoiceprint
        if (enrolled == null) {
            appendLog("Enroll your voice first via Admin Setup.")
            speak("Please enroll your voice first")
            return
        }
        if (socket?.isConnected != true || !isAppApproved) {
            appendLog("Wait for keypad approval (Press A on lock) first.")
            speak("Approve connection on the lock first")
            return
        }
        if (isAlarmActive) {
            appendLog("Lock is in ALARM state. Press Master Reset on hardware.")
            return
        }

        verifyVoiceButton.text = "Listening (2.5s)... Speak now"
        captureAndExtractVoiceprint("Verify") { liveVector ->
            verifyVoiceButton.text = "Verify My Voice"
            val score = VoiceBiometrics.cosineSimilarity(enrolled, liveVector)
            val pct = String.format(Locale.US, "%.1f%%", score * 100.0)
            val reqPct = String.format(Locale.US, "%.0f%%", similarityThreshold * 100.0)

            if (score >= similarityThreshold) {
                saveFailedVoiceAttempts(0)
                appendLog("VOICE MATCH ($pct >= $reqPct)! Sending AUTH_KEY...")
                speak("Biometric voice verified. Enter your keypad password.")
                sendMessage(authKey, "AUTH_KEY (hidden)")
            } else {
                val newFails = failedVoiceAttempts + 1
                saveFailedVoiceAttempts(newFails)
                val remaining = (maxVoiceTrials - newFails).coerceAtLeast(0)

                if (newFails >= maxVoiceTrials) {
                    appendLog("VOICE REJECTED ($pct < $reqPct). 10/10 FAILS — SENDING ALARM KEY!")
                    speak("Maximum voice attempts exceeded. Security alarm activated.")
                    sendMessage(alarmKey, "ALARM_KEY (hidden)")
                } else {
                    appendLog("VOICE REJECTED ($pct < $reqPct). $remaining trial(s) remaining.")
                    speak("Voice mismatch. $remaining attempts remaining.")
                }
            }
        }
    }

    /* ================= UI BUILDER ================= */

    private fun buildUi() {
        val background = 0xFF111827.toInt()
        val panel = 0xFF1F2937.toInt()
        val white = 0xFFF9FAFB.toInt()
        val muted = 0xFF9CA3AF.toInt()
        val accent = 0xFF8B83FF.toInt()
        val emerald = 0xFF10B981.toInt()
        val crimson = 0xFFEF4444.toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            setBackgroundColor(background)
        }

        root.addView(TextView(this).apply {
            text = "DIGITAL LOCK V2"
            textSize = 23f
            setTextColor(white)
            letterSpacing = 0.08f
        })

        root.addView(TextView(this).apply {
            text = "Two-factor biometric access control"
            textSize = 13f
            setTextColor(muted)
            setPadding(0, dp(2), 0, dp(10))
        })

        status = TextView(this).apply {
            text = "●  Disconnected"
            textSize = 14f
            setTextColor(0xFFFCA5A5.toInt())
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setBackgroundColor(panel)
        }
        root.addView(status, matchWidth())

        label(root, "1. BLUETOOTH CONNECTION", muted)
        deviceSpinner = Spinner(this).apply { setBackgroundColor(white) }
        root.addView(deviceSpinner, matchWidth())

        val btRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        refreshButton = button("Refresh", accent).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(6) }
        }
        connectButton = button("Connect", 0xFF374151.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(6) }
        }
        btRow.addView(refreshButton)
        btRow.addView(connectButton)
        root.addView(btRow, matchWidth())

        refreshButton.setOnClickListener { loadPairedDevices() }
        connectButton.setOnClickListener {
            if (socket?.isConnected == true) disconnect(sendBye = true) else connectSelected()
        }

        label(root, "2. VOICE ENROLLMENT (ADMIN PROTECTED)", muted)
        adminToggleButton = button("Unlock Voice Enrollment (Admin)", 0xFF374151.toInt())
        root.addView(adminToggleButton, matchWidth())
        adminToggleButton.setOnClickListener { handleAdminGateTap() }

        enrollContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(10), dp(10), dp(8))
            setBackgroundColor(panel)
        }

        enrollStatusText = TextView(this).apply {
            textSize = 13f
            setPadding(0, 0, 0, dp(6))
        }
        enrollContainer.addView(enrollStatusText, matchWidth())

        val enrollRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        enrollButton = button("Record Sample (0/3)", accent).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f)
                .apply { rightMargin = dp(6) }
        }
        resetEnrollButton = button("Reset", 0xFF4B5563.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(6) }
        }
        enrollRow.addView(enrollButton)
        enrollRow.addView(resetEnrollButton)
        enrollContainer.addView(enrollRow, matchWidth())

        enrollButton.setOnClickListener { handleEnrollTap() }
        resetEnrollButton.setOnClickListener { clearVoiceprint() }

        thresholdLabel = TextView(this).apply {
            text = "Strictness Threshold: 88%"
            textSize = 12f
            setTextColor(muted)
        }
        enrollContainer.addView(thresholdLabel)

        thresholdSlider = SeekBar(this).apply {
            max = 21 // 75% to 96%
            progress = 13 // 88%
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val pct = 75 + progress
                    similarityThreshold = pct / 100.0
                    thresholdLabel.text = "Strictness Threshold: $pct%"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        enrollContainer.addView(thresholdSlider, matchWidth())
        root.addView(enrollContainer, matchWidth())

        label(root, "3. AUTHENTICATE", muted)
        voiceTrialsText = TextView(this).apply {
            textSize = 12f
            setPadding(0, 0, 0, dp(4))
        }
        root.addView(voiceTrialsText)

        verifyVoiceButton = button("Verify My Voice", emerald).apply {
            textSize = 16f
            setPadding(0, dp(12), 0, dp(12))
            isEnabled = false
        }
        root.addView(verifyVoiceButton, matchWidth())
        verifyVoiceButton.setOnClickListener { handleVerifyTap() }

        triggerAlarmButton = button("Trigger Emergency Alarm", crimson).apply {
            isEnabled = false
        }
        root.addView(triggerAlarmButton, matchWidth())
        triggerAlarmButton.setOnClickListener {
            appendLog("Manual emergency alarm triggered.")
            speak("Emergency alarm activated")
            sendMessage(alarmKey, "ALARM_KEY (hidden)")
        }

        label(root, "ACTIVITY LOG", muted)
        logView = TextView(this).apply {
            text = "Ready. Connect to Digital_Lock, then press 'A' on the lock keypad to accept."
            textSize = 12f
            setTextColor(white)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(panel)
        }
        val scroll = ScrollView(this).apply { addView(logView) }
        root.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        setContentView(root)
        updateEnrollmentUi()
        loadPairedDevices()
    }

    private fun label(parent: LinearLayout, text: String, color: Int) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextColor(color)
            setPadding(0, dp(8), 0, dp(4))
            letterSpacing = 0.06f
        })
    }

    private fun button(textValue: String, color: Int) = Button(this).apply {
        text = textValue
        textSize = 13f
        isAllCaps = false
        setTextColor(0xFFFFFFFF.toInt())
        setBackgroundTintList(android.content.res.ColorStateList.valueOf(color))
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(6) }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /* ================= PERMISSIONS & BLUETOOTH ================= */

    private fun hasConnectPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun hasScanPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun hasAudioPermission(): Boolean {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasConnectPermission()) needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            if (!hasScanPermission()) needed.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (!hasAudioPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 100)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            if (hasConnectPermission()) loadPairedDevices()
            if (!hasScanPermission()) appendLog("Bluetooth scan permission is required.")
            if (!hasAudioPermission()) appendLog("Microphone permission is required.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadPairedDevices() {
        if (!hasConnectPermission()) {
            requestNeededPermissions()
            return
        }
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) {
            appendLog("Turn Bluetooth on, then tap Refresh.")
            return
        }

        pairedDevices = adapter.bondedDevices.sortedBy { it.name ?: it.address }
        val names = if (pairedDevices.isEmpty()) {
            listOf("No paired devices. Pair Digital_Lock in Android settings.")
        } else {
            pairedDevices.map { "${it.name ?: "Unknown"}  (${it.address})" }
        }

        deviceSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, names
        )
        appendLog("Found ${pairedDevices.size} paired device(s).")
    }

    @SuppressLint("MissingPermission")
    private fun connectSelected() {
        if (!hasConnectPermission() || !hasScanPermission()) {
            requestNeededPermissions()
            return
        }
        if (pairedDevices.isEmpty()) {
            appendLog("No paired devices. Pair Digital_Lock first.")
            return
        }

        val device = pairedDevices.getOrNull(deviceSpinner.selectedItemPosition) ?: return
        setStatus("●  Connecting to ${device.name ?: "device"}…", 0xFFFCD34D.toInt())
        connectButton.isEnabled = false

        thread {
            try {
                try {
                    if (hasScanPermission()) bluetoothAdapter?.cancelDiscovery()
                } catch (_: SecurityException) {
                }

                val newSocket = device.createRfcommSocketToServiceRecord(sppUuid)
                newSocket.connect()
                socket = newSocket
                isAppApproved = false

                runOnUiThread {
                    setStatus(
                        "●  Awaiting Keypad Approval (Press A)",
                        0xFFFCD34D.toInt()
                    )
                    connectButton.text = "Disconnect"
                    connectButton.isEnabled = true
                    updateEnrollmentUi()
                    appendLog("Connected to ${device.name}. Press 'A' on lock keypad to accept...")
                }

                startReader(newSocket)
                sendMessage("HELLO", "HELLO (Connection Request)")
            } catch (e: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                socket = null
                isAppApproved = false
                runOnUiThread {
                    setStatus("●  Connection failed", 0xFFFCA5A5.toInt())
                    connectButton.isEnabled = true
                    updateEnrollmentUi()
                    appendLog("Connection failed: ${e.message ?: "unknown error"}")
                }
            }
        }
    }

    private fun startReader(activeSocket: BluetoothSocket) {
        readerThread = thread {
            val lineBuilder = StringBuilder()
            try {
                val input = activeSocket.inputStream
                val buffer = ByteArray(256)
                while (activeSocket.isConnected) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    val chunk = String(buffer, 0, count, Charsets.UTF_8)
                    for (ch in chunk) {
                        if (ch == '\r') continue
                        if (ch == '\n') {
                            val line = lineBuilder.toString().trim()
                            lineBuilder.setLength(0)
                            if (line.isNotEmpty()) {
                                runOnUiThread { handleIncomingLine(line) }
                            }
                        } else {
                            lineBuilder.append(ch)
                        }
                    }
                }
            } catch (_: IOException) {
            }
        }
    }

    private fun handleIncomingLine(line: String) {
        appendLog("RX: $line")
        when (line) {
            "CONN_OK" -> {
                isAppApproved = true
                setStatus("●  Approved & Connected", 0xFF86EFAC.toInt())
                speak("Connection accepted.")
                updateEnrollmentUi()
            }
            "CONN_DENIED" -> {
                speak("Connection refused by lock.")
                appendLog("Lock keypad refused connection.")
                disconnect(sendBye = false)
            }
            "ALARM_ACTIVE" -> {
                isAlarmActive = true
                setStatus("●  ALARM ACTIVE (Hardware Locked)", 0xFFFCA5A5.toInt())
                speak("Warning. Security alarm triggered.")
                updateEnrollmentUi()
            }
            "ALARM_RESET" -> {
                isAlarmActive = false
                isAppApproved = false
                saveFailedVoiceAttempts(0)
                appendLog("Hardware Master Reset received. Trials cleared.")
                speak("System reset.")
                if (socket?.isConnected == true) {
                    setStatus("●  Awaiting Keypad Approval (Press A)", 0xFFFCD34D.toInt())
                    sendMessage("HELLO", "HELLO (Re-request after reset)")
                }
                updateEnrollmentUi()
            }
        }
    }

    private fun sendMessage(rawCommand: String, logLabel: String) {
        val activeSocket = socket ?: return
        if (!activeSocket.isConnected) return

        thread {
            try {
                activeSocket.outputStream.write((rawCommand + "\n").toByteArray(Charsets.UTF_8))
                activeSocket.outputStream.flush()
                runOnUiThread { appendLog("TX: $logLabel") }
            } catch (e: Exception) {
                runOnUiThread { appendLog("Send failed: ${e.message}") }
            }
        }
    }

    private fun disconnect(sendBye: Boolean) {
        if (sendBye && socket?.isConnected == true) {
            try {
                socket?.outputStream?.write("BYE\n".toByteArray(Charsets.UTF_8))
                socket?.outputStream?.flush()
            } catch (_: Exception) {
            }
        }
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        isAppApproved = false
        setStatus("●  Disconnected", 0xFFFCA5A5.toInt())
        connectButton.text = "Connect"
        updateEnrollmentUi()
        appendLog("Disconnected.")
    }

    private fun setStatus(text: String, color: Int) {
        status.text = text
        status.setTextColor(color)
    }

    private fun appendLog(line: String) {
        logView.append("\n$line")
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        try { socket?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}

/* ================= PURE-KOTLIN MFCC + PITCH VOICEPRINT ENGINE ================= */

object VoiceBiometrics {
    private const val NUM_MFCC = 20
    private const val NUM_FILTERS = 26
    private const val FFT_SIZE = 512
    const val FEATURE_DIM = NUM_MFCC * 4 + 2 // 82-D biometric voiceprint

    fun extractVoiceprint(pcm: ShortArray, sampleRate: Int): DoubleArray? {
        val signal = DoubleArray(pcm.size) { pcm[it] / 32768.0 }

        val frameSize = (sampleRate * 0.025).toInt()
        val hopSize = (sampleRate * 0.010).toInt()
        if (signal.size < frameSize * 15) return null

        val frameStarts = mutableListOf<Int>()
        val frameRms = mutableListOf<Double>()
        var pos = 0
        while (pos + frameSize <= signal.size) {
            var sumSq = 0.0
            for (i in 0 until frameSize) {
                val s = signal[pos + i]
                sumSq += s * s
            }
            frameStarts.add(pos)
            frameRms.add(sqrt(sumSq / frameSize))
            pos += hopSize
        }

        val maxRms = frameRms.maxOrNull() ?: return null
        val vadThreshold = maxOf(0.015, maxRms * 0.22)

        val preEmph = DoubleArray(signal.size)
        preEmph[0] = signal[0]
        for (i in 1 until signal.size) {
            preEmph[i] = signal[i] - 0.97 * signal[i - 1]
        }

        val window = DoubleArray(frameSize) { n ->
            0.54 - 0.46 * cos(2.0 * PI * n / (frameSize - 1))
        }
        val filterbank = buildMelFilterbank(sampleRate)

        val mfccFrames = mutableListOf<DoubleArray>()
        val pitchFrames = mutableListOf<Double>()

        for (idx in frameStarts.indices) {
            if (frameRms[idx] < vadThreshold) continue
            val start = frameStarts[idx]

            pitchFrames.add(estimatePitch(signal, start, frameSize, sampleRate))

            val re = DoubleArray(FFT_SIZE)
            val im = DoubleArray(FFT_SIZE)
            for (i in 0 until frameSize) {
                re[i] = preEmph[start + i] * window[i]
            }
            fft(re, im)

            val halfFft = FFT_SIZE / 2 + 1
            val powerSpec = DoubleArray(halfFft) { k ->
                (re[k] * re[k] + im[k] * im[k]) / FFT_SIZE
            }

            val logMel = DoubleArray(NUM_FILTERS) { m ->
                var energy = 0.0
                val weights = filterbank[m]
                for (k in 0 until halfFft) {
                    energy += powerSpec[k] * weights[k]
                }
                ln(maxOf(energy, 1e-10))
            }

            val coeffs = DoubleArray(NUM_MFCC) { cIdx ->
                val c = cIdx + 1
                var sum = 0.0
                for (m in 0 until NUM_FILTERS) {
                    sum += logMel[m] * cos(PI * c * (m + 0.5) / NUM_FILTERS)
                }
                sum * sqrt(2.0 / NUM_FILTERS)
            }
            mfccFrames.add(coeffs)
        }

        if (mfccFrames.size < 15) return null

        val deltaFrames = Array(mfccFrames.size) { t ->
            val prev = mfccFrames[maxOf(0, t - 1)]
            val next = mfccFrames[minOf(mfccFrames.size - 1, t + 1)]
            DoubleArray(NUM_MFCC) { c -> (next[c] - prev[c]) / 2.0 }
        }

        val features = DoubleArray(FEATURE_DIM)
        val nFrames = mfccFrames.size.toDouble()

        for (c in 0 until NUM_MFCC) {
            var mean = 0.0
            var dMean = 0.0
            for (t in mfccFrames.indices) {
                mean += mfccFrames[t][c]
                dMean += deltaFrames[t][c]
            }
            mean /= nFrames
            dMean /= nFrames

            var varSum = 0.0
            var dVarSum = 0.0
            for (t in mfccFrames.indices) {
                val diff = mfccFrames[t][c] - mean
                val dDiff = deltaFrames[t][c] - dMean
                varSum += diff * diff
                dVarSum += dDiff * dDiff
            }

            features[c] = mean
            features[NUM_MFCC + c] = sqrt(varSum / nFrames)
            features[NUM_MFCC * 2 + c] = dMean
            features[NUM_MFCC * 3 + c] = sqrt(dVarSum / nFrames)
        }

        val pitchMean = pitchFrames.average()
        val pitchStd = sqrt(pitchFrames.map { (it - pitchMean).pow(2) }.average())
        features[NUM_MFCC * 4] = pitchMean
        features[NUM_MFCC * 4 + 1] = pitchStd

        return l2Normalize(features)
    }

    fun averageAndNormalize(vectors: List<DoubleArray>): DoubleArray {
        val avg = DoubleArray(FEATURE_DIM)
        for (v in vectors) {
            for (i in 0 until FEATURE_DIM) avg[i] += v[i]
        }
        for (i in 0 until FEATURE_DIM) avg[i] /= vectors.size
        return l2Normalize(avg)
    }

    fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0.0) 0.0 else (dot / denom).coerceIn(-1.0, 1.0)
    }

    private fun l2Normalize(v: DoubleArray): DoubleArray {
        val norm = sqrt(v.sumOf { it * it })
        if (norm == 0.0) return v
        return DoubleArray(v.size) { v[it] / norm }
    }

    private fun estimatePitch(
        signal: DoubleArray,
        start: Int,
        frameSize: Int,
        sampleRate: Int
    ): Double {
        val minLag = sampleRate / 300
        val maxLag = sampleRate / 80
        var bestLag = minLag
        var bestCorr = -1.0

        for (lag in minLag..minOf(maxLag, frameSize / 2)) {
            var corr = 0.0
            for (i in 0 until frameSize - lag) {
                corr += signal[start + i] * signal[start + i + lag]
            }
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        val hz = sampleRate.toDouble() / bestLag
        return (hz - 80.0) / 220.0
    }

    private fun buildMelFilterbank(sampleRate: Int): Array<DoubleArray> {
        val lowMel = 2595.0 * log10(1.0 + 80.0 / 700.0)
        val highMel = 2595.0 * log10(1.0 + (sampleRate / 2.0) / 700.0)
        val melPoints = DoubleArray(NUM_FILTERS + 2) { i ->
            lowMel + i * (highMel - lowMel) / (NUM_FILTERS + 1)
        }
        val bins = IntArray(NUM_FILTERS + 2) { i ->
            val hz = 700.0 * (10.0.pow(melPoints[i] / 2595.0) - 1.0)
            floor((FFT_SIZE + 1) * hz / sampleRate).toInt().coerceIn(0, FFT_SIZE / 2)
        }

        val halfFft = FFT_SIZE / 2 + 1
        return Array(NUM_FILTERS) { m ->
            val filter = DoubleArray(halfFft)
            val left = bins[m]
            val center = bins[m + 1]
            val right = bins[m + 2]

            if (center > left) {
                for (k in left..center) {
                    filter[k] = (k - left).toDouble() / (center - left)
                }
            }
            if (right > center) {
                for (k in center..right) {
                    filter[k] = (right - k).toDouble() / (right - center)
                }
            }
            filter
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tmpRe = re[i]; re[i] = re[j]; re[j] = tmpRe
                val tmpIm = im[i]; im[i] = im[j]; im[j] = tmpIm
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                    val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe
                    im[i + k + len / 2] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}