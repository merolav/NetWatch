package com.netwatch.dvr34567

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private enum class ViewMode { SINGLE, GRID_1_8, GRID_9_16 }

    private data class TileHolder(
        val channel: Int,
        val container: FrameLayout,
        val textureView: TextureView,
        val titleLabel: TextView,
        val statusLabel: TextView,
        var surface: Surface? = null,
    )

    private lateinit var hostInput: EditText
    private lateinit var portInput: EditText
    private lateinit var userInput: EditText
    private lateinit var passInput: EditText
    private lateinit var rememberPassCheck: CheckBox
    private lateinit var streamToggleBtn: Button
    private lateinit var toggleFormBtn: Button
    private lateinit var formContainer: LinearLayout
    private lateinit var statusBanner: TextView
    private lateinit var videoGrid: GridLayout
    private lateinit var channelBar: LinearLayout
    private lateinit var logBox: TextView

    private lateinit var btnSingle: Button
    private lateinit var btnGrid18: Button
    private lateinit var btnGrid916: Button

    private var viewMode = ViewMode.SINGLE
    private var selectedChannel = 0
    private var totalChannels = 16
    private var streamType = "Extra1"
    private var channelTitles = MutableList(16) { "Canale ${it + 1}" }
    private var formVisible = true
    private var isStreaming = false

    private val tiles = LinkedHashMap<Int, TileHolder>()
    private val logLines = ArrayList<String>()
    private var activeSession: DvripMultiStreamSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val saved = CredentialStore.load(this)
        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
            isFillViewport = true
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(24))
        }
        root.addView(content)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val titleView = TextView(this).apply {
            text = "NetWatch 34567"
            textSize = 18f
            setTextColor(Color.parseColor("#F1F5F9"))
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        toggleFormBtn = makeButton("Nascondi impostazioni", "#1E293B", "#CBD5E1") {
            formVisible = !formVisible
            formContainer.visibility = if (formVisible) View.VISIBLE else View.GONE
            toggleFormBtn.text = if (formVisible) "Nascondi impostazioni" else "Impostazioni DVR"
        }
        header.addView(titleView)
        header.addView(toggleFormBtn)
        content.addView(header)

        formContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBox("#111827", "#1E293B", 10)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        hostInput = makeInput("Indirizzo IP o DDNS (es. 192.168.1.10)", saved.host)
        portInput = makeInput("Porta (34567)", saved.port.toString(), InputType.TYPE_CLASS_NUMBER)
        userInput = makeInput("Username", saved.username)
        passInput = makeInput("Password (vuota se predefinita)", saved.password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)

        val rowHostPort = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hostInput.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2.2f).apply {
            marginEnd = dp(8)
        }
        portInput.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        rowHostPort.addView(hostInput)
        rowHostPort.addView(portInput)

        val rowUserPass = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        userInput.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        }
        passInput.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        rowUserPass.addView(userInput)
        rowUserPass.addView(passInput)

        val rowSaveCreds = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        rememberPassCheck = CheckBox(this).apply {
            text = "Ricorda password"
            isChecked = saved.rememberPassword
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnCheckedChangeListener { _, isChecked ->
                if (!isChecked) {
                    saveCurrentPrefs(showFeedback = false)
                }
            }
        }
        val btnSaveCreds = makeButton("Salva dati", "#1E293B", "#E2E8F0") {
            saveCurrentPrefs(showFeedback = true)
        }
        rowSaveCreds.addView(rememberPassCheck)
        rowSaveCreds.addView(btnSaveCreds)

        val rowActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val btnStart = makeButton("Avvia Live", "#2563EB", "#FFFFFF") { startStreaming() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        }
        val btnStop = makeButton("Ferma", "#DC2626", "#FFFFFF") { stopStreaming("Stream fermato.") }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f).apply { marginEnd = dp(6) }
        }
        val btnProbe = makeButton("Verifica", "#1E293B", "#E2E8F0") { runProbe() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f)
        }
        rowActions.addView(btnStart)
        rowActions.addView(btnStop)
        rowActions.addView(btnProbe)

        streamToggleBtn = makeButton("Qualità Singola: Fluido (Extra1)", "#0B1120", "#94A3B8") {
            streamType = if (streamType == "Extra1") "Main" else "Extra1"
            streamToggleBtn.text = if (streamType == "Extra1") {
                "Qualità Singola: Fluido (Extra1)"
            } else {
                "Qualità Singola: HD (Main)"
            }
            if (isStreaming && viewMode == ViewMode.SINGLE) {
                startStreaming()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }

        formContainer.addView(rowHostPort)
        formContainer.addView(rowUserPass)
        formContainer.addView(rowSaveCreds)
        formContainer.addView(rowActions)
        formContainer.addView(streamToggleBtn)
        content.addView(formContainer)

        statusBanner = TextView(this).apply {
            text = "Pronto. Inserisci IP/DDNS del DVR sulla porta 34567."
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(2), dp(10), dp(2), dp(8))
        }
        content.addView(statusBanner)

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        btnSingle = makeButton("Singola", "#2563EB", "#FFFFFF") { switchMode(ViewMode.SINGLE) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        }
        btnGrid18 = makeButton("Visione 1-8", "#1E293B", "#CBD5E1") { switchMode(ViewMode.GRID_1_8) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
        }
        btnGrid916 = makeButton("Visione 9-16", "#1E293B", "#CBD5E1") { switchMode(ViewMode.GRID_9_16) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        modeRow.addView(btnSingle)
        modeRow.addView(btnGrid18)
        modeRow.addView(btnGrid916)
        content.addView(modeRow)

        videoGrid = GridLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        content.addView(videoGrid)

        channelBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        content.addView(channelBar)

        // Diagnostic log box for troubleshooting stream handshakes & MediaCodec
        val logHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(6))
        }
        val logTitle = TextView(this).apply {
            text = "Log diagnostica DVRIP"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnCopyLog = makeButton("Copia log", "#1E293B", "#CBD5E1") {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("DVRIP Log", logLines.joinToString("\n")))
            statusBanner.text = "Log copiato negli appunti."
        }
        logHeader.addView(logTitle)
        logHeader.addView(btnCopyLog)
        content.addView(logHeader)

        logBox = TextView(this).apply {
            text = "Nessun evento ancora registrato."
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.parseColor("#94A3B8"))
            background = roundedBox("#060913", "#1E293B", 8)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        content.addView(logBox)

        setContentView(root)
        rebuildVideoGrid()
        rebuildChannelButtons()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val wasRunning = isStreaming
        if (wasRunning) stopStreaming("Rotazione schermo...")
        rebuildVideoGrid()
        if (wasRunning) {
            videoGrid.postDelayed({ startStreaming() }, 200)
        }
    }

    override fun onPause() {
        super.onPause()
        if (isStreaming) {
            stopStreaming("In pausa.")
        }
    }

    override fun onDestroy() {
        stopStreaming("Chiuso.")
        super.onDestroy()
    }

    private fun appendLog(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        runOnUiThread {
            logLines.add(0, "[$ts] $msg")
            if (logLines.size > 25) {
                logLines.removeAt(logLines.lastIndex)
            }
            logBox.text = logLines.joinToString("\n")
        }
    }

    private fun switchMode(nextMode: ViewMode, forceStart: Boolean = false) {
        val wasRunning = isStreaming || forceStart
        stopStreaming(if (wasRunning) "Cambio vista..." else "Vista selezionata.")
        viewMode = nextMode
        updateModeButtonStyles()
        rebuildVideoGrid()
        rebuildChannelButtons()
        if (wasRunning && hostInput.text.toString().trim().isNotEmpty()) {
            videoGrid.postDelayed({ startStreaming() }, 200)
        }
    }

    private fun updateModeButtonStyles() {
        styleTabButton(btnSingle, viewMode == ViewMode.SINGLE)
        styleTabButton(btnGrid18, viewMode == ViewMode.GRID_1_8)
        styleTabButton(btnGrid916, viewMode == ViewMode.GRID_9_16)
    }

    private fun activeChannelList(): List<Int> {
        return when (viewMode) {
            ViewMode.SINGLE -> listOf(selectedChannel)
            ViewMode.GRID_1_8 -> (0..7).toList()
            ViewMode.GRID_9_16 -> (8..15).toList()
        }
    }

    private fun rebuildVideoGrid() {
        for (tile in tiles.values) {
            tile.surface?.release()
        }
        tiles.clear()
        videoGrid.removeAllViews()

        val channels = activeChannelList()
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val cols = when {
            viewMode == ViewMode.SINGLE -> 1
            isLandscape -> 4
            else -> 2
        }
        videoGrid.columnCount = cols

        val screenWidth = resources.displayMetrics.widthPixels - dp(28)
        val cellWidth = if (cols == 1) screenWidth else (screenWidth - dp(6) * (cols - 1)) / cols
        val videoHeight = (cellWidth * 9) / 16

        for (ch in channels) {
            val card = FrameLayout(this).apply {
                background = roundedBox("#060913", "#1E293B", 8)
                val lp = GridLayout.LayoutParams().apply {
                    width = cellWidth
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
                layoutParams = lp
                if (viewMode != ViewMode.SINGLE) {
                    setOnClickListener {
                        selectedChannel = ch
                        switchMode(ViewMode.SINGLE, forceStart = true)
                    }
                }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }

            val textureView = TextureView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, videoHeight)
            }

            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(8), dp(5), dp(8), dp(5))
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleLabel = TextView(this).apply {
                text = "${ch + 1}. ${channelTitles.getOrElse(ch) { "Canale ${ch + 1}" }}"
                textSize = 11f
                setTextColor(Color.parseColor("#E2E8F0"))
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val statusLabel = TextView(this).apply {
                text = "ATTESA"
                textSize = 10f
                setTextColor(Color.parseColor("#94A3B8"))
            }
            bar.addView(titleLabel)
            bar.addView(statusLabel)

            inner.addView(textureView)
            inner.addView(bar)
            card.addView(inner)
            videoGrid.addView(card)

            val holder = TileHolder(ch, card, textureView, titleLabel, statusLabel)
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                    holder.surface = Surface(st)
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    holder.surface?.release()
                    holder.surface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
            if (textureView.isAvailable && textureView.surfaceTexture != null) {
                holder.surface = Surface(textureView.surfaceTexture)
            }
            tiles[ch] = holder
        }
    }

    private fun rebuildChannelButtons() {
        channelBar.removeAllViews()
        channelBar.visibility = if (viewMode == ViewMode.SINGLE) View.VISIBLE else View.GONE
        if (viewMode != ViewMode.SINGLE) return

        val perRow = 4
        var rowLayout: LinearLayout? = null
        val count = totalChannels.coerceIn(1, 16)

        for (i in 0 until count) {
            if (i % perRow == 0) {
                rowLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 0, 0, dp(6))
                }
                channelBar.addView(rowLayout)
            }
            val active = i == selectedChannel
            val btn = makeButton("CH ${i + 1}", if (active) "#2563EB" else "#111827", "#E2E8F0") {
                selectedChannel = i
                rebuildChannelButtons()
                val wasRunning = isStreaming
                stopStreaming("Cambio canale...")
                rebuildVideoGrid()
                if (wasRunning) {
                    videoGrid.postDelayed({ startStreaming() }, 200)
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if ((i + 1) % perRow != 0) marginEnd = dp(6)
                }
            }
            rowLayout?.addView(btn)
        }
    }

    private fun saveCurrentPrefs(showFeedback: Boolean = false) {
        val host = hostInput.text.toString().trim()
        val port = portInput.text.toString().trim().toIntOrNull() ?: 34567
        val user = userInput.text.toString().trim().ifEmpty { "admin" }
        val pass = passInput.text.toString()
        val rememberPass = rememberPassCheck.isChecked

        CredentialStore.save(this, host, port, user, pass, rememberPass)
        if (showFeedback) {
            statusBanner.text = if (rememberPass) {
                "IP/DDNS, username e password salvati (password cifrata)."
            } else {
                "IP/DDNS e username salvati (password non memorizzata)."
            }
            appendLog("Dati salvati per $host:$port")
        }
    }

    private fun runProbe() {
        val host = hostInput.text.toString().trim()
        val port = portInput.text.toString().trim().toIntOrNull() ?: 34567
        val user = userInput.text.toString().trim().ifEmpty { "admin" }
        val pass = passInput.text.toString()

        if (host.isEmpty()) {
            statusBanner.text = "Inserisci prima l'indirizzo IP o DDNS del DVR."
            return
        }
        saveCurrentPrefs(showFeedback = false)
        statusBanner.text = "Verifica connessione su $host:$port..."
        appendLog("Probe su $host:$port...")

        thread {
            val res = probeDvrDevice(host, port, user, pass)
            runOnUiThread {
                if (res.ok) {
                    totalChannels = res.channelCount.coerceIn(1, 16)
                    for (i in res.channelTitles.indices) {
                        if (i < channelTitles.size) {
                            channelTitles[i] = res.channelTitles[i]
                        }
                    }
                    val infoText = "OK: ${res.deviceType} · FW ${res.softwareVersion} · ${res.channelCount} canali"
                    statusBanner.text = infoText
                    appendLog(infoText)
                    rebuildVideoGrid()
                    rebuildChannelButtons()
                } else {
                    statusBanner.text = res.errorMessage ?: "Verifica fallita."
                    appendLog(res.errorMessage ?: "Verifica fallita.")
                }
            }
        }
    }

    private fun startStreaming() {
        val host = hostInput.text.toString().trim()
        val port = portInput.text.toString().trim().toIntOrNull() ?: 34567
        val user = userInput.text.toString().trim().ifEmpty { "admin" }
        val pass = passInput.text.toString()

        if (host.isEmpty()) {
            statusBanner.text = "Inserisci prima l'indirizzo IP o DDNS del DVR."
            return
        }
        saveCurrentPrefs(showFeedback = false)
        stopStreaming("Connessione a $host:$port...")

        val channels = activeChannelList()
        val surfaceMap = LinkedHashMap<Int, Surface>()
        for (ch in channels) {
            val holder = tiles[ch] ?: continue
            val surf = holder.surface ?: holder.textureView.surfaceTexture?.let {
                Surface(it).also { s -> holder.surface = s }
            }
            if (surf != null) {
                surfaceMap[ch] = surf
            }
        }

        if (surfaceMap.isEmpty()) {
            appendLog("Attesa inizializzazione TextureView...")
            videoGrid.postDelayed({ startStreaming() }, 200)
            return
        }

        val activeStreamType = if (viewMode == ViewMode.SINGLE) streamType else "Extra1"
        isStreaming = true
        statusBanner.text = when (viewMode) {
            ViewMode.SINGLE -> "Avvio Canale ${selectedChannel + 1} ($activeStreamType)..."
            ViewMode.GRID_1_8 -> "Avvio Visione 1-8..."
            ViewMode.GRID_9_16 -> "Avvio Visione 9-16..."
        }

        val session = DvripMultiStreamSession(
            host = host,
            port = port,
            username = user,
            password = pass,
            channels = channels,
            streamType = activeStreamType,
            surfaces = surfaceMap,
            onChannelStatus = { ch, msg, live ->
                runOnUiThread {
                    tiles[ch]?.statusLabel?.apply {
                        text = msg
                        setTextColor(Color.parseColor(if (live) "#4ADE80" else "#F87171"))
                    }
                    if (live) {
                        statusBanner.text = "Streaming attivo ($host:$port)"
                    }
                }
            },
            onSessionError = { errMsg ->
                runOnUiThread {
                    isStreaming = false
                    statusBanner.text = errMsg
                }
            },
            onLog = { logMsg -> appendLog(logMsg) },
        )
        activeSession = session
        session.start()
    }

    private fun stopStreaming(bannerText: String) {
        isStreaming = false
        activeSession?.stop()
        activeSession = null
        statusBanner.text = bannerText
        for (tile in tiles.values) {
            tile.statusLabel.text = "FERMO"
            tile.statusLabel.setTextColor(Color.parseColor("#94A3B8"))
        }
    }

    private fun makeInput(hintText: String, initial: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        return EditText(this).apply {
            hint = hintText
            setText(initial)
            inputType = type
            textSize = 14f
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
            background = roundedBox("#0B1120", "#334155", 6)
            setPadding(dp(10), dp(9), dp(10), dp(9))
        }
    }

    private fun makeButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor(fgHex))
            background = roundedBox(bgHex, "#334155", 6)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            minimumHeight = dp(40)
            setOnClickListener { onClick() }
        }
    }

    private fun styleTabButton(btn: Button, active: Boolean) {
        btn.background = roundedBox(if (active) "#2563EB" else "#1E293B", if (active) "#3B82F6" else "#334155", 6)
        btn.setTextColor(Color.parseColor(if (active) "#FFFFFF" else "#CBD5E1"))
    }

    private fun roundedBox(bgHex: String, strokeHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
