package com.clipdownloader.ui.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi

/**
 * 液态玻璃绘制器（每个玻璃控件持有一个实例，仅改动 UI 展示层）。
 *
 * 渲染优先级：
 * 1. API 33+ 且非低端机：AGSL RuntimeShader —— 基于共享背景快照做模糊 + RGB 边缘色散 fringe + 染色 + 高光；
 * 2. API 31~32 且非低端机：RenderEffect 离屏模糊 + 染色蒙层 + 彩色渐变描边（fringe 的兼容近似）；
 * 3. API < 31 / 低内存设备 / list item 关闭背景采样：半透明蒙层降级，不读取快照、不用任何新 API。
 */
internal class LiquidGlassPainter(private val view: View) {

    private val density = view.resources.displayMetrics.density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.1f * density).coerceAtLeast(1f)
    }

    private val rectF = RectF()
    private val clipPath = Path()
    private var geomW = -1f
    private var geomH = -1f
    private var geomRadius = -1f
    private var geomFringe = true

    private var agslPainter: AgslGlassPainter? = null
    private var blurPainter: BlurNodeGlassPainter? = null
    private var agslUnavailable = false
    private var blurUnavailable = false

    fun draw(canvas: Canvas, state: LiquidGlassState, config: LiquidGlassConfig) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = config.cornerRadiusPx.coerceIn(0f, minOf(w, h) / 2f)
        ensureGeometry(w, h, radius, config)

        val bmp = state.snapshot
        val canSampleBackdrop = config.enableBackdropBlur &&
            state.isBackdropAvailable() &&
            bmp != null && !bmp.isRecycled

        var drewBackdrop = false
        canvas.save()
        try {
            canvas.clipPath(clipPath)
            if (canSampleBackdrop) {
                if (state.agslSupported && config.enableFringe) {
                    ensurePainters(state, needAgsl = true)
                    val painter = agslPainter
                    if (painter != null) {
                        drewBackdrop = try {
                            painter.draw(canvas, state, config, bmp!!, radius)
                            true
                        } catch (t: Throwable) {
                            // 部分机型 AGSL 编译/绘制异常：永久降级到 RenderEffect 或蒙层，绝不让页面崩溃
                            agslUnavailable = true
                            agslPainter = null
                            false
                        }
                    }
                }
                if (!drewBackdrop) {
                    ensurePainters(state, needAgsl = false)
                    val painter = blurPainter
                    if (painter != null) {
                        drewBackdrop = try {
                            painter.draw(canvas, state, config, bmp!!, radius)
                            true
                        } catch (t: Throwable) {
                            blurUnavailable = true
                            blurPainter = null
                            false
                        }
                    }
                }
            }

            if (!drewBackdrop) {
                // 降级/纯色卡片：如果本来就不要求背景模糊（如 COUI 卡片），直接用配置的染色不透明度；
                // 如果是系统不支持模糊，则提高不透明度保证文字可读
                val fallbackAlpha = if (!config.enableBackdropBlur) {
                    config.tintAlpha
                } else {
                    (config.tintAlpha + 0.28f).coerceAtMost(0.92f)
                }
                fillPaint.shader = null
                fillPaint.color = tintWithAlpha(config.tintColor, fallbackAlpha)
                canvas.drawRect(0f, 0f, w, h, fillPaint)
            }
        } finally {
            canvas.restore()
        }

        drawSheenAndRim(canvas, w, h, radius, config)
    }

    private fun ensurePainters(state: LiquidGlassState, needAgsl: Boolean) {
        if (needAgsl && state.agslSupported && !agslUnavailable && agslPainter == null) {
            agslPainter = try {
                createAgslPainter()
            } catch (t: Throwable) {
                agslUnavailable = true
                null
            }
        }
        if (state.backdropSupported && !blurUnavailable && blurPainter == null) {
            blurPainter = try {
                createBlurPainter()
            } catch (t: Throwable) {
                blurUnavailable = true
                null
            }
        }
    }

    private fun createAgslPainter(): AgslGlassPainter? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AgslGlassPainter(view)
        } else {
            null
        }
    }

    private fun createBlurPainter(): BlurNodeGlassPainter? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BlurNodeGlassPainter(view)
        } else {
            null
        }
    }

    private fun ensureGeometry(w: Float, h: Float, radius: Float, config: LiquidGlassConfig) {
        if (geomW == w && geomH == h && geomRadius == radius && geomFringe == config.enableFringe) {
            return
        }
        geomW = w
        geomH = h
        geomRadius = radius
        geomFringe = config.enableFringe

        rectF.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(rectF, radius, radius, Path.Direction.CW)

        // 顶部菲涅尔高光：由白到透明的竖向渐变，模拟玻璃上缘的反光
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.62f,
            Color.argb(28, 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )

        // 边缘描边：开启 fringe 时用青→白→品红→白→青的色散渐变；关闭时退回普通高光描边
        rimPaint.shader = if (config.enableFringe) {
            LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    0x9900E5FF.toInt(),
                    0xCCFFFFFF.toInt(),
                    0x88FF4FD8.toInt(),
                    0xCCFFFFFF.toInt(),
                    0x9900E5FF.toInt()
                ),
                floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            // COUI 卡片/栏的细高光描边：左上亮、中部几乎透明、右下微亮，模拟材质边缘反光
            LinearGradient(
                0f, 0f, w, h,
                intArrayOf(0x4DFFFFFF.toInt(), 0x14FFFFFF.toInt(), 0x26FFFFFF.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun drawSheenAndRim(canvas: Canvas, w: Float, h: Float, radius: Float, config: LiquidGlassConfig) {
        // 高光只画在玻璃圆角内部
        canvas.save()
        try {
            canvas.clipPath(clipPath)
            canvas.drawRect(0f, 0f, w, h * 0.62f, sheenPaint)
        } finally {
            canvas.restore()
        }

        // 描边画在边界内侧，避免半像素溢出
        val inset = rimPaint.strokeWidth / 2f
        rectF.set(inset, inset, w - inset, h - inset)
        val r = (radius - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(rectF, r, r, rimPaint)
    }
}

private fun tintWithAlpha(color: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
}

/**
 * AGSL 液态玻璃着色器（仅 API 33+ 使用）。
 * - content：共享背景快照（通过 BitmapShader 注入）
 * - uSize / uRadius：控件尺寸与圆角，用来计算圆角矩形 SDF 边缘
 * - uBlur：多采样点扩散半径，决定磨砂模糊强度
 * - uFringe：边缘 RGB 偏移量（色散 fringe），0 表示关闭
 * - uTint：主题 surface 染色（rgb + alpha 混合比例）
 */
private val AGSL_LIQUID_GLASS = """
    uniform shader content;
    uniform float2 uSize;
    uniform float uRadius;
    uniform float uBlur;
    uniform float uFringe;
    uniform float4 uTint;

    half4 main(float2 p) {
        float r = max(uBlur, 0.0);
        float q = r * 0.7071;
        half4 acc = content.eval(p) * 0.20;
        acc += content.eval(p + float2(r, 0.0)) * 0.10;
        acc += content.eval(p + float2(-r, 0.0)) * 0.10;
        acc += content.eval(p + float2(0.0, r)) * 0.10;
        acc += content.eval(p + float2(0.0, -r)) * 0.10;
        acc += content.eval(p + float2(q, q)) * 0.05;
        acc += content.eval(p + float2(q, -q)) * 0.05;
        acc += content.eval(p + float2(-q, q)) * 0.05;
        acc += content.eval(p + float2(-q, -q)) * 0.05;
        float h = r * 0.5;
        acc += content.eval(p + float2(h, 0.0)) * 0.05;
        acc += content.eval(p + float2(-h, 0.0)) * 0.05;
        acc += content.eval(p + float2(0.0, h)) * 0.05;
        acc += content.eval(p + float2(0.0, -h)) * 0.05;

        float2 halfSize = uSize * 0.5;
        float2 d = abs(p - halfSize) - (halfSize - float2(uRadius));
        float sd = length(max(d, float2(0.0))) + min(max(d.x, d.y), 0.0) - uRadius;

        float edgeWidth = max(uFringe * 2.5, 1.0);
        float edge = 1.0 - smoothstep(0.0, edgeWidth, -sd);
        float2 dir = p - halfSize;
        float2 n = dir / max(length(dir), 0.0001);
        half4 rSample = content.eval(p + n * (uFringe * edge));
        half4 bSample = content.eval(p - n * (uFringe * edge));
        half3 rgb = half3(mix(acc.r, rSample.r, 0.5), acc.g, mix(acc.b, bSample.b, 0.5));

        half3 tintRgb = half3(uTint.r, uTint.g, uTint.b);
        rgb = mix(rgb, tintRgb, uTint.a);
        float sheen = 1.0 - smoothstep(0.0, uSize.y * 0.75, p.y);
        rgb += half3(0.06) * sheen;
        rgb += half3(0.16) * (1.0 - smoothstep(0.0, 1.5, -sd));
        return half4(clamp(rgb, half3(0.0), half3(1.0)), 1.0);
    }
""".trimIndent()

/**
 * API 33+：AGSL RuntimeShader 液态玻璃。
 * 直接从共享的低分辨率快照采样，一次完成 13 点近似高斯模糊、边缘 RGB 色散、染色与高光，
 * 因此每个控件都拥有正确的圆角边缘色散（而不是整屏边缘）。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class AgslGlassPainter(private val view: View) {

    private val density = view.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isFilterBitmap = true
    }
    private val matrix = Matrix()
    private val viewLoc = IntArray(2)
    private val rootLoc = IntArray(2)

    private val shader = RuntimeShader(AGSL_LIQUID_GLASS)
    private var bitmapShader: BitmapShader? = null
    private var boundBitmap: Bitmap? = null

    fun draw(
        canvas: Canvas,
        state: LiquidGlassState,
        config: LiquidGlassConfig,
        bitmap: Bitmap,
        radiusPx: Float
    ) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (boundBitmap !== bitmap) {
            val bs = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            bitmapShader = bs
            boundBitmap = bitmap
            shader.setInputShader("content", bs)
        }
        val bs = bitmapShader ?: return

        // 快照位图像素 → 当前控件局部坐标：滚动时也保证采样区域对齐屏幕位置
        view.getLocationInWindow(viewLoc)
        state.rootView?.getLocationInWindow(rootLoc)
        val vx = (viewLoc[0] - rootLoc[0]).toFloat()
        val vy = (viewLoc[1] - rootLoc[1]).toFloat()
        matrix.setScale(1f / state.snapshotScaleX, 1f / state.snapshotScaleY)
        matrix.postTranslate(-vx, -vy)
        bs.setLocalMatrix(matrix)

        shader.setFloatUniform("uSize", floatArrayOf(w, h))
        shader.setFloatUniform("uRadius", floatArrayOf(radiusPx))
        // blurRadius 作用：控制 AGSL 多采样点的扩散半径（换算成当前屏幕像素）；越大越模糊
        shader.setFloatUniform("uBlur", floatArrayOf(config.blurRadiusDp * density))
        // enableFringe/fringeWidth 作用：控制边缘 RGB 偏移像素数；0 表示不做色散
        shader.setFloatUniform(
            "uFringe",
            floatArrayOf(if (config.enableFringe) config.fringeWidthDp * density else 0f)
        )
        // tint 作用：把主题 surface 色按 tintAlpha 混入玻璃，控制通透度和可读性
        val tint = config.tintColor
        shader.setFloatUniform(
            "uTint",
            floatArrayOf(
                Color.red(tint) / 255f,
                Color.green(tint) / 255f,
                Color.blue(tint) / 255f,
                config.tintAlpha
            )
        )

        paint.shader = shader
        canvas.drawRect(0f, 0f, w, h, paint)
    }
}

/**
 * API 31~32：RenderEffect 离屏模糊。
 * 共享快照只做一次模糊，再把模糊结果按控件位置映射绘制；fringe 用控件自身的彩色渐变描边近似。
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class BlurNodeGlassPainter(private val view: View) {

    private val density = view.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val viewLoc = IntArray(2)
    private val rootLoc = IntArray(2)

    private var renderNode: RenderNode? = null
    private var boundGeneration = -1
    private var nodeSnapshotW = -1
    private var nodeSnapshotH = -1

    fun draw(
        canvas: Canvas,
        state: LiquidGlassState,
        config: LiquidGlassConfig,
        bitmap: Bitmap,
        radiusPx: Float
    ) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val node = renderNode ?: RenderNode("liquidGlassBackdrop").also { renderNode = it }
        if (boundGeneration != state.generation ||
            nodeSnapshotW != bitmap.width ||
            nodeSnapshotH != bitmap.height
        ) {
            node.setPosition(0, 0, bitmap.width, bitmap.height)
            // RenderEffect 的模糊 sigma 以快照像素为单位，乘上缩放比保证视觉模糊半径与 blurRadiusDp 一致
            val sigma = (config.blurRadiusDp * density * state.snapshotScaleX).coerceAtLeast(0.5f)
            node.setRenderEffect(
                RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.CLAMP)
            )
            val recording = node.beginRecording(bitmap.width, bitmap.height)
            recording.drawBitmap(bitmap, 0f, 0f, null)
            node.endRecording()
            boundGeneration = state.generation
            nodeSnapshotW = bitmap.width
            nodeSnapshotH = bitmap.height
        }

        view.getLocationInWindow(viewLoc)
        state.rootView?.getLocationInWindow(rootLoc)
        val vx = (viewLoc[0] - rootLoc[0]).toFloat()
        val vy = (viewLoc[1] - rootLoc[1]).toFloat()

        canvas.save()
        try {
            canvas.translate(-vx, -vy)
            canvas.scale(1f / state.snapshotScaleX, 1f / state.snapshotScaleY)
            canvas.drawRenderNode(node)
        } finally {
            canvas.restore()
        }

        // blur 结果之上叠加染色蒙层（tint + tintAlpha）
        paint.shader = null
        paint.color = tintWithAlpha(config.tintColor, config.tintAlpha)
        canvas.drawRect(0f, 0f, w, h, paint)
    }
}
