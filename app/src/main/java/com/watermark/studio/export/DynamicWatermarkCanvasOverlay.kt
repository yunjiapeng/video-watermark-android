package com.watermark.studio.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import com.watermark.studio.engine.WatermarkRenderer
import com.watermark.studio.model.WatermarkLayer

/**
 * Media3 原生硬件叠加器：采用双缓冲乒乓 BitmapOverlay，确保动态水印逐帧刷新且无内存抖动
 */
@UnstableApi
class DynamicWatermarkCanvasOverlay(
    private val layersSnapshot: List<WatermarkLayer>
) : BitmapOverlay() {

    private val renderer = WatermarkRenderer()
    private var bmpA: Bitmap? = null
    private var bmpB: Bitmap? = null
    private var canvasA: Canvas? = null
    private var canvasB: Canvas? = null
    private var toggle = false
    private var targetW = 1280
    private var targetH = 720

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        val w = videoSize.width.coerceAtLeast(16)
        val h = videoSize.height.coerceAtLeast(16)
        if (w != targetW || h != targetH || bmpA == null) {
            recycleBuffers()
            targetW = w
            targetH = h
            allocateBuffers(w, h)
        }
    }

    private fun allocateBuffers(w: Int, h: Int) {
        val a = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmpA = a
        bmpB = b
        canvasA = Canvas(a)
        canvasB = Canvas(b)
    }

    private fun recycleBuffers() {
        bmpA?.let { if (!it.isRecycled) it.recycle() }
        bmpB?.let { if (!it.isRecycled) it.recycle() }
        bmpA = null
        bmpB = null
        canvasA = null
        canvasB = null
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        if (bmpA == null || bmpB == null || bmpA!!.isRecycled || bmpB!!.isRecycled) {
            allocateBuffers(targetW, targetH)
        }
        toggle = !toggle
        val activeBmp = if (toggle) bmpA!! else bmpB!!
        val activeCanvas = if (toggle) canvasA!! else canvasB!!

        // 清空上一帧缓冲避免拖尾残影
        activeCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val timeSec = presentationTimeUs / 1_000_000f
        renderer.renderLayers(
            canvas = activeCanvas,
            layers = layersSnapshot,
            timeSec = timeSec,
            canvasW = activeBmp.width.toFloat(),
            canvasH = activeBmp.height.toFloat(),
            outGeometries = null
        )
        return activeBmp
    }

    override fun release() {
        super.release()
        recycleBuffers()
    }
}
