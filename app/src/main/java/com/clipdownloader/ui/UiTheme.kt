package com.clipdownloader.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue
import com.clipdownloader.R
import com.clipdownloader.util.PreferencesManager

/**
 * COUI / AppMarket 风格的主题入口（只负责 UI 外观，不涉及任何业务逻辑）。
 *
 * 对应 AppMarket 的主题设置：
 * - 深色模式：跟随系统 / 浅色 / 深色（由 AppCompatDelegate 处理）
 * - 主题色：7 组预设强调色（默认 #5B7CFF，与 AppMarket 默认 seed 一致）
 * - 纯黑（AMOLED）：深色模式下覆盖底层与系统栏为黑色
 * - 页面缩放：通过覆盖 densityDpi 实现全局 UI 缩放
 */
object UiTheme {

    /** 主题色预设名称（显示在设置页） */
    val ACCENT_NAMES = arrayOf("默认蓝", "薄荷绿", "晴空蓝", "紫罗兰", "樱粉", "暖橙", "珊瑚红")

    /** 与 ACCENT_NAMES 一一对应的 ThemeOverlay；索引 0 为默认主题，无需 overlay */
    private val ACCENT_OVERLAYS = intArrayOf(
        0,
        R.style.ThemeOverlay_ClipDownloader_AccentMint,
        R.style.ThemeOverlay_ClipDownloader_AccentSky,
        R.style.ThemeOverlay_ClipDownloader_AccentViolet,
        R.style.ThemeOverlay_ClipDownloader_AccentRose,
        R.style.ThemeOverlay_ClipDownloader_AccentOrange,
        R.style.ThemeOverlay_ClipDownloader_AccentRed
    )

    /** 在 Activity.onCreate 里、super.onCreate 之前调用，应用强调色与 AMOLED 覆盖 */
    fun apply(activity: Activity) {
        val prefs = PreferencesManager(activity)
        activity.setTheme(R.style.Theme_ClipDownloader)
        val accentIndex = prefs.getUiAccent().coerceIn(0, ACCENT_OVERLAYS.size - 1)
        val overlay = ACCENT_OVERLAYS[accentIndex]
        if (overlay != 0) {
            activity.theme.applyStyle(overlay, true)
        }
        if (prefs.isAmoledDark() && isDark(activity, prefs.getThemeMode())) {
            activity.theme.applyStyle(R.style.ThemeOverlay_ClipDownloader_Amoled, true)
        }
    }

    /** 当前是否处于深色（结合主题模式与系统 uiMode） */
    fun isDark(context: Context, themeMode: Int): Boolean {
        return when (themeMode) {
            1 -> false
            2 -> true
            else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
    }

    /** Activity.attachBaseContext 使用：按「页面缩放」覆盖 densityDpi */
    fun wrapBase(newBase: Context): Context {
        val scale = PreferencesManager(newBase).getUiPageScale()
        if (scale == 1f) return newBase
        val config = Configuration(newBase.resources.configuration)
        config.densityDpi = (config.densityDpi * scale).toInt().coerceAtLeast(1)
        return newBase.createConfigurationContext(config)
    }

    /** 解析主题颜色属性，供自定义 View 在运行时取色 */
    fun resolveColor(context: Context, attrRes: Int, fallback: Int): Int {
        val tv = TypedValue()
        if (context.theme.resolveAttribute(attrRes, tv, true)) {
            return if (tv.resourceId != 0) {
                androidx.core.content.ContextCompat.getColor(context, tv.resourceId)
            } else {
                tv.data
            }
        }
        return fallback
    }

    fun dp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density
}
