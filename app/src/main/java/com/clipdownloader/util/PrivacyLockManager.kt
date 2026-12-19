package com.clipdownloader.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.clipdownloader.DownloadResultActivity
import com.clipdownloader.LockActivity
import com.clipdownloader.ShareActivity
import com.clipdownloader.model.PrivacyLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全局隐私保护管理器（进程内单例）：
 * - 统一托管应用锁会话状态机（冷启动 & 切后台自动重锁）；
 * - 自动为所有 Activity 开关 `FLAG_SECURE`（防截屏与最近任务卡片预览泄露）；
 * - 探测本机是否支持系统生物识别 / 锁屏凭据快捷解锁。
 */
object PrivacyLockManager {

    private val initialized = AtomicBoolean(false)
    val gate = PrivacyLock.SessionGate()
    @Volatile private var lockScreenOpen = false
    @Volatile private var lastLaunchElapsedMs = 0L

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val prefs = PreferencesManager(appCtx)
        // 启动时若未开启应用锁，无需保持锁定
        if (!prefs.isAppLockEnabled()) gate.onUnlockSuccess()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                // 整个 App 切到后台或息屏：立即重新上锁
                gate.onProcessBackground(prefs.isAppLockEnabled())
            }
        })
    }

    /** 给指定 Activity 应用最新的防截屏与后台遮罩标记（FLAG_SECURE） */
    fun applySecureFlag(activity: Activity) {
        val prefs = PreferencesManager(activity)
        if (prefs.isScreenSecureEnabled()) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** 当前是否处于已锁定态（供 MainActivity 阻止未解锁前读剪贴板/弹权限等） */
    fun isLocked(context: Context): Boolean {
        val prefs = PreferencesManager(context)
        return gate.isLocked(prefs.isAppLockEnabled())
    }

    /** 标记解锁页已打开 / 已关闭，避免连续 onResume 叠起两层 LockActivity */
    fun onLockScreenVisible(visible: Boolean) {
        lockScreenOpen = visible
        if (!visible) lastLaunchElapsedMs = 0L
    }

    /** 若当前界面需要解锁，则立即拉起 [LockActivity] 覆盖在顶层；返回 true 表示已拦截 */
    fun enforceLockIfNeeded(activity: Activity): Boolean {
        if (activity is LockActivity || activity is ShareActivity || activity is DownloadResultActivity) {
            return false
        }
        val prefs = PreferencesManager(activity)
        if (!gate.isLocked(prefs.isAppLockEnabled())) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (lockScreenOpen || now - lastLaunchElapsedMs < 800L) return true
        lastLaunchElapsedMs = now
        val intent = Intent(activity, LockActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        activity.startActivity(intent)
        activity.overridePendingTransition(0, 0)
        return true
    }

    /** 本机是否已录入生物识别（指纹 / 面容）或系统锁屏凭据 */
    fun canUseBiometric(context: Context): Boolean {
        val bm = BiometricManager.from(context)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        return bm.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
    }
}
