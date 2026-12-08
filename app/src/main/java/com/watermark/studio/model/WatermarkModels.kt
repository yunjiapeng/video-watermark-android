package com.watermark.studio.model

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import java.util.UUID
import kotlin.random.Random

enum class LayerType {
    TEXT,
    IMAGE
}

enum class MotionMode(val label: String, val desc: String) {
    STATIC("静态固定", "固定位置或呼吸"),
    BOUNCE("边缘碰撞", "触边斜向反弹"),
    MARQUEE("横向跑马灯", "横幅循环滚动"),
    VERTICAL_MARQUEE("纵向滚动", "上下循环飘过"),
    RANDOM("随机闪现", "防 AI 擦除"),
    WAVE("波浪漂浮", "正弦曲线游走"),
    ORBIT("椭圆环绕", "围绕锚点公转"),
    TILE("全屏斜铺", "阵型滚动防盗")
}

data class WatermarkLayer(
    val id: String = UUID.randomUUID().toString(),
    var name: String = "文字水印",
    val type: LayerType = LayerType.TEXT,
    var visible: Boolean = true,
    var x: Float = 0.5f,
    var y: Float = 0.5f,
    var opacity: Float = 0.90f,
    var rotation: Float = 0f,

    // 文字属性
    var text: String = "❤Made By Love With YunYun❤",
    var fontSize: Float = 44f,
    var fontIndex: Int = 0,
    var customTypeface: Typeface? = null,
    var bold: Boolean = true,
    var italic: Boolean = false,
    var color: Int = Color.WHITE,
    var strokeEnabled: Boolean = true,
    var strokeColor: Int = Color.parseColor("#DB2777"),
    var strokeWidth: Float = 3f,
    var shadowEnabled: Boolean = true,
    var bgEnabled: Boolean = false,
    var bgColor: Int = Color.parseColor("#0F172A"),

    // 图片属性
    var bitmap: Bitmap? = null,
    var widthRatio: Float = 0.20f,
    var borderRadiusPct: Float = 0f,

    // 动态属性
    var motion: MotionMode = MotionMode.MARQUEE,
    var speed: Float = 1.0f,
    var direction: Int = -1,
    var bounceColorShift: Boolean = false,
    var pulseOrFade: Boolean = true,
    var waveAmplitude: Float = 0.14f,
    var orbitRadiusX: Float = 0.20f,
    var orbitRadiusY: Float = 0.16f,
    var tileGapX: Float = 0.34f,
    var tileGapY: Float = 0.28f,
    var tileAngle: Float = -28f,
    var seed: Int = Random.nextInt(100000, 999999)
) {
    fun snapshot(): WatermarkLayer = copy(
        bitmap = bitmap?.let {
            if (!it.isRecycled) it else null
        }
    )
}

data class ExportConfig(
    val targetHeight: Int = 720, // 0 表示保持原视频分辨率
    val includeAudio: Boolean = true
)

object WatermarkPresets {
    fun createDefaultLayer(): WatermarkLayer = WatermarkLayer(
        name = "默认跑马灯",
        type = LayerType.TEXT,
        text = "❤Made By Love With YunYun❤",
        x = 0.5f,
        y = 0.5f,
        opacity = 0.90f,
        fontSize = 44f,
        bold = true,
        color = Color.WHITE,
        strokeEnabled = true,
        strokeColor = Color.parseColor("#DB2777"),
        strokeWidth = 3f,
        shadowEnabled = true,
        motion = MotionMode.MARQUEE,
        speed = 1.0f,
        direction = -1
    )

    fun applyPreset(layer: WatermarkLayer, key: String) {
        when (key) {
            "corner" -> {
                layer.motion = MotionMode.STATIC
                layer.x = 0.85f
                layer.y = 0.88f
                layer.rotation = 0f
                layer.opacity = 0.82f
                layer.bgEnabled = true
                layer.strokeEnabled = false
                if (layer.type == LayerType.TEXT) layer.fontSize = 28f
            }
            "bounce" -> {
                layer.motion = MotionMode.BOUNCE
                layer.x = 0.4f
                layer.y = 0.45f
                layer.speed = 1.2f
                layer.rotation = 0f
                layer.bounceColorShift = true
            }
            "marquee" -> {
                layer.motion = MotionMode.MARQUEE
                layer.x = 0.5f
                layer.y = 0.5f
                layer.speed = 1.0f
                layer.direction = -1
                layer.rotation = 0f
            }
            "tile" -> {
                layer.motion = MotionMode.TILE
                layer.opacity = 0.25f
                layer.speed = 0.8f
                layer.tileAngle = -28f
                layer.bgEnabled = false
                layer.strokeEnabled = false
                if (layer.type == LayerType.TEXT) layer.fontSize = 34f
            }
            "random" -> {
                layer.motion = MotionMode.RANDOM
                layer.speed = 1.3f
                layer.opacity = 0.72f
                layer.pulseOrFade = true
                layer.rotation = -12f
            }
        }
    }
}
