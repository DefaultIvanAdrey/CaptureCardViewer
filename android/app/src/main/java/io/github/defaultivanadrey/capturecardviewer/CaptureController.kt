package io.github.defaultivanadrey.capturecardviewer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor

data class CameraEntry(val id: String, val label: String, val external: Boolean)

/**
 * Thin Camera2 wrapper. USB/UVC capture cards show up as LENS_FACING_EXTERNAL cameras
 * on devices whose camera HAL supports external cameras (same path Chrome uses for getUserMedia).
 * All Listener callbacks are delivered on the main thread.
 */
class CaptureController(context: Context, private val listener: Listener) {

    interface Listener {
        fun onCaptureStarted(size: Size, fps: Range<Int>?)
        fun onCaptureStopped()
        fun onCaptureError(message: String)
    }

    private val manager = context.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var surface: Surface? = null

    @Volatile private var device: CameraDevice? = null
    @Volatile private var session: CameraCaptureSession? = null
    @Volatile private var request: CaptureRequest? = null
    @Volatile private var generation = 0   // invalidates callbacks from stale sessions

    var isPaused = false
        private set

    fun listCameras(): List<CameraEntry> =
        manager.cameraIdList.mapNotNull { id ->
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
                ?: return@mapNotNull null
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            val label = when (facing) {
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "USB capture ($id)"
                CameraCharacteristics.LENS_FACING_FRONT -> "Front camera ($id)"
                CameraCharacteristics.LENS_FACING_BACK -> "Back camera ($id)"
                else -> "Camera $id"
            }
            CameraEntry(id, label, facing == CameraCharacteristics.LENS_FACING_EXTERNAL)
        }.sortedByDescending { it.external }

    fun sizesFor(cameraId: String): List<Size> {
        val map = manager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        return map.getOutputSizes(SurfaceTexture::class.java)
            ?.distinct()
            ?.sortedByDescending { it.width.toLong() * it.height }
            ?: emptyList()
    }

    @SuppressLint("MissingPermission") // Caller checks CAMERA permission first.
    fun start(cameraId: String, size: Size, texture: SurfaceTexture) {
        stopInternal(notify = false)
        val gen = ++generation

        val t = HandlerThread("CaptureThread").apply { start() }
        val h = Handler(t.looper)
        thread = t
        handler = h

        val chars = try {
            manager.getCameraCharacteristics(cameraId)
        } catch (e: Exception) {
            fail(gen, "Cannot read device: ${e.message}")
            return
        }
        val fps = pickFpsRange(chars)

        texture.setDefaultBufferSize(size.width, size.height)
        val target = Surface(texture)
        surface = target

        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != generation) { camera.close(); return }
                    device = camera
                    createSession(gen, camera, target, size, fps, h)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    fail(gen, "Capture device disconnected")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    fail(gen, errorText(error))
                }
            }, h)
        } catch (e: Exception) {
            fail(gen, "Cannot open device: ${e.message}")
        }
    }

    private fun createSession(
        gen: Int, camera: CameraDevice, target: Surface,
        size: Size, fps: Range<Int>?, h: Handler
    ) {
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (gen != generation) { s.close(); return }
                session = s
                try {
                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(target)
                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        if (fps != null) set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
                    }.build()
                    request = req
                    s.setRepeatingRequest(req, null, h)
                    main.post {
                        if (gen == generation) {
                            isPaused = false
                            listener.onCaptureStarted(size, fps)
                        }
                    }
                } catch (e: Exception) {
                    fail(gen, "Cannot start stream: ${e.message}")
                }
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                fail(gen, "Device rejected ${size.width}×${size.height}. Try another resolution.")
            }
        }
        try {
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                listOf(OutputConfiguration(target)),
                Executor { r -> h.post(r) },
                callback
            )
            camera.createCaptureSession(config)
        } catch (e: Exception) {
            fail(gen, "Cannot configure stream: ${e.message}")
        }
    }

    /** Pause freezes the last frame on screen (stops the repeating request). */
    fun setPaused(paused: Boolean): Boolean {
        val s = session ?: return false
        val r = request ?: return false
        val h = handler ?: return false
        return try {
            if (paused) s.stopRepeating() else s.setRepeatingRequest(r, null, h)
            isPaused = paused
            true
        } catch (e: Exception) {
            false
        }
    }

    fun stop() = stopInternal(notify = true)

    private fun stopInternal(notify: Boolean) {
        val wasActive = thread != null
        generation++
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        request = null
        runCatching { surface?.release() }
        surface = null
        thread?.quitSafely()
        thread = null
        handler = null
        isPaused = false
        if (notify && wasActive) listener.onCaptureStopped()
    }

    private fun fail(gen: Int, message: String) {
        main.post {
            if (gen == generation) {
                stopInternal(notify = false)
                listener.onCaptureError(message)
            }
        }
    }

    private fun pickFpsRange(chars: CameraCharacteristics): Range<Int>? =
        chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })

    private fun errorText(error: Int) = when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "Device is in use by another app"
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "Too many cameras open"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "Camera disabled by device policy"
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "Capture device error"
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "Camera service error"
        else -> "Unknown camera error ($error)"
    }

    companion object {
        /** Prefer 1080p, then the largest 16:9 mode, then the largest mode. */
        fun pickDefaultSize(sizes: List<Size>): Size? =
            sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
                ?: sizes.firstOrNull { it.width * 9 == it.height * 16 }
                ?: sizes.firstOrNull()
    }
}
