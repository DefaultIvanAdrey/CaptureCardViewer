package io.github.defaultivanadrey.capturecardviewer

import android.content.Context
import android.util.AttributeSet
import android.view.TextureView

/** TextureView that letterboxes itself to the stream's aspect ratio (16:9 by default). */
class AspectTextureView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : TextureView(context, attrs) {

    private var ratioW = 16
    private var ratioH = 9

    fun setAspect(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (width == ratioW && height == ratioH) return
        ratioW = width
        ratioH = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w == 0 || h == 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        if (w.toLong() * ratioH > h.toLong() * ratioW) {
            setMeasuredDimension((h.toLong() * ratioW / ratioH).toInt(), h)
        } else {
            setMeasuredDimension(w, (w.toLong() * ratioH / ratioW).toInt())
        }
    }
}
