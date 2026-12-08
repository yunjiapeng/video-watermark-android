package com.watermark.studio.engine

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.watermark.studio.model.LayerType
import com.watermark.studio.model.MotionMode
import com.watermark.studio.model.WatermarkLayer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class LayerBounds(
    val width: Float,
    val height: Float,
    val fontSizePx: Float,
    val lineHeightPx: Float,
    val lines: List<String>
)

data class LayerFrameState(
    val cx: Float,
    val cy: Float,
    val rotationDeg: Float,
    val opacityFactor: Float,
    val hueShift: Float,
    val isTiled: Boolean = false,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val gapX: Float = 0f,
    val gapY: Float = 0f
)

data class RenderedLayerGeometry(
    val layerId: String,
    val cx: Float,
    val cy: Float,
    val width: Float,
    val height: Float,
    val rotationDeg: Float,
    val isTiled: Boolean
)

/**
 * 线程安全的确定性水印测量、运动与 Canvas 绘制引擎（预览与 Media3 导出共用）
 */
class WatermarkRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tempRect = RectF()
    private val clipPath = Path()
    private val hslBuffer = FloatArray(3)

    private val builtinTypefaces = arrayOf(
        Typeface.DEFAULT,
        Typeface.SANS_SERIF,
        Typeface.SERIF,
        Typeface.MONOSPACE
    )

    private fun resolveTypeface(layer: WatermarkLayer): Typeface {
        val base = layer.customTypeface ?: builtinTypefaces[layer.fontIndex.coerceIn(0, builtinTypefaces.lastIndex)]
        val style = when {
            layer.bold && layer.italic -> Typeface.BOLD_ITALIC
            layer.bold -> Typeface.BOLD
            layer.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return Typeface.create(base, style)
    }

    fun measureLayer(layer: WatermarkLayer, canvasW: Float, canvasH: Float): LayerBounds {
        val scale = canvasH / 720f
        if (layer.type == LayerType.IMAGE) {
            val w = max(24f, canvasW * layer.widthRatio.coerceIn(0.03f, 0.95f))
            val bmp = layer.bitmap
            val h = if (bmp != null && !bmp.isRecycled && bmp.width > 0) {
                w * (bmp.height.toFloat() / bmp.width.toFloat())
            } else {
                w * 0.65f
            }
            return LayerBounds(w, h, 0f, 0f, emptyList())
        }

        val fontSizePx = max(10f, layer.fontSize * scale)
        val lineHeightPx = fontSizePx * 1.24f
        val rawText = if (layer.text.isEmpty()) " " else layer.text
        val lines = rawText.split("\n")
        val paddingPx = if (layer.bgEnabled) 14f * scale else 4f * scale

        fillPaint.typeface = resolveTypeface(layer)
        fillPaint.textSize = fontSizePx

        var maxLineW = 0f
        for (line in lines) {
            val w = fillPaint.measureText(if (line.isEmpty()) " " else line)
            if (w > maxLineW) maxLineW = w
        }

        val strokeExtra = if (layer.strokeEnabled) layer.strokeWidth * scale else 0f
        val totalW = max(24f, maxLineW + paddingPx * 2f + strokeExtra)
        val totalH = max(24f, lines.size * lineHeightPx + paddingPx * 2f + strokeExtra * 0.5f)
        return LayerBounds(totalW, totalH, fontSizePx, lineHeightPx, lines)
    }

    private fun foldRange(pos: Float, minVal: Float, maxVal: Float): Pair<Float, Int> {
        if (maxVal <= minVal) return Pair((minVal + maxVal) * 0.5f, 0)
        val span = maxVal - minVal
        val period = span * 2f
        val offset = pos - minVal
        val wrapped = ((offset % period) + period) % period
        val bounces = floor(abs(offset) / span).toInt()
        val value = if (wrapped <= span) minVal + wrapped else maxVal - (wrapped - span)
        return Pair(value, bounces)
    }

    private fun nextMulberry32(stateArr: IntArray): Float {
        var t = stateArr[0] + 0x6D2B79F5
        stateArr[0] = t
        var r = (t xor (t ushr 15)) * (1 or t)
        r = r xor (r + ((r xor (r ushr 7)) * (61 or r)))
        val unsigned = (r xor (r ushr 14)).toLong() and 0xFFFFFFFFL
        return unsigned.toFloat() / 4294967296f
    }

    fun computeLayerFrame(
        layer: WatermarkLayer,
        timeSec: Float,
        canvasW: Float,
        canvasH: Float,
        bounds: LayerBounds
    ): LayerFrameState {
        val t = max(0f, timeSec)
        val speed = layer.speed.coerceIn(0.1f, 8f)
        val anchorX = layer.x.coerceIn(0f, 1f) * canvasW
        val anchorY = layer.y.coerceIn(0f, 1f) * canvasH
        val scaleW = canvasW / 1280f
        val scaleH = canvasH / 720f

        val baseRad = layer.rotation * PI.toFloat() / 180f
        val cosA = abs(cos(baseRad))
        val sinA = abs(sin(baseRad))
        val halfW = (bounds.width * cosA + bounds.height * sinA) * 0.5f
        val halfH = (bounds.width * sinA + bounds.height * cosA) * 0.5f

        return when (layer.motion) {
            MotionMode.STATIC -> {
                val factor = if (layer.pulseOrFade) {
                    0.52f + 0.48f * (0.5f + 0.5f * sin(t * speed * 2.8f))
                } else 1f
                LayerFrameState(anchorX, anchorY, layer.rotation, factor, 0f)
            }
            MotionMode.BOUNCE -> {
                val minX = halfW + 4f * scaleW
                val maxX = canvasW - halfW - 4f * scaleW
                val minY = halfH + 4f * scaleH
                val maxY = canvasH - halfH - 4f * scaleH
                val angleDeg = 32 + (layer.seed % 27)
                val angleRad = angleDeg * PI.toFloat() / 180f
                val velocity = 210f * speed * scaleW
                val vx = cos(angleRad) * velocity * (if (layer.direction >= 0) 1f else -1f)
                val vy = sin(angleRad) * velocity
                val startX = anchorX.coerceIn(min(minX, maxX), max(minX, maxX))
                val startY = anchorY.coerceIn(min(minY, maxY), max(minY, maxY))
                val fx = foldRange(startX + vx * t, minX, maxX)
                val fy = foldRange(startY + vy * t, minY, maxY)
                val hue = if (layer.bounceColorShift) ((fx.second + fy.second) * 47 % 360).toFloat() else 0f
                LayerFrameState(fx.first, fy.first, layer.rotation, 1f, hue)
            }
            MotionMode.MARQUEE -> {
                val dir = if (layer.direction >= 0) 1f else -1f
                val spanX = canvasW + bounds.width + 40f * scaleW
                val velX = 220f * speed * scaleW
                val off = (((anchorX + bounds.width * 0.5f + dir * velX * t) % spanX) + spanX) % spanX
                LayerFrameState(-bounds.width * 0.5f + off, anchorY, layer.rotation, 1f, 0f)
            }
            MotionMode.VERTICAL_MARQUEE -> {
                val dir = if (layer.direction >= 0) 1f else -1f
                val spanY = canvasH + bounds.height + 40f * scaleH
                val velY = 170f * speed * scaleH
                val off = (((anchorY + bounds.height * 0.5f + dir * velY * t) % spanY) + spanY) % spanY
                LayerFrameState(anchorX, -bounds.height * 0.5f + off, layer.rotation, 1f, 0f)
            }
            MotionMode.RANDOM -> {
                val interval = max(0.35f, 2.4f / speed)
                val slot = floor(t / interval).toInt()
                val phase = (t - slot * interval) / interval
                val rng = intArrayOf(layer.seed xor ((slot + 1) * 0x9E3779B9.toInt()))
                val safeMinX = min(canvasW * 0.5f, halfW + 18f * scaleW)
                val safeMaxX = max(canvasW * 0.5f, canvasW - halfW - 18f * scaleW)
                val safeMinY = min(canvasH * 0.5f, halfH + 18f * scaleH)
                val safeMaxY = max(canvasH * 0.5f, canvasH - halfH - 18f * scaleH)
                val rx = safeMinX + nextMulberry32(rng) * (safeMaxX - safeMinX)
                val ry = safeMinY + nextMulberry32(rng) * (safeMaxY - safeMinY)
                val fadeFactor = if (layer.pulseOrFade) {
                    when {
                        phase < 0.16f -> phase / 0.16f
                        phase > 0.84f -> (1f - phase) / 0.16f
                        else -> 1f
                    }
                } else 1f
                LayerFrameState(rx, ry, layer.rotation, fadeFactor, 0f)
            }
            MotionMode.WAVE -> {
                val dir = if (layer.direction >= 0) 1f else -1f
                val spanW = canvasW + bounds.width + 40f * scaleW
                val velW = 185f * speed * scaleW
                val off = (((anchorX + bounds.width * 0.5f + dir * velW * t) % spanW) + spanW) % spanW
                val amp = canvasH * layer.waveAmplitude.coerceIn(0.02f, 0.4f)
                val cy = (anchorY + sin(t * speed * 2.6f + (layer.seed % 6)) * amp)
                    .coerceIn(halfH + 4f, max(halfH + 4f, canvasH - halfH - 4f))
                LayerFrameState(-bounds.width * 0.5f + off, cy, layer.rotation, 1f, 0f)
            }
            MotionMode.ORBIT -> {
                val rx = canvasW * layer.orbitRadiusX.coerceIn(0.03f, 0.45f)
                val ry = canvasH * layer.orbitRadiusY.coerceIn(0.03f, 0.45f)
                val theta = t * speed * 1.45f + (layer.seed % 360) * PI.toFloat() / 180f
                val cx = (anchorX + cos(theta) * rx).coerceIn(halfW + 4f, max(halfW + 4f, canvasW - halfW - 4f))
                val cy = (anchorY + sin(theta) * ry).coerceIn(halfH + 4f, max(halfH + 4f, canvasH - halfH - 4f))
                LayerFrameState(cx, cy, layer.rotation, 1f, 0f)
            }
            MotionMode.TILE -> {
                val gapX = max(bounds.width * 1.15f, canvasW * layer.tileGapX.coerceIn(0.12f, 0.8f))
                val gapY = max(bounds.height * 1.35f, canvasH * layer.tileGapY.coerceIn(0.12f, 0.8f))
                val drift = 55f * speed * scaleW * t
                LayerFrameState(
                    cx = canvasW * 0.5f,
                    cy = canvasH * 0.5f,
                    rotationDeg = layer.tileAngle + layer.rotation,
                    opacityFactor = 1f,
                    hueShift = 0f,
                    isTiled = true,
                    offsetX = drift % gapX,
                    offsetY = (drift * 0.45f) % gapY,
                    gapX = gapX,
                    gapY = gapY
                )
            }
        }
    }

    private fun shiftColorHue(color: Int, hueShift: Float): Int {
        if (hueShift == 0f) return color
        Color.colorToHSV(color, hslBuffer)
        if (hslBuffer[1] < 0.15f) {
            hslBuffer[1] = 0.85f
            hslBuffer[2] = 0.95f
        }
        hslBuffer[0] = (hslBuffer[0] + hueShift) % 360f
        return Color.HSVToColor(Color.alpha(color), hslBuffer)
    }

    private fun drawSingleWatermarkAtOrigin(
        canvas: Canvas,
        layer: WatermarkLayer,
        bounds: LayerBounds,
        frame: LayerFrameState,
        canvasH: Float,
        alphaInt: Int
    ) {
        val scale = canvasH / 720f
        val w = bounds.width
        val h = bounds.height

        if (layer.type == LayerType.IMAGE) {
            val bmp = layer.bitmap
            tempRect.set(-w * 0.5f, -h * 0.5f, w * 0.5f, h * 0.5f)
            if (bmp != null && !bmp.isRecycled) {
                canvas.save()
                if (layer.borderRadiusPct > 0f) {
                    val rad = min(w, h) * (layer.borderRadiusPct / 100f)
                    clipPath.reset()
                    clipPath.addRoundRect(tempRect, rad, rad, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                }
                bitmapPaint.alpha = alphaInt
                canvas.drawBitmap(bmp, null, tempRect, bitmapPaint)
                canvas.restore()
            } else {
                bgPaint.color = Color.argb((alphaInt * 0.85f).roundToInt(), 30, 41, 59)
                canvas.drawRoundRect(tempRect, 8f * scale, 8f * scale, bgPaint)
                fillPaint.color = Color.argb(alphaInt, 186, 230, 253)
                fillPaint.textSize = 14f * scale
                fillPaint.textAlign = Paint.Align.CENTER
                fillPaint.typeface = Typeface.DEFAULT_BOLD
                fillPaint.clearShadowLayer()
                canvas.drawText("请选择图片水印", 0f, 5f * scale, fillPaint)
            }
            return
        }

        if (layer.bgEnabled) {
            val bgAlpha = (alphaInt * 0.88f).roundToInt()
            bgPaint.color = Color.argb(bgAlpha, Color.red(layer.bgColor), Color.green(layer.bgColor), Color.blue(layer.bgColor))
            tempRect.set(-w * 0.5f, -h * 0.5f, w * 0.5f, h * 0.5f)
            canvas.drawRoundRect(tempRect, 10f * scale, 10f * scale, bgPaint)
        }

        val tf = resolveTypeface(layer)
        val baseFill = shiftColorHue(layer.color, frame.hueShift)
        fillPaint.typeface = tf
        fillPaint.textSize = bounds.fontSizePx
        fillPaint.textAlign = Paint.Align.CENTER
        fillPaint.color = Color.argb(alphaInt, Color.red(baseFill), Color.green(baseFill), Color.blue(baseFill))

        if (layer.shadowEnabled) {
            fillPaint.setShadowLayer(10f * scale, 0f, 3f * scale, Color.argb((alphaInt * 0.7f).roundToInt(), 0, 0, 0))
        } else {
            fillPaint.clearShadowLayer()
        }

        if (layer.strokeEnabled && layer.strokeWidth > 0f) {
            strokePaint.typeface = tf
            strokePaint.textSize = bounds.fontSizePx
            strokePaint.textAlign = Paint.Align.CENTER
            strokePaint.strokeWidth = layer.strokeWidth * scale
            strokePaint.color = Color.argb(
                alphaInt,
                Color.red(layer.strokeColor),
                Color.green(layer.strokeColor),
                Color.blue(layer.strokeColor)
            )
        }

        val fm = fillPaint.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) * 0.5f
        val totalH = bounds.lines.size * bounds.lineHeightPx
        val startY = -totalH * 0.5f + bounds.lineHeightPx * 0.5f + baselineOffset

        for (i in bounds.lines.indices) {
            val line = bounds.lines[i]
            val ly = startY + i * bounds.lineHeightPx
            if (layer.strokeEnabled && layer.strokeWidth > 0f) {
                canvas.drawText(line, 0f, ly, strokePaint)
            }
            canvas.drawText(line, 0f, ly, fillPaint)
        }
    }

    fun renderLayers(
        canvas: Canvas,
        layers: List<WatermarkLayer>,
        timeSec: Float,
        canvasW: Float,
        canvasH: Float,
        outGeometries: MutableMap<String, RenderedLayerGeometry>? = null
    ) {
        outGeometries?.clear()

        for (layer in layers) {
            if (!layer.visible) continue
            val bounds = measureLayer(layer, canvasW, canvasH)
            val frame = computeLayerFrame(layer, timeSec, canvasW, canvasH, bounds)
            val finalAlpha = (layer.opacity * frame.opacityFactor).coerceIn(0f, 1f)
            val alphaInt = (finalAlpha * 255f).roundToInt()

            if (alphaInt <= 1) {
                outGeometries?.put(
                    layer.id,
                    RenderedLayerGeometry(layer.id, frame.cx, frame.cy, bounds.width, bounds.height, frame.rotationDeg, frame.isTiled)
                )
                continue
            }

            if (frame.isTiled) {
                val diag = hypot(canvasW, canvasH)
                val cols = ceil(diag / frame.gapX).toInt() + 2
                val rows = ceil(diag / frame.gapY).toInt() + 2
                canvas.save()
                canvas.translate(canvasW * 0.5f, canvasH * 0.5f)
                canvas.rotate(frame.rotationDeg)
                for (r in -rows..rows) {
                    val stagger = if ((r and 1) == 1) frame.gapX * 0.5f else 0f
                    for (c in -cols..cols) {
                        val tx = c * frame.gapX + frame.offsetX + stagger
                        val ty = r * frame.gapY + frame.offsetY
                        canvas.save()
                        canvas.translate(tx, ty)
                        drawSingleWatermarkAtOrigin(canvas, layer, bounds, frame, canvasH, alphaInt)
                        canvas.restore()
                    }
                }
                canvas.restore()
            } else {
                canvas.save()
                canvas.translate(frame.cx, frame.cy)
                canvas.rotate(frame.rotationDeg)
                drawSingleWatermarkAtOrigin(canvas, layer, bounds, frame, canvasH, alphaInt)
                canvas.restore()
            }

            outGeometries?.put(
                layer.id,
                RenderedLayerGeometry(layer.id, frame.cx, frame.cy, bounds.width, bounds.height, frame.rotationDeg, frame.isTiled)
            )
        }
    }
}
