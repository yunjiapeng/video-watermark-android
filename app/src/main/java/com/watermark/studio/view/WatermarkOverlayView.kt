package com.watermark.studio.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.watermark.studio.engine.RenderedLayerGeometry
import com.watermark.studio.engine.WatermarkRenderer
import com.watermark.studio.model.LayerType
import com.watermark.studio.model.MotionMode
import com.watermark.studio.model.WatermarkLayer
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

class WatermarkOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var layers: List<WatermarkLayer> = emptyList()
    var selectedLayerId: String? = null
    var demoMode: Boolean = true
    var currentTimeSec: Float = 0f
    var showOverlayBox: Boolean = true
    var showGrid: Boolean = false

    // 原视频尺寸，用于精确对齐 fit 模式下的居中画面矩形
    var mediaWidth: Int = 1280
    var mediaHeight: Int = 720

    var onLayerSelected: ((String?) -> Unit)? = null
    var onLayerMutated: (() -> Unit)? = null

    private val renderer = WatermarkRenderer()
    private val geometries = mutableMapOf<String, RenderedLayerGeometry>()

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val solidLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0EA5E9")
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(60, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
    }
    private val demoPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 15, 23, 42)
    }
    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0F2FE")
        textSize = 24f
    }

    private enum class DragMode { NONE, MOVE, SCALE, ROTATE, PINCH, TILE_ADJUST }

    private var dragMode = DragMode.NONE
    private var activeLayer: WatermarkLayer? = null
    private var startX = 0f
    private var startY = 0f
    private var startLayerX = 0.5f
    private var startLayerY = 0.5f
    private var startDist = 1f
    private var startAngle = 0f
    private var startFontSize = 44f
    private var startWidthRatio = 0.2f
    private var startRotation = 0f
    private var startTileGap = 0.34f
    private var startTileAngle = -28f
    private var snapX = false
    private var snapY = false

    private val handleOffsets = arrayOf(
        floatArrayOf(-0.5f, -0.5f),
        floatArrayOf(0f, -0.5f),
        floatArrayOf(0.5f, -0.5f),
        floatArrayOf(0.5f, 0f),
        floatArrayOf(0.5f, 0.5f),
        floatArrayOf(0f, 0.5f),
        floatArrayOf(-0.5f, 0.5f),
        floatArrayOf(-0.5f, 0f)
    )

    private fun computeStageRect(): FloatArray {
        val vw = width.toFloat().coerceAtLeast(1f)
        val vh = height.toFloat().coerceAtLeast(1f)
        val mw = mediaWidth.toFloat().coerceAtLeast(16f)
        val mh = mediaHeight.toFloat().coerceAtLeast(16f)
        val scale = min(vw / mw, vh / mh)
        val dw = mw * scale
        val dh = mh * scale
        val left = (vw - dw) * 0.5f
        val top = (vh - dh) * 0.5f
        return floatArrayOf(left, top, dw, dh)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val stage = computeStageRect()
        val left = stage[0]
        val top = stage[1]
        val dw = stage[2]
        val dh = stage[3]

        canvas.save()
        canvas.translate(left, top)
        canvas.clipRect(0f, 0f, dw, dh)

        if (demoMode) {
            drawDemoBackground(canvas, dw, dh, currentTimeSec)
        }

        renderer.renderLayers(canvas, layers, currentTimeSec, dw, dh, geometries)

        if (showGrid) {
            for (i in 1..2) {
                canvas.drawLine(dw * i / 3f, 0f, dw * i / 3f, dh, gridPaint)
                canvas.drawLine(0f, dh * i / 3f, dw, dh * i / 3f, gridPaint)
            }
        }

        if (showOverlayBox) {
            if (snapX) canvas.drawLine(dw * 0.5f, 0f, dw * 0.5f, dh, boxPaint)
            if (snapY) canvas.drawLine(0f, dh * 0.5f, dw, dh * 0.5f, boxPaint)
            drawSelectionOverlay(canvas, dw, dh)
        }

        canvas.restore()
    }

    private fun drawDemoBackground(canvas: Canvas, w: Float, h: Float, t: Float) {
        demoPaint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(Color.parseColor("#0B1222"), Color.parseColor("#13213C"), Color.parseColor("#09111F")),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, demoPaint)

        val ox = w * (0.28f + 0.12f * sin(t * 0.55f))
        val oy = h * (0.35f + 0.1f * cos(t * 0.45f))
        demoPaint.shader = RadialGradient(
            ox, oy, w * 0.4f,
            Color.argb(72, 56, 189, 248), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, demoPaint)
        demoPaint.shader = null
    }

    private fun drawSelectionOverlay(canvas: Canvas, dw: Float, dh: Float) {
        val sel = layers.firstOrNull { it.id == selectedLayerId && it.visible } ?: return
        val geo = geometries[sel.id] ?: return
        if (geo.isTiled) return

        canvas.save()
        canvas.translate(geo.cx, geo.cy)
        canvas.rotate(geo.rotationDeg)
        val hw = geo.width * 0.5f
        val hh = geo.height * 0.5f
        canvas.drawRect(-hw, -hh, hw, hh, boxPaint)

        val rotArm = 36f
        canvas.drawLine(0f, -hh, 0f, -hh - rotArm, solidLinePaint)
        canvas.drawCircle(0f, -hh - rotArm - 8f, 11f, handleFillPaint)
        canvas.drawCircle(0f, -hh - rotArm - 8f, 11f, handleStrokePaint)

        for (hOff in handleOffsets) {
            val hx = hOff[0] * geo.width
            val hy = hOff[1] * geo.height
            canvas.drawRect(hx - 9f, hy - 9f, hx + 9f, hy + 9f, handleFillPaint)
            canvas.drawRect(hx - 9f, hy - 9f, hx + 9f, hy + 9f, handleStrokePaint)
        }
        canvas.restore()

        val info = if (sel.type == LayerType.TEXT) {
            "${sel.fontSize.roundToInt()}px · ${sel.rotation.roundToInt()}° · (${(sel.x * 100).roundToInt()}%, ${(sel.y * 100).roundToInt()}%)"
        } else {
            "${(sel.widthRatio * 100).roundToInt()}% · ${sel.rotation.roundToInt()}°"
        }
        val tw = hudTextPaint.measureText(info) + 24f
        val lx = (geo.cx - tw * 0.5f).coerceIn(8f, (dw - tw - 8f).coerceAtLeast(8f))
        var ly = geo.cy + hh + 14f
        if (ly + 36f > dh) ly = (geo.cy - hh - 46f).coerceAtLeast(8f)
        canvas.drawRoundRect(lx, ly, lx + tw, ly + 34f, 10f, 10f, hudBgPaint)
        canvas.drawText(info, lx + 12f, ly + 24f, hudTextPaint)
    }

    private fun toLocal(px: Float, py: Float, cx: Float, cy: Float, deg: Float): Pair<Float, Float> {
        val rad = -deg * PI.toFloat() / 180f
        val dx = px - cx
        val dy = py - cy
        return Pair(dx * cos(rad) - dy * sin(rad), dx * sin(rad) + dy * cos(rad))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val stage = computeStageRect()
        val sx = event.x - stage[0]
        val sy = event.y - stage[1]
        val dw = stage[2]
        val dh = stage[3]

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val sel = layers.firstOrNull { it.id == selectedLayerId && it.visible }
                val selGeo = sel?.let { geometries[it.id] }
                if (sel != null && selGeo != null && !selGeo.isTiled && showOverlayBox) {
                    val local = toLocal(sx, sy, selGeo.cx, selGeo.cy, selGeo.rotationDeg)
                    val tol = 34f
                    val rotY = -selGeo.height * 0.5f - 44f
                    if (hypot(local.first, local.second - rotY) <= tol) {
                        dragMode = DragMode.ROTATE
                        activeLayer = sel
                        startX = selGeo.cx
                        startY = selGeo.cy
                        return true
                    }
                    for (hOff in handleOffsets) {
                        val hx = hOff[0] * selGeo.width
                        val hy = hOff[1] * selGeo.height
                        if (kotlin.math.abs(local.first - hx) <= tol && kotlin.math.abs(local.second - hy) <= tol) {
                            dragMode = DragMode.SCALE
                            activeLayer = sel
                            startX = selGeo.cx
                            startY = selGeo.cy
                            startDist = hypot(sx - selGeo.cx, sy - selGeo.cy).coerceAtLeast(16f)
                            startFontSize = sel.fontSize
                            startWidthRatio = sel.widthRatio
                            return true
                        }
                    }
                }

                // 命中图层主体
                val hit = layers.lastOrNull { layer ->
                    if (!layer.visible) return@lastOrNull false
                    val g = geometries[layer.id] ?: return@lastOrNull false
                    if (g.isTiled) return@lastOrNull false
                    val loc = toLocal(sx, sy, g.cx, g.cy, g.rotationDeg)
                    kotlin.math.abs(loc.first) <= g.width * 0.5f + 18f &&
                        kotlin.math.abs(loc.second) <= g.height * 0.5f + 18f
                }

                if (hit != null) {
                    if (selectedLayerId != hit.id) {
                        selectedLayerId = hit.id
                        onLayerSelected?.invoke(hit.id)
                    }
                    dragMode = DragMode.MOVE
                    activeLayer = hit
                    startX = sx
                    startY = sy
                    startLayerX = hit.x
                    startLayerY = hit.y
                    invalidate()
                    return true
                }

                if (sel != null && sel.motion == MotionMode.TILE) {
                    dragMode = DragMode.TILE_ADJUST
                    activeLayer = sel
                    startX = sx
                    startY = sy
                    startTileGap = sel.tileGapX
                    startTileAngle = sel.tileAngle
                    return true
                }

                if (selectedLayerId != null) {
                    selectedLayerId = null
                    onLayerSelected?.invoke(null)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    val sel = layers.firstOrNull { it.id == selectedLayerId && it.visible } ?: return true
                    val p0x = event.getX(0)
                    val p0y = event.getY(0)
                    val p1x = event.getX(1)
                    val p1y = event.getY(1)
                    dragMode = DragMode.PINCH
                    activeLayer = sel
                    startDist = hypot(p1x - p0x, p1y - p0y).coerceAtLeast(16f)
                    startAngle = atan2(p1y - p0y, p1x - p0x) * 180f / PI.toFloat()
                    startFontSize = sel.fontSize
                    startWidthRatio = sel.widthRatio
                    startRotation = sel.rotation
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val layer = activeLayer ?: return true
                when (dragMode) {
                    DragMode.MOVE -> {
                        var nx = (startLayerX + (sx - startX) / dw).coerceIn(0.02f, 0.98f)
                        var ny = (startLayerY + (sy - startY) / dh).coerceIn(0.02f, 0.98f)
                        snapX = kotlin.math.abs(nx - 0.5f) < 0.02f
                        snapY = kotlin.math.abs(ny - 0.5f) < 0.02f
                        if (snapX) nx = 0.5f
                        if (snapY) ny = 0.5f

                        when (layer.motion) {
                            MotionMode.MARQUEE, MotionMode.WAVE -> layer.y = ny
                            MotionMode.VERTICAL_MARQUEE -> layer.x = nx
                            else -> {
                                layer.x = nx
                                layer.y = ny
                            }
                        }
                        onLayerMutated?.invoke()
                        invalidate()
                    }
                    DragMode.SCALE -> {
                        val curDist = hypot(sx - startX, sy - startY).coerceAtLeast(10f)
                        val ratio = curDist / startDist
                        if (layer.type == LayerType.TEXT) {
                            layer.fontSize = (startFontSize * ratio).coerceIn(12f, 220f)
                        } else {
                            layer.widthRatio = (startWidthRatio * ratio).coerceIn(0.04f, 0.95f)
                        }
                        onLayerMutated?.invoke()
                        invalidate()
                    }
                    DragMode.ROTATE -> {
                        var deg = atan2(sy - startY, sx - startX) * 180f / PI.toFloat() + 90f
                        while (deg > 180f) deg -= 360f
                        while (deg < -180f) deg += 360f
                        layer.rotation = deg.roundToInt().toFloat()
                        onLayerMutated?.invoke()
                        invalidate()
                    }
                    DragMode.PINCH -> {
                        if (event.pointerCount >= 2) {
                            val p0x = event.getX(0)
                            val p0y = event.getY(0)
                            val p1x = event.getX(1)
                            val p1y = event.getY(1)
                            val dist = hypot(p1x - p0x, p1y - p0y).coerceAtLeast(12f)
                            val ang = atan2(p1y - p0y, p1x - p0x) * 180f / PI.toFloat()
                            val ratio = dist / startDist
                            if (layer.type == LayerType.TEXT) {
                                layer.fontSize = (startFontSize * ratio).coerceIn(12f, 220f)
                            } else {
                                layer.widthRatio = (startWidthRatio * ratio).coerceIn(0.04f, 0.95f)
                            }
                            var dAng = ang - startAngle
                            while (dAng > 180f) dAng -= 360f
                            while (dAng < -180f) dAng += 360f
                            var nextRot = startRotation + dAng
                            while (nextRot > 180f) nextRot -= 360f
                            while (nextRot < -180f) nextRot += 360f
                            layer.rotation = nextRot.roundToInt().toFloat()
                            onLayerMutated?.invoke()
                            invalidate()
                        }
                    }
                    DragMode.TILE_ADJUST -> {
                        val dx = (sx - startX) / dw
                        val dy = (sy - startY) / dh
                        layer.tileGapX = (startTileGap + dx * 0.5f).coerceIn(0.14f, 0.65f)
                        layer.tileGapY = (layer.tileGapX - 0.04f).coerceAtLeast(0.14f)
                        layer.tileAngle = (startTileAngle + dy * 90f).coerceIn(-60f, 60f)
                        onLayerMutated?.invoke()
                        invalidate()
                    }
                    DragMode.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_UP -> {
                if (event.actionMasked != MotionEvent.ACTION_POINTER_UP || event.pointerCount <= 2) {
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        dragMode = DragMode.NONE
                        activeLayer = null
                        snapX = false
                        snapY = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                        invalidate()
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
