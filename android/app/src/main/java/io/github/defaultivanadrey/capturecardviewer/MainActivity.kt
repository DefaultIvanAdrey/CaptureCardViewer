package io.github.defaultivanadrey.capturecardviewer

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Range
import android.util.Size
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity(), CaptureController.Listener {

    private lateinit var root: View
    private lateinit var preview: AspectTextureView
    private lateinit var status: TextView
    private lateinit var info: TextView
    private lateinit var controls: View
    private lateinit var deviceSpinner: Spinner
    private lateinit var sizeSpinner: Spinner
    private lateinit var startBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var audioBtn: Button
    private lateinit var themeBtn: Button
    private lateinit var fullscreenBtn: Button

    private lateinit var capture: CaptureController
    private lateinit var audio: AudioPassthrough
    private lateinit var cameraManager: CameraManager

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())

    private var cameras = listOf<CameraEntry>()
    private var sizes = listOf<Size>()
    private var selectedCameraId: String? = null
    private var selectedSize: Size? = null

    private var running = false        // stream is actually live
    private var wantRunning = false    // user intent; survives onPause/onResume
    private var pendingStart = false   // waiting for TextureView surface
    private var audioWanted = false
    private var fullscreen = true
    private var palette = Palette.GRUVBOX
    private var streamInfo = ""

    private val hideControls = Runnable { if (running) controls.visibility = View.GONE }

    private val availability = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) = refreshCameras()
        override fun onCameraUnavailable(cameraId: String) = refreshCameras()
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        preview = findViewById(R.id.preview)
        status = findViewById(R.id.status)
        info = findViewById(R.id.info)
        controls = findViewById(R.id.controls)
        deviceSpinner = findViewById(R.id.deviceSpinner)
        sizeSpinner = findViewById(R.id.sizeSpinner)
        startBtn = findViewById(R.id.startBtn)
        pauseBtn = findViewById(R.id.pauseBtn)
        audioBtn = findViewById(R.id.audioBtn)
        themeBtn = findViewById(R.id.themeBtn)
        fullscreenBtn = findViewById(R.id.fullscreenBtn)

        capture = CaptureController(this, this)
        audio = AudioPassthrough(this)
        cameraManager = getSystemService(CameraManager::class.java)

        fullscreen = prefs.getBoolean(KEY_FULLSCREEN, true)
        audioWanted = prefs.getBoolean(KEY_AUDIO, false)
        palette = Palette.byName(prefs.getString(KEY_THEME, null))

        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (pendingStart) {
                    pendingStart = false
                    startCapture()
                }
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                capture.stop()
                return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }

        deviceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                cameras.getOrNull(pos)?.let { selectCamera(it.id, restart = true) }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        sizeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val s = sizes.getOrNull(pos) ?: return
                if (s == selectedSize) return
                selectedSize = s
                selectedCameraId?.let { prefs.edit().putString(KEY_SIZE_PREFIX + it, s.toString()).apply() }
                if (wantRunning) startCapture()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        startBtn.setOnClickListener { if (wantRunning) stopCapture() else startCapture() }
        pauseBtn.setOnClickListener { togglePause() }
        audioBtn.setOnClickListener { toggleAudio() }
        themeBtn.setOnClickListener {
            palette = palette.next()
            prefs.edit().putString(KEY_THEME, palette.name).apply()
            applyTheme()
        }
        fullscreenBtn.setOnClickListener { toggleFullscreen() }

        applyTheme()
        refreshCameras()
        updateButtons()

        // Auto-start when a capture card is already plugged in.
        if (cameras.any { it.external }) wantRunning = true
        else showStatus(getString(if (cameras.isEmpty()) R.string.no_device else R.string.no_external))
    }

    override fun onResume() {
        super.onResume()
        cameraManager.registerAvailabilityCallback(availability, ui)
        applyFullscreen()
        refreshCameras()
        if (wantRunning) startCapture()
    }

    override fun onPause() {
        super.onPause()
        cameraManager.unregisterAvailabilityCallback(availability)
        pendingStart = false
        capture.stop()   // wantRunning is kept so we resume on return
        audio.stop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreen()
    }

    // ---------------------------------------------------------------- devices

    private fun refreshCameras() {
        val list = runCatching { capture.listCameras() }.getOrDefault(emptyList())
        if (cameras.isNotEmpty() && list.map { it.id } == cameras.map { it.id }) return

        val hadExternal = cameras.any { it.external }
        cameras = list
        deviceSpinner.adapter = themedAdapter(list.map { it.label })

        if (list.isEmpty()) {
            selectedCameraId = null
            selectedSize = null
            sizes = emptyList()
            sizeSpinner.adapter = themedAdapter(emptyList())
            if (!running) showStatus(getString(R.string.no_device))
            return
        }

        val pref = selectedCameraId ?: prefs.getString(KEY_CAMERA, null)
        val prefEntry = list.firstOrNull { it.id == pref }
        val choice = when {
            prefEntry?.external == true -> prefEntry
            list.any { it.external } -> list.first { it.external }
            prefEntry != null -> prefEntry
            else -> list.first()
        }
        deviceSpinner.setSelection(list.indexOf(choice))
        val changed = choice.id != selectedCameraId
        selectCamera(choice.id, restart = false)

        if (!hadExternal && choice.external && !running && !wantRunning) {
            showStatus(getString(R.string.device_detected))
        } else if (changed && wantRunning) {
            startCapture()
        }
    }

    private fun selectCamera(id: String, restart: Boolean) {
        if (id == selectedCameraId) return
        selectedCameraId = id
        prefs.edit().putString(KEY_CAMERA, id).apply()

        sizes = runCatching { capture.sizesFor(id) }.getOrDefault(emptyList())
        sizeSpinner.adapter = themedAdapter(sizes.map { "${it.width}×${it.height}" })
        val saved = prefs.getString(KEY_SIZE_PREFIX + id, null)
        val idx = sizes.indexOfFirst { it.toString() == saved }.takeIf { it >= 0 }
            ?: sizes.indexOf(CaptureController.pickDefaultSize(sizes)).coerceAtLeast(0)
        selectedSize = sizes.getOrNull(idx)
        if (sizes.isNotEmpty()) sizeSpinner.setSelection(idx)

        if (restart && wantRunning) startCapture()
    }

    // ---------------------------------------------------------------- capture

    private fun startCapture() {
        wantRunning = true
        updateButtons()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        val id = selectedCameraId
        val size = selectedSize
        if (id == null || size == null) {
            wantRunning = false
            updateButtons()
            showStatus(getString(R.string.no_device))
            return
        }
        preview.setAspect(size.width, size.height)
        val st = preview.surfaceTexture
        if (st == null || !preview.isAvailable) {
            pendingStart = true
            return
        }
        showStatus(getString(R.string.starting))
        capture.start(id, size, st)
    }

    private fun stopCapture() {
        wantRunning = false
        pendingStart = false
        capture.stop()
        audio.stop()
        updateButtons()
        showStatus(getString(R.string.stopped))
    }

    private fun togglePause() {
        if (!running) return
        capture.setPaused(!capture.isPaused)
        updateButtons()
        showControls()
    }

    override fun onCaptureStarted(size: Size, fps: Range<Int>?) {
        running = true
        status.visibility = View.GONE
        streamInfo = "${size.width}×${size.height}" + (fps?.let { " @ ${it.upper} fps" } ?: "")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (audioWanted) startAudio()
        updateButtons()
        showControls()
    }

    override fun onCaptureStopped() {
        running = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        audio.stop()
        updateButtons()
        showControls()
    }

    override fun onCaptureError(message: String) {
        running = false
        wantRunning = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        audio.stop()
        updateButtons()
        showControls()
        showStatus(message)
    }

    // ---------------------------------------------------------------- audio

    private fun toggleAudio() {
        audioWanted = !audioWanted
        prefs.edit().putBoolean(KEY_AUDIO, audioWanted).apply()
        if (audioWanted && running) startAudio() else audio.stop()
        updateButtons()
    }

    private fun startAudio() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        if (!audio.start()) toast(getString(R.string.no_usb_audio))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_CAMERA -> if (granted) startCapture() else {
                wantRunning = false
                updateButtons()
                showStatus(getString(R.string.camera_denied))
            }
            REQ_AUDIO -> if (granted) {
                if (running) startAudio()
            } else {
                audioWanted = false
                prefs.edit().putBoolean(KEY_AUDIO, false).apply()
                updateButtons()
            }
        }
    }

    // ---------------------------------------------------------------- UI

    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        prefs.edit().putBoolean(KEY_FULLSCREEN, fullscreen).apply()
        applyFullscreen()
        updateButtons()
    }

    private fun applyFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(!fullscreen)
            window.insetsController?.let { c ->
                if (fullscreen) {
                    c.hide(WindowInsets.Type.systemBars())
                    c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    c.show(WindowInsets.Type.systemBars())
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (fullscreen) {
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            } else 0
        }
    }

    private fun applyTheme() {
        root.setBackgroundColor(palette.background)
        controls.setBackgroundColor(palette.panel)
        status.setTextColor(palette.foreground)
        status.setBackgroundColor(palette.panel)
        info.setTextColor(palette.foreground)
        listOf(startBtn, pauseBtn, audioBtn, themeBtn, fullscreenBtn).forEach { it.setTextColor(palette.accent) }
        (deviceSpinner.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged()
        (sizeSpinner.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged()
        updateButtons()
    }

    private fun updateButtons() {
        startBtn.setText(if (wantRunning) R.string.stop else R.string.start)
        pauseBtn.isEnabled = running
        pauseBtn.setText(if (capture.isPaused) R.string.resume else R.string.pause)
        audioBtn.setText(if (audioWanted) R.string.audio_on else R.string.audio_off)
        fullscreenBtn.setText(if (fullscreen) R.string.exit_fullscreen else R.string.fullscreen)
        themeBtn.text = getString(R.string.theme_fmt, palette.label)
        info.text = when {
            !running -> ""
            capture.isPaused -> getString(R.string.paused_fmt, streamInfo)
            else -> streamInfo
        }
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }

    private fun showControls() {
        controls.visibility = View.VISIBLE
        ui.removeCallbacks(hideControls)
        if (running) ui.postDelayed(hideControls, HIDE_DELAY_MS)
    }

    private fun themedAdapter(items: List<String>) =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    setTextColor(palette.foreground)
                }
        }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // Any touch reveals the controls; they auto-hide while streaming.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) showControls()
        return super.dispatchTouchEvent(ev)
    }

    // Keyboard shortcuts matching the web version: F fullscreen · Space pause · Enter start
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_F -> { toggleFullscreen(); return true }
                KeyEvent.KEYCODE_SPACE -> { togglePause(); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (!wantRunning) startCapture()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val REQ_CAMERA = 1
        private const val REQ_AUDIO = 2
        private const val HIDE_DELAY_MS = 3000L
        private const val KEY_CAMERA = "camera"
        private const val KEY_SIZE_PREFIX = "size_"
        private const val KEY_AUDIO = "audio"
        private const val KEY_THEME = "theme"
        private const val KEY_FULLSCREEN = "fullscreen"
    }
}
