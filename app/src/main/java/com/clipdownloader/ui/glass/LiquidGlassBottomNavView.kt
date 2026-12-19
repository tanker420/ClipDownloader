package com.clipdownloader.ui.glass

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import com.clipdownloader.ui.UiTheme
import com.clipdownloader.util.PreferencesManager
import com.google.android.material.bottomnavigation.BottomNavigationView

/**
 * COUI / AppMarket 风格底部导航（仍继承 BottomNavigationView，菜单选中逻辑完全不变）。
 *
 * 对应 AppMarket 主题设置：
 * - 「悬浮底部栏」：开 = 悬浮胶囊（左右 16dp 边距、32dp 圆角）；关 = 贴底全宽导航栏
 * - 「底栏模糊」+「材质模糊」：同时开启时采样背景做磨砂；否则为半透明纯色栏
 * - 选中态使用主题色胶囊指示器（ColorOS 17 风格）
 */
class LiquidGlassBottomNavView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.bottomNavigationStyle
) : BottomNavigationView(context, attrs, defStyleAttr) {

    private val painter = LiquidGlassPainter(this)
    private val density = resources.displayMetrics.density
    private val baseConfig = LiquidGlassConfig.read(
        context = context,
        attrs = attrs,
        defaultCornerRadiusDp = 0f,
        defaultTintAlpha = 0.58f
    )
    private var config: LiquidGlassConfig = baseConfig.copy(enableFringe = false)
    private var glassState: LiquidGlassState? = null
    private var floating = true

    init {
        // 去掉 Material3 默认的不透明 surface 背景，由玻璃层接管
        setBackgroundColor(Color.TRANSPARENT)
        elevation = 0f
        configureFromPreferences()
        styleItems()
    }

    private fun configureFromPreferences() {
        val prefs = PreferencesManager(context)
        floating = prefs.isFloatingBottomBarEnabled()
        val blurRequested = prefs.isUiBlurEnabled() && prefs.isBottomBarBlurEnabled()
        val radiusPx = if (floating) 30f * density else 0f
        // tintAlpha：模糊开启时用较低不透明度突出通透感；关闭模糊时用 COUI bar 的高不透明度保证可读性
        config = baseConfig.copy(
            tintColor = androidx.core.content.ContextCompat.getColor(context, com.clipdownloader.R.color.coui_bar),
            enableBackdropBlur = blurRequested,
            enableFringe = false,
            tintAlpha = if (blurRequested) 0.58f else 0.88f,
            cornerRadiusPx = radiusPx
        )
    }

    private fun styleItems() {
        val primary = UiTheme.resolveColor(
            context, androidx.appcompat.R.attr.colorPrimary, 0xFF5B7CFF.toInt()
        )
        val onSurfaceVariant = UiTheme.resolveColor(
            context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF6E7079.toInt()
        )
        val stateList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(primary, onSurfaceVariant)
        )
        setItemIconTintList(stateList)
        setItemTextColor(stateList)
        // COUI 选中胶囊：主题色 18% 不透明度，56x32dp
        setItemActiveIndicatorEnabled(true)
        setItemActiveIndicatorColor(ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 0x2E)))
        setItemActiveIndicatorWidth((56f * density).toInt())
        setItemActiveIndicatorHeight((32f * density).toInt())
        setItemActiveIndicatorMarginHorizontal((8f * density).toInt())
        // 默认指示器形状本身就是胶囊，无需额外覆盖 ShapeAppearance
    }

    private fun applyLayoutParams() {
        val lp = layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val horizontal = if (floating) (16f * density).toInt() else 0
        val bottom = if (floating) (12f * density).toInt() else 0
        lp.setMargins(horizontal, 0, horizontal, bottom)
        lp.height = (68f * density).toInt()
        layoutParams = lp
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyLayoutParams()
        val state = LiquidGlassState.get(this)
        glassState = state
        state.register(this, config.enableBackdropBlur)
    }

    override fun onDetachedFromWindow() {
        glassState?.unregister(this)
        glassState = null
        super.onDetachedFromWindow()
    }

    override fun draw(canvas: Canvas) {
        if (LiquidGlassState.isCapturing) return
        val state = glassState ?: LiquidGlassState.get(this).also {
            glassState = it
            it.register(this, config.enableBackdropBlur)
        }
        painter.draw(canvas, state, config)
        super.draw(canvas)
    }
}
