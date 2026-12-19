package com.clipdownloader.ui.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import com.clipdownloader.ui.UiTheme
import com.clipdownloader.util.PreferencesManager

/**
 * COUI / AppMarket 风格背景（对应 AppMarket 的 BgEffectBackground 着色器背景）：
 * - 浅色：粉白 → 淡紫 → 浅蓝的柔和渐变光斑（AppMarket PHONE_LIGHT 配色）
 * - 深色：深蓝紫底 + 蓝紫/靛蓝光斑（AppMarket PHONE_DARK 配色）
 * - 纯黑（AMOLED）：关闭光斑，使用纯黑底
 *
 * 静态绘制、无动画，零额外 GPU 开销；始终作为页面最底层，为磨砂栏提供采样源。
 */
class LiquidGlassBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val prefs = PreferencesManager(context)
    private val dark = UiTheme.isDark(context, prefs.getThemeMode())
    private val amoled = dark && prefs.isAmoledDark()
    private var blobs: List<Shader> = emptyList()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        if (amoled) {
            blobs = emptyList()
            return
        }
        val maxDim = maxOf(w, h).toFloat()
        blobs = if (dark) {
            listOf(
                radialBlob(w * 0.12f, h * 0.08f, maxDim * 0.62f, 0xFF3B2A7E.toInt(), 0.62f),
                radialBlob(w * 0.95f, h * 0.28f, maxDim * 0.56f, 0xFF1E3A8A.toInt(), 0.55f),
                radialBlob(w * 0.28f, h * 0.86f, maxDim * 0.60f, 0xFF5B2A6E.toInt(), 0.48f),
                radialBlob(w * 0.88f, h * 0.92f, maxDim * 0.50f, 0xFF1D4FA8.toInt(), 0.42f)
            )
        } else {
            listOf(
                radialBlob(w * 0.86f, h * 0.10f, maxDim * 0.68f, 0xFFFFE3F0.toInt(), 0.95f),
                radialBlob(w * 0.02f, h * 0.32f, maxDim * 0.58f, 0xFFF8C4DB.toInt(), 0.62f),
                radialBlob(w * 0.96f, h * 0.56f, maxDim * 0.60f, 0xFFC7D1FF.toInt(), 0.82f),
                radialBlob(w * 0.08f, h * 0.95f, maxDim * 0.58f, 0xFF9FD0FF.toInt(), 0.72f),
                radialBlob(w * 0.55f, h * 0.78f, maxDim * 0.62f, 0xFFE6D8FF.toInt(), 0.66f)
            )
        }
    }

    private fun radialBlob(cx: Float, cy: Float, radius: Float, color: Int, alpha: Float): Shader {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        val center = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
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
        if (amoled) {
            canvas.drawColor(Color.BLACK)
            return
        }
        canvas.drawColor(if (dark) 0xFF0E0F17.toInt() else 0xFFF5F3F8.toInt())
        val w = width.toFloat()
        val h = height.toFloat()
        for (shader in blobs) {
            paint.shader = shader
            canvas.drawRect(0f, 0f, w, h, paint)
        }
        paint.shader = null
    }
}
