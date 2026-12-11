package io.github.defaultivanadrey.capturecardviewer

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.serenegiant.usb.Size
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), UvcController.Listener {

    // ------------------------------------------------------------------ views
    private lateinit var setup: View
    private lateinit var viewer: View
    private lateinit var preview: AspectSurfaceView
    private lateinit var toolbar: View
    private lateinit var liveBadge: View
    private lateinit var liveDot: View
    private lateinit var liveText: TextView
    private lateinit var resText: TextView
    private lateinit var pausedBanner: View
    private lateinit var noCardAlert: View
    private lateinit var btnStart: TextView
    private lateinit var btnPause: ImageButton
    private lateinit var btnMute: ImageButton
    private lateinit var btnFull: ImageButton
    private lateinit var btnTheme: ImageButton
    private lateinit var btnBattery: TextView
    private lateinit var volSlider: SeekBar
    private lateinit var videoSels: List<Spinner>
    private lateinit var audioSels: List<Spinner>
    private lateinit var resSel: Spinner
    private lateinit var modeSel: Spinner
    private lateinit var audioSwitch: SwitchCompat
    private lateinit var hideSwitch: SwitchCompat
    private lateinit var wakeSwitch: SwitchCompat
    private lateinit var refreshSwitch: SwitchCompat
    private lateinit var scrim: View
    private lateinit var sheet: View
    private lateinit var stats: TextView
    private lateinit var fitButtons: List<Pair<TextView, Fit>>
    private lateinit var themeButtons: List<Pair<TextView, Int>>

    // ------------------------------------------------------------------ state
    private lateinit var uvc: UvcController
    private lateinit var audio: AudioPassthrough
    private lateinit var tuner: DisplayTuner
    private lateinit var audioManager: AudioManager
    private val prefs by lazy { getSharedPreferences("capture-viewer", MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())

    private var devices = listOf<UsbDevice>()
    private var audioOptions = listOf<Pair<String, String>>()   // value -> label
    private var wantLive = false        // user intent; survives background/theme changes
    private var connecting = false
    private var announced = false
    private var currentSize: Size? = null
    private var currentDevice: UsbDevice? = null
    private var fullscreen = true
    private var suppressSpinners = false

    // Resolution first: Auto = 1080p at the highest fps the card offers at 1080p.
    private val resPresets = listOf(
        "auto" to "Auto (1080p, highest fps)",
        "1920x1080" to "1080p",
        "1280x720" to "720p (smoothest on USB 2.0)",
        "2560x1440" to "1440p",
        "3840x2160" to "4K"
    )

    private val hideControls = Runnable {
        if (uvc.isStreaming && !uvc.isPaused && !isSheetOpen()) {
            toolbar.animate().alpha(0f).setDuration(250).withEndAction { toolbar.visibility = View.INVISIBLE }
            liveBadge.animate().alpha(0f).setDuration(250)
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refreshAudio()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refreshAudio()
    }

    // ================================================================== lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(nightModeFor(prefs.getString(K_THEME, "dark")))
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()

        uvc = UvcController(this, this)
        audio = AudioPassthrough(this)
        tuner = DisplayTuner(this)
        audioManager = getSystemService(AudioManager::class.java)

        wantLive = savedInstanceState?.getBoolean(S_WANT_LIVE) ?: false
        fullscreen = prefs.getBoolean(K_FULLSCREEN, true)

        setupControls()
        applyFit()
        applyVolume()
        updateThemeUi()
        updateBatteryButton()
        showSetup()
        handleUsbIntent(intent)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isSheetOpen() -> closeSheet()
                    uvc.isStreaming || connecting -> userStop()
                    else -> finish()
                }
            }
        })
    }

    override fun onStart() {
        super.onStart()
        uvc.attach()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, ui)
        refreshDevices()
        refreshAudio()
        if (wantLive) startStream()
    }

    override fun onResume() {
        super.onResume()
        updateBatteryButton()   // returning from the battery settings screen
    }

    override fun onStop() {
        super.onStop()
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        audio.stop()
        connecting = false
        tuner.reset(preview.holder.surface)
        uvc.release()       // frees the USB device; wantLive restarts it on return
        showSetup()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(S_WANT_LIVE, wantLive || uvc.isStreaming)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUsbIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreen()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        capWidths()
    }

    /** Launched/brought forward by plugging in a capture card: start it right away (like Noir). */
    private fun handleUsbIntent(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        dev?.let { prefs.edit().putString(K_VIDEO, keyOf(it)).apply() }
        wantLive = true
    }

    // ================================================================== view wiring

    private fun bindViews() {
        setup = findViewById(R.id.setup)
        viewer = findViewById(R.id.viewer)
        preview = findViewById(R.id.preview)
        toolbar = findViewById(R.id.toolbar)
        liveBadge = findViewById(R.id.liveBadge)
        liveDot = findViewById(R.id.liveDot)
        liveText = findViewById(R.id.liveText)
        resText = findViewById(R.id.resText)
        pausedBanner = findViewById(R.id.pausedBanner)
        noCardAlert = findViewById(R.id.noCardAlert)
        btnStart = findViewById(R.id.btnStart)
        btnPause = findViewById(R.id.btnPause)
        btnMute = findViewById(R.id.btnMute)
        btnFull = findViewById(R.id.btnFull)
        btnTheme = findViewById(R.id.btnTheme)
        btnBattery = findViewById(R.id.btnBattery)
        volSlider = findViewById(R.id.volSlider)
        videoSels = listOf(findViewById(R.id.videoSel), findViewById(R.id.videoSel2))
        audioSels = listOf(findViewById(R.id.audioSel), findViewById(R.id.audioSel2))
        resSel = findViewById(R.id.resSel)
        modeSel = findViewById(R.id.modeSel)
        audioSwitch = findViewById(R.id.audioSwitch)
        hideSwitch = findViewById(R.id.hideSwitch)
        wakeSwitch = findViewById(R.id.wakeSwitch)
        refreshSwitch = findViewById(R.id.refreshSwitch)
        scrim = findViewById(R.id.scrim)
        sheet = findViewById(R.id.sheet)
        stats = findViewById(R.id.stats)
        fitButtons = listOf(
            findViewById<TextView>(R.id.fitContain) to Fit.CONTAIN,
            findViewById<TextView>(R.id.fitCover) to Fit.COVER,
            findViewById<TextView>(R.id.fitFill) to Fit.FILL,
            findViewById<TextView>(R.id.sFitContain) to Fit.CONTAIN,
            findViewById<TextView>(R.id.sFitCover) to Fit.COVER,
            findViewById<TextView>(R.id.sFitFill) to Fit.FILL,
        )
        themeButtons = listOf(
            findViewById<TextView>(R.id.themeLight) to AppCompatDelegate.MODE_NIGHT_NO,
            findViewById<TextView>(R.id.themeDark) to AppCompatDelegate.MODE_NIGHT_YES,
            findViewById<TextView>(R.id.themeSystem) to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
        )
        capWidths()
    }

    private fun capWidths() {
        val dm = resources.displayMetrics
        fun dp(v: Int) = (v * dm.density).roundToInt()
        val column = findViewById<View>(R.id.setupColumn)
        column.layoutParams = column.layoutParams.apply { width = minOf(dp(460), dm.widthPixels - dp(32)) }
        sheet.layoutParams = sheet.layoutParams.apply { width = minOf(dp(400), dm.widthPixels) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                uvc.setSurface(holder.surface)
                if (uvc.isStreaming) applyTuning()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) = uvc.setSurface(null)
        })

        resSel.adapter = adapter(resPresets.map { it.second })
        resSel.setSelection(resPresets.indexOfFirst { it.first == prefs.getString(K_RES, "auto") }.coerceAtLeast(0))
        resSel.onItemSelectedListener = onSelect { pos ->
            val v = resPresets[pos].first
            if (v != prefs.getString(K_RES, "auto")) {
                prefs.edit().putString(K_RES, v).apply()
                currentDevice?.let { prefs.edit().remove(K_MODE_PREFIX + keyOf(it)).apply() }
            }
        }

        videoSels.forEach { sp ->
            sp.onItemSelectedListener = onSelect { pos ->
                val d = devices.getOrNull(pos) ?: return@onSelect
                val key = keyOf(d)
                if (key == prefs.getString(K_VIDEO, null) && currentDevice?.deviceName == d.deviceName) return@onSelect
                prefs.edit().putString(K_VIDEO, key).apply()
                syncSpinners()
                if (uvc.isStreaming || connecting) startStream()
            }
        }
        audioSels.forEach { sp ->
            sp.onItemSelectedListener = onSelect { pos ->
                val v = audioOptions.getOrNull(pos)?.first ?: return@onSelect
                if (v == prefs.getString(K_AUDIO, "auto")) return@onSelect
                prefs.edit().putString(K_AUDIO, v).apply()
                syncSpinners()
                if (uvc.isStreaming) startAudio()
            }
        }
        modeSel.onItemSelectedListener = onSelect { pos ->
            val m = uvc.modes.getOrNull(pos) ?: return@onSelect
            val cur = currentSize
            if (cur != null && UvcController.sameMode(cur, m)) return@onSelect
            currentDevice?.let { prefs.edit().putString(K_MODE_PREFIX + keyOf(it), modeKey(m)).apply() }
            uvc.changeMode(m)
        }

        bindSwitch(audioSwitch, K_AUDIO_ON, true) { if (uvc.isStreaming) startAudio() }
        bindSwitch(hideSwitch, K_AUTO_HIDE, true) { poke() }
        bindSwitch(wakeSwitch, K_WAKE, true) { applyWake() }
        bindSwitch(refreshSwitch, K_MATCH_REFRESH, true) { applyTuning(); updateStats() }

        btnStart.setOnClickListener { startStream() }
        findViewById<View>(R.id.btnRefresh).setOnClickListener {
            refreshDevices(); refreshAudio(); toast("Devices refreshed")
        }
        findViewById<View>(R.id.btnStop).setOnClickListener { userStop() }
        btnPause.setOnClickListener { togglePause() }
        btnMute.setOnClickListener { toggleMute() }
        btnFull.setOnClickListener { toggleFullscreen() }
        btnBattery.setOnClickListener { requestBatteryExemption() }
        findViewById<View>(R.id.btnShot).setOnClickListener { screenshot() }
        findViewById<View>(R.id.btnSettings).setOnClickListener { openSheet() }
        findViewById<View>(R.id.btnCloseSheet).setOnClickListener { closeSheet() }
        findViewById<View>(R.id.btnShortcuts).setOnClickListener { showShortcuts() }
        scrim.setOnClickListener { closeSheet() }
        btnTheme.setOnClickListener {
            changeTheme(if (isDark()) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES)
        }
        themeButtons.forEach { (b, mode) -> b.setOnClickListener { changeTheme(mode) } }
        fitButtons.forEach { (b, f) -> b.setOnClickListener { prefs.edit().putString(K_FIT, f.key).apply(); applyFit(); poke() } }

        volSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs.edit().putInt(K_VOLUME, p).putBoolean(K_MUTED, false).apply()
                applyVolume(); poke()
            }
            override fun onStartTrackingTouch(sb: SeekBar) { ui.removeCallbacks(hideControls) }
            override fun onStopTrackingTouch(sb: SeekBar) { poke() }
        })

        // Tap shows controls, double-tap toggles fullscreen (like the web app's dblclick)
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { poke(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { toggleFullscreen(); return true }
        })
        viewer.setOnTouchListener { _, ev -> poke(); gestures.onTouchEvent(ev) }
    }

    // ================================================================== devices

    private fun refreshDevices() {
        devices = uvc.listDevices()
        val labels = devices.map { d ->
            val name = d.productName?.takeIf { it.isNotBlank() } ?: "USB video device"
            "$name (%04x:%04x)".format(d.vendorId, d.productId)
        }.ifEmpty { listOf("No capture card connected") }
        suppressSpinners = true
        videoSels.forEach { it.adapter = adapter(labels) }
        suppressSpinners = false
        syncSpinners()
        noCardAlert.visibility = if (devices.isEmpty()) View.VISIBLE else View.GONE
        updateStartButton()
    }

    private fun refreshAudio() {
        val inputs = audio.usbInputs()
        audioOptions = buildList {
            add("auto" to "Capture card audio (auto)")
            inputs.forEach { add("id:${it.id}" to (it.productName?.toString()?.ifBlank { null } ?: "USB audio ${it.id}")) }
            add("none" to "None (video only)")
        }
        suppressSpinners = true
        audioSels.forEach { it.adapter = adapter(audioOptions.map { o -> o.second }) }
        suppressSpinners = false
        syncSpinners()
        if (uvc.isStreaming && !uvc.isPaused && prefs.getBoolean(K_AUDIO_ON, true) && !audio.isRunning) startAudio()
    }

    private fun selectedDevice(): UsbDevice? {
        val key = prefs.getString(K_VIDEO, null)
        return devices.firstOrNull { keyOf(it) == key } ?: devices.firstOrNull()
    }

    private fun syncSpinners() {
        suppressSpinners = true
        val vi = devices.indexOf(selectedDevice()).coerceAtLeast(0)
        videoSels.forEach { if (it.count > vi) it.setSelection(vi, false) }
        val av = prefs.getString(K_AUDIO, "auto")
        val ai = audioOptions.indexOfFirst { it.first == av }.takeIf { it >= 0 } ?: 0
        audioSels.forEach { if (it.count > ai) it.setSelection(ai, false) }
        suppressSpinners = false
    }

    // ================================================================== capture

    private fun startStream() {
        wantLive = true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        val d = selectedDevice()
        if (d == null) {
            wantLive = false
            connecting = false
            noCardAlert.visibility = View.VISIBLE
            toast("No capture card detected", "Check the cable and that your device supports USB OTG.")
            updateStartButton()
            return
        }
        audio.stop()
        connecting = true
        updateStartButton()
        currentDevice = d
        uvc.start(d) { modes -> chooseMode(d, modes) }
    }

    private fun chooseMode(d: UsbDevice, modes: List<Size>): Size? {
        prefs.getString(K_MODE_PREFIX + keyOf(d), null)?.let { saved ->
            modes.firstOrNull { modeKey(it) == saved }?.let { return it }
        }
        val res = prefs.getString(K_RES, "auto") ?: "auto"
        val (w, h) = if (res == "auto") 1920 to 1080
            else res.split("x").let { (it[0].toIntOrNull() ?: 1920) to (it.getOrNull(1)?.toIntOrNull() ?: 1080) }
        return UvcController.choose(modes, w, h)
    }

    private fun userStop() {
        wantLive = false
        connecting = false
        audio.stop()
        tuner.reset(preview.holder.surface)
        uvc.stop()
        closeSheet()
        showSetup()
        toast("Capture stopped")
    }

    override fun onStreamStarted(device: UsbDevice, size: Size, modes: List<Size>) {
        connecting = false
        wantLive = true
        currentDevice = device
        currentSize = size
        preview.setAspect(size.width, size.height)
        showViewer()
        updatePauseUi()
        populateModes(modes, size)
        resText.text = "${size.width}×${size.height}" + (UvcController.fpsOf(size)?.let { " · $it fps" } ?: "")
        startAudio()
        applyWake()
        applyTuning()
        poke()
        if (!announced) {
            toast("Capture started", UvcController.label(size))
            announced = true
        }
        updateStats()
        maybeAskBattery()
    }

    override fun onStreamStopped() {
        audio.stop()
        connecting = false
        tuner.reset(preview.holder.surface)
        if (!isFinishing) showSetup()
    }

    override fun onDeviceDetached(device: UsbDevice) {
        audio.stop()
        connecting = false
        wantLive = false
        announced = false
        tuner.reset(preview.holder.surface)
        closeSheet()
        showSetup()
        toast("Device disconnected", "The capture source was unplugged or stopped.")
    }

    override fun onPermissionDenied(device: UsbDevice) {
        connecting = false
        wantLive = false
        updateStartButton()
        toast("USB permission denied", "Allow access to the capture card to start viewing.")
    }

    override fun onDevicesChanged() {
        val had = devices.map { it.deviceName }.toSet()
        refreshDevices()
        val added = devices.any { it.deviceName !in had }
        if (added && !connecting) toast("Devices changed", "A capture card was connected.")
        if (wantLive && !uvc.isStreaming && !connecting && devices.isNotEmpty()) startStream()
    }

    private fun populateModes(modes: List<Size>, current: Size) {
        val labels = modes.map { UvcController.label(it) }.ifEmpty { listOf(UvcController.label(current)) }
        suppressSpinners = true
        modeSel.adapter = adapter(labels)
        val idx = modes.indexOfFirst { UvcController.sameMode(it, current) }.coerceAtLeast(0)
        modeSel.setSelection(idx, false)
        suppressSpinners = false
    }

    // ================================================================== device tuning

    /** Frame rate of the current mode; assumes 60 if the card doesn't report it. */
    private fun streamFps(): Float = currentSize?.let { UvcController.fpsOf(it) }?.toFloat() ?: 60f

    private fun applyTuning() {
        val surface = preview.holder.surface
        if (uvc.isStreaming && prefs.getBoolean(K_MATCH_REFRESH, true)) tuner.apply(surface, streamFps())
        else tuner.reset(surface)
        ui.postDelayed({ updateStats() }, 500)   // refresh rate switch takes a moment
    }

    private fun isBatteryUnrestricted(): Boolean =
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

    private fun updateBatteryButton() {
        val ok = isBatteryUnrestricted()
        btnBattery.text = if (ok) "Battery: unrestricted ✓" else getString(R.string.battery_btn)
        btnBattery.isEnabled = !ok
        btnBattery.alpha = if (ok) 0.6f else 1f
    }

    /** Ask once, after the first successful stream, so HiOS doesn't throttle playback. */
    private fun maybeAskBattery() {
        if (prefs.getBoolean(K_BATTERY_ASKED, false) || isBatteryUnrestricted()) return
        prefs.edit().putBoolean(K_BATTERY_ASKED, true).apply()
        AlertDialog.Builder(this)
            .setTitle(R.string.battery_title)
            .setMessage(R.string.battery_body)
            .setPositiveButton(R.string.allow) { _, _ -> requestBatteryExemption() }
            .setNegativeButton(R.string.not_now, null)
            .show()
    }

    @SuppressLint("BatteryLife") // sideloaded viewer app; exemption is user-confirmed
    private fun requestBatteryExemption() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { startActivity(direct) }
            .recoverCatching { startActivity(fallback) }
            .onFailure { toast("Open Settings → Battery → Capture Viewer → Unrestricted") }
    }

    // ================================================================== audio

    private fun startAudio() {
        audio.stop()
        val sel = prefs.getString(K_AUDIO, "auto") ?: "auto"
        if (!prefs.getBoolean(K_AUDIO_ON, true) || sel == "none" || !uvc.isStreaming) { updateStats(); return }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        val id = sel.removePrefix("id:").toIntOrNull()
        if (!audio.start(id, currentDevice?.productName)) {
            toast("Audio unavailable", "No USB audio input found. Started with video only.")
        }
        applyVolume()
        updateStats()
    }

    private fun applyVolume() {
        val vol = prefs.getInt(K_VOLUME, 100).coerceIn(0, 100)
        val muted = prefs.getBoolean(K_MUTED, false) || vol == 0
        audio.setVolume(if (muted) 0f else vol / 100f)
        volSlider.progress = vol
        btnMute.setImageResource(if (muted) R.drawable.ic_mute else R.drawable.ic_vol)
        btnMute.contentDescription = if (muted) "Unmute" else "Mute"
    }

    private fun toggleMute() {
        val muted = !prefs.getBoolean(K_MUTED, false)
        val e = prefs.edit().putBoolean(K_MUTED, muted)
        if (!muted && prefs.getInt(K_VOLUME, 100) == 0) e.putInt(K_VOLUME, 50)
        e.apply()
        applyVolume()
        poke()
    }

    private fun nudgeVolume(d: Int) {
        val v = (prefs.getInt(K_VOLUME, 100) + d).coerceIn(0, 100)
        prefs.edit().putInt(K_VOLUME, v).putBoolean(K_MUTED, false).apply()
        applyVolume()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_CAMERA -> if (granted) startStream() else {
                wantLive = false
                toast("Permission needed", "Android requires camera permission to read USB capture cards.")
            }
            REQ_AUDIO -> if (granted) startAudio() else {
                prefs.edit().putBoolean(K_AUDIO_ON, false).apply()
                audioSwitch.isChecked = false
                toast("Audio unavailable", "Started with video only.")
            }
        }
    }

    // ================================================================== viewer controls

    private fun togglePause() {
        if (!uvc.isStreaming) return
        uvc.setPaused(!uvc.isPaused)
        if (uvc.isPaused) audio.stop() else startAudio()
        updatePauseUi()
        poke()
    }

    private fun updatePauseUi() {
        val p = uvc.isPaused
        pausedBanner.visibility = if (p) View.VISIBLE else View.GONE
        liveDot.setBackgroundResource(if (p) R.drawable.dot_paused else R.drawable.dot_live)
        liveText.text = if (p) "PAUSED" else "LIVE"
        btnPause.setImageResource(if (p) R.drawable.ic_play else R.drawable.ic_pause)
        btnPause.contentDescription = if (p) "Resume" else "Pause"
        liveDot.animate().cancel()
        liveDot.alpha = 1f
        if (!p) pulse()
    }

    private fun pulse() {
        liveDot.animate().alpha(0.35f).setDuration(800).withEndAction {
            liveDot.animate().alpha(1f).setDuration(800).withEndAction {
                if (uvc.isStreaming && !uvc.isPaused) pulse()
            }
        }
    }

    private fun applyFit() {
        val fit = Fit.of(prefs.getString(K_FIT, "contain"))
        preview.fit = fit
        fitButtons.forEach { (b, f) -> styleToggle(b, f == fit) }
    }

    private fun cycleFit() {
        val next = Fit.of(prefs.getString(K_FIT, "contain")).next()
        prefs.edit().putString(K_FIT, next.key).apply()
        applyFit()
        toast("Video fit: " + when (next) { Fit.CONTAIN -> "Fit"; Fit.COVER -> "Fill"; Fit.FILL -> "Stretch" })
    }

    private fun styleToggle(b: TextView, on: Boolean) {
        b.setBackgroundResource(if (on) R.drawable.bg_toggle_on else 0)
        b.setTextColor(ContextCompat.getColor(this, if (on) R.color.foreground else R.color.muted_foreground))
        b.isSelected = on
    }

    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        prefs.edit().putBoolean(K_FULLSCREEN, fullscreen).apply()
        applyFullscreen()
    }

    private fun applyFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, !fullscreen)
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (fullscreen) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
        c.isAppearanceLightStatusBars = !isDark()
        c.isAppearanceLightNavigationBars = !isDark()
        btnFull.setImageResource(if (fullscreen) R.drawable.ic_min else R.drawable.ic_max)
        btnFull.contentDescription = if (fullscreen) "Exit fullscreen" else "Fullscreen"
    }

    private fun applyWake() {
        if (uvc.isStreaming && prefs.getBoolean(K_WAKE, true))
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** PNG of what's on the preview surface, saved to Pictures/Capture Viewer. */
    private fun screenshot() {
        if (!uvc.isStreaming || preview.width == 0 || preview.height == 0) return
        val bmp = Bitmap.createBitmap(preview.width, preview.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(preview, bmp, { result ->
            if (result != PixelCopy.SUCCESS) { toast("Screenshot failed"); return@request }
            Thread {
                val ok = saveBitmap(bmp)
                ui.post { if (ok) toast("Screenshot saved", "${bmp.width}×${bmp.height} PNG · Pictures/Capture Viewer") else toast("Screenshot failed") }
            }.start()
        }, ui)
        poke()
    }

    private fun saveBitmap(bmp: Bitmap): Boolean = runCatching {
        val name = "capture-" + SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).format(Date()) + ".png"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Capture Viewer")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: return false
        } else {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Capture Viewer").apply { mkdirs() }
            FileOutputStream(File(dir, name)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        true
    }.getOrDefault(false)

    // ================================================================== theme

    private fun nightModeFor(v: String?) = when (v) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "system" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        else -> AppCompatDelegate.MODE_NIGHT_YES
    }

    private fun isDark() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun changeTheme(mode: Int) {
        val v = when (mode) {
            AppCompatDelegate.MODE_NIGHT_NO -> "light"
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM -> "system"
            else -> "dark"
        }
        if (v == prefs.getString(K_THEME, "dark")) return
        prefs.edit().putString(K_THEME, v).apply()
        AppCompatDelegate.setDefaultNightMode(mode)   // recreates; stream resumes via wantLive
    }

    private fun updateThemeUi() {
        btnTheme.setImageResource(if (isDark()) R.drawable.ic_sun else R.drawable.ic_moon)
        val cur = nightModeFor(prefs.getString(K_THEME, "dark"))
        themeButtons.forEach { (b, m) -> styleToggle(b, m == cur) }
    }

    // ================================================================== screens, sheet, auto-hide

    private fun showSetup() {
        setup.visibility = View.VISIBLE
        ui.removeCallbacks(hideControls)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateStartButton()
    }

    private fun showViewer() {
        setup.visibility = View.GONE
        updateStartButton()
    }

    private fun updateStartButton() {
        btnStart.text = if (connecting) "Connecting…" else getString(R.string.start_viewing)
        val enabled = !connecting && devices.isNotEmpty()
        btnStart.isEnabled = enabled
        btnStart.alpha = if (enabled) 1f else 0.5f
    }

    private fun isSheetOpen() = sheet.visibility == View.VISIBLE

    private fun openSheet() {
        updateStats()
        updateThemeUi()
        updateBatteryButton()
        scrim.visibility = View.VISIBLE
        sheet.visibility = View.VISIBLE
        sheet.translationX = sheet.width.toFloat().takeIf { it > 0 } ?: 1000f
        sheet.animate().translationX(0f).setDuration(250).start()
        poke()
    }

    private fun closeSheet() {
        if (!isSheetOpen()) return
        scrim.visibility = View.GONE
        sheet.animate().translationX(sheet.width.toFloat()).setDuration(200)
            .withEndAction { sheet.visibility = View.GONE }.start()
        poke()
    }

    private fun poke() {
        ui.removeCallbacks(hideControls)
        toolbar.animate().cancel(); liveBadge.animate().cancel()
        toolbar.visibility = View.VISIBLE
        toolbar.alpha = 1f
        liveBadge.alpha = 1f
        if (prefs.getBoolean(K_AUTO_HIDE, true) && uvc.isStreaming && !uvc.isPaused && !isSheetOpen())
            ui.postDelayed(hideControls, 2500)
    }

    private fun updateStats() {
        val s = currentSize
        val d = currentDevice
        stats.text = if (!uvc.isStreaming || s == null) "Status        Not streaming" else buildString {
            appendLine("Device        ${d?.productName ?: "—"}")
            appendLine("Resolution    ${s.width}×${s.height}")
            appendLine("Format        ${UvcController.formatName(s)}")
            appendLine("Frame rate    ${UvcController.fpsOf(s)?.let { "$it fps" } ?: "—"}")
            appendLine("Display       ${tuner.currentRefresh.roundToInt()} Hz")
            appendLine("Audio         ${if (audio.isRunning) audio.inputName ?: "On" else "Off"}")
            appendLine("Sample rate   ${if (audio.isRunning) "${audio.sampleRate / 1000.0} kHz" else "—"}")
            append("Channels      ${if (audio.isRunning) audio.channels else "—"}")
        }
    }

    private fun showShortcuts() {
        AlertDialog.Builder(this)
            .setTitle(R.string.shortcuts)
            .setMessage(R.string.shortcuts_body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ================================================================== keyboard (matches the web app)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed)
            return super.dispatchKeyEvent(event)
        val live = uvc.isStreaming
        val handled = when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> {
                if (isSheetOpen()) closeSheet() else if (live || connecting) userStop(); true
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (!live && !connecting && event.repeatCount == 0) { startStream(); true } else false
            KeyEvent.KEYCODE_SPACE -> if (live && event.repeatCount == 0) { togglePause(); true } else false
            KeyEvent.KEYCODE_F -> { if (event.repeatCount == 0) toggleFullscreen(); true }
            KeyEvent.KEYCODE_M -> if (live) { if (event.repeatCount == 0) toggleMute(); true } else false
            KeyEvent.KEYCODE_A -> if (live) { if (event.repeatCount == 0) cycleFit(); true } else false
            KeyEvent.KEYCODE_S -> if (live) { if (event.repeatCount == 0) screenshot(); true } else false
            KeyEvent.KEYCODE_COMMA -> if (live) { openSheet(); true } else false
            KeyEvent.KEYCODE_SLASH -> if (event.isShiftPressed) { showShortcuts(); true } else false
            KeyEvent.KEYCODE_DPAD_UP -> if (live && !isSheetOpen()) { nudgeVolume(5); true } else false
            KeyEvent.KEYCODE_DPAD_DOWN -> if (live && !isSheetOpen()) { nudgeVolume(-5); true } else false
            else -> false
        }
        if (handled) { if (live) poke(); return true }
        return super.dispatchKeyEvent(event)
    }

    // ================================================================== helpers

    private fun adapter(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun onSelect(block: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
            if (!suppressSpinners) block(pos)
        }
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }

    private fun bindSwitch(sw: SwitchCompat, key: String, def: Boolean, onChange: (Boolean) -> Unit) {
        sw.isChecked = prefs.getBoolean(key, def)
        sw.setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply(); onChange(on) }
    }

    private fun toast(title: String, desc: String? = null) =
        Toast.makeText(this, if (desc != null) "$title\n$desc" else title, Toast.LENGTH_SHORT).show()

    private fun keyOf(d: UsbDevice) = "%04x:%04x".format(d.vendorId, d.productId)
    private fun modeKey(s: Size) = "${s.width}x${s.height}:${s.type}:${UvcController.fpsOf(s) ?: 0}"

    companion object {
        private const val REQ_CAMERA = 1
        private const val REQ_AUDIO = 2
        private const val S_WANT_LIVE = "wantLive"
        private const val K_VIDEO = "video"
        private const val K_AUDIO = "audio"
        private const val K_RES = "res"
        private const val K_MODE_PREFIX = "mode:"
        private const val K_AUDIO_ON = "audioOn"
        private const val K_VOLUME = "volume"
        private const val K_MUTED = "muted"
        private const val K_FIT = "fit"
        private const val K_THEME = "theme"
        private const val K_AUTO_HIDE = "autoHide"
        private const val K_WAKE = "wake"
        private const val K_FULLSCREEN = "fullscreen"
        private const val K_MATCH_REFRESH = "matchRefresh"
        private const val K_BATTERY_ASKED = "batteryAsked"
    }
}
