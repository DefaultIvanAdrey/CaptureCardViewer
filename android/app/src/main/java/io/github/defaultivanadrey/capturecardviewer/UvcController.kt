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
 * the same approach Noir uses. This does NOT depend on the phone's camera HAL exposing
 * external cameras, which is why Camera2 only showed the front/rear cameras.
 *
 * All [Listener] callbacks are delivered on the main thread.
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

        /** Best-effort fps read; the field name differs between UVCCamera forks. */
        fun fpsOf(s: Size): Int? = runCatching {
            when (val v = s.javaClass.getField("fps").get(s)) {
                is Number -> v.toInt().takeIf { it > 0 }
                else -> null
            }
        }.getOrNull()

        fun label(s: Size): String {
            val fps = fpsOf(s)?.let { " · $it fps" } ?: ""
            return "${s.width}×${s.height} ${formatName(s)}$fps"
        }

        /**
         * Pick a mode near the requested resolution. MJPEG is preferred (Noir's advice:
         * USB 2.0 cards need MJPEG to reach 1080p without lag).
         */
        fun choose(modes: List<Size>, w: Int, h: Int): Size? {
            if (modes.isEmpty()) return null
            val exact = modes.filter { it.width == w && it.height == h }
            exact.firstOrNull(::isMjpeg)?.let { return it }
            exact.firstOrNull()?.let { return it }
            val area = w.toLong() * h
            val under = modes.filter { it.width.toLong() * it.height <= area }
                .sortedWith(compareByDescending<Size> { it.width.toLong() * it.height }.thenByDescending { isMjpeg(it) })
            return under.firstOrNull() ?: modes.minByOrNull { it.width.toLong() * it.height }
        }
    }
}
