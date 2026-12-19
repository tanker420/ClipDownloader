package com.clipdownloader.ui.glass

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 共享玻璃状态（对应 Haze 的 HazeState）：
 * 同一个页面根视图下的所有玻璃组件共享同一份低分辨率背景快照。
 * 只有内容/滚动/布局发生变化且超过采样间隔时才重新截取一次快照，
 * 避免每个玻璃组件各自截图、各自模糊造成掉帧。
 *
 * 线程模型：全部方法只在主线程调用。
 */
class LiquidGlassState private constructor(root: View) {

    private val rootRef = WeakReference(root)

    /** API 31+ 且不是低内存设备，才允许真实背景模糊（RenderEffect） */
    val backdropSupported: Boolean

    /** API 33+ 且不是低内存设备，才允许 AGSL RuntimeShader 做真正的边缘色散 fringe */
    val agslSupported: Boolean

    /** 背景快照（按 0.25 倍缩放绘制，模糊后看不出像素块） */
    var snapshot: Bitmap? = null
        private set
    var snapshotScaleX: Float = 1f
        private set
    var snapshotScaleY: Float = 1f
        private set

    /** 每次重绘快照递增；玻璃组件据此更新 BitmapShader 的坐标矩阵 */
    var generation: Int = 0
        private set

    private class Entry(val view: WeakReference<View>, var needsBackdrop: Boolean)

    private val glassViews = ArrayList<Entry>()
    private var dirty = true
    private var lastCaptureAt = 0L
    private var captureScheduled = false
    private var captureFailed = false

    init {
        val appContext = root.context.applicationContext
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice == true
        // 对应 AppMarket「材质模糊」设置：关闭后不采集背景快照，全部玻璃组件走半透明蒙层
        val blurEnabled = com.clipdownloader.util.PreferencesManager(appContext).isUiBlurEnabled()

        // 低端设备、低版本系统或用户关闭模糊时统一降级，防止 RenderEffect 崩溃或掉帧
        backdropSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !lowRam && blurEnabled
        agslSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !lowRam && blurEnabled

        val vto = root.viewTreeObserver
        vto.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                onPreDrawInternal()
                return true
            }
        })
        vto.addOnScrollChangedListener { invalidate() }
        vto.addOnGlobalLayoutListener { invalidate() }
    }

    val rootView: View?
        get() = rootRef.get()

    /** 真实背景采样当前是否可用（系统支持且未发生截取异常） */
    fun isBackdropAvailable(): Boolean = backdropSupported && !captureFailed

    fun register(view: View, needsBackdrop: Boolean) {
        glassViews.removeAll { it.view.get() == null }
        val existing = glassViews.firstOrNull { it.view.get() === view }
        if (existing != null) {
            existing.needsBackdrop = needsBackdrop
        } else {
            glassViews.add(Entry(WeakReference(view), needsBackdrop))
        }
        invalidate()
    }

    fun unregister(view: View) {
        glassViews.removeAll { it.view.get() == null || it.view.get() === view }
        invalidate()
    }

    /** 标记快照需要更新（滚动 / 布局变化 / 切换页签后触发） */
    fun invalidate() {
        dirty = true
        // 模糊关闭 / 低端降级 / 页面没有需要采样背景的玻璃组件时，不额外触发根视图重绘
        if (!backdropSupported || captureFailed || !hasVisibleGlass()) return
        val root = rootRef.get() ?: return
        if (root.isAttachedToWindow) root.invalidate()
    }

    private fun hasVisibleGlass(): Boolean {
        glassViews.removeAll { it.view.get() == null }
        return glassViews.any { it.needsBackdrop && it.view.get()?.isShown == true }
    }

    private fun onPreDrawInternal() {
        if (!backdropSupported || captureFailed || !dirty) return
        val root = rootRef.get() ?: return
        if (!root.isAttachedToWindow || !hasVisibleGlass()) return
        if (root.width <= 0 || root.height <= 0) return

        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastCaptureAt
        if (elapsed >= CAPTURE_INTERVAL_MS) {
            try {
                capture(root)
            } catch (t: Throwable) {
                // 极端机型上软件绘制根视图可能抛异常：永久关闭背景采样，玻璃自动降级为蒙层
                captureFailed = true
            }
            lastCaptureAt = now
            dirty = false
        } else if (!captureScheduled) {
            captureScheduled = true
            root.postDelayed({
                captureScheduled = false
                if (root.isAttachedToWindow) root.invalidate()
            }, CAPTURE_INTERVAL_MS - elapsed)
        }
    }

    private fun capture(root: View) {
        val sw = (root.width * SNAPSHOT_SCALE).toInt().coerceAtLeast(1)
        val sh = (root.height * SNAPSHOT_SCALE).toInt().coerceAtLeast(1)

        val old = snapshot
        val target: Bitmap = if (old == null || old.isRecycled ||
            old.width != sw || old.height != sh
        ) {
            old?.recycle()
            Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { snapshot = it }
        } else {
            old
        }
        target.eraseColor(Color.TRANSPARENT)
        snapshotScaleX = sw.toFloat() / root.width
        snapshotScaleY = sh.toFloat() / root.height

        val canvas = Canvas(target)
        canvas.scale(snapshotScaleX, snapshotScaleY)
        isCapturing = true
        try {
            root.draw(canvas)
        } finally {
            isCapturing = false
        }
        generation++
    }

    companion object {
        /** 快照重绘最小间隔：约 11 次/秒，滚动时稳定采样，避免每帧全屏重绘 */
        private const val CAPTURE_INTERVAL_MS = 90L

        /** 快照缩放比例：1/4 分辨率足够模糊使用，绘制耗时与显存都降为 1/16 */
        private const val SNAPSHOT_SCALE = 0.25f

        /**
         * 生成快照期间为 true。所有玻璃组件在 draw() 检测到该标记会跳过自身绘制，
         * 防止把玻璃界面（以及上层文字/图标）递归画进快照产生重影。
         */
        @JvmStatic
        @Volatile
        var isCapturing: Boolean = false

        private val states = WeakHashMap<View, LiquidGlassState>()

        fun get(view: View): LiquidGlassState {
            val root = resolveContentRoot(view)
            synchronized(states) {
                states[root]?.let { return it }
                val state = LiquidGlassState(root)
                states[root] = state
                return state
            }
        }

        /** 取 Activity 的内容根视图，避免把系统栏、DecorView 画进快照 */
        private fun resolveContentRoot(view: View): View {
            val decor = view.rootView
            val content = decor.findViewById<ViewGroup>(android.R.id.content)
            return content?.getChildAt(0) ?: decor
        }
    }
}
