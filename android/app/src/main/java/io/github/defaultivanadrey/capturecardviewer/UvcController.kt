package io.github.defaultivanadrey.capturecardviewer

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.serenegiant.usb.Size

/**
 * Talks to USB capture cards directly over USB host (libusb + libuvc via UVCAndroid),
 * the same approach Noir uses. Does NOT depend on the phone's camera HAL exposing
 * external cameras. All [Listener] callbacks are delivered on the main thread.
 */
class UvcController(context: Context, private val listener: Listener) {

    interface Listener {
        fun onDevicesChanged()
        fun onStreamStarted(device: UsbDevice, size: Size, modes: List<Size>)
        fun onStreamStopped()
        fun onDeviceDetached(device: UsbDevice)
        fun onPermissionDenied(device: UsbDevice)
    }

    private val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val main = Handler(Looper.getMainLooper())

    private var helper: CameraHelper? = null
    private var surface: Surface? = null
    private var surfaceAttached = false
    private var chooser: (List<Size>) -> Size? = { null }
    // Selection waiting for the camera service to report the device (onAttach) or for permission.
    private var pending: UsbDevice? = null

    var device: UsbDevice? = null
        private set
    var isStreaming = false
        private set
    var isPaused = false
        private set
    var modes: List<Size> = emptyList()
        private set

    // ------------------------------------------------------------ lifecycle

    fun attach() {
        if (helper != null) return
        helper = CameraHelper().also { it.setStateCallback(state) }
    }

    fun release() {
        stop()
        helper?.release()
        helper = null
        device = null
    }

    /** UVC devices = anything exposing a USB Video Class interface. */
    fun listDevices(): List<UsbDevice> =
        usb.deviceList.values.filter { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }
        }.sortedBy { it.deviceName }

    // ------------------------------------------------------------ streaming

    fun start(target: UsbDevice, sizeChooser: (List<Size>) -> Size?) {
        val h = helper ?: return
        chooser = sizeChooser
        val prev = device
        if (prev != null && prev.deviceName != target.deviceName && isStreaming) stop()
        device = target
        pending = target
        isPaused = false
        // Triggers the USB permission dialog if needed, then onDeviceOpen.
        h.selectDevice(target)
    }

    fun stop() {
        pending = null
        val h = helper ?: return
        detachSurface()
        if (isStreaming || h.isCameraOpened) runCatching { h.closeCamera() }
        isStreaming = false
        isPaused = false
    }

    /** Switch resolution/format without reopening the device. */
    fun changeMode(size: Size) {
        val h = helper ?: return
        if (!isStreaming) return
        detachSurface()
        runCatching { h.stopPreview() }
        runCatching { h.setPreviewSize(size) }
        runCatching { h.startPreview() }
        isPaused = false
        attachSurface()
        val actual = h.previewSize ?: size
        device?.let { listener.onStreamStarted(it, actual, modes) }
    }

    /** Pause stops the preview; the SurfaceView keeps showing the last frame. */
    fun setPaused(paused: Boolean) {
        val h = helper ?: return
        if (!isStreaming || paused == isPaused) return
        runCatching { if (paused) h.stopPreview() else h.startPreview() }
        isPaused = paused
    }

    fun setSurface(s: Surface?) {
        if (s == null) {
            detachSurface()
            surface = null
        } else {
            surface = s
            if (isStreaming) attachSurface()
        }
    }

    private fun attachSurface() {
        val h = helper ?: return
        val s = surface ?: return
        if (surfaceAttached || !s.isValid) return
        runCatching { h.addSurface(s, false) }.onSuccess { surfaceAttached = true }
    }

    private fun detachSurface() {
        val h = helper
        val s = surface
        if (surfaceAttached && h != null && s != null) runCatching { h.removeSurface(s) }
        surfaceAttached = false
    }

    // ------------------------------------------------------------ callbacks

    private fun same(a: UsbDevice?, b: UsbDevice?) = a != null && b != null && a.deviceName == b.deviceName

    private val state = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            main.post {
                // The service may connect after start() was called; re-issue the selection.
                if (same(device, pending) && !isStreaming) helper?.selectDevice(device)
                listener.onDevicesChanged()
            }
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            main.post {
                if (!same(device, this@UvcController.device)) return@post
                helper?.openCamera()
            }
        }

        override fun onCameraOpen(device: UsbDevice) {
            main.post {
                val h = helper ?: return@post
                if (!same(device, this@UvcController.device)) return@post
                pending = null
                modes = runCatching { h.supportedSizeList?.toList() }.getOrNull().orEmpty()
                val want = chooser(modes)
                val cur = h.previewSize
                if (want != null && (cur == null || !sameMode(want, cur))) {
                    runCatching { h.setPreviewSize(want) }
                }
                runCatching { h.startPreview() }
                isStreaming = true
                isPaused = false
                attachSurface()
                val actual = h.previewSize ?: want ?: cur
                if (actual != null) listener.onStreamStarted(device, actual, modes)
            }
        }

        override fun onCameraClose(device: UsbDevice) {
            main.post {
                if (!same(device, this@UvcController.device)) return@post
                surfaceAttached = false
                if (isStreaming) {
                    isStreaming = false
                    listener.onStreamStopped()
                }
            }
        }

        override fun onDeviceClose(device: UsbDevice) {}

        override fun onDetach(device: UsbDevice) {
            main.post {
                if (same(device, this@UvcController.device)) {
                    surfaceAttached = false
                    isStreaming = false
                    this@UvcController.device = null
                    listener.onDeviceDetached(device)
                }
                listener.onDevicesChanged()
            }
        }

        override fun onCancel(device: UsbDevice) {
            main.post {
                if (same(device, pending)) pending = null
                listener.onPermissionDenied(device)
            }
        }
    }

    companion object {
        // UVC frame descriptor subtypes (Size.type)
        private const val FRAME_UNCOMPRESSED = 5
        private const val FRAME_MJPEG = 7
        private const val FRAME_FRAME_BASED = 17

        fun sameMode(a: Size, b: Size) = a.width == b.width && a.height == b.height && a.type == b.type

        fun formatName(s: Size) = when (s.type) {
            FRAME_MJPEG -> "MJPEG"
            FRAME_UNCOMPRESSED -> "YUY2"
            FRAME_FRAME_BASED -> "H.264"
            else -> "fmt ${s.type}"
        }

        fun isMjpeg(s: Size) = s.type == FRAME_MJPEG

        /**
         * Highest frame rate this mode advertises. The Size class differs between UVCCamera
         * forks, so read whichever field exists: a scalar/array/list `fps` or `frameRates`,
         * or frame `intervals` (100 ns units → fps = 10,000,000 / interval).
         */
        fun fpsOf(s: Size): Int? {
            fun numbers(v: Any?): List<Double> = when (v) {
                is Number -> listOf(v.toDouble())
                is FloatArray -> v.map { it.toDouble() }
                is IntArray -> v.map { it.toDouble() }
                is DoubleArray -> v.toList()
                is Iterable<*> -> v.mapNotNull { (it as? Number)?.toDouble() }
                else -> emptyList()
            }
            fun field(name: String): Any? =
                runCatching { s.javaClass.getField(name).get(s) }.getOrNull()
            for (name in listOf("fps", "frameRates", "fpsList")) {
                numbers(field(name)).filter { it in 1.0..1000.0 }.maxOrNull()?.let { return it.toInt() }
            }
            numbers(field("intervals")).filter { it > 0 }.minOrNull()?.let { iv ->
                val fps = 10_000_000.0 / iv
                if (fps in 1.0..1000.0) return Math.round(fps).toInt()
            }
            return null
        }

        fun label(s: Size): String {
            val fps = fpsOf(s)?.let { " · $it fps" } ?: ""
            return "${s.width}×${s.height} ${formatName(s)}$fps"
        }

        /** Among modes at one resolution: highest fps first, then MJPEG (fast on USB 2.0). */
        private val bestAtResolution =
            compareByDescending<Size> { fpsOf(it) ?: -1 }.thenByDescending { isMjpeg(it) }

        /**
         * Resolution is the priority: stay at the requested resolution (1080p by default)
         * and pick its highest-fps mode. Only fall back to a smaller resolution when the
         * card doesn't offer the requested one. H.264 modes are skipped because the
         * preview pipeline renders MJPEG/YUY2.
         */
        fun choose(modes: List<Size>, w: Int, h: Int): Size? {
            val usable = modes.filter { it.type != FRAME_FRAME_BASED }.ifEmpty { modes }
            if (usable.isEmpty()) return null
            usable.filter { it.width == w && it.height == h }
                .sortedWith(bestAtResolution).firstOrNull()?.let { return it }
            val area = w.toLong() * h
            val under = usable.filter { it.width.toLong() * it.height <= area }
            val pool = under.ifEmpty { usable }
            val bestArea = if (under.isNotEmpty()) pool.maxOf { it.width.toLong() * it.height }
                           else pool.minOf { it.width.toLong() * it.height }
            return pool.filter { it.width.toLong() * it.height == bestArea }
                .sortedWith(bestAtResolution).firstOrNull()
        }
    }
}
