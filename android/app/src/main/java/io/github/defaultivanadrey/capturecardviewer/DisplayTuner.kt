package io.github.defaultivanadrey.capturecardviewer

import android.app.Activity
import android.os.Build
import android.os.PowerManager
import android.view.Display
import android.view.Surface
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Device-level tuning for smooth playback on high-refresh phones such as the
 * TECNO Camon 50 Ultra (144 Hz AMOLED, HiOS):
 *  - picks a display mode whose refresh rate is a whole multiple of the video fps
 *    (e.g. 60 Hz for 30/60 fps) so every frame is shown for the same time;
 *  - tells the compositor the surface's frame rate (Android 11+);
 *  - enables sustained performance mode where supported to avoid thermal throttling.
 */
class DisplayTuner(private val activity: Activity) {

    private val power = activity.getSystemService(PowerManager::class.java)

    private val display: Display?
        get() = if (Build.VERSION.SDK_INT >= 30) activity.display
                else @Suppress("DEPRECATION") activity.windowManager.defaultDisplay

    /** Refresh rate the screen is running at right now. */
    val currentRefresh: Float get() = display?.refreshRate ?: 0f

    fun apply(surface: Surface?, fps: Float) {
        val d = display ?: return
        val current = d.mode
        val modes = d.supportedModes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        val target = pickMode(modes.map { it.modeId to it.refreshRate }, fps)
        if (target != null) {
            val lp = activity.window.attributes
            if (lp.preferredDisplayModeId != target) {
                lp.preferredDisplayModeId = target
                activity.window.attributes = lp
            }
        }
        if (surface != null && surface.isValid) runCatching {
            when {
                Build.VERSION.SDK_INT >= 31 -> surface.setFrameRate(
                    fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS
                )
                Build.VERSION.SDK_INT >= 30 -> surface.setFrameRate(
                    fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                )
            }
        }
        setSustained(true)
    }

    fun reset(surface: Surface?) {
        val lp = activity.window.attributes
        if (lp.preferredDisplayModeId != 0) {
            lp.preferredDisplayModeId = 0
            activity.window.attributes = lp
        }
        if (Build.VERSION.SDK_INT >= 30 && surface != null && surface.isValid) runCatching {
            surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
        setSustained(false)
    }

    private fun setSustained(on: Boolean) {
        if (power?.isSustainedPerformanceModeSupported == true) {
            runCatching { activity.window.setSustainedPerformanceMode(on) }
        }
    }

    companion object {
        /**
         * Lowest refresh rate that is a whole multiple of [fps]; if none (e.g. 50 fps on a
         * 60/90/120/144 Hz panel) use the highest rate, where uneven frame timing is smallest.
         */
        fun pickMode(modes: List<Pair<Int, Float>>, fps: Float): Int? {
            if (modes.isEmpty() || fps <= 0f) return null
            val multiples = modes.filter { (_, hz) ->
                val r = hz / fps
                r >= 0.99f && abs(r - r.roundToInt()) < 0.02f
            }
            return (multiples.minByOrNull { it.second } ?: modes.maxByOrNull { it.second })?.first
        }
    }
}
