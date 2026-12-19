package com.clipdownloader.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.clipdownloader.R
import com.clipdownloader.ui.glass.LiquidGlassConfig
import com.clipdownloader.ui.glass.LiquidGlassPainter
import com.clipdownloader.ui.glass.LiquidGlassState
import com.clipdownloader.util.PreferencesManager

/**
 * COUI / AppMarket 风格大标题顶栏：
 * - 28sp 粗体大标题 + 13sp 次级说明，左对齐底部，高度 100dp（对应 AppMarket TopAppBar 大标题样式）
 * - 背景为 COUI bar 色；「材质模糊」开启时做实时磨砂，关闭时为高不透明度纯色
 * - 保留 title / subtitle 属性，MainActivity 原有赋值逻辑无需改动
 */
class CouiTopBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(UiTheme.resolveColor(this.context, com.google.android.material.R.attr.colorOnSurface, 0xFF1A1B20.toInt()))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val subtitleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(UiTheme.resolveColor(this.context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF6E7079.toInt()))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    var title: CharSequence
        get() = titleView.text
        set(value) {
            titleView.text = value
        }

    var subtitle: CharSequence
        get() = subtitleView.text
        set(value) {
            subtitleView.text = value
            subtitleView.visibility = if (value.isNullOrEmpty()) GONE else VISIBLE
        }

    private val prefs = PreferencesManager(context)
    private val blurEnabled = prefs.isUiBlurEnabled()
    private val painter = LiquidGlassPainter(this)
    private val config: LiquidGlassConfig = LiquidGlassConfig.read(
        context = context,
        attrs = attrs,
        defaultCornerRadiusDp = 0f,
        defaultTintAlpha = if (blurEnabled) 0.58f else 0.88f
    ).copy(
        tintColor = ContextCompat.getColor(context, R.color.coui_bar),
        enableBackdropBlur = blurEnabled,
        enableFringe = false
    )
    private var glassState: LiquidGlassState? = null

    init {
        val paddingH = (24f * resources.displayMetrics.density).toInt()
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.START
            addView(titleView)
            addView(
                subtitleView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                setMargins(paddingH, 0, paddingH, (16f * resources.displayMetrics.density).toInt())
            }
        )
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
