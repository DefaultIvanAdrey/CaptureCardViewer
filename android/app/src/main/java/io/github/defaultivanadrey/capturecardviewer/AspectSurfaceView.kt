package io.github.defaultivanadrey.capturecardviewer

import android.content.Context
import android.util.AttributeSet
import android.view.SurfaceView

enum class Fit(val key: String) { CONTAIN("contain"), COVER("cover"), FILL("fill");
    fun next() = entries[(ordinal + 1) % entries.size]
    companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: CONTAIN }
}

/** SurfaceView that sizes itself like CSS object-fit: contain (Fit), cover (Fill) or fill (Stretch). */
class AspectSurfaceView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : SurfaceView(context, attrs) {

    private var rw = 16
    private var rh = 9
    var fit = Fit.CONTAIN
        set(v) { if (field != v) { field = v; requestLayout() } }

    fun setAspect(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == rw && h == rh)) return
        rw = w; rh = h
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w == 0 || h == 0 || fit == Fit.FILL) {
            setMeasuredDimension(w, h); return
        }
        val viewWider = w.toLong() * rh > h.toLong() * rw
        val fitHeight = if (fit == Fit.CONTAIN) viewWider else !viewWider
        if (fitHeight) setMeasuredDimension((h.toLong() * rw / rh).toInt(), h)
        else setMeasuredDimension(w, (w.toLong() * rh / rw).toInt())
    }
}
