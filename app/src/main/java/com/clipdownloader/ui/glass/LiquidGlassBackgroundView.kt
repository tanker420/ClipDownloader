package com.clipdownloader.ui.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.clipdownloader.R

/**
 * 液态玻璃背景：在主题背景色上叠加几团柔和的品牌色光斑（静态绘制，零动画开销）。
 * 作用：给上层玻璃组件提供稳定的彩色采样源，使磨砂/色散效果可见；
 * 内容滚动时仍由 LiquidGlassState 统一采样，避免每帧重绘背景。
 */
class LiquidGlassBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backgroundColor = ContextCompat.getColor(context, R.color.background)
    private val primaryColor = ContextCompat.getColor(context, R.color.primary)
    private val secondaryColor = ContextCompat.getColor(context, R.color.secondary)
    private var blobs: List<Shader> = emptyList()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val maxDim = maxOf(w, h).toFloat()
        blobs = listOf(
            radialBlob(w * 0.12f, h * 0.10f, maxDim * 0.55f, primaryColor, 44),
            radialBlob(w * 0.98f, h * 0.36f, maxDim * 0.50f, secondaryColor, 34),
            radialBlob(w * 0.20f, h * 0.82f, maxDim * 0.55f, primaryColor, 30),
            radialBlob(w * 0.88f, h * 0.96f, maxDim * 0.45f, secondaryColor, 26)
        )
    }

    private fun radialBlob(cx: Float, cy: Float, radius: Float, color: Int, alpha: Int): Shader {
        val center = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
        val edge = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))
        return RadialGradient(
            cx, cy, radius,
            intArrayOf(center, edge),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(backgroundColor)
        val w = width.toFloat()
        val h = height.toFloat()
        for (shader in blobs) {
            paint.shader = shader
            canvas.drawRect(0f, 0f, w, h, paint)
        }
        paint.shader = null
    }
}
