package dev.lanmsg

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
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
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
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
    private var chatHeaderSubtitle: TextView? = null
    private var chatScroll: ScrollView? = null
    private var chatMsgsBox: LinearLayout? = null
    private var chatMicBtn: ImageButton? = null
    private var chatSendBtn: ImageButton? = null
    private var chatInput: EditText? = null
    private var chatAttachBar: LinearLayout? = null
    private var chatAttachThumb: ImageView? = null
    private var chatAttachLabel: TextView? = null
    private var pendingAttachPath: String? = null
    private var activeVideoView: VideoView? = null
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
    private var playingBtn: Button? = null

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

        // Avoid starting microphone FGS before permission is granted; LanmsgService guards it too.
        runCatching { startForegroundService(Intent(this, LanmsgService::class.java)) }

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
        chatHeaderSubtitle = null
        chatScroll = null
        chatMsgsBox = null
        chatMicBtn = null
        chatSendBtn = null
        chatInput = null
        chatAttachBar = null
        chatAttachThumb = null
        chatAttachLabel = null
        recTimerLabel = null
        pendingAttachPath = null
    }

    override fun onDestroy() {
        polling = false
        recording.set(false)
        stopPlayback()
        unregisterBackForChat()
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
            runCatching { startForegroundService(Intent(this, LanmsgService::class.java)) }
        }
    }

    private fun schedulePoll() {
        if (!polling) return
        bgExec.execute {
            try {
                val peers = JSONObject(httpGet("/api/peers")).optJSONArray("peers") ?: JSONArray()
                val msgs = JSONObject(httpGet("/api/messages")).optJSONArray("messages") ?: JSONArray()
                val call = JSONObject(httpGet("/api/call/status"))
                val msig = buildMsgsSig(selectedPeerId, msgs)
                val psig = buildPeersSig(peers, msgs)
                val phase = call.optString("phase", "idle")
                ui.post {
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
        val sb = StringBuilder(peerId ?: "").append('|')
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            sb.append(m.optLong("seq")).append(':').append(if (m.optBoolean("acked")) '1' else '0').append(',')
        }
        return sb.toString()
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
                    "audio" -> "Voice note"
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
            text = "lanmsg"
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
        val next = !LanmsgService.speakerOn
        LanmsgService.speakerOn = next
        val svc = Intent(this, LanmsgService::class.java).apply {
            action = LanmsgService.ACTION_SET_SPEAKER
            putExtra(LanmsgService.EXTRA_SPEAKER, next)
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
        val spkOn = LanmsgService.speakerOn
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
        hdrCol.addView(TextView(this).apply {
            text = selectedPeerName
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(cOnSurface))
            maxLines = 1
        })
        chatHeaderSubtitle = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor(cOnVariant))
            maxLines = 1
        }
        hdrCol.addView(chatHeaderSubtitle)
        header.addView(hdrCol)
        updateChatHeaderPresence()
        if (peerId != "all") {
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

        // Spacious icon pill composer: + | EditText | Paste | Timer | (Mic OR Send).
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
                bgExec.execute {
                    val ok = runCatching {
                        val r = httpPost("/api/send", JSONObject().put("to", peerId).put("text", txt))
                        !r.contains("\"error\"")
                    }.getOrDefault(false)
                    ui.post {
                        if (ok) {
                            input.setText("")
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

        pill.addView(iconButton(R.drawable.ic_add, cContainer, cPrimary, "Attach image, video, audio, or file", 48) {
            openNativeFilePicker()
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
        val spkOn = LanmsgService.speakerOn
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
        bgExec.execute {
            val ok = runCatching {
                val r = httpPost("/api/send-file", JSONObject().put("to", peerId).put("path", path))
                !r.contains("\"error\"")
            }.getOrDefault(false)
            ui.post {
                if (ok) {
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
        val ts = formatTime(m.optLong("ts", 0L))
        val ack = if (outgoing) (if (m.optBoolean("acked", false)) " ✓" else " ·") else ""
        val maxBubbleW = (resources.displayMetrics.widthPixels * 0.78f).toInt()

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
                val senderName = m.optString("from_name", m.optString("from_id", "D"))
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
            "file" -> roundedBg(cFileContainer, 18f)
            "audio" -> roundedBg(cPrimaryContainer, 22f)
            "image" -> roundedBg(cContainer, 16f)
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
            val pad = if (kind == "image") dp(4) else dp(12)
            val padV = if (kind == "image") dp(4) else dp(8)
            setPadding(pad, padV, pad, padV)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        if (!outgoing && isRoom && !samePrev) {
            bubble.addView(TextView(this).apply {
                text = m.optString("from_name", m.optString("from_id", "Peer"))
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(cPrimary))
                setPadding(if (kind == "image") dp(6) else 0, 0, 0, dp(2))
            })
        }

        val fileUrl = "$baseUrl/api/files/${Uri.encode(stored)}"
        when (kind) {
            "image" -> {
                val img = ImageView(this).apply {
                    contentDescription = "Image: $fileName"
                    layoutParams = LinearLayout.LayoutParams(dp(236), dp(176))
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                roundViewCorners(img, 14f)
                val cached = imgCache.get(fileUrl)
                if (cached != null) {
                    img.setImageBitmap(cached)
                } else {
                    bgExec.execute {
                        runCatching {
                            val bytes = URL(fileUrl).readBytes()
                            val bmp = decodeDownsampled(bytes, dp(236), dp(176))
                            if (bmp != null) {
                                imgCache.put(fileUrl, bmp)
                                ui.post { img.setImageBitmap(bmp) }
                            }
                        }
                    }
                }
                bubble.addView(img)
                bubble.setOnClickListener {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fileUrl)).setDataAndType(Uri.parse(fileUrl), "image/*"))
                    }.onFailure {
                        Toast.makeText(this, "No image viewer available for local file", Toast.LENGTH_SHORT).show()
                    }
                }
                bubble.setOnLongClickListener { copyText("filename", fileName); true }
            }
            "video" -> {
                val vv = VideoView(this).apply {
                    contentDescription = "Video: $fileName"
                    layoutParams = LinearLayout.LayoutParams(dp(240), dp(160))
                    setVideoURI(Uri.parse(fileUrl))
                    setOnCompletionListener { if (activeVideoView === this) activeVideoView = null }
                    setOnClickListener {
                        if (isPlaying) {
                            pause()
                            if (activeVideoView === this) activeVideoView = null
                        } else {
                            activeVideoView = this
                            start()
                        }
                    }
                }
                roundViewCorners(vv, 12f)
                bubble.addView(vv)
                bubble.addView(TextView(this).apply {
                    text = "Tap video to play/pause · ${formatBytes(m.optLong("file_size", 0))}"
                    textSize = 11f
                    setTextColor(Color.parseColor(cOnVariant))
                    setPadding(0, dp(4), 0, 0)
                })
            }
            "audio" -> {
                val isPlayingThis = playingKey == stored
                val audioRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val btn = flatButton(
                    if (isPlayingThis) "Stop" else "Play",
                    "#563791",
                    cOnPrimaryContainer,
                    999f,
                    "Play or stop voice note",
                    64,
                    48,
                ) {}
                btn.setOnClickListener { toggleVoicePlayback(stored, fileUrl, btn) }
                if (isPlayingThis) playingBtn = btn // Rebind live button after message list rebuild.
                audioRow.addView(btn)
                audioRow.addView(TextView(this).apply {
                    text = "▁▃▆▄▇▅▂▆▃▅  ${formatBytes(m.optLong("file_size", 0))}"
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setTextColor(Color.parseColor(cOnPrimaryContainer))
                    setPadding(dp(10), 0, dp(4), 0)
                })
                bubble.addView(audioRow)
            }
            "file" -> {
                bubble.addView(TextView(this).apply {
                    text = fileName
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                    maxWidth = maxBubbleW - dp(28)
                    setTextColor(Color.parseColor("#F5E6F0"))
                })
                bubble.addView(TextView(this).apply {
                    text = "${formatBytes(m.optLong("file_size", 0))}  $ts$ack"
                    textSize = 11f
                    setTextColor(Color.parseColor("#E3C2D6"))
                })
                bubble.setOnClickListener {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fileUrl)))
                    }.onFailure {
                        Toast.makeText(this, "No app available to open $fileName", Toast.LENGTH_SHORT).show()
                    }
                }
                bubble.setOnLongClickListener { copyText("filename", fileName); true }
            }
            else -> {
                val textBody = m.optString("text", "")
                val shortSingleLine = textBody.length <= 26 && !textBody.contains('\n')
                if (shortSingleLine) {
                    val inlineRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.BOTTOM
                    }
                    inlineRow.addView(TextView(this).apply {
                        text = textBody
                        textSize = 15.5f
                        maxWidth = maxBubbleW - dp(84)
                        setTextColor(Color.parseColor(if (outgoing) cOnPrimaryContainer else cOnSurface))
                    })
                    inlineRow.addView(TextView(this).apply {
                        text = "$ts$ack"
                        textSize = 10.5f
                        setTextColor(Color.parseColor("#B7B0C7"))
                        setPadding(dp(8), 0, 0, dp(1))
                    })
                    bubble.addView(inlineRow)
                } else {
                    bubble.addView(TextView(this).apply {
                        text = textBody
                        textSize = 15.5f
                        maxWidth = maxBubbleW - dp(24)
                        setTextColor(Color.parseColor(if (outgoing) cOnPrimaryContainer else cOnSurface))
                    })
                }
                bubble.setOnLongClickListener { copyText("message", textBody); true }
            }
        }

        val inlineTextDone = kind == "text" && m.optString("text", "").let { it.length <= 26 && !it.contains('\n') }
        if (kind != "file" && !inlineTextDone) {
            bubble.addView(TextView(this).apply {
                text = "$ts$ack"
                textSize = 10.5f
                gravity = Gravity.END
                setTextColor(Color.parseColor("#B7B0C7"))
                setPadding(dp(if (kind == "image") 6 else 0), dp(2), dp(if (kind == "image") 6 else 0), 0)
            })
        }

        row.addView(bubble)
        return row
    }

    private fun stopPlayback() {
        runCatching { player?.release() }
        player = null
        playingBtn?.text = "Play"
        playingBtn = null
        playingKey = null
    }

    private fun toggleVoicePlayback(key: String, url: String, btn: Button) {
        if (playingKey == key) {
            stopPlayback()
            return
        }
        stopPlayback()
        runCatching {
            player = MediaPlayer().apply {
                setDataSource(url)
                setOnPreparedListener { mp ->
                    if (playingKey == key) mp.start()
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
            btn.text = "Stop"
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
                val name = sanitizeFileName(queryDisplayName(uri) ?: "attachment")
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
