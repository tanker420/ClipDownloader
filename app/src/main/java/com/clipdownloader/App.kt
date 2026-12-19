package com.clipdownloader

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import com.clipdownloader.util.LogFile
import com.clipdownloader.util.PreferencesManager
import java.lang.ref.WeakReference

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        applyTheme(PreferencesManager(this).getThemeMode())
        createNotificationChannels()
        LogFile.init(this)
        com.clipdownloader.util.PrivacyLockManager.init(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                com.clipdownloader.util.PrivacyLockManager.applySecureFlag(activity)
            }
            override fun onActivityResumed(activity: Activity) {
                activeActivityRef = WeakReference(activity)
                com.clipdownloader.util.PrivacyLockManager.applySecureFlag(activity)
                com.clipdownloader.util.PrivacyLockManager.enforceLockIfNeeded(activity)
            }
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                activeActivityRef = WeakReference(activity)
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (activeActivityRef?.get() === activity) activeActivityRef = null
            }
        })
    }

    companion object {
        const val CHANNEL_ID_DOWNLOAD = "download_progress"
        const val CHANNEL_ID_RESULT = "download_result"

        @Volatile private var activeActivityRef: WeakReference<Activity>? = null
        @Volatile private var startedActivities = 0

        /** 当前处于前台的 Activity（用于后台触发抖音评论抓取时按需用 WebView 刷新网页身份） */
        @JvmStatic
        fun currentActivity(): Activity? = activeActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

        /** App 是否在前台（有已启动的 Activity）。后台补齐评论在 App 前台或补齐评论的前台服务在跑时进行 */
        @JvmStatic
        fun isForeground(): Boolean = startedActivities > 0

        /** 0=跟随系统 1=浅色 2=深色 */
        @JvmStatic fun applyTheme(mode: Int) {
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                1 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                2 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            // 下载进度通知渠道
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_DOWNLOAD,
                    "下载进度",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "视频/图片下载进度通知"
                }
            )

            // 下载结果通知渠道
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_RESULT,
                    "下载完成",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "下载完成或失败通知"
                    enableVibration(true)
                }
            )
        }
    }
}
