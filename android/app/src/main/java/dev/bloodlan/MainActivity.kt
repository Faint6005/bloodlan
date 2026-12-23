package dev.bloodlan

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dark Material 3 UI for Android (zero WebView).
 *
 * - Persistent chat scaffold (polling updates only messages/call banner/mic state, never wipes drafts)
 * - Incoming circular avatars, sender names in Wi-Fi Room, timestamps, ACK checkmarks, 3dp tails
 * - LruCache + downsampled bitmap decoding, rounded image clipping, waveform voice notes w/ Play/Stop
 * - Full Back navigation (OnBackInvokedCallback on API 33+ and onBackPressed fallback)
 * - 48dp touch targets, dynamic Mic/Send swap, IME Send/Done actions, sanitized clipboard paste confirm
 */
class MainActivity : Activity() {
    private val bgExec = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val baseUrl = "http://127.0.0.1:45890"
    private val pickFileReq = 2001

    // Dark Material 3 palette matching linux_gui/style.blood.
    private val cSurface = "#111013"
    private val cContainerLow = "#19171C"
    private val cContainer = "#201E25"
    private val cContainerHigh = "#2A2631"
    private val cOutline = "#302B3A"
    private val cOnSurface = "#E4E2E9"
    private val cOnVariant = "#A49FB0"
    private val cPrimary = "#BFA6F2"
    private val cOnPrimary = "#1C1038"
    private val cPrimaryContainer = "#432B73"
    private val cOnPrimaryContainer = "#F4EEFF"
    private val cSecondaryContainer = "#3A3050"
    private val cFileContainer = "#5B284B"
    private val cOnline = "#38C976"
    private val cAccept = "#1D6B47"
    private val cDanger = "#9E2228"

    private val imgCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private lateinit var root: LinearLayout
    private lateinit var statusSpacer: View
    private var backCallback: OnBackInvokedCallback? = null

    // Persistent chat views (only rebuilt when entering/leaving chat).
    private var chatCallBanner: LinearLayout? = null
    private var chatCallLabel: TextView? = null
    private var chatCallAccept: Button? = null
    private var chatCallReject: Button? = null
    private var chatCallEnd: Button? = null
    private var chatCallSpeaker: ImageButton? = null
    private var chatHeaderAvatarBox: FrameLayout? = null
    private var chatHeaderTitle: TextView? = null
    private var chatHeaderSubtitle: TextView? = null
    private var chatScroll: ScrollView? = null
    private var chatMsgsBox: LinearLayout? = null
    private var chatMicBtn: ImageButton? = null
    private var chatSendBtn: ImageButton? = null
    private var chatInput: EditText? = null
    private var chatAttachBar: LinearLayout? = null
    private var chatAttachThumb: ImageView? = null
    private var chatAttachLabel: TextView? = null
    private var chatReplyBar: LinearLayout? = null
    private var chatReplyTitle: TextView? = null
    private var chatReplyText: TextView? = null
    private var replyToId: String = ""
    private var replyToName: String = ""
    private var replyToText: String = ""
    private var pendingAttachPath: String? = null
    private var activeVideoView: VideoView? = null
    private var activeDialog: Dialog? = null
    private var isForeground: Boolean = true
    private var myDeviceName: String = Build.MODEL ?: "Android"
    private var myDeviceId: String = ""
    private val appVersion = "0.5.0"
    private var updateAvailableVer: String = ""
    private var updateAvailableUrl: String = ""
    private var updateDismissed = false
    private var updateCheckedThisRun = false
    private var peerUpdateBanner: LinearLayout? = null
    private val linkPreviewCache = HashMap<String, JSONObject>()
    private val linkPreviewTried = HashSet<String>()
    private val linkExec = Executors.newSingleThreadExecutor()
    private val quickEmojis = listOf("❤️", "😂", "😮", "😢", "🙏", "👍")
    private var msgsDirty = false
    private var recStartedMs = 0L
    private var recTimerLabel: TextView? = null

    // Persistent peer-list views.
    private var peerListBox: LinearLayout? = null
    private var peerCallBanner: LinearLayout? = null

    private var selectedPeerId: String? = null
    private var selectedPeerName: String = ""
    private var peerFilter: String = "all"
    private var peersJson = JSONArray()
    private var msgsJson = JSONArray()
    private var callJson = JSONObject()
    private var lastPeersSig = ""
    private var lastMsgsSig = ""
    private var lastCallPhase = "idle"
    private var polling = true
    private var forceScrollBottom = false
    private var backRegistered = false

    private var recording = AtomicBoolean(false)
    private var recordThread: Thread? = null
    private var player: MediaPlayer? = null
    private var playingKey: String? = null
    private var playingBtn: ImageButton? = null
    private var playingSeek: SeekBar? = null
    private var playingTimeLbl: TextView? = null
    private var playingDefaultLabel: String = "0:00"
    private val progressTicker = object : Runnable {
        override fun run() {
            val mp = player
            val sk = playingSeek
            val tl = playingTimeLbl
            if (mp != null && playingKey != null) {
                runCatching {
                    if (mp.isPlaying) {
                        val pos = mp.currentPosition
                        val dur = mp.duration.coerceAtLeast(1)
                        sk?.max = dur
                        sk?.progress = pos
                        tl?.text = "${formatDurationMs(pos.toLong())} / ${formatDurationMs(dur.toLong())}"
                    }
                }
                ui.postDelayed(this, 250)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        }
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1001)

        // Avoid starting microphone FGS before permission is granted; BloodlanService guards it too.
        runCatching { startForegroundService(Intent(this, BloodlanService::class.java)) }

        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = OnBackInvokedCallback {
                if (selectedPeerId != null) closeChat()
            }
        }

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(cSurface))
        }
        // Status-bar strip matches header surface (#19171C) seamlessly.
        statusSpacer = View(this).apply {
            setBackgroundColor(Color.parseColor(cContainerLow))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(cSurface))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        outer.addView(statusSpacer)
        outer.addView(root)

        outer.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                statusSpacer.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    sys.top,
                )
                view.setPadding(sys.left, 0, sys.right, maxOf(sys.bottom, ime.bottom))
            } else {
                @Suppress("DEPRECATION")
                statusSpacer.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    insets.systemWindowInsetTop,
                )
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    0,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            insets
        }

        setContentView(outer)
        mountPeerListScreen()
        maybeShowWhatsNew()
        schedulePoll()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selectedPeerId != null) {
            closeChat()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun registerBackForChat() {
        if (Build.VERSION.SDK_INT >= 33 && !backRegistered) {
            backCallback?.let {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    it,
                )
                backRegistered = true
            }
        }
    }

    private fun unregisterBackForChat() {
        if (Build.VERSION.SDK_INT >= 33 && backRegistered) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backRegistered = false
        }
    }

    private fun closeChat() {
        unregisterBackForChat()
        stopPlayback()
        activeVideoView = null
        msgsDirty = false
        selectedPeerId = null
        BloodlanService.activeChatPeer = null
        clearChatRefs()
        lastPeersSig = ""
        mountPeerListScreen()
    }

    private fun clearChatRefs() {
        chatCallBanner = null
        chatCallLabel = null
        chatCallAccept = null
        chatCallReject = null
        chatCallEnd = null
        chatCallSpeaker = null
        chatHeaderAvatarBox = null
        chatHeaderTitle = null
        chatHeaderSubtitle = null
        chatScroll = null
        chatMsgsBox = null
        chatMicBtn = null
        chatSendBtn = null
        chatInput = null
        chatAttachBar = null
        chatAttachThumb = null
        chatAttachLabel = null
        chatReplyBar = null
        chatReplyTitle = null
        chatReplyText = null
        replyToId = ""
        replyToName = ""
        replyToText = ""
        recTimerLabel = null
        pendingAttachPath = null
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        BloodlanService.activeChatPeer = selectedPeerId
    }

    override fun onPause() {
        isForeground = false
        BloodlanService.activeChatPeer = null
        runCatching { activeVideoView?.pause() }
        if (player?.isPlaying == true) {
            stopPlayback()
        }
        super.onPause()
    }

    override fun onDestroy() {
        polling = false
        recording.set(false)
        BloodlanService.activeChatPeer = null
        activeDialog?.dismiss()
        activeDialog = null
        stopPlayback()
        unregisterBackForChat()
        linkExec.shutdownNow()
        bgExec.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            runCatching { startForegroundService(Intent(this, BloodlanService::class.java)) }
        }
    }

    private fun schedulePoll() {
        if (!polling) return
        bgExec.execute {
            try {
                val statusObj = JSONObject(httpGet("/api/status"))
                val peers = JSONObject(httpGet("/api/peers")).optJSONArray("peers") ?: JSONArray()
                val msgs = JSONObject(httpGet("/api/messages")).optJSONArray("messages") ?: JSONArray()
                val call = JSONObject(httpGet("/api/call/status"))
                val myName = statusObj.optString("name", myDeviceName)
                val myId = statusObj.optString("id", myDeviceId)
                val gossipVer = statusObj.optString("known_latest_ver", "")
                val msig = buildMsgsSig(selectedPeerId, msgs)
                val psig = buildPeersSig(peers, msgs)
                val phase = call.optString("phase", "idle")
                val curPeer = selectedPeerId
                if (curPeer != null && isForeground && hasUnseenIncoming(curPeer, msgs)) {
                    runCatching { httpPost("/api/seen", JSONObject().put("to", curPeer)) }
                }
                ui.post {
                    if (myName.isNotEmpty()) myDeviceName = myName
                    if (myId.isNotEmpty()) myDeviceId = myId
                    if (gossipVer.isNotEmpty() && isVerNewer(gossipVer, appVersion) && updateAvailableVer.isEmpty()) {
                        updateAvailableVer = gossipVer
                        updateAvailableUrl = "https://github.com/Faint6005/bloodlan/releases/latest"
                        updatePeerUpdateBanner()
                    }
                    if (!updateCheckedThisRun) {
                        updateCheckedThisRun = true
                        maybeCheckUpdateMorning()
                    }
                    peersJson = peers
                    msgsJson = msgs
                    callJson = call
                    if (selectedPeerId == null) {
                        if (psig != lastPeersSig) {
                            lastPeersSig = psig
                            populatePeerRows()
                        }
                        if (phase != lastCallPhase) {
                            lastCallPhase = phase
                            updatePeerCallBanner()
                        }
                    } else {
                        val videoBusy = activeVideoView?.isPlaying == true
                        if (msig != lastMsgsSig || (msgsDirty && !videoBusy)) {
                            if (videoBusy) {
                                msgsDirty = true
                            } else {
                                msgsDirty = false
                                lastMsgsSig = msig
                                populateMessages()
                            }
                        }
                        updateChatHeaderPresence()
                        updateChatCallBanner()
                        updateRecTimer()
                        lastCallPhase = phase
                    }
                }
            } catch (_: Exception) {
            }
            ui.postDelayed({ schedulePoll() }, 900)
        }
    }

    private fun buildPeersSig(peers: JSONArray, msgs: JSONArray): String {
        val sb = StringBuilder(peerFilter).append('|').append(msgs.length()).append('|')
        for (i in 0 until peers.length()) {
            val p = peers.getJSONObject(i)
            sb.append(p.optString("id")).append(':')
                .append(if (p.optBoolean("online")) '1' else '0')
                .append(':').append(p.optString("name")).append(';')
        }
        return sb.toString()
    }

    private fun buildMsgsSig(peerId: String?, msgs: JSONArray): String {
        val sb = StringBuilder(peerId ?: "").append('|').append(linkPreviewCache.size).append('|')
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            sb.append(m.optLong("seq")).append(':')
                .append(if (m.optBoolean("acked")) '1' else '0')
                .append(if (m.optBoolean("seen")) '1' else '0')
                .append(':')
            val rx = m.optJSONArray("reactions")
            if (rx != null) {
                for (ri in 0 until rx.length()) {
                    val ro = rx.optJSONObject(ri) ?: continue
                    sb.append(ro.optString("from_id")).append('=').append(ro.optString("emoji")).append('|')
                }
            }
            sb.append(',')
        }
        return sb.toString()
    }

    private fun hasUnseenIncoming(peerId: String, msgs: JSONArray): Boolean {
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            if (m.optBoolean("outgoing", false) || m.optBoolean("seen", false)) continue
            val to = m.optString("to", "all")
            val fromId = m.optString("from_id", "")
            val inThread = if (peerId == "all") to == "all" else (to != "all" && (to == peerId || fromId == peerId))
            if (inThread) return true
        }
        return false
    }

    private fun formatDurationMs(ms: Long): String {
        val secs = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.getDefault(), "%d:%02d", secs / 60L, secs % 60L)
    }

    private fun isVoiceNote(kind: String, fileName: String): Boolean =
        kind == "audio" && fileName.startsWith("voice-") && fileName.endsWith(".wav")

    private fun peerDisplayName(peerId: String, fallback: String): String {
        val p = findPeerObj(peerId)
        val n = p?.optString("name", "") ?: ""
        return if (n.isNotEmpty()) n else fallback
    }

    private fun buildReceiptText(ts: String, outgoing: Boolean, acked: Boolean, seen: Boolean, prefix: String = ""): CharSequence {
        val base = if (prefix.isNotEmpty()) "$prefix  $ts" else ts
        if (!outgoing) return base
        val suffix = when {
            seen -> " ✓✓"
            acked -> " ✓✓"
            else -> " ·"
        }
        val full = "$base$suffix"
        val sp = SpannableString(full)
        val start = base.length
        val colorHex = when {
            seen -> "#8EE3FF"
            acked -> "#A9A1BA"
            else -> "#B7B0C7"
        }
        sp.setSpan(ForegroundColorSpan(Color.parseColor(colorHex)), start, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (seen) {
            sp.setSpan(StyleSpan(Typeface.BOLD), start, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private fun applyDialogInsets(v: View) {
        v.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            insets
        }
    }

    private fun openRenameDialog(targetPeerId: String?, currentName: String, subtitle: String) {
        activeDialog?.dismiss()
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(roundedBg(cContainerLow, 22f, cOutline))
        val dlgBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cContainerLow, 22f, cOutline)
            setPadding(dp(20), dp(18), dp(20), dp(16))
            minimumWidth = dp(300)
        }
        dlgBox.addView(TextView(this).apply {
            text = if (targetPeerId == null) "Rename this device" else "Set nickname"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnSurface))
        })
        dlgBox.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(Color.parseColor(cOnVariant))
            setPadding(0, dp(4), 0, dp(12))
        })
        val input = EditText(this).apply {
            setText(currentName)
            setSelection(currentName.length)
            hint = "Device name"
            setTextColor(Color.parseColor(cOnSurface))
            setHintTextColor(Color.parseColor(cOnVariant))
            background = roundedBg(cContainer, 14f, cOutline)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            minimumHeight = dp(48)
            isSingleLine = true
        }
        dlgBox.addView(input)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(16), 0, 0)
        }
        if (targetPeerId != null) {
            btnRow.addView(flatButton("Reset", cContainerHigh, cOnSurface, 16f, "Reset nickname", 68, 48) {
                bgExec.execute {
                    val ok = runCatching {
                        !httpPost("/api/peer/alias", JSONObject().put("id", targetPeerId).put("alias", "")).contains("\"error\"")
                    }.getOrDefault(false)
                    ui.post {
                        if (ok) {
                            lastPeersSig = ""
                            lastMsgsSig = ""
                            Toast.makeText(this, "Nickname reset", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Could not reset nickname", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                dlg.dismiss()
            })
            btnRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        }
        btnRow.addView(flatButton("Cancel", cContainerHigh, cOnSurface, 16f, "Cancel rename", 72, 48) { dlg.dismiss() })
        btnRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        btnRow.addView(flatButton("Save", cPrimary, cOnPrimary, 16f, "Save name", 72, 48) {
            val nm = input.text.toString().trim()
            if (nm.isEmpty()) {
                Toast.makeText(this, "Name cannot be empty", Toast.LENGTH_SHORT).show()
                return@flatButton
            }
            bgExec.execute {
                val ok = runCatching {
                    val r = if (targetPeerId == null) {
                        httpPost("/api/name", JSONObject().put("name", nm))
                    } else {
                        httpPost("/api/peer/alias", JSONObject().put("id", targetPeerId).put("alias", nm))
                    }
                    !r.contains("\"error\"")
                }.getOrDefault(false)
                ui.post {
                    if (ok) {
                        if (targetPeerId == null) {
                            myDeviceName = nm
                            Toast.makeText(this, "Renamed to $nm", Toast.LENGTH_SHORT).show()
                        } else {
                            selectedPeerName = nm
                            chatHeaderTitle?.text = nm
                            lastPeersSig = ""
                            lastMsgsSig = ""
                            Toast.makeText(this, "Saved nickname", Toast.LENGTH_SHORT).show()
                        }
                        dlg.dismiss()
                    } else {
                        Toast.makeText(this, "Could not rename device", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
        dlgBox.addView(btnRow)
        dlg.setContentView(dlgBox)
        dlg.setOnDismissListener { if (activeDialog === dlg) activeDialog = null }
        activeDialog = dlg
        dlg.show()
    }

    private fun startReplyTo(m: JSONObject) {
        val kind = m.optString("kind", "text")
        val fn = m.optString("file_name", "file")
        val outgoing = m.optBoolean("outgoing", false)
        replyToId = m.optString("id", "")
        replyToName = if (outgoing) "You" else peerDisplayName(m.optString("from_id", ""), m.optString("from_name", "Peer"))
        replyToText = when (kind) {
            "image" -> "Image: $fn"
            "video" -> "Video: $fn"
            "audio" -> if (isVoiceNote(kind, fn)) "Voice note" else fn
            "file" -> fn
            else -> m.optString("text", "")
        }.take(120)
        chatReplyTitle?.text = "Replying to $replyToName"
        chatReplyText?.text = replyToText
        chatReplyBar?.visibility = if (replyToId.isNotEmpty()) View.VISIBLE else View.GONE
        chatInput?.requestFocus()
    }

    private fun clearReply() {
        replyToId = ""
        replyToName = ""
        replyToText = ""
        chatReplyBar?.visibility = View.GONE
    }

    private fun showImageViewer(stored: String, fileName: String, mime: String) {
        activeDialog?.dismiss()
        val dlg = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0C10"))
        }
        applyDialogInsets(wrap)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cContainerLow))
            setPadding(dp(4), dp(8), dp(8), dp(8))
        }
        bar.addView(iconButton(R.drawable.ic_close, cContainerLow, cOnSurface, "Close image viewer", 48) {
            dlg.dismiss()
        })
        bar.addView(TextView(this).apply {
            text = fileName
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnSurface))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) }
        })
        bar.addView(iconButton(R.drawable.ic_open_in_new, cContainerHigh, cOnSurface, "Open in default app", 48) {
            BloodlanFileProvider.openInApp(this, stored, fileName, mime)
        })
        wrap.addView(bar)
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val statusLbl = TextView(this).apply {
            text = "Loading image..."
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(cOnVariant))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val f = File(File(filesDir, "bloodlan/files"), stored)
        bgExec.execute {
            val bmp = runCatching {
                if (f.exists()) {
                    decodeDownsampledFile(f.absolutePath, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
                } else {
                    val bytes = URL("$baseUrl/api/files/${Uri.encode(stored)}").readBytes()
                    decodeDownsampled(bytes, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
                }
            }.getOrNull()
            ui.post {
                if (bmp != null) {
                    statusLbl.visibility = View.GONE
                    img.visibility = View.VISIBLE
                    img.setImageBitmap(bmp)
                } else {
                    statusLbl.text = "Could not load image preview. Tap Open to view."
                }
            }
        }
        img.visibility = View.GONE
        wrap.addView(statusLbl)
        wrap.addView(img)
        dlg.setContentView(wrap)
        dlg.setOnDismissListener { if (activeDialog === dlg) activeDialog = null }
        activeDialog = dlg
        dlg.show()
    }

    private fun showVideoViewer(stored: String, fileName: String, mime: String) {
        activeDialog?.dismiss()
        stopPlayback()
        val dlg = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0C10"))
        }
        applyDialogInsets(wrap)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cContainerLow))
            setPadding(dp(4), dp(8), dp(8), dp(8))
        }
        bar.addView(iconButton(R.drawable.ic_close, cContainerLow, cOnSurface, "Close video viewer", 48) {
            dlg.dismiss()
        })
        bar.addView(TextView(this).apply {
            text = fileName
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnSurface))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) }
        })
        bar.addView(iconButton(R.drawable.ic_open_in_new, cContainerHigh, cOnSurface, "Open in default app", 48) {
            BloodlanFileProvider.openInApp(this, stored, fileName, mime)
        })
        wrap.addView(bar)
        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val uri = BloodlanFileProvider.uriFor(stored)
        val vv = VideoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
            val mc = MediaController(this@MainActivity)
            mc.setAnchorView(stage)
            setMediaController(mc)
            setVideoURI(uri)
            setOnPreparedListener { start() }
            setOnErrorListener { _, _, _ ->
                Toast.makeText(this@MainActivity, "Could not play in-chat. Tap Open.", Toast.LENGTH_SHORT).show()
                true
            }
        }
        activeVideoView = vv
        stage.addView(vv)
        wrap.addView(stage)
        dlg.setContentView(wrap)
        dlg.setOnDismissListener {
            runCatching { vv.stopPlayback() }
            if (activeVideoView === vv) activeVideoView = null
            if (activeDialog === dlg) activeDialog = null
        }
        activeDialog = dlg
        dlg.show()
    }

    private fun showDarkActionSheet(title: String, items: List<Pair<String, () -> Unit>>) {
        activeDialog?.dismiss()
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(roundedBg(cContainerLow, 22f, cOutline))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cContainerLow, 22f, cOutline)
            setPadding(dp(12), dp(14), dp(12), dp(12))
            minimumWidth = dp(280)
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnVariant))
            setPadding(dp(12), dp(2), dp(12), dp(10))
        })
        items.forEach { (label, action) ->
            box.addView(flatButton(label, cContainer, cOnSurface, 14f, label, 240, 48) {
                dlg.dismiss()
                action()
            }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(48),
                ).apply { bottomMargin = dp(6) }
            })
        }
        dlg.setContentView(box)
        dlg.setOnDismissListener { if (activeDialog === dlg) activeDialog = null }
        activeDialog = dlg
        dlg.show()
    }

    private fun showMessageActions(m: JSONObject) {
        val kind = m.optString("kind", "text")
        val stored = m.optString("stored_name", "")
        val fileName = m.optString("file_name", "file")
        val mime = m.optString("mime", "")
        val msgId = m.optString("id", "")
        val peerId = selectedPeerId ?: "all"
        activeDialog?.dismiss()
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(roundedBg(cContainerLow, 22f, cOutline))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cContainerLow, 22f, cOutline)
            setPadding(dp(14), dp(14), dp(14), dp(12))
            minimumWidth = dp(290)
        }
        // Instagram / WhatsApp-style quick emoji reaction bar (6 evenly spaced 48dp cells).
        if (msgId.isNotEmpty()) {
            val rxBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = roundedBg(cContainer, 999f, cOutline)
                setPadding(dp(4), dp(2), dp(4), dp(2))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) }
            }
            for (em in quickEmojis) {
                rxBar.addView(TextView(this).apply {
                    text = em
                    textSize = 22f
                    gravity = Gravity.CENTER
                    contentDescription = "React with $em"
                    layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
                    background = maskedRipple(roundedBg(cContainer, 999f))
                    setOnClickListener {
                        dlg.dismiss()
                        toggleReaction(peerId, msgId, em)
                    }
                })
            }
            box.addView(rxBar)
        }
        val actions = mutableListOf<Pair<String, () -> Unit>>("Reply" to { startReplyTo(m) })
        if (kind == "text") {
            actions.add("Copy text" to { copyText("message", m.optString("text", "")) })
        } else {
            actions.add("Copy filename" to { copyText("filename", fileName) })
            if (stored.isNotEmpty()) {
                actions.add("Open in default app" to { BloodlanFileProvider.openInApp(this, stored, fileName, mime) })
            }
        }
        for ((label, fn) in actions) {
            box.addView(flatButton(label, cContainerHigh, cOnSurface, 14f, label, 180, 48) {
                dlg.dismiss()
                fn()
            }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(48),
                ).apply { bottomMargin = dp(6) }
            })
        }
        dlg.setContentView(box)
        dlg.setOnDismissListener { if (activeDialog === dlg) activeDialog = null }
        activeDialog = dlg
        dlg.show()
    }

    private fun toggleReaction(peerId: String, msgId: String, emoji: String) {
        bgExec.execute {
            runCatching {
                httpPost("/api/react", JSONObject().put("to", peerId).put("msg_id", msgId).put("emoji", emoji))
            }
            ui.post { lastMsgsSig = "" }
        }
    }

    private fun isVerNewer(cand: String, cur: String): Boolean {
        val cp = cand.trim().trimStart('v', 'V').split(".")
        val bp = cur.trim().trimStart('v', 'V').split(".")
        for (i in 0 until 3) {
            val a = cp.getOrNull(i)?.toIntOrNull() ?: 0
            val b = bp.getOrNull(i)?.toIntOrNull() ?: 0
            if (a > b) return true
            if (a < b) return false
        }
        return false
    }

    private fun maybeShowWhatsNew() {
        val prefs = getSharedPreferences("bloodlan_prefs", MODE_PRIVATE)
        if (prefs.getString("last_seen_version", "") == appVersion) return
        activeDialog?.dismiss()
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(roundedBg(cContainerLow, 22f, cOutline))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cContainerLow, 22f, cOutline)
            setPadding(dp(20), dp(18), dp(20), dp(16))
            minimumWidth = dp(290)
        }
        box.addView(TextView(this).apply {
            text = "What's new in v$appVersion"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnSurface))
            setPadding(0, 0, 0, dp(10))
        })
        val notes = listOf(
            "• Renamed to Bloodlan with a new crimson icon on Android and Linux.",
            "• Message reactions: long-press any message to react with an emoji.",
            "• Link previews: shared website links show a card with the page image.",
            "• Update alerts: checks once on open and each morning (plus LAN gossip).",
            "• Plain-language summary shown once after every update.",
        )
        for (line in notes) {
            box.addView(TextView(this).apply {
                text = line
                textSize = 13.5f
                setTextColor(Color.parseColor(cOnVariant))
                setPadding(0, 0, 0, dp(6))
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, 0)
        }
        row.addView(flatButton("Got it", cPrimary, cOnPrimary, 16f, "Dismiss changelog", 88, 48) {
            prefs.edit().putString("last_seen_version", appVersion).apply()
            dlg.dismiss()
        })
        box.addView(row)
        dlg.setContentView(box)
        dlg.setOnDismissListener { if (activeDialog === dlg) activeDialog = null }
        activeDialog = dlg
        dlg.show()
    }

    private fun maybeCheckUpdateMorning() {
        val prefs = getSharedPreferences("bloodlan_prefs", MODE_PRIVATE)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (prefs.getString("last_update_check_day", "") == today) return
        val prevEtag = prefs.getString("update_etag", "") ?: ""
        linkExec.execute {
            var conn: HttpURLConnection? = null
            try {
                conn = URL("https://api.github.com/repos/Faint6005/bloodlan/releases/latest").openConnection() as HttpURLConnection
                conn.connectTimeout = 4000
                conn.readTimeout = 4000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "bloodlan-updater")
                if (prevEtag.isNotEmpty()) conn.setRequestProperty("If-None-Match", prevEtag)
                val code = conn.responseCode
                if (code == 200 || code == 304) {
                    prefs.edit().putString("last_update_check_day", today).apply()
                }
                if (code == 200) {
                    val etag = conn.getHeaderField("ETag") ?: ""
                    if (etag.isNotEmpty()) prefs.edit().putString("update_etag", etag).apply()
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val d = JSONObject(body)
                    val tag = d.optString("tag_name", "").trim().trimStart('v', 'V')
                    var dlUrl = d.optString("html_url", "https://github.com/Faint6005/bloodlan/releases/latest")
                    val assets = d.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val u = assets.optJSONObject(i)?.optString("browser_download_url", "") ?: ""
                            if (u.endsWith(".apk")) { dlUrl = u; break }
                        }
                    }
                    if (tag.isNotEmpty() && isVerNewer(tag, appVersion)) {
                        ui.post {
                            updateAvailableVer = tag
                            updateAvailableUrl = dlUrl
                            updatePeerUpdateBanner()
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun updatePeerUpdateBanner() {
        val banner = peerUpdateBanner ?: return
        banner.removeAllViews()
        if (updateAvailableVer.isEmpty() || updateDismissed) {
            banner.visibility = View.GONE
            return
        }
        banner.visibility = View.VISIBLE
        banner.addView(TextView(this).apply {
            text = "Update available: v$updateAvailableVer"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#F0E8FF"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        banner.addView(flatButton("Update", cPrimary, cOnPrimary, 16f, "Download update", 72, 48) {
            val u = updateAvailableUrl.ifEmpty { "https://github.com/Faint6005/bloodlan/releases/latest" }
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
                .onFailure { Toast.makeText(this, "Could not open browser", Toast.LENGTH_SHORT).show() }
        })
        banner.addView(iconButton(R.drawable.ic_close, "#2C2047", "#D6C4FB", "Dismiss update banner", 48) {
            updateDismissed = true
            banner.visibility = View.GONE
        })
    }

    private fun extractFirstUrl(text: String): String? {
        val m = Regex("""https?://[^\s"'<>]+""").find(text) ?: return null
        return m.value.trimEnd('.', ',', ')', ']', ';', '\'')
    }

    private fun isSafeExternalUrl(rawUrl: String): Boolean {
        return runCatching {
            val u = URL(rawUrl)
            if (u.protocol != "http" && u.protocol != "https") return false
            val host = u.host ?: return false
            val addrs = java.net.InetAddress.getAllByName(host)
            addrs.all { !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isSiteLocalAddress && !it.isLinkLocalAddress }
        }.getOrDefault(false)
    }

    private fun openSafeConnection(startUrl: String, userAgent: String): Pair<HttpURLConnection, String>? {
        var cur = startUrl
        for (hop in 0 until 4) {
            if (!isSafeExternalUrl(cur)) return null
            val c = URL(cur).openConnection() as HttpURLConnection
            c.connectTimeout = 4000
            c.readTimeout = 4000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", userAgent)
            val code = c.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) return null
                cur = URL(URL(cur), loc).toString()
                continue
            }
            return if (code in 200..299) c to cur else { c.disconnect(); null }
        }
        return null
    }

    private fun fetchLinkPreviewAsync(url: String) {
        if (linkPreviewTried.contains(url)) return
        linkPreviewTried.add(url)
        linkExec.execute {
            var conn: HttpURLConnection? = null
            try {
                val pair = openSafeConnection(url, "Mozilla/5.0 bloodlan-preview") ?: return@execute
                conn = pair.first
                val finalUrl = pair.second
                val ct = conn.contentType?.lowercase(Locale.US) ?: ""
                if (!ct.contains("html") && !ct.contains("text/")) return@execute
                val bytes = ByteArrayOutputStream()
                conn.inputStream.use { ins ->
                    val buf = ByteArray(8192)
                    while (bytes.size() < 262144) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        bytes.write(buf, 0, n)
                    }
                }
                val html = bytes.toString("UTF-8")
                fun meta(vararg names: String): String {
                    for (n in names) {
                        val p1 = Regex("""<meta[^>]+(?:property|name)\s*=\s*["']${Regex.escape(n)}["'][^>]+content\s*=\s*["']([^"']+)["']""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                        val p2 = Regex("""<meta[^>]+content\s*=\s*["']([^"']+)["'][^>]+(?:property|name)\s*=\s*["']${Regex.escape(n)}["']""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                        val m = p1.find(html) ?: p2.find(html)
                        if (m != null) return android.text.Html.fromHtml(m.groupValues[1], android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim()
                    }
                    return ""
                }
                var title = meta("og:title", "twitter:title")
                if (title.isEmpty()) {
                    val tm = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)
                    if (tm != null) title = android.text.Html.fromHtml(tm.groupValues[1], android.text.Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim()
                }
                val desc = meta("og:description", "twitter:description", "description")
                val site = meta("og:site_name").ifEmpty { URL(finalUrl).host ?: "" }
                val imgRaw = meta("og:image", "twitter:image")
                var imgPath = ""
                if (imgRaw.isNotEmpty()) {
                    val imgUrl = URL(URL(finalUrl), imgRaw).toString()
                    var ic: HttpURLConnection? = null
                    try {
                        val ipair = openSafeConnection(imgUrl, "Mozilla/5.0")
                        if (ipair != null) {
                            ic = ipair.first
                            val ib = ByteArrayOutputStream()
                            ic.inputStream.use { ins ->
                                val buf = ByteArray(8192)
                                while (ib.size() < 2_097_152) {
                                    val n = ins.read(buf)
                                    if (n <= 0) break
                                    ib.write(buf, 0, n)
                                }
                            }
                            val bmp = decodeDownsampled(ib.toByteArray(), dp(240), dp(140))
                            if (bmp != null) {
                                val dir = File(cacheDir, "link_previews").apply { mkdirs() }
                                val f = File(dir, "${imgUrl.hashCode().toUInt()}.jpg")
                                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                                imgPath = f.absolutePath
                                imgCache.put("preview:$imgPath", bmp)
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        ic?.disconnect()
                    }
                }
                if (title.isNotEmpty() || desc.isNotEmpty() || imgPath.isNotEmpty()) {
                    val obj = JSONObject()
                        .put("url", url)
                        .put("site", site.take(48))
                        .put("title", title.take(120))
                        .put("description", desc.take(180))
                        .put("image_path", imgPath)
                    ui.post {
                        linkPreviewCache[url] = obj
                        lastMsgsSig = ""
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun bubbleBg(colorHex: String, tl: Float, tr: Float, br: Float, bl: Float): GradientDrawable =
        GradientDrawable().apply {
            val d = resources.displayMetrics.density
            setColor(Color.parseColor(colorHex))
            cornerRadii = floatArrayOf(tl * d, tl * d, tr * d, tr * d, br * d, br * d, bl * d, bl * d)
        }

    private fun roundedBg(colorHex: String, radiusDp: Float, strokeHex: String? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = radiusDp * resources.displayMetrics.density
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }

    private fun maskedRipple(base: GradientDrawable, rippleHex: String = "#33FFFFFF"): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(Color.parseColor(rippleHex)), base, base)

    private fun iconButton(
        resId: Int,
        bgHex: String,
        tintHex: String,
        desc: String,
        sizeDp: Int = 48,
        radiusDp: Float = 999f,
        onClick: () -> Unit,
    ): ImageButton = ImageButton(this).apply {
        setImageResource(resId)
        setColorFilter(Color.parseColor(tintHex))
        contentDescription = desc
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = maskedRipple(roundedBg(bgHex, radiusDp))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        minimumWidth = dp(sizeDp)
        minimumHeight = dp(sizeDp)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        setOnClickListener { onClick() }
    }

    private fun flatButton(
        label: String,
        bgHex: String,
        textHex: String = cOnSurface,
        radiusDp: Float = 18f,
        desc: String,
        minW: Int = 48,
        minH: Int = 48,
        onClick: () -> Unit,
    ): Button = Button(this).apply {
        text = label
        contentDescription = desc
        isAllCaps = false
        textSize = 13.5f
        setTextColor(Color.parseColor(textHex))
        background = roundedBg(bgHex, radiusDp)
        stateListAnimator = null // Flat Material 3 pill with no legacy shadow box.
        minWidth = dp(minW)
        minHeight = dp(minH)
        minimumWidth = dp(minW)
        minimumHeight = dp(minH)
        setPadding(dp(12), 0, dp(12), 0)
        setOnClickListener { onClick() }
    }

    private fun avatarView(title: String, sizeDp: Int = 44, isRoom: Boolean = false, online: Boolean = false): FrameLayout {
        val box = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
        val circle = TextView(this).apply {
            text = title.firstOrNull()?.uppercase() ?: "D"
            textSize = sizeDp * 0.36f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(if (isRoom) "#F3ECFF" else cOnPrimaryContainer))
            background = roundedBg(if (isRoom) "#5B3B96" else cPrimaryContainer, if (isRoom) 13f else 999f)
            layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }
        box.addView(circle)
        if (online && !isRoom) {
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(cOnline))
                    setStroke(dp(2), Color.parseColor(cContainerLow))
                }
                layoutParams = FrameLayout.LayoutParams(dp(13), dp(13), Gravity.BOTTOM or Gravity.END)
            }
            box.addView(dot)
        }
        return box
    }

    private fun formatTime(tsMs: Long): String {
        if (tsMs <= 0L) return ""
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(tsMs))
    }

    private fun formatBytes(n: Long): String = when {
        n < 1024L -> "$n B"
        n < 1024L * 1024L -> "${n / 1024L} KB"
        else -> String.format(Locale.getDefault(), "%.1f MB", n / (1024.0 * 1024.0))
    }

    private fun lastMsgForPeer(peerId: String): Pair<String, String> {
        for (i in msgsJson.length() - 1 downTo 0) {
            val m = msgsJson.getJSONObject(i)
            val to = m.optString("to", "all")
            val fromId = m.optString("from_id", "")
            val belongs = if (peerId == "all") to == "all" else (to != "all" && (to == peerId || fromId == peerId))
            if (belongs) {
                val pref = if (m.optBoolean("outgoing", false)) "You: " else ""
                val txt = when (m.optString("kind", "text")) {
                    "image" -> "Image"
                    "video" -> "Video"
                    "audio" -> if (isVoiceNote("audio", m.optString("file_name", ""))) "Voice note" else m.optString("file_name", "Audio")
                    "file" -> m.optString("file_name", "File")
                    else -> m.optString("text", "")
                }
                return "$pref$txt" to formatTime(m.optLong("ts", 0L))
            }
        }
        return "" to ""
    }

    private fun mountPeerListScreen() {
        root.removeAllViews()
        peerCallBanner = null

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cContainerLow))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            minimumHeight = dp(58)
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Bloodlan"
            textSize = 21f
            setTextColor(Color.parseColor(cOnSurface))
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(this).apply {
            text = "Unencrypted Wi-Fi LAN"
            textSize = 11.5f
            setTextColor(Color.parseColor(cOnVariant))
        })
        header.addView(titleCol)
        header.addView(iconButton(R.drawable.ic_edit, cContainerLow, cOnSurface, "Rename this device", 48) {
            openRenameDialog(null, myDeviceName, "Other devices on Wi-Fi see this name.")
        })
        root.addView(header)

        // Filter chips (all 48dp minimum touch targets).
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor(cContainerLow))
            setPadding(dp(14), 0, dp(14), dp(10))
        }
        listOf("all" to "All", "online" to "Online", "room" to "Room").forEach { (key, label) ->
            val active = peerFilter == key
            chips.addView(flatButton(
                label,
                if (active) cSecondaryContainer else cContainer,
                if (active) cOnPrimaryContainer else cOnVariant,
                20f,
                "Filter $label",
                64,
                48,
            ) {
                peerFilter = key
                lastPeersSig = ""
                mountPeerListScreen()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(48),
                ).apply { rightMargin = dp(8) }
            })
        }
        root.addView(chips)

        peerCallBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cPrimaryContainer))
            setPadding(dp(16), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        root.addView(peerCallBanner)
        updatePeerCallBanner()

        peerUpdateBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#2C2047"))
            setPadding(dp(14), dp(6), dp(8), dp(6))
            visibility = View.GONE
        }
        root.addView(peerUpdateBanner)
        updatePeerUpdateBanner()

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        peerListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
        }
        scroll.addView(peerListBox)
        root.addView(scroll)
        populatePeerRows()

        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cContainerLow))
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        val ipInput = EditText(this).apply {
            hint = "Device IP (e.g. 192.168.1.25)"
            contentDescription = "Manual device IP address"
            setTextColor(Color.parseColor(cOnSurface))
            setHintTextColor(Color.parseColor(cOnVariant))
            background = roundedBg(cContainer, 18f, cOutline)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minimumHeight = dp(48)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val doAdd: () -> Unit = {
            val h = ipInput.text.toString().trim()
            if (h.isNotEmpty()) {
                bgExec.execute {
                    val ok = runCatching {
                        httpPost("/api/peer", JSONObject().put("host", h).put("port", 45889))
                    }.isSuccess
                    ui.post {
                        if (ok) {
                            ipInput.setText("")
                            Toast.makeText(this, "Added $h", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Could not add device", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        ipInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                doAdd()
                true
            } else false
        }
        addRow.addView(ipInput)
        addRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        addRow.addView(flatButton("Add", cContainerHigh, cOnSurface, 18f, "Add device by IP", 64, 48, doAdd))
        root.addView(addRow)
    }

    private fun toggleSpeaker() {
        val next = !BloodlanService.speakerOn
        BloodlanService.speakerOn = next
        val svc = Intent(this, BloodlanService::class.java).apply {
            action = BloodlanService.ACTION_SET_SPEAKER
            putExtra(BloodlanService.EXTRA_SPEAKER, next)
        }
        runCatching { startForegroundService(svc) }
        updateChatCallBanner()
        updatePeerCallBanner()
    }

    private fun styleSpeakerBtn(btn: ImageButton, on: Boolean) {
        btn.setImageResource(if (on) R.drawable.ic_speaker else R.drawable.ic_earpiece)
        btn.setColorFilter(Color.parseColor(if (on) cOnPrimary else cOnSurface))
        btn.background = maskedRipple(roundedBg(if (on) cPrimary else cContainerHigh, 999f))
        btn.contentDescription = if (on) "Turn speaker off" else "Turn speaker on"
    }

    private fun updatePeerCallBanner() {
        val banner = peerCallBanner ?: return
        banner.removeAllViews()
        val phase = callJson.optString("phase", "idle")
        if (phase == "idle") {
            banner.visibility = View.GONE
            return
        }
        banner.visibility = View.VISIBLE
        val spkOn = BloodlanService.speakerOn
        val route = if (spkOn) "Speaker" else "Earpiece"
        banner.addView(TextView(this).apply {
            text = when (phase) {
                "ringing" -> "Incoming call from ${callJson.optString("peer_name")}"
                "outgoing" -> "Calling ${callJson.optString("peer_name")}..."
                else -> "On call · $route"
            }
            textSize = 13.5f
            setTextColor(Color.parseColor(cOnPrimaryContainer))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (phase == "ringing") {
            banner.addView(flatButton("Answer", cAccept, "#E8FFF3", 18f, "Answer call", 72, 48) {
                bgExec.execute { runCatching { httpPost("/api/call/accept", JSONObject()) } }
            })
            banner.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })
            banner.addView(flatButton("Decline", cDanger, "#FFECEC", 18f, "Decline call", 72, 48) {
                bgExec.execute { runCatching { httpPost("/api/call/reject", JSONObject()) } }
            })
        } else {
            val spkBtn = iconButton(
                if (spkOn) R.drawable.ic_speaker else R.drawable.ic_earpiece,
                if (spkOn) cPrimary else cContainerHigh,
                if (spkOn) cOnPrimary else cOnSurface,
                if (spkOn) "Turn speaker off" else "Turn speaker on",
                48,
            ) { toggleSpeaker() }
            banner.addView(spkBtn)
            banner.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })
            banner.addView(flatButton("Hang up", cDanger, "#FFECEC", 18f, "End call", 80, 48) {
                bgExec.execute { runCatching { httpPost("/api/call/end", JSONObject()) } }
            })
        }
    }

    private fun populatePeerRows() {
        val list = peerListBox ?: return
        list.removeAllViews()

        if (peerFilter == "all" || peerFilter == "room") {
            val (pv, tm) = lastMsgForPeer("all")
            list.addView(peerRow("all", "Wi-Fi Room", pv.ifEmpty { "Everyone on Wi-Fi" }, tm, true, true))
        }

        var shownDevices = 0
        if (peerFilter != "room") {
            for (i in 0 until peersJson.length()) {
                val p = peersJson.getJSONObject(i)
                val online = p.optBoolean("online", false)
                if (peerFilter == "online" && !online) continue
                shownDevices++
                val pid = p.getString("id")
                val name = p.optString("name", pid)
                val ip = p.optString("ip", "")
                val (pv, tm) = lastMsgForPeer(pid)
                list.addView(peerRow(pid, name, pv.ifEmpty { "${if (online) "Online" else "Offline"} · $ip" }, tm, false, online))
            }
            if (shownDevices == 0) {
                list.addView(TextView(this).apply {
                    text = if (peerFilter == "online") "No online devices right now." else "No devices yet. Enter an IP address below."
                    textSize = 13.5f
                    setTextColor(Color.parseColor(cOnVariant))
                    gravity = Gravity.CENTER
                    setPadding(dp(24), dp(28), dp(24), dp(20))
                })
            }
        }
    }

    private fun peerRow(id: String, title: String, subtitle: String, timeStr: String, isRoom: Boolean, online: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Open chat with $title"
            background = maskedRipple(roundedBg(cContainerLow, 16f))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minimumHeight = dp(64)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(4) }
            setOnClickListener {
                selectedPeerId = id
                selectedPeerName = title
                lastMsgsSig = ""
                forceScrollBottom = true
                mountChatScaffold()
            }
        }
        row.addView(avatarView(title, 44, isRoom, online))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val topLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topLine.addView(TextView(this).apply {
            text = title
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnSurface))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (timeStr.isNotEmpty()) {
            topLine.addView(TextView(this).apply {
                text = timeStr
                textSize = 11f
                setTextColor(Color.parseColor(cOnVariant))
            })
        }
        info.addView(topLine)
        info.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            maxLines = 1
            setTextColor(Color.parseColor(cOnVariant))
        })
        row.addView(info)
        return row
    }

    private fun findPeerObj(peerId: String): JSONObject? {
        for (i in 0 until peersJson.length()) {
            val p = peersJson.getJSONObject(i)
            if (p.optString("id") == peerId) return p
        }
        return null
    }

    private fun updateChatHeaderPresence() {
        val peerId = selectedPeerId ?: return
        val avBox = chatHeaderAvatarBox ?: return
        val sub = chatHeaderSubtitle ?: return
        val isRoom = peerId == "all"
        val peer = if (isRoom) null else findPeerObj(peerId)
        val online = isRoom || (peer?.optBoolean("online", false) == true)
        avBox.removeAllViews()
        avBox.addView(avatarView(selectedPeerName, 38, isRoom, online && !isRoom))
        sub.text = if (isRoom) {
            "Everyone on Wi-Fi · Unencrypted"
        } else {
            val ip = peer?.optString("ip", "") ?: ""
            val state = if (online) "Online" else "Offline"
            if (ip.isNotEmpty()) "$state · $ip · Unencrypted" else "$state · Unencrypted LAN"
        }
    }

    private fun updateRecTimer() {
        val lbl = recTimerLabel ?: return
        if (!recording.get()) {
            lbl.visibility = View.GONE
            return
        }
        val secs = ((System.currentTimeMillis() - recStartedMs) / 1000L).coerceAtLeast(0L)
        lbl.text = String.format(Locale.getDefault(), "%d:%02d", secs / 60L, secs % 60L)
        lbl.visibility = View.VISIBLE
    }

    private fun mountChatScaffold() {
        val peerId = selectedPeerId ?: return mountPeerListScreen()
        BloodlanService.activeChatPeer = peerId
        registerBackForChat()
        root.removeAllViews()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cContainerLow))
            setPadding(dp(4), dp(6), dp(10), dp(6))
            minimumHeight = dp(60)
        }
        header.addView(iconButton(R.drawable.ic_back, cContainerLow, cOnSurface, "Back to device list", 48) {
            closeChat()
        })
        chatHeaderAvatarBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { rightMargin = dp(10) }
        }
        header.addView(chatHeaderAvatarBox)
        val hdrCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        chatHeaderTitle = TextView(this).apply {
            text = selectedPeerName
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnSurface))
            maxLines = 1
        }
        hdrCol.addView(chatHeaderTitle)
        chatHeaderSubtitle = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor(cOnVariant))
            maxLines = 1
        }
        hdrCol.addView(chatHeaderSubtitle)
        header.addView(hdrCol)
        updateChatHeaderPresence()
        if (peerId != "all") {
            header.addView(iconButton(R.drawable.ic_edit, cContainerLow, cOnSurface, "Rename $selectedPeerName", 48) {
                val orig = findPeerObj(peerId)?.optString("original_name", selectedPeerName) ?: selectedPeerName
                openRenameDialog(peerId, selectedPeerName, "Original device name: $orig")
            })
            header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(4), 1) })
            header.addView(iconButton(R.drawable.ic_call, cAccept, "#E8FFF3", "Start voice call with $selectedPeerName", 48) {
                bgExec.execute {
                    val ok = runCatching {
                        !httpPost("/api/call/start", JSONObject().put("to", peerId)).contains("\"error\"")
                    }.getOrDefault(false)
                    if (!ok) ui.post { Toast.makeText(this, "Could not start call", Toast.LENGTH_SHORT).show() }
                }
            })
        }
        root.addView(header)

        // Persistent call banner (updated in-place without rebuilding chat).
        chatCallBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cPrimaryContainer))
            setPadding(dp(14), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        chatCallLabel = TextView(this).apply {
            textSize = 13.5f
            setTextColor(Color.parseColor(cOnPrimaryContainer))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        chatCallAccept = flatButton("Answer", cAccept, "#E8FFF3", 16f, "Answer call", 68, 48) {
            bgExec.execute { runCatching { httpPost("/api/call/accept", JSONObject()) } }
        }
        chatCallReject = flatButton("Decline", cDanger, "#FFECEC", 16f, "Decline call", 68, 48) {
            bgExec.execute { runCatching { httpPost("/api/call/reject", JSONObject()) } }
        }
        chatCallSpeaker = iconButton(R.drawable.ic_earpiece, cContainerHigh, cOnSurface, "Turn speaker on", 48) {
            toggleSpeaker()
        }
        chatCallEnd = flatButton("Hang up", cDanger, "#FFECEC", 16f, "End call", 76, 48) {
            bgExec.execute { runCatching { httpPost("/api/call/end", JSONObject()) } }
        }
        chatCallBanner!!.addView(chatCallLabel)
        chatCallBanner!!.addView(chatCallAccept)
        chatCallBanner!!.addView(chatCallSpeaker)
        chatCallBanner!!.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })
        chatCallBanner!!.addView(chatCallReject)
        chatCallBanner!!.addView(chatCallEnd)
        root.addView(chatCallBanner)
        updateChatCallBanner()

        // Messages area.
        chatScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        chatMsgsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        chatScroll!!.addView(chatMsgsBox)
        root.addView(chatScroll)

        // Pending clipboard attachment preview bar with image thumbnail.
        chatAttachBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E1B24"))
            setPadding(dp(12), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        chatAttachThumb = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(10) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        roundViewCorners(chatAttachThumb!!, 8f)
        chatAttachLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor(cOnPrimaryContainer))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        chatAttachBar!!.addView(chatAttachThumb)
        chatAttachBar!!.addView(chatAttachLabel)
        chatAttachBar!!.addView(flatButton("Send", cPrimary, cOnPrimary, 16f, "Send pasted attachment", 64, 48) {
            val p = pendingAttachPath
            pendingAttachPath = null
            chatAttachBar?.visibility = View.GONE
            chatAttachThumb?.visibility = View.GONE
            if (p != null) sendFileChecked(peerId, p)
        })
        chatAttachBar!!.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })
        chatAttachBar!!.addView(flatButton("Cancel", cContainerHigh, cOnSurface, 16f, "Cancel pasted attachment", 64, 48) {
            pendingAttachPath = null
            chatAttachBar?.visibility = View.GONE
            chatAttachThumb?.visibility = View.GONE
        })
        root.addView(chatAttachBar)

        // Reply preview bar above composer.
        chatReplyBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1C1923"))
            setPadding(dp(12), dp(6), dp(6), dp(6))
            visibility = View.GONE
        }
        chatReplyBar!!.addView(View(this).apply {
            setBackgroundColor(Color.parseColor(cPrimary))
            layoutParams = LinearLayout.LayoutParams(dp(3), dp(34)).apply { rightMargin = dp(10) }
        })
        val rCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        chatReplyTitle = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cPrimary))
            maxLines = 1
        }
        chatReplyText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor(cOnVariant))
            maxLines = 1
        }
        rCol.addView(chatReplyTitle)
        rCol.addView(chatReplyText)
        chatReplyBar!!.addView(rCol)
        chatReplyBar!!.addView(iconButton(R.drawable.ic_close, "#1C1923", cOnVariant, "Cancel reply", 48) {
            clearReply()
        })
        root.addView(chatReplyBar)

        // Spacious icon pill composer (NO emoji button on Android; phone keyboard has emojis).
        val composerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(cSurface))
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(cContainer, 24f, cOutline)
            setPadding(dp(2), 0, dp(2), 0)
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val input = EditText(this).apply {
            hint = "Message..."
            contentDescription = "Message text"
            setTextColor(Color.parseColor(cOnSurface))
            setHintTextColor(Color.parseColor(cOnVariant))
            background = null
            textSize = 15.5f
            setPadding(dp(4), dp(10), dp(4), dp(10))
            minimumHeight = dp(48)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = 4
            setHorizontallyScrolling(false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        chatInput = input

        val doSend: () -> Unit = {
            val txt = input.text.toString().trim()
            if (txt.isNotEmpty()) {
                val rid = replyToId
                val rname = replyToName
                val rtext = replyToText
                bgExec.execute {
                    val ok = runCatching {
                        val payload = JSONObject()
                            .put("to", peerId)
                            .put("text", txt)
                            .put("reply_to_id", rid)
                            .put("reply_to_name", rname)
                            .put("reply_to_text", rtext)
                        val r = httpPost("/api/send", payload)
                        !r.contains("\"error\"")
                    }.getOrDefault(false)
                    ui.post {
                        if (ok) {
                            input.setText("")
                            clearReply()
                            lastMsgsSig = ""
                            forceScrollBottom = true
                        } else {
                            Toast.makeText(this, "Send failed. Check connection.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                doSend()
                true
            } else false
        }

        recTimerLabel = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#FF7A7E"))
            setPadding(dp(4), 0, dp(8), 0)
            visibility = View.GONE
        }

        val micBtn = iconButton(R.drawable.ic_mic, cPrimaryContainer, cOnPrimaryContainer, "Record voice note", 48) {
            toggleVoiceNote(peerId)
        }
        val sendBtn = iconButton(R.drawable.ic_send, cPrimary, cOnPrimary, "Send message", 48, 999f, doSend).apply {
            visibility = View.GONE
        }
        chatMicBtn = micBtn
        chatSendBtn = sendBtn

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val hasText = !s.isNullOrBlank()
                if (recording.get()) {
                    micBtn.visibility = View.VISIBLE
                    sendBtn.visibility = View.GONE
                } else {
                    micBtn.visibility = if (hasText) View.GONE else View.VISIBLE
                    sendBtn.visibility = if (hasText) View.VISIBLE else View.GONE
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        pill.addView(iconButton(R.drawable.ic_add, cContainer, cPrimary, "Attach or paste", 48) {
            showDarkActionSheet("Attach", listOf(
                "Attach image, video, audio, or file" to { openNativeFilePicker() },
                "Paste from clipboard" to { pasteFromClipboard(peerId, input) },
            ))
        })
        pill.addView(input)
        pill.addView(recTimerLabel)

        composerWrap.addView(pill)
        composerWrap.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })
        composerWrap.addView(micBtn)
        composerWrap.addView(sendBtn)
        root.addView(composerWrap)

        populateMessages()
    }

    private fun updateChatCallBanner() {
        val banner = chatCallBanner ?: return
        val phase = callJson.optString("phase", "idle")
        if (phase == "idle") {
            banner.visibility = View.GONE
            return
        }
        banner.visibility = View.VISIBLE
        val spkOn = BloodlanService.speakerOn
        val route = if (spkOn) "Speaker" else "Earpiece"
        chatCallLabel?.text = when (phase) {
            "ringing" -> "Incoming call from ${callJson.optString("peer_name")}"
            "outgoing" -> "Calling ${callJson.optString("peer_name")}..."
            else -> "${callJson.optString("peer_name")} · $route"
        }
        if (phase == "ringing") {
            chatCallAccept?.visibility = View.VISIBLE
            chatCallReject?.visibility = View.VISIBLE
            chatCallSpeaker?.visibility = View.GONE
            chatCallEnd?.visibility = View.GONE
        } else {
            chatCallAccept?.visibility = View.GONE
            chatCallReject?.visibility = View.GONE
            chatCallSpeaker?.visibility = View.VISIBLE
            chatCallSpeaker?.let { styleSpeakerBtn(it, spkOn) }
            chatCallEnd?.visibility = View.VISIBLE
        }
    }

    private fun copyText(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "Copied $label", Toast.LENGTH_SHORT).show()
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.')
        return if (cleaned.isEmpty()) "paste-${System.currentTimeMillis()}" else cleaned.take(80)
    }

    private fun pasteFromClipboard(peerId: String, input: EditText) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        if (clip == null || clip.itemCount == 0) {
            Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val item = clip.getItemAt(0)
        val uri = item.uri
        if (uri != null) {
            bgExec.execute {
                runCatching {
                    val mime = contentResolver.getType(uri) ?: ""
                    val rawName = queryDisplayName(uri) ?: if (mime.startsWith("image/")) "paste-${System.currentTimeMillis()}.png" else "paste-${System.currentTimeMillis()}"
                    val dest = File(cacheDir, sanitizeFileName(rawName))
                    contentResolver.openInputStream(uri)?.use { ins ->
                        FileOutputStream(dest).use { outs -> ins.copyTo(outs) }
                    }
                    val thumb = if (mime.startsWith("image/")) {
                        runCatching { decodeDownsampledFile(dest.absolutePath, dp(44), dp(44)) }.getOrNull()
                    } else null
                    ui.post {
                        pendingAttachPath = dest.absolutePath
                        chatAttachLabel?.text = "Ready: ${dest.name}"
                        if (thumb != null) {
                            chatAttachThumb?.setImageBitmap(thumb)
                            chatAttachThumb?.visibility = View.VISIBLE
                        } else {
                            chatAttachThumb?.visibility = View.GONE
                        }
                        chatAttachBar?.visibility = View.VISIBLE
                    }
                }.onFailure {
                    ui.post { Toast.makeText(this, "Could not read clipboard item", Toast.LENGTH_SHORT).show() }
                }
            }
            return
        }
        val txt = item.coerceToText(this)?.toString() ?: ""
        if (txt.isNotEmpty()) {
            val start = input.selectionStart.coerceAtLeast(0)
            input.text.insert(start, txt)
        } else {
            Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendFileChecked(peerId: String, path: String) {
        val rid = replyToId
        val rname = replyToName
        val rtext = replyToText
        bgExec.execute {
            val ok = runCatching {
                val payload = JSONObject()
                    .put("to", peerId)
                    .put("path", path)
                    .put("reply_to_id", rid)
                    .put("reply_to_name", rname)
                    .put("reply_to_text", rtext)
                val r = httpPost("/api/send-file", payload)
                !r.contains("\"error\"")
            }.getOrDefault(false)
            ui.post {
                if (ok) {
                    clearReply()
                    lastMsgsSig = ""
                    forceScrollBottom = true
                    Toast.makeText(this, "Sent file", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Could not send file", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun senderKey(m: JSONObject): String =
        if (m.optBoolean("outgoing", false)) "__me__" else m.optString("from_id", "")

    private fun populateMessages() {
        val peerId = selectedPeerId ?: return
        val scroll = chatScroll ?: return
        val box = chatMsgsBox ?: return

        val nearBottom = forceScrollBottom || run {
            val child = scroll.getChildAt(0)
            child == null || (child.bottom - (scroll.height + scroll.scrollY)) < dp(140)
        }
        forceScrollBottom = false

        val visible = mutableListOf<JSONObject>()
        for (i in 0 until msgsJson.length()) {
            val m = msgsJson.getJSONObject(i)
            val to = m.optString("to", "all")
            val fromId = m.optString("from_id", "")
            val belongs = if (peerId == "all") to == "all" else (to != "all" && (to == peerId || fromId == peerId))
            if (belongs) visible.add(m)
        }

        box.removeAllViews()
        if (visible.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "No messages yet. Write a message, paste an image, or attach a file."
                textSize = 14f
                setTextColor(Color.parseColor(cOnVariant))
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(48), dp(24), dp(48))
            })
            return
        }

        for (i in visible.indices) {
            val m = visible[i]
            val cur = senderKey(m)
            val samePrev = i > 0 && senderKey(visible[i - 1]) == cur
            val sameNext = i + 1 < visible.size && senderKey(visible[i + 1]) == cur
            box.addView(messageBubble(m, peerId == "all", samePrev, sameNext))
        }

        if (nearBottom) {
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun decodeDownsampledFile(path: String, reqW: Int, reqH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outHeight / sample > reqH * 2 || bounds.outWidth / sample > reqW * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(path, opts)
    }

    private fun decodeDownsampled(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outHeight / sample > reqH * 2 || bounds.outWidth / sample > reqW * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun roundViewCorners(v: View, radiusDp: Float) {
        val r = radiusDp * resources.displayMetrics.density
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        v.clipToOutline = true
    }

    private fun messageBubble(m: JSONObject, isRoom: Boolean, samePrev: Boolean, sameNext: Boolean): View {
        val outgoing = m.optBoolean("outgoing", false)
        val kind = m.optString("kind", "text")
        val stored = m.optString("stored_name", "")
        val fileName = m.optString("file_name", "file")
        val mime = m.optString("mime", "")
        val ts = formatTime(m.optLong("ts", 0L))
        val acked = m.optBoolean("acked", false)
        val seen = m.optBoolean("seen", false)
        val isVn = isVoiceNote(kind, fileName)
        val availW = resources.displayMetrics.widthPixels - dp(24)
        val maxBubbleW = if (outgoing) {
            (availW - dp(56)).coerceAtMost((resources.displayMetrics.widthPixels * 0.78f).toInt())
        } else {
            (availW - dp(90)).coerceAtMost((resources.displayMetrics.widthPixels * 0.74f).toInt())
        }.coerceAtLeast(dp(180))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (outgoing) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(if (samePrev) 2 else 8) }
        }

        if (!outgoing) {
            if (!sameNext) {
                val senderName = peerDisplayName(m.optString("from_id", ""), m.optString("from_name", m.optString("from_id", "D")))
                row.addView(avatarView(senderName, 28, false, false).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                        gravity = Gravity.BOTTOM
                        rightMargin = dp(6)
                    }
                })
            } else {
                row.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(34), 1)
                })
            }
        }

        val bg = when (kind) {
            "file" -> if (outgoing) bubbleBg(cFileContainer, 18f, 18f, 3f, 18f) else bubbleBg("#2B2131", 18f, 18f, 18f, 3f)
            "audio" -> if (outgoing) bubbleBg(cPrimaryContainer, 20f, 20f, 3f, 20f) else bubbleBg(cContainer, 20f, 20f, 20f, 3f)
            "image", "video" -> roundedBg(cContainer, 16f)
            else -> if (outgoing) {
                when {
                    samePrev && !sameNext -> bubbleBg(cPrimaryContainer, 18f, 4f, 3f, 18f)
                    sameNext -> bubbleBg(cPrimaryContainer, 18f, 4f, 4f, 18f)
                    else -> bubbleBg(cPrimaryContainer, 18f, 18f, 3f, 18f)
                }
            } else {
                when {
                    samePrev && !sameNext -> bubbleBg(cContainer, 4f, 18f, 18f, 3f)
                    sameNext -> bubbleBg(cContainer, 4f, 18f, 18f, 4f)
                    else -> bubbleBg(cContainer, 18f, 18f, 18f, 3f)
                }
            }
        }

        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = maskedRipple(bg)
            val pad = if (kind == "image" || kind == "video") dp(4) else dp(12)
            val padV = if (kind == "image" || kind == "video") dp(4) else dp(8)
            setPadding(pad, padV, pad, padV)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setOnLongClickListener { showMessageActions(m); true }
        }

        if (!outgoing && isRoom && !samePrev) {
            bubble.addView(TextView(this).apply {
                text = peerDisplayName(m.optString("from_id", ""), m.optString("from_name", m.optString("from_id", "Peer")))
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(cPrimary))
                setPadding(if (kind == "image" || kind == "video") dp(6) else 0, 0, 0, dp(2))
            })
        }

        val rToId = m.optString("reply_to_id", "")
        if (rToId.isNotEmpty()) {
            val baseFill = roundedBg("#26BFA6F2", 8f)
            val accentStrip = GradientDrawable().apply {
                setColor(Color.parseColor(cPrimary))
                cornerRadii = floatArrayOf(dp(8).toFloat(), dp(8).toFloat(), 0f, 0f, 0f, 0f, dp(8).toFloat(), dp(8).toFloat())
            }
            val quoteBg = LayerDrawable(arrayOf(baseFill, accentStrip)).apply {
                setLayerWidth(1, dp(3))
                setLayerGravity(1, Gravity.START)
            }
            val qCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = quoteBg
                setPadding(dp(10), dp(5), dp(10), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = dp(4)
                    if (kind == "image" || kind == "video") {
                        leftMargin = dp(4)
                        rightMargin = dp(4)
                    }
                }
            }
            val qCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            qCol.addView(TextView(this).apply {
                text = m.optString("reply_to_name", "Message")
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#D6C4FB"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            })
            qCol.addView(TextView(this).apply {
                text = m.optString("reply_to_text", "")
                textSize = 11.5f
                maxLines = 1
                maxWidth = maxBubbleW - dp(48)
                setTextColor(Color.parseColor("#CBC4D8"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            })
            qCard.addView(qCol)
            bubble.addView(qCard)
        }

        val fileUrl = "$baseUrl/api/files/${Uri.encode(stored)}"
        when (kind) {
            "image" -> {
                val imgW = (maxBubbleW - dp(8)).coerceIn(dp(160), dp(236))
                val imgH = (imgW * 176) / 236
                val img = ImageView(this).apply {
                    contentDescription = "Image: $fileName"
                    layoutParams = LinearLayout.LayoutParams(imgW, imgH)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                roundViewCorners(img, 14f)
                val cached = imgCache.get(fileUrl)
                if (cached != null) {
                    img.setImageBitmap(cached)
                } else {
                    bgExec.execute {
                        runCatching {
                            val localFile = File(File(filesDir, "bloodlan/files"), stored)
                            val bmp = if (localFile.exists()) {
                                decodeDownsampledFile(localFile.absolutePath, dp(236), dp(176))
                            } else {
                                val bytes = URL(fileUrl).readBytes()
                                decodeDownsampled(bytes, dp(236), dp(176))
                            }
                            if (bmp != null) {
                                imgCache.put(fileUrl, bmp)
                                ui.post { img.setImageBitmap(bmp) }
                            }
                        }
                    }
                }
                bubble.addView(img)
                bubble.setOnClickListener { showImageViewer(stored, fileName, mime) }
            }
            "video" -> {
                val vCardW = (maxBubbleW - dp(8)).coerceIn(dp(180), dp(244))
                val vCard = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg("#1E1A26", 12f)
                    setPadding(dp(12), dp(14), dp(12), dp(14))
                    layoutParams = LinearLayout.LayoutParams(vCardW, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                vCard.addView(iconButton(R.drawable.ic_play, cPrimary, cOnPrimary, "Play video", 48) {
                    showVideoViewer(stored, fileName, mime)
                })
                val vCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                vCol.addView(TextView(this).apply {
                    text = fileName
                    textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    setTextColor(Color.parseColor(cOnSurface))
                })
                vCol.addView(TextView(this).apply {
                    text = "Video · ${formatBytes(m.optLong("file_size", 0))}"
                    textSize = 11.5f
                    setTextColor(Color.parseColor(cOnVariant))
                })
                vCard.addView(vCol)
                vCard.addView(iconButton(R.drawable.ic_open_in_new, cContainerHigh, cOnSurface, "Open video externally", 48) {
                    BloodlanFileProvider.openInApp(this, stored, fileName, mime)
                })
                bubble.addView(vCard)
                bubble.setOnClickListener { showVideoViewer(stored, fileName, mime) }
            }
            "audio" -> {
                val isPlayingThis = playingKey == stored
                val sz = m.optLong("file_size", 0)
                val estDur = if (isVn && sz > 44L) formatDurationMs(((sz - 44L) * 1000L) / 32000L) else formatBytes(sz)
                val defLbl = if (isVn) "Voice note · $estDur" else formatBytes(sz)
                val audioRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        (maxBubbleW - dp(24)).coerceAtLeast(dp(160)),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                val seek = SeekBar(this).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    progressTintList = ColorStateList.valueOf(Color.parseColor(if (outgoing) cPrimary else "#C8B8EC"))
                    thumbTintList = ColorStateList.valueOf(Color.parseColor(if (outgoing) cPrimary else "#C8B8EC"))
                    progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
                }
                val tLbl = TextView(this).apply {
                    text = defLbl
                    textSize = 11f
                    setTextColor(Color.parseColor(if (outgoing) "#CFC7E0" else cOnVariant))
                    setPadding(dp(8), 0, 0, 0)
                }
                val btnBg = if (outgoing) "#563791" else cContainerHigh
                val btnFg = if (outgoing) cOnPrimaryContainer else cOnSurface
                val btn = iconButton(
                    if (isPlayingThis) R.drawable.ic_pause else R.drawable.ic_play,
                    btnBg,
                    btnFg,
                    "Play or pause audio",
                    48,
                ) {}
                btn.setOnClickListener { toggleVoicePlayback(stored, fileUrl, btn, seek, tLbl, defLbl) }
                if (isPlayingThis) {
                    playingBtn = btn
                    playingSeek = seek
                    playingTimeLbl = tLbl
                    playingDefaultLabel = defLbl
                }
                seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser && playingKey == stored) runCatching { player?.seekTo(progress) }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
                audioRow.addView(btn)
                val mid = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), 0, dp(4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                if (!isVn) {
                    mid.addView(TextView(this).apply {
                        text = fileName
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        maxLines = 1
                        setTextColor(Color.parseColor(if (outgoing) cOnPrimaryContainer else cOnSurface))
                        setPadding(dp(8), 0, 0, dp(2))
                    })
                }
                mid.addView(seek)
                mid.addView(tLbl)
                audioRow.addView(mid)
                if (!isVn) {
                    audioRow.addView(iconButton(R.drawable.ic_open_in_new, btnBg, btnFg, "Open audio in default app", 48) {
                        BloodlanFileProvider.openInApp(this, stored, fileName, mime)
                    })
                }
                bubble.addView(audioRow)
            }
            "file" -> {
                val extRaw = fileName.substringAfterLast('.', "FILE").uppercase(Locale.getDefault()).take(4)
                val badgeBg = when (extRaw) {
                    "APK" -> "#1D5740"
                    "PDF" -> "#6B2632"
                    "ZIP", "TAR", "7Z", "GZ" -> "#5C4319"
                    else -> "#3D2140"
                }
                val frow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                frow.addView(TextView(this).apply {
                    text = extRaw.ifEmpty { "FILE" }
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#FFFFFF"))
                    background = roundedBg(badgeBg, 10f)
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                    minWidth = dp(44)
                })
                val fCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, dp(4), 0)
                }
                fCol.addView(TextView(this).apply {
                    text = fileName
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    maxWidth = maxBubbleW - dp(84)
                    setTextColor(Color.parseColor("#F5E6F0"))
                })
                fCol.addView(TextView(this).apply {
                    text = buildReceiptText(ts, outgoing, acked, seen, formatBytes(m.optLong("file_size", 0)))
                    textSize = 11f
                    setTextColor(Color.parseColor("#E3C2D6"))
                })
                frow.addView(fCol)
                bubble.addView(frow)
                bubble.setOnClickListener {
                    BloodlanFileProvider.openInApp(this, stored, fileName, mime)
                }
            }
            else -> {
                val textBody = m.optString("text", "")
                val shortSingleLine = textBody.length <= 24 && !textBody.contains('\n') && rToId.isEmpty()
                if (shortSingleLine) {
                    val inlineRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.BOTTOM
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    }
                    inlineRow.addView(TextView(this).apply {
                        text = textBody
                        textSize = 15.5f
                        maxWidth = maxBubbleW - dp(92)
                        setTextColor(Color.parseColor(if (outgoing) cOnPrimaryContainer else cOnSurface))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    })
                    inlineRow.addView(TextView(this).apply {
                        text = buildReceiptText(ts, outgoing, acked, seen)
                        textSize = 10.5f
                        setTextColor(Color.parseColor("#B7B0C7"))
                        setPadding(dp(8), 0, 0, dp(1))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    })
                    bubble.addView(inlineRow)
                } else {
                    bubble.addView(TextView(this).apply {
                        text = textBody
                        textSize = 15.5f
                        setSingleLine(false)
                        maxLines = Int.MAX_VALUE
                        maxWidth = maxBubbleW - dp(24)
                        setTextColor(Color.parseColor(if (outgoing) cOnPrimaryContainer else cOnSurface))
                        // Explicit WRAP_CONTENT prevents vertical LinearLayout from shrinking this to a narrow reply quote card.
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    })
                }
                bubble.setOnClickListener { showMessageActions(m) }
                // Rich link preview card (with cached website image).
                val foundUrl = extractFirstUrl(textBody)
                if (foundUrl != null) {
                    val pv = linkPreviewCache[foundUrl]
                    if (pv != null) {
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            background = maskedRipple(roundedBg("#18151F", 12f, "#322C40"))
                            setPadding(dp(6), dp(6), dp(6), dp(8))
                            layoutParams = LinearLayout.LayoutParams(
                                (maxBubbleW - dp(24)).coerceIn(dp(180), dp(250)),
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply { topMargin = dp(6) }
                            setOnClickListener {
                                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(foundUrl))) }
                                    .onFailure { Toast.makeText(this@MainActivity, "Could not open link", Toast.LENGTH_SHORT).show() }
                            }
                        }
                        val imgPath = pv.optString("image_path", "")
                        if (imgPath.isNotEmpty()) {
                            val bmp = imgCache.get("preview:$imgPath") ?: runCatching { decodeDownsampledFile(imgPath, dp(240), dp(140)) }.getOrNull()
                            if (bmp != null) {
                                imgCache.put("preview:$imgPath", bmp)
                                val iv = ImageView(this).apply {
                                    setImageBitmap(bmp)
                                    scaleType = ImageView.ScaleType.CENTER_CROP
                                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(130)).apply { bottomMargin = dp(6) }
                                }
                                roundViewCorners(iv, 8f)
                                card.addView(iv)
                            }
                        }
                        val site = pv.optString("site", "")
                        if (site.isNotEmpty()) {
                            card.addView(TextView(this).apply {
                                text = site
                                textSize = 10.5f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(Color.parseColor(cPrimary))
                                setPadding(dp(4), 0, dp(4), dp(2))
                            })
                        }
                        val title = pv.optString("title", "")
                        if (title.isNotEmpty()) {
                            card.addView(TextView(this).apply {
                                text = title
                                textSize = 12.5f
                                typeface = Typeface.DEFAULT_BOLD
                                maxLines = 2
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                setTextColor(Color.parseColor("#F0ECF8"))
                                setPadding(dp(4), 0, dp(4), dp(2))
                            })
                        }
                        val desc = pv.optString("description", "")
                        if (desc.isNotEmpty()) {
                            card.addView(TextView(this).apply {
                                text = desc
                                textSize = 11f
                                maxLines = 2
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                setTextColor(Color.parseColor(cOnVariant))
                                setPadding(dp(4), 0, dp(4), 0)
                            })
                        }
                        bubble.addView(card)
                    } else {
                        fetchLinkPreviewAsync(foundUrl)
                    }
                }
            }
        }

        val inlineTextDone = kind == "text" && m.optString("text", "").let { it.length <= 24 && !it.contains('\n') && rToId.isEmpty() }
        if (kind != "file" && !inlineTextDone) {
            bubble.addView(TextView(this).apply {
                text = buildReceiptText(ts, outgoing, acked, seen)
                textSize = 10.5f
                gravity = Gravity.END
                setTextColor(Color.parseColor("#B7B0C7"))
                setPadding(dp(if (kind == "image" || kind == "video") 6 else 0), dp(2), dp(if (kind == "image" || kind == "video") 6 else 0), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.END
                }
            })
        }

        val replyQuick = iconButton(R.drawable.ic_reply, cSurface, "#6D677B", "Reply to message", 48) {
            startReplyTo(m)
        }.apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
        }
        val bubbleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        bubbleWrap.addView(bubble)
        val rxArr = m.optJSONArray("reactions")
        if (rxArr != null && rxArr.length() > 0) {
            val peerId = selectedPeerId ?: "all"
            val msgId = m.optString("id", "")
            val counts = LinkedHashMap<String, Int>()
            val mineSet = HashSet<String>()
            for (ri in 0 until rxArr.length()) {
                val rObj = rxArr.optJSONObject(ri) ?: continue
                val em = rObj.optString("emoji", "")
                if (em.isEmpty()) continue
                counts[em] = (counts[em] ?: 0) + 1
                if (rObj.optString("from_id", "") == myDeviceId) mineSet.add(em)
            }
            if (counts.isNotEmpty()) {
                val rxCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(2)
                        gravity = if (outgoing) Gravity.END else Gravity.START
                    }
                }
                var curRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = if (outgoing) Gravity.END else Gravity.START
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = dp(2)
                        gravity = if (outgoing) Gravity.END else Gravity.START
                    }
                }
                var rowCnt = 0
                for ((em, cnt) in counts) {
                    if (rowCnt == 4) {
                        rxCol.addView(curRow)
                        curRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = if (outgoing) Gravity.END else Gravity.START
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                bottomMargin = dp(2)
                                gravity = if (outgoing) Gravity.END else Gravity.START
                            }
                        }
                        rowCnt = 0
                    }
                    val mine = mineSet.contains(em)
                    val tapWrap = FrameLayout(this).apply {
                        minimumWidth = dp(40)
                        minimumHeight = dp(36)
                        setPadding(0, dp(2), dp(4), dp(2))
                        setOnClickListener { toggleReaction(peerId, msgId, em) }
                    }
                    tapWrap.addView(TextView(this).apply {
                        text = if (cnt > 1) "$em $cnt" else em
                        textSize = 12f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor(if (mine) "#F4EEFF" else cOnSurface))
                        background = maskedRipple(roundedBg(if (mine) "#3D2E62" else "#262230", 999f, if (mine) "#8958F2" else "#383246"))
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.CENTER,
                        )
                    })
                    curRow.addView(tapWrap)
                    rowCnt++
                }
                if (rowCnt > 0) rxCol.addView(curRow)
                bubbleWrap.addView(rxCol)
            }
        }

        if (outgoing) {
            row.addView(replyQuick)
            row.addView(bubbleWrap)
        } else {
            row.addView(bubbleWrap)
            row.addView(replyQuick)
        }
        return row
    }

    private fun stopPlayback() {
        ui.removeCallbacks(progressTicker)
        runCatching { player?.release() }
        player = null
        playingBtn?.setImageResource(R.drawable.ic_play)
        playingSeek?.progress = 0
        playingTimeLbl?.text = playingDefaultLabel
        playingBtn = null
        playingSeek = null
        playingTimeLbl = null
        playingKey = null
    }

    private fun toggleVoicePlayback(key: String, url: String, btn: ImageButton, seek: SeekBar, timeLbl: TextView, defLabel: String) {
        if (playingKey == key) {
            stopPlayback()
            return
        }
        stopPlayback()
        runCatching {
            player = MediaPlayer().apply {
                setDataSource(url)
                setOnPreparedListener { mp ->
                    if (playingKey == key) {
                        seek.max = mp.duration.coerceAtLeast(1)
                        timeLbl.text = "0:00 / ${formatDurationMs(mp.duration.toLong())}"
                        mp.start()
                        ui.post(progressTicker)
                    }
                }
                setOnCompletionListener { ui.post { stopPlayback() } }
                setOnErrorListener { _, _, _ ->
                    ui.post {
                        stopPlayback()
                        Toast.makeText(this@MainActivity, "Could not play audio", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                prepareAsync()
            }
            playingKey = key
            playingBtn = btn
            playingSeek = seek
            playingTimeLbl = timeLbl
            playingDefaultLabel = defLabel
            btn.setImageResource(R.drawable.ic_pause)
        }.onFailure {
            Toast.makeText(this, "Could not play audio", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openNativeFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, pickFileReq)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickFileReq || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val peerId = selectedPeerId ?: "all"
        bgExec.execute {
            runCatching {
                val name = "${System.currentTimeMillis()}_${sanitizeFileName(queryDisplayName(uri) ?: "attachment")}"
                val dest = File(cacheDir, name)
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                }
                ui.post { sendFileChecked(peerId, dest.absolutePath) }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return null
    }

    private fun toggleVoiceNote(peerId: String) {
        if (recording.get()) {
            recording.set(false)
            recTimerLabel?.visibility = View.GONE
            chatMicBtn?.setImageResource(R.drawable.ic_mic)
            chatMicBtn?.background = maskedRipple(roundedBg(cPrimaryContainer, 999f))
            val hasText = !chatInput?.text.isNullOrBlank()
            chatMicBtn?.visibility = if (hasText) View.GONE else View.VISIBLE
            chatSendBtn?.visibility = if (hasText) View.VISIBLE else View.GONE
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Microphone permission required", Toast.LENGTH_SHORT).show()
            return
        }
        recording.set(true)
        recStartedMs = System.currentTimeMillis()
        updateRecTimer()
        chatMicBtn?.setImageResource(R.drawable.ic_stop)
        chatMicBtn?.background = maskedRipple(roundedBg(cDanger, 999f))
        chatMicBtn?.visibility = View.VISIBLE
        chatSendBtn?.visibility = View.GONE
        recordThread = Thread {
            val rate = 16000
            val bufSz = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(1280)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSz,
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                ui.post {
                    recording.set(false)
                    recTimerLabel?.visibility = View.GONE
                    chatMicBtn?.setImageResource(R.drawable.ic_mic)
                    chatMicBtn?.background = maskedRipple(roundedBg(cPrimaryContainer, 999f))
                    Toast.makeText(this, "Could not open microphone", Toast.LENGTH_SHORT).show()
                }
                return@Thread
            }
            val pcmOut = ByteArrayOutputStream()
            val tmp = ByteArray(640)
            try {
                rec.startRecording()
                while (recording.get()) {
                    val n = rec.read(tmp, 0, tmp.size)
                    if (n > 0) pcmOut.write(tmp, 0, n)
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
            val pcm = pcmOut.toByteArray()
            if (pcm.isNotEmpty()) {
                val wavFile = File(cacheDir, "voice-${System.currentTimeMillis()}.wav")
                wavFile.writeBytes(wrapWav(pcm, rate))
                runCatching {
                    httpPost(
                        "/api/send-file",
                        JSONObject().put("to", peerId).put("path", wavFile.absolutePath).put("kind", "audio"),
                    )
                }
                ui.post {
                    lastMsgsSig = ""
                    forceScrollBottom = true
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val out = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray())
        out.putInt(36 + pcm.size)
        out.put("WAVE".toByteArray())
        out.put("fmt ".toByteArray())
        out.putInt(16)
        out.putShort(1)
        out.putShort(1)
        out.putInt(sampleRate)
        out.putInt(sampleRate * 2)
        out.putShort(2)
        out.putShort(16)
        out.put("data".toByteArray())
        out.putInt(pcm.size)
        out.put(pcm)
        return out.array()
    }

    private fun httpGet(path: String): String {
        val conn = URL("$baseUrl$path").openConnection() as HttpURLConnection
        conn.connectTimeout = 800
        conn.readTimeout = 800
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPost(path: String, body: JSONObject): String {
        val conn = URL("$baseUrl$path").openConnection() as HttpURLConnection
        conn.connectTimeout = 2000
        conn.readTimeout = 10000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
