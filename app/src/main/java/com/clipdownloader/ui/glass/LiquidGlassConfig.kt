package com.clipdownloader.ui.glass

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.util.TypedValue
import androidx.core.content.ContextCompat
import com.clipdownloader.R

/**
 * 液态玻璃参数配置。
 *
 * 说明：本项目是纯 View 体系（XML + ViewBinding），没有 Compose，因此不接入 Haze；
 * 改为在 View 层用原生 RenderEffect（API 31+）与 AGSL RuntimeShader（API 33+）实现同样的
 * 「背景采样 + 磨砂模糊 + 边缘色散 fringe + 菲涅尔高光」效果，零新增第三方依赖。
 *
 * 各参数作用：
 * - [blurRadiusDp]：背景模糊半径（dp）。越大越朦胧，采样范围也越大；低端设备/低版本会降级为不模糊。
 * - [tintColor]：玻璃染色底色，取自主题 colorSurface，自动随浅色/深色模式变化。
 * - [tintAlpha]：染色混合比例（0~1）。越大越不透明、文字越清晰；越小越通透。
 * - [enableFringe]：是否开启边缘色散（fringe）。这是液态玻璃与普通磨砂的核心区别：
 *   API 33+ 用 AGSL 做 RGB 通道偏移，API 31~32 / 低端机降级为彩色渐变描边。
 * - [fringeWidthDp]：边缘色散宽度（dp），控制彩边范围与 RGB 偏移量。
 * - [cornerRadiusPx]：玻璃圆角半径（px），与控件自身的圆角保持一致。
 * - [enableBackdropBlur]：是否采样页面背景做真实模糊；RecyclerView 的 item 关闭此项，
 *   只保留染色 + 边缘色散高光，避免滚动列表时频繁采样导致掉帧。
 */
data class LiquidGlassConfig(
    val blurRadiusDp: Float = 18f,
    val tintColor: Int = Color.WHITE,
    val tintAlpha: Float = 0.60f,
    val enableFringe: Boolean = false,
    val fringeWidthDp: Float = 2.5f,
    val cornerRadiusPx: Float = 0f,
    val enableBackdropBlur: Boolean = true
) {
    companion object {
        fun read(
            context: Context,
            attrs: AttributeSet?,
            defaultCornerRadiusDp: Float,
            defaultTintAlpha: Float = 0.60f
        ): LiquidGlassConfig {
            val density = context.resources.displayMetrics.density
            var cornerRadiusPx = defaultCornerRadiusDp * density
            var tintAlpha = defaultTintAlpha
            var blurRadiusDp = 18f
            var enableFringe = false
            var enableBackdropBlur = true

            if (attrs != null) {
                // 卡片沿用 app:cardCornerRadius，保证玻璃形状与 MaterialCardView 原圆角一致
                val materialAttrs = context.obtainStyledAttributes(
                    attrs,
                    intArrayOf(com.google.android.material.R.attr.cardCornerRadius)
                )
                try {
                    cornerRadiusPx = materialAttrs.getDimension(0, cornerRadiusPx)
                } finally {
                    materialAttrs.recycle()
                }

                val ta = context.obtainStyledAttributes(attrs, R.styleable.LiquidGlassView)
                try {
                    if (ta.hasValue(R.styleable.LiquidGlassView_lgCornerRadius)) {
                        cornerRadiusPx = ta.getDimension(
                            R.styleable.LiquidGlassView_lgCornerRadius,
                            cornerRadiusPx
                        )
                    }
                    tintAlpha = ta.getFloat(R.styleable.LiquidGlassView_lgTintAlpha, tintAlpha)
                    blurRadiusDp = ta.getDimension(
                        R.styleable.LiquidGlassView_lgBlurRadius,
                        blurRadiusDp * density
                    ) / density
                    enableFringe = ta.getBoolean(
                        R.styleable.LiquidGlassView_lgFringe,
                        enableFringe
                    )
                    enableBackdropBlur = ta.getBoolean(
                        R.styleable.LiquidGlassView_lgBackdrop,
                        enableBackdropBlur
                    )
                } finally {
                    ta.recycle()
                }
            }

            return LiquidGlassConfig(
                blurRadiusDp = blurRadiusDp,
                tintColor = resolveSurfaceColor(context),
                tintAlpha = tintAlpha.coerceIn(0f, 1f),
                enableFringe = enableFringe,
                fringeWidthDp = 2.5f,
                cornerRadiusPx = cornerRadiusPx,
                enableBackdropBlur = enableBackdropBlur
            )
        }

        /** 从主题解析 colorSurface，深浅色模式自动取对应颜色 */
        private fun resolveSurfaceColor(context: Context): Int {
            val tv = TypedValue()
            val attr = com.google.android.material.R.attr.colorSurface
            if (context.theme.resolveAttribute(attr, tv, true)) {
                return if (tv.resourceId != 0) {
                    ContextCompat.getColor(context, tv.resourceId)
                } else {
                    tv.data
                }
            }
            return 0xFFFAFAFA.toInt()
        }
    }
}
