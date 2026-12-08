package com.watermark.studio.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.CanvasOverlay
import com.watermark.studio.engine.WatermarkRenderer
import com.watermark.studio.model.WatermarkLayer

/**
 * Media3 原生 OpenGL 纹理叠加器：在硬件管线内按帧时间戳绘制全部动态水印
 */
@UnstableApi
class DynamicWatermarkCanvasOverlay(
    private val layersSnapshot: List<WatermarkLayer>
) : CanvasOverlay(true) {

    private val renderer = WatermarkRenderer()

    override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
        // 必须清空上一帧透明画布，避免动态水印留下拖尾残影
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val timeSec = presentationTimeUs / 1_000_000f
        renderer.renderLayers(
            canvas = canvas,
            layers = layersSnapshot,
            timeSec = timeSec,
            canvasW = canvas.width.toFloat(),
            canvasH = canvas.height.toFloat(),
            outGeometries = null
        )
    }
}
