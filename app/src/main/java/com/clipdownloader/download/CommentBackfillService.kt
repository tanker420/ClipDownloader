package com.clipdownloader.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.clipdownloader.App
import com.clipdownloader.MainActivity
import com.clipdownloader.util.LogFile

/**
 * 后台补齐评论用的前台服务：补齐期间在通知栏挂一条常驻通知，让 App 退到后台、熄屏之后还能接着补，
 * 补完（或被暂停 / 关掉）就消失。
 *
 * - 没有它的时候，App 一退到后台系统就可能限制联网或冻结进程（真机上实测：退到后台 6 秒后 DNS 解析失败），
 *   所以补齐只能等 App 回到前台再做；有了它，只要系统不杀进程就能一直补；
 * - 正在发请求时持有 CPU 唤醒锁，熄屏后 CPU 不休眠；队列在等待（作品间隔、风控冷却、网络异常暂停）时释放；
 * - 熄屏久了系统会进入省电模式（Doze），那时没在「不受电池优化影响」名单里的 App 联不了网——
 *   设置里有入口让用户去允许；
 * - 通知里只有进度数字，不出现任何作品标题或文案。
 */
class CommentBackfillService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var lastText = ""

    /** 队列状态一变就核对唤醒锁：有补齐任务在跑才持有 */
    private val stateListener: () -> Unit = { syncWakeLock() }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createChannel()
        startInForeground(lastText.ifBlank { "正在补齐评论" })
        CommentArchiveQueue.get(this).let { queue ->
            queue.addStateListener(stateListener)
            // 等着「App 回到前台」的补齐任务现在可以开始了
            queue.wakeBackfill()
        }
        LogFile.d(TAG, "补齐评论的前台服务已启动")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: lastText.ifBlank { "正在补齐评论" }
        startInForeground(text)
        if (intent == null) {
            // 被系统杀掉后重启（START_STICKY）：重新算一遍还差什么
            CommentBackfill.get(this).requestScan()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        CommentArchiveQueue.get(this).removeStateListener(stateListener)
        releaseWakeLock()
        isRunning = false
        LogFile.d(TAG, "补齐评论的前台服务已停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startInForeground(text: String) {
        lastText = text
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("ClipDownloader")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "评论补齐进度", NotificationManager.IMPORTANCE_LOW).apply {
                description = "后台补齐评论时的常驻通知（不含作品标题）"
                setShowBadge(false)
            }
        )
    }

    /** 有补齐任务正在跑才持有唤醒锁；队列在等待时释放，不白耗电 */
    private fun syncWakeLock() {
        val active = CommentArchiveQueue.get(this).isBackfillTaskRunning()
        if (active) {
            val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClipDownloader:CommentBackfill")
                .apply { setReferenceCounted(false) }
                .also { wakeLock = it }
            if (!wl.isHeld) wl.acquire(MAX_WAKELOCK_MS)
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        if (wl.isHeld) wl.release()
        wakeLock = null
    }

    companion object {
        private const val TAG = "CommentBackfillService"
        const val CHANNEL_ID = "comment_backfill"
        private const val NOTIFICATION_ID = 4101
        private const val EXTRA_TEXT = "text"

        /** 唤醒锁单次最长持有时间：任务一直在跑的话，每次状态变化都会续上 */
        private const val MAX_WAKELOCK_MS = 2L * 60L * 60L * 1000L

        /** 服务是否在运行（同一进程内有效） */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * 启动（已在运行就更新通知文字）。
         * Android 12 起不允许 App 在后台时自己启动前台服务，所以只有 App 在前台、或服务本来就在跑时才启动；
         * 否则什么都不做，等下次回到前台再启动。
         */
        fun start(context: Context, text: String): Boolean {
            if (!App.isForeground() && !isRunning) return false
            return try {
                ContextCompat.startForegroundService(
                    context, Intent(context, CommentBackfillService::class.java).putExtra(EXTRA_TEXT, text)
                )
                true
            } catch (e: Exception) {
                LogFile.w(TAG, "启动补齐评论的前台服务失败: ${e.javaClass.simpleName}: ${e.message}")
                false
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CommentBackfillService::class.java))
        }

        /** 是否已允许「不受电池优化影响」（熄屏久了不被系统断网） */
        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return pm.isIgnoringBatteryOptimizations(context.packageName)
        }
    }
}
