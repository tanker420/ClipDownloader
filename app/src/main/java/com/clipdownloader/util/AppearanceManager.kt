package com.clipdownloader.util

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import com.clipdownloader.R

/**
 * 外观引擎：对齐 FlClash 的 ThemeProps / AppSettingProps。
 *
 * - 主题色：8 个预置色 x 4 种色彩风格，编译期生成 32 套 ThemeOverlay（见 values/palette_styles.xml）
 * - 纯黑：深色下再叠一层 ThemeOverlay.ClipDownloader.PureBlack
 * - 文字缩放：在 attachBaseContext 里改 Configuration.fontScale
 * - 列表样式 / 填充图标 / 悬浮导航栏 / 标签页动画：见 [FlListStyler] 与 MainActivity
 */
object AppearanceManager {

    /** 预置主题色下标；-1 表示跟随系统动态取色 */
    const val COLOR_DYNAMIC = -1

    private val PRESETS = intArrayOf(
        0xFFF44847.toInt(), 0xFF007AFF.toInt(), 0xFFCB30E0.toInt(), 0xFFFF2D55.toInt(),
        0xFFFF8D28.toInt(), 0xFFFFCC00.toInt(), 0xFF34C759.toInt(), 0xFF8E8E93.toInt()
    )

    /** 预置色在色板里的下标；不在预置里的自定义色回落到第 0 个 */
    fun presetIndexOf(color: Int): Int {
        val idx = PRESETS.indexOf(color)
        return if (idx >= 0) idx else 0
    }

    fun isPreset(color: Int): Boolean = PRESETS.contains(color)

    /** 32 套色板叠加层：P{色下标}S{风格} */
    private val OVERLAYS = arrayOf(
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P0S0, R.style.ThemeOverlay_ClipDownloader_Palette_P0S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P0S2, R.style.ThemeOverlay_ClipDownloader_Palette_P0S3
        ),
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P1S0, R.style.ThemeOverlay_ClipDownloader_Palette_P1S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P1S2, R.style.ThemeOverlay_ClipDownloader_Palette_P1S3
        ),
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P2S0, R.style.ThemeOverlay_ClipDownloader_Palette_P2S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P2S2, R.style.ThemeOverlay_ClipDownloader_Palette_P2S3
        ),
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P3S0, R.style.ThemeOverlay_ClipDownloader_Palette_P3S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P3S2, R.style.ThemeOverlay_ClipDownloader_Palette_P3S3
        ),
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P4S0, R.style.ThemeOverlay_ClipDownloader_Palette_P4S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P4S2, R.style.ThemeOverlay_ClipDownloader_Palette_P4S3
        ),
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P5S0, R.style.ThemeOverlay_ClipDownloader_Palette_P5S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P5S2, R.style.ThemeOverlay_ClipDownloader_Palette_P5S3
        ),
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P6S0, R.style.ThemeOverlay_ClipDownloader_Palette_P6S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P6S2, R.style.ThemeOverlay_ClipDownloader_Palette_P6S3
        ),
        intArrayOf(
            R.style.ThemeOverlay_ClipDownloader_Palette_P7S0, R.style.ThemeOverlay_ClipDownloader_Palette_P7S1,
            R.style.ThemeOverlay_ClipDownloader_Palette_P7S2, R.style.ThemeOverlay_ClipDownloader_Palette_P7S3
        )
    )

    /**
     * 在 setContentView 之前调用：给 Activity 主题叠加色板与纯黑。
     * 叠加顺序：基础主题 → 色板 → 纯黑（纯黑必须最后，才能压住表面层级）。
     */
    fun applyToActivity(activity: Activity) {
        val prefs = PreferencesManager(activity)
        val theme = activity.theme

        val color = prefs.getPrimaryColor()
        if (color != COLOR_DYNAMIC) {
            val p = presetIndexOf(color)
            val s = prefs.getColorStyle()
            theme.applyStyle(OVERLAYS[p][s], true)
        }

        if (prefs.isPureBlack() && isNightMode(activity)) {
            theme.applyStyle(R.style.ThemeOverlay_ClipDownloader_PureBlack, true)
        }
    }

    fun isNightMode(context: Context): Boolean {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    /** 文字缩放：Activity 的 attachBaseContext 里包一层 */
    fun wrap(base: Context): Context {
        val prefs = PreferencesManager(base)
        if (!prefs.isTextScaleEnabled()) return base
        val scale = prefs.getTextScale()
        if (Math.abs(scale - 1f) < 0.01f) return base
        val config = Configuration(base.resources.configuration)
        config.fontScale = scale
        return base.createConfigurationContext(config)
    }

    /** 主题模式：0=跟随系统 1=浅色 2=深色 */
    fun applyNightMode(mode: Int) {
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                1 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                2 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    val COLOR_STYLE_LABELS = arrayOf("鲜明", "着色", "柔和", "单色")
    val LIST_STYLE_LABELS = arrayOf("分隔线", "分段卡片")
    val TAB_ANIMATION_LABELS = arrayOf("淡入淡出", "滑动")
}
