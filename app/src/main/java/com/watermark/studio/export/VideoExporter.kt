package com.watermark.studio.export

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.watermark.studio.model.ExportConfig
import com.watermark.studio.model.WatermarkLayer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class NativeExportOutput(
    val displayName: String,
    val sizeBytes: Long,
    val shareUri: Uri
)

@UnstableApi
class VideoExporter(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeTransformer: Transformer? = null
    private var progressRunnable: Runnable? = null
    private var tempOutFile: File? = null

    fun startExport(
        sourceUri: Uri,
        layers: List<WatermarkLayer>,
        config: ExportConfig,
        onProgress: (Int) -> Unit,
        onComplete: (NativeExportOutput) -> Unit,
        onError: (String) -> Unit
    ) {
        cancel()

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "watermarked_$stamp.mp4"
        val cacheFile = File(exportDir, fileName)
        if (cacheFile.exists()) cacheFile.delete()
        tempOutFile = cacheFile

        val snapshot = layers.map { it.snapshot() }
        val overlay = DynamicWatermarkCanvasOverlay(snapshot)
        val overlayEffect = OverlayEffect(ImmutableList.of<TextureOverlay>(overlay))

        val videoEffects = mutableListOf<androidx.media3.common.Effect>()
        if (config.targetHeight > 0) {
            videoEffects.add(Presentation.createForHeight(config.targetHeight))
        }
        videoEffects.add(overlayEffect)

        val effects = Effects(ImmutableList.of(), ImmutableList.copyOf(videoEffects))
        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(sourceUri))
            .setRemoveAudio(!config.includeAudio)
            .setEffects(effects)
            .build()

        val sequence = EditedMediaItemSequence(editedItem)
        val composition = Composition.Builder(sequence)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()

        val transformer = Transformer.Builder(context)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    stopPolling()
                    activeTransformer = null
                    Thread {
                        try {
                            val saved = saveMp4ToGallery(cacheFile, fileName)
                            mainHandler.post { onComplete(saved) }
                        } catch (e: Exception) {
                            mainHandler.post { onError(e.message ?: "保存视频到相册失败") }
                        }
                    }.start()
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    stopPolling()
                    activeTransformer = null
                    cacheFile.delete()
                    onError(exportException.localizedMessage ?: "硬件导出失败 (${exportException.errorCodeName})")
                }
            })
            .build()

        activeTransformer = transformer
        transformer.start(composition, cacheFile.absolutePath)

        val holder = ProgressHolder()
        val poller = object : Runnable {
            override fun run() {
                val t = activeTransformer ?: return
                val state = t.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress.coerceIn(0, 99))
                }
                mainHandler.postDelayed(this, 180L)
            }
        }
        progressRunnable = poller
        mainHandler.postDelayed(poller, 180L)
    }

    private fun saveMp4ToGallery(cacheFile: File, fileName: String): NativeExportOutput {
        val sizeBytes = cacheFile.length()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/WatermarkStudio")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法创建相册视频条目")
            resolver.openOutputStream(uri)?.use { out ->
                cacheFile.inputStream().use { input -> input.copyTo(out) }
            } ?: throw IllegalStateException("无法写入相册文件")

            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            cacheFile.delete()
            return NativeExportOutput(fileName, sizeBytes, uri)
        } else {
            val moviesDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
            val outDir = File(moviesDir, "WatermarkStudio").apply { mkdirs() }
            val destFile = File(outDir, fileName)
            cacheFile.copyTo(destFile, overwrite = true)
            cacheFile.delete()
            MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null)
            val shareUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
            return NativeExportOutput(fileName, sizeBytes, shareUri)
        }
    }

    private fun stopPolling() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    fun cancel() {
        stopPolling()
        try {
            activeTransformer?.cancel()
        } catch (_: Exception) {
        }
        activeTransformer = null
        tempOutFile?.delete()
        tempOutFile = null
    }
}
