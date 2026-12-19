package com.clipdownloader.ui.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import com.google.android.material.card.MaterialCardView

/**
 * 液态玻璃卡片：保持 MaterialCardView 的圆角形状、布局与点击行为不变，
 * 仅把背景绘制替换为 LiquidGlassPainter（模糊 + 边缘色散 fringe + 高光 + 染色）。
 *
 * 降级策略：
 * - API 33+：AGSL 模糊 + 真正的 RGB 边缘色散；
 * - API 31~32：RenderEffect 模糊 + 彩色边缘描边；
 * - API < 31 / 低内存设备 / app:lgBackdrop="false"：半透明蒙层 + 彩边高光。
 */
class LiquidGlassCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialCardViewStyle
) : MaterialCardView(context, attrs, defStyleAttr) {

    private val painter = LiquidGlassPainter(this)
    // COUI / AppMarket 卡片：半透明表面 + 24dp 圆角 + 细高光描边；
    // 不采集整屏快照（AppMarket 的卡片本身是半透明表面，不做背景模糊），保证列表滚动性能
    private val config = LiquidGlassConfig.read(
        context = context,
        attrs = attrs,
        defaultCornerRadiusDp = 24f,
        defaultTintAlpha = 0.78f
    ).copy(enableBackdropBlur = false, enableFringe = false)
    private var glassState: LiquidGlassState? = null

    init {
        // 玻璃层由 painter 绘制；保留 MaterialShapeDrawable（透明填充）以维持圆角轮廓裁剪
        setCardBackgroundColor(Color.TRANSPARENT)
        cardElevation = 0f
        strokeWidth = 0
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val state = LiquidGlassState.get(this)
        glassState = state
        state.register(this, false)
    }

    override fun onDetachedFromWindow() {
        glassState?.unregister(this)
        glassState = null
        super.onDetachedFromWindow()
    }

    override fun draw(canvas: Canvas) {
        // 生成共享背景快照时跳过玻璃组件自身，避免把玻璃界面递归画进快照
        if (LiquidGlassState.isCapturing) return
        val state = glassState ?: LiquidGlassState.get(this).also {
            glassState = it
            it.register(this, false)
        }
        painter.draw(canvas, state, config)
        super.draw(canvas)
    }
}
