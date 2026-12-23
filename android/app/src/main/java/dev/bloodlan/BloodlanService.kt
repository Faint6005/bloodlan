package dev.bloodlan

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class BloodlanService : Service() {
    private var multicastLock: WifiManager.MulticastLock? = null
    private var daemonProc: Process? = null
    private var watcher: Thread? = null
    private var voiceEngine: VoiceCallEngine? = null
    private val watching = AtomicBoolean(false)
    private var lastSeenSeq = 0L
    private var initialSyncDone = false
    private var lastCallPhase = "idle"
    private var msgNotifId = 50000

    companion object {
        private const val CH_BG = "bloodlan_bg"
        private const val CH_MSG = "bloodlan_msg"
        private const val CH_CALL = "bloodlan_call"
        private const val BG_NOTIF_ID = 45889
        private const val CALL_NOTIF_ID = 45892
        private const val TCP_PORT = 45889
        private const val HTTP_PORT = 45890
        private const val MCAST_PORT = 45888
        private const val AUDIO_PORT = 45891
        const val ACTION_SET_SPEAKER = "dev.bloodlan.SET_SPEAKER"
        const val EXTRA_SPEAKER = "speaker"
        @Volatile
        var speakerOn: Boolean = false
        @Volatile
        var activeChatPeer: String? = null
    }

    private fun applyAudioRoute(active: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (!active) {
            speakerOn = false
            runCatching {
                if (Build.VERSION.SDK_INT >= 31) {
                    am.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = false
                }
                am.mode = AudioManager.MODE_NORMAL
            }
            return
        }
        runCatching {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= 31) {
                if (speakerOn) {
                    val spk = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (spk != null) am.setCommunicationDevice(spk)
                } else {
                    val ear = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                    if (ear != null) am.setCommunicationDevice(ear) else am.clearCommunicationDevice()
                }
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = speakerOn
            }
        }
    }

    private fun buildBgNotification(): Notification =
        Notification.Builder(this, CH_BG)
            .setContentTitle("bloodlan is running")
            .setContentText("Listening for Wi-Fi messages & calls (plain LAN)")
            .setSmallIcon(R.drawable.ic_stat_bloodlan)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .build()

    private fun promoteForeground() {
        val notif = buildBgNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (Build.VERSION.SDK_INT >= 30 &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(BG_NOTIF_ID, notif, fgsType)
        } else {
            startForeground(BG_NOTIF_ID, notif)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannels()
        promoteForeground()

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("bloodlan-mcast").apply {
            setReferenceCounted(false)
            acquire()
        }

        startBloodDaemon()
        startEventWatcher()
    }

    private fun startBloodDaemon() {
        val bin = File(applicationInfo.nativeLibraryDir, "libbloodlan_bin.so")
        if (!bin.exists()) return
        val dataDir = File(filesDir, "bloodlan").apply { mkdirs() }.absolutePath
        val deviceName = Build.MODEL ?: "Android"
        try {
            val pb = ProcessBuilder(
                bin.absolutePath,
                "daemon",
                "--data-dir", dataDir,
                "--name", deviceName,
                "--port", TCP_PORT.toString(),
                "--http-port", HTTP_PORT.toString(),
                "--mcast-port", MCAST_PORT.toString(),
                "--audio-port", AUDIO_PORT.toString(),
                "--no-audio-udp",
                "--no-notify",
            )
            pb.environment()["HOME"] = filesDir.absolutePath
            pb.redirectErrorStream(true)
            daemonProc = pb.start()
        } catch (_: Exception) {
        }
    }

    private fun startEventWatcher() {
        watching.set(true)
        watcher = Thread {
            while (watching.get()) {
                try {
                    if (daemonProc == null || !daemonProc!!.isAlive) {
                        startBloodDaemon()
                    }
                    pollMessages()
                    pollCallStatus()
                } catch (_: Exception) {
                }
                try {
                    Thread.sleep(1000)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun httpGet(path: String): String {
        val conn = URL("http://127.0.0.1:$HTTP_PORT$path").openConnection() as HttpURLConnection
        conn.connectTimeout = 800
        conn.readTimeout = 800
        conn.requestMethod = "GET"
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostEmpty(path: String) {
        val conn = URL("http://127.0.0.1:$HTTP_PORT$path").openConnection() as HttpURLConnection
        conn.connectTimeout = 800
        conn.readTimeout = 800
        conn.requestMethod = "POST"
        conn.doOutput = true
        try {
            conn.outputStream.use { it.write("{}".toByteArray()) }
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun sanitizeSegment(raw: String, fallback: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9._ -]"), "_").trim('.', ' ')
        return if (cleaned.isEmpty()) fallback else cleaned.take(64)
    }

    private fun isRecordedVoiceNote(kind: String, fileName: String): Boolean =
        kind == "audio" && fileName.startsWith("voice-") && fileName.endsWith(".wav")

    private fun writeToMediaStoreDownloads(src: File, relPath: String, displayName: String, mime: String): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        var uri: android.net.Uri? = null
        return try {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return false
            val out = contentResolver.openOutputStream(uri) ?: throw IllegalStateException("openOutputStream null")
            out.use { outs ->
                src.inputStream().use { ins -> ins.copyTo(outs, bufferSize = 65536) }
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
            true
        } catch (_: Exception) {
            uri?.let { runCatching { contentResolver.delete(it, null, null) } }
            false
        }
    }

    private fun autoSaveToDownloads(senderName: String, fileName: String, storedName: String, mime: String): Boolean {
        if (storedName.isEmpty() || storedName.contains("/") || storedName.contains("..")) return false
        val src = File(File(filesDir, "bloodlan/files"), storedName)
        if (!src.exists()) return false
        val safeSender = sanitizeSegment(senderName, "unknown-device")
        val safeFile = sanitizeSegment(fileName, "file")
        val resolvedMime = BloodlanFileProvider.resolveMime(safeFile, mime)
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/bloodlan/$safeSender"

        if (Build.VERSION.SDK_INT >= 29) {
            if (writeToMediaStoreDownloads(src, relPath, safeFile, resolvedMime)) return true
            if (resolvedMime != "application/octet-stream" &&
                writeToMediaStoreDownloads(src, relPath, safeFile, "application/octet-stream")
            ) {
                return true
            }
        }
        return try {
            @Suppress("DEPRECATION")
            val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val dir = File(base, "bloodlan/$safeSender").apply { mkdirs() }
            var dest = File(dir, safeFile)
            var idx = 1
            while (dest.exists() && idx < 999) {
                dest = File(dir, "${idx}_$safeFile")
                idx++
            }
            src.inputStream().use { ins ->
                FileOutputStream(dest).use { outs -> ins.copyTo(outs, bufferSize = 65536) }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun postMsgNotification(mgr: NotificationManager, from: String, text: String) {
        val popup = Notification.Builder(this, CH_MSG)
            .setContentTitle(from)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_bloodlan)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        mgr.notify(msgNotifId++, popup)
    }

    private fun pollMessages() {
        val json = JSONObject(httpGet("/api/messages?since=${lastSeenSeq + 1}"))
        val arr = json.optJSONArray("messages") ?: return
        if (!initialSyncDone) {
            for (i in 0 until arr.length()) {
                val seq = arr.getJSONObject(i).optLong("seq", 0L)
                if (seq > lastSeenSeq) lastSeenSeq = seq
            }
            initialSyncDone = true
            return
        }
        val mgr = getSystemService(NotificationManager::class.java)
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val seq = m.optLong("seq", 0L)
            if (seq > lastSeenSeq) lastSeenSeq = seq
            if (!m.optBoolean("outgoing", false)) {
                val from = m.optString("from_name", "Peer")
                val kind = m.optString("kind", "text")
                val fileName = m.optString("file_name", "file")
                val storedName = m.optString("stored_name", "")
                val mime = m.optString("mime", "")
                val isVoiceNote = isRecordedVoiceNote(kind, fileName)
                val fromId = m.optString("from_id", "")
                val toId = m.optString("to", "all")
                val viewing = activeChatPeer
                val suppressPopup = viewing != null && (if (toId == "all") viewing == "all" else viewing == fromId)
                if (kind != "text" && !isVoiceNote) {
                    Thread {
                        val saved = autoSaveToDownloads(from, fileName, storedName, mime)
                        if (!suppressPopup) {
                            val text = when (kind) {
                                "image" -> if (saved) "Saved image to Downloads/bloodlan/$from" else "Sent an image (tap to open)"
                                "video" -> if (saved) "Saved video to Downloads/bloodlan/$from" else "Sent a video (tap to open)"
                                "audio" -> if (saved) "Saved $fileName to Downloads/bloodlan/$from" else "Sent audio: $fileName"
                                else -> if (saved) "Saved $fileName to Downloads/bloodlan/$from" else "Sent $fileName (tap to open)"
                            }
                            postMsgNotification(mgr, from, text)
                        }
                    }.apply {
                        isDaemon = true
                        start()
                    }
                } else if (!suppressPopup) {
                    val text = if (isVoiceNote) "Sent a voice message" else m.optString("text", "")
                    postMsgNotification(mgr, from, text)
                }
            }
        }
    }

    private fun pollCallStatus() {
        val st = JSONObject(httpGet("/api/call/status"))
        val phase = st.optString("phase", "idle")
        val mgr = getSystemService(NotificationManager::class.java)

        if (phase == "ringing" && lastCallPhase != "ringing") {
            val peerName = st.optString("peer_name", "Peer")
            val popup = Notification.Builder(this, CH_CALL)
                .setContentTitle("Incoming voice call")
                .setContentText("$peerName is calling on Wi-Fi")
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentIntent(openAppIntent())
                .setOngoing(true)
                .build()
            mgr.notify(CALL_NOTIF_ID, popup)
        } else if (phase != "ringing" && lastCallPhase == "ringing") {
            mgr.cancel(CALL_NOTIF_ID)
        }

        if (phase == "active" && voiceEngine == null) {
            val peerIp = st.optString("peer_ip", "")
            val peerAudioPort = st.optInt("peer_audio_port", AUDIO_PORT)
            if (peerIp.isNotEmpty()) {
                applyAudioRoute(true)
                voiceEngine = VoiceCallEngine(AUDIO_PORT, peerIp, peerAudioPort).also { it.start() }
            }
        } else if (phase != "active" && voiceEngine != null) {
            voiceEngine?.stop()
            voiceEngine = null
            applyAudioRoute(false)
        } else if (phase == "idle" && lastCallPhase != "idle") {
            applyAudioRoute(false)
        }

        lastCallPhase = phase
    }

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteForeground()
        if (intent?.action == ACTION_SET_SPEAKER) {
            speakerOn = intent.getBooleanExtra(EXTRA_SPEAKER, false)
            if (lastCallPhase == "active" || lastCallPhase == "outgoing") {
                applyAudioRoute(true)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        watching.set(false)
        voiceEngine?.stop()
        voiceEngine = null
        applyAudioRoute(false)
        try {
            httpPostEmpty("/api/stop")
        } catch (_: Exception) {
        }
        daemonProc?.destroy()
        daemonProc = null
        multicastLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannels() {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CH_BG, "bloodlan Background", NotificationManager.IMPORTANCE_LOW)
        )
        mgr.createNotificationChannel(
            NotificationChannel(CH_MSG, "bloodlan Messages", NotificationManager.IMPORTANCE_HIGH)
        )
        mgr.createNotificationChannel(
            NotificationChannel(CH_CALL, "bloodlan Voice Calls", NotificationManager.IMPORTANCE_HIGH)
        )
    }
}
