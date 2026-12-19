package com.clipdownloader.ui.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import com.google.android.material.bottomnavigation.BottomNavigationView

/**
 * 液态玻璃底部导航：保留 BottomNavigationView 的菜单选中与切换逻辑，
 * 仅把不透明背景替换为玻璃层（配合 XML 中的圆角/边距形成悬浮胶囊）。
 */
class LiquidGlassBottomNavView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.bottomNavigationStyle
) : BottomNavigationView(context, attrs, defStyleAttr) {

    private val painter = LiquidGlassPainter(this)
    private val config = LiquidGlassConfig.read(
        context = context,
        attrs = attrs,
        defaultCornerRadiusDp = 0f,
        defaultTintAlpha = 0.58f
    )
    private var glassState: LiquidGlassState? = null

    init {
        // Material3 默认给 BottomNavigationView 不透明 surface 背景，这里改为透明交给玻璃层
        setBackgroundColor(Color.TRANSPARENT)
        elevation = 0f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val state = LiquidGlassState.get(this)
        glassState = state
        state.register(this)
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
            it.register(this)
        }
        painter.draw(canvas, state, config)
        super.draw(canvas)
    }
}
