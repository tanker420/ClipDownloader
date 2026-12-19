package com.clipdownloader.ui.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import com.google.android.material.appbar.MaterialToolbar

/**
 * 液态玻璃工具栏：保留 MaterialToolbar 原有标题/菜单/返回按钮逻辑，
 * 仅把不透明背景替换为玻璃层。API 31 以下或低端机自动降级为半透明蒙层。
 */
class LiquidGlassToolbar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.toolbarStyle
) : MaterialToolbar(context, attrs, defStyleAttr) {

    private val painter = LiquidGlassPainter(this)
    private val blurEnabled =
        com.clipdownloader.util.PreferencesManager(context).isUiBlurEnabled()
    // COUI 顶栏：磨砂模糊（由「材质模糊」开关控制）+ 纯白高光描边，不使用彩虹色散
    private val config = LiquidGlassConfig.read(
        context = context,
        attrs = attrs,
        defaultCornerRadiusDp = 0f,
        defaultTintAlpha = if (blurEnabled) 0.58f else 0.88f
    ).copy(
        tintColor = androidx.core.content.ContextCompat.getColor(context, com.clipdownloader.R.color.coui_bar),
        enableBackdropBlur = blurEnabled,
        enableFringe = false
    )
    private var glassState: LiquidGlassState? = null

    init {
        // 去掉 Toolbar 自带的不透明 surface 背景，由玻璃层接管
        setBackgroundColor(Color.TRANSPARENT)
        elevation = 0f
        setTitleTextAppearance(context, com.clipdownloader.R.style.TextAppearance_ClipDownloader_ToolbarTitle)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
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
