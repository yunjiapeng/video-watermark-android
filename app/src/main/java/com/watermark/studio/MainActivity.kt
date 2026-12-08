package com.watermark.studio

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.watermark.studio.databinding.ActivityMainBinding
import com.watermark.studio.databinding.DialogExportBinding
import com.watermark.studio.databinding.ItemLayerBinding
import com.watermark.studio.export.VideoExporter
import com.watermark.studio.model.ExportConfig
import com.watermark.studio.model.LayerType
import com.watermark.studio.model.MotionMode
import com.watermark.studio.model.WatermarkLayer
import com.watermark.studio.model.WatermarkPresets
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@UnstableApi
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var exporter: VideoExporter
    private var exoPlayer: ExoPlayer? = null

    private val layers = mutableListOf<WatermarkLayer>()
    private var selectedLayerId: String? = null
    private var sourceVideoUri: Uri? = null
    private var isDemoMode: Boolean = true
    private var isDemoPlaying: Boolean = true
    private var demoTimeSec: Float = 0f
    private val demoDurationSec: Float = 10f
    private var isScrubbing: Boolean = false
    private var isSyncingUi: Boolean = false
    private var isExporting: Boolean = false

    private val customFontNames = mutableListOf("系统默认", "无衬线 (Sans)", "衬线 (Serif)", "等宽 (Mono)")
    private val customTypefaces = mutableListOf<Typeface?>(null, null, null, null)
    private lateinit var fontAdapter: ArrayAdapter<String>
    private lateinit var layerAdapter: LayerAdapter

    private val motionButtons = mutableMapOf<MotionMode, TextView>()
    private val swatchViews = mutableListOf<Pair<Int, View>>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastFrameMs: Long = System.currentTimeMillis()

    private val frameTickRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(0L, 100L)) / 1000f
            lastFrameMs = now

            if (!isExporting) {
                if (isDemoMode) {
                    if (isDemoPlaying && !isScrubbing) {
                        demoTimeSec = (demoTimeSec + dt) % demoDurationSec
                    }
                    binding.watermarkOverlay.currentTimeSec = demoTimeSec
                    if (!isScrubbing) {
                        binding.seekTimeline.progress = ((demoTimeSec / demoDurationSec) * 1000f).roundToInt()
                    }
                    binding.tvTimeCode.text = "${formatTime(demoTimeSec)} / ${formatTime(demoDurationSec)}"
                } else {
                    val player = exoPlayer
                    if (player != null) {
                        val posSec = player.currentPosition / 1000f
                        val durSec = (player.duration.coerceAtLeast(1000L)) / 1000f
                        binding.watermarkOverlay.currentTimeSec = posSec
                        if (!isScrubbing) {
                            binding.seekTimeline.progress = ((posSec / durSec) * 1000f).roundToInt().coerceIn(0, 1000)
                        }
                        binding.tvTimeCode.text = "${formatTime(posSec)} / ${formatTime(durSec)}"
                    }
                }
                binding.watermarkOverlay.invalidate()
            }

            mainHandler.postDelayed(this, 16L)
        }
    }

    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadVideoUri(uri)
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadImageWatermark(uri)
    }

    private val pickFontLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadCustomFont(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupSystemBarInsets()

        exporter = VideoExporter(this)
        initPlayer()
        initDefaultLayers()
        setupDynamicWidgets()
        setupTabsAndListeners()
        syncInspectorFromSelected()

        lastFrameMs = System.currentTimeMillis()
        mainHandler.post(frameTickRunnable)
    }

    private fun setupSystemBarInsets() {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false

        val baseTopPadL = binding.topBar.paddingLeft
        val baseTopPadT = binding.topBar.paddingTop
        val baseTopPadR = binding.topBar.paddingRight
        val baseTopPadB = binding.topBar.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(insets.left, 0, insets.right, 0)
            binding.topBar.setPadding(
                baseTopPadL,
                baseTopPadT + insets.top,
                baseTopPadR,
                baseTopPadB
            )
            binding.panelScroll.setPadding(
                binding.panelScroll.paddingLeft,
                binding.panelScroll.paddingTop,
                binding.panelScroll.paddingRight,
                insets.bottom
            )
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    private fun initPlayer() {
        exoPlayer = ExoPlayer.Builder(this).build().apply {
            repeatMode = Player.REPEAT_MODE_ALL
            addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        binding.watermarkOverlay.mediaWidth = videoSize.width
                        binding.watermarkOverlay.mediaHeight = videoSize.height
                        binding.tvMediaMeta.text = "视频 · ${videoSize.width}×${videoSize.height}"
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isDemoMode) {
                        binding.btnPlayPause.text = if (isPlaying) "⏸" else "▶"
                    }
                }
            })
        }
        binding.playerView.player = exoPlayer
    }

    private fun initDefaultLayers() {
        val defaultLayer = WatermarkPresets.createDefaultLayer()
        layers.add(defaultLayer)
        selectedLayerId = defaultLayer.id
        binding.watermarkOverlay.layers = layers
        binding.watermarkOverlay.selectedLayerId = selectedLayerId
    }

    private fun selectedLayer(): WatermarkLayer? = layers.firstOrNull { it.id == selectedLayerId }

    private fun setupDynamicWidgets() {
        // 图层列表
        layerAdapter = LayerAdapter()
        binding.rvLayers.layoutManager = LinearLayoutManager(this)
        binding.rvLayers.adapter = layerAdapter

        // 字体下拉
        fontAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, customFontNames).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spFontFamily.adapter = fontAdapter

        // 颜色色板
        val colors = intArrayOf(
            Color.WHITE,
            Color.parseColor("#38BDF8"),
            Color.parseColor("#F472B6"),
            Color.parseColor("#FBBF24"),
            Color.parseColor("#34D399"),
            Color.parseColor("#0F172A")
        )
        val density = resources.displayMetrics.density
        for (c in colors) {
            val dot = View(this).apply {
                val size = (28 * density).roundToInt()
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = (10 * density).roundToInt()
                }
                setBackgroundColor(c)
                setOnClickListener {
                    val l = selectedLayer() ?: return@setOnClickListener
                    l.color = c
                    updateSwatchHighlight(c)
                    binding.watermarkOverlay.invalidate()
                }
            }
            swatchViews.add(c to dot)
            binding.colorSwatchRow.addView(dot)
        }

        // 九宫格快捷对齐
        val alignCoords = arrayOf(
            floatArrayOf(0.12f, 0.14f) to "↖",
            floatArrayOf(0.50f, 0.14f) to "↑",
            floatArrayOf(0.88f, 0.14f) to "↗",
            floatArrayOf(0.12f, 0.50f) to "←",
            floatArrayOf(0.50f, 0.50f) to "•",
            floatArrayOf(0.88f, 0.50f) to "→",
            floatArrayOf(0.12f, 0.86f) to "↙",
            floatArrayOf(0.50f, 0.86f) to "↓",
            floatArrayOf(0.88f, 0.86f) to "↘"
        )
        for ((coords, label) in alignCoords) {
            val btn = TextView(this).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setBackgroundResource(R.drawable.bg_tab_selector)
                layoutParams = GridLayout.LayoutParams().apply {
                    width = (34 * density).roundToInt()
                    height = (32 * density).roundToInt()
                    setMargins(2, 2, 2, 2)
                }
                setOnClickListener {
                    val l = selectedLayer() ?: return@setOnClickListener
                    l.x = coords[0]
                    l.y = coords[1]
                    syncInspectorFromSelected()
                    binding.watermarkOverlay.invalidate()
                }
            }
            binding.alignGrid.addView(btn)
        }

        // 8 种动态出现方式网格按钮
        for (mode in MotionMode.entries) {
            val tv = TextView(this).apply {
                text = "${mode.label}\n${mode.desc}"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setBackgroundResource(R.drawable.bg_tab_selector)
                setPadding((10 * density).roundToInt(), (8 * density).roundToInt(), (10 * density).roundToInt(), (8 * density).roundToInt())
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(4, 4, 4, 4)
                }
                setOnClickListener {
                    val l = selectedLayer() ?: return@setOnClickListener
                    l.motion = mode
                    syncInspectorFromSelected()
                    layerAdapter.notifyDataSetChanged()
                    binding.watermarkOverlay.invalidate()
                }
            }
            motionButtons[mode] = tv
            binding.motionGrid.addView(tv)
        }
    }

    private fun setupTabsAndListeners() {
        // 顶栏导入与导出
        binding.btnImportVideo.setOnClickListener { pickVideoLauncher.launch("video/*") }
        binding.btnExportVideo.setOnClickListener { showExportDialog() }

        // 画布回调
        binding.watermarkOverlay.onLayerSelected = { id ->
            selectedLayerId = id
            layerAdapter.notifyDataSetChanged()
            syncInspectorFromSelected()
        }
        binding.watermarkOverlay.onLayerMutated = {
            syncInspectorFromSelected()
        }

        // 播控条
        binding.btnPlayPause.setOnClickListener {
            if (isDemoMode) {
                isDemoPlaying = !isDemoPlaying
                binding.btnPlayPause.text = if (isDemoPlaying) "⏸" else "▶"
            } else {
                exoPlayer?.let { p ->
                    if (p.isPlaying) p.pause() else p.play()
                }
            }
        }

        binding.seekTimeline.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ratio = progress / 1000f
                if (isDemoMode) {
                    demoTimeSec = ratio * demoDurationSec
                } else {
                    exoPlayer?.let { p ->
                        val targetMs = (p.duration.coerceAtLeast(1000L) * ratio).toLong()
                        p.seekTo(targetMs)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) { isScrubbing = true }
            override fun onStopTrackingTouch(seekBar: SeekBar?) { isScrubbing = false }
        })

        binding.btnToggleOverlay.isSelected = true
        binding.btnToggleOverlay.setOnClickListener {
            val next = !binding.watermarkOverlay.showOverlayBox
            binding.watermarkOverlay.showOverlayBox = next
            it.isSelected = next
            binding.watermarkOverlay.invalidate()
        }
        binding.btnToggleGrid.setOnClickListener {
            val next = !binding.watermarkOverlay.showGrid
            binding.watermarkOverlay.showGrid = next
            it.isSelected = next
            binding.watermarkOverlay.invalidate()
        }
        binding.btnSwitchDemo.setOnClickListener { switchToDemoMode() }

        // 4 分组 Tab 切换
        binding.tabLayers.setOnClickListener { selectTab(0) }
        binding.tabContent.setOnClickListener { selectTab(1) }
        binding.tabTransform.setOnClickListener { selectTab(2) }
        binding.tabMotion.setOnClickListener { selectTab(3) }
        selectTab(0)

        // 添加图层与预设
        binding.btnAddText.setOnClickListener {
            val nl = WatermarkPresets.createDefaultLayer().apply {
                name = "文字水印 ${layers.size + 1}"
            }
            layers.add(nl)
            selectedLayerId = nl.id
            binding.watermarkOverlay.selectedLayerId = nl.id
            layerAdapter.notifyDataSetChanged()
            syncInspectorFromSelected()
            selectTab(1)
        }
        binding.btnAddImage.setOnClickListener { pickImageLauncher.launch("image/*") }

        val presetMap = mapOf(
            binding.presetCorner to "corner",
            binding.presetBounce to "bounce",
            binding.presetMarquee to "marquee",
            binding.presetTile to "tile",
            binding.presetRandom to "random"
        )
        for ((view, key) in presetMap) {
            view.setOnClickListener {
                val target = selectedLayer() ?: WatermarkPresets.createDefaultLayer().also {
                    layers.add(it)
                    selectedLayerId = it.id
                    binding.watermarkOverlay.selectedLayerId = it.id
                }
                WatermarkPresets.applyPreset(target, key)
                layerAdapter.notifyDataSetChanged()
                syncInspectorFromSelected()
                binding.watermarkOverlay.invalidate()
            }
        }

        // 内容属性监听
        binding.btnImportFont.setOnClickListener { pickFontLauncher.launch("*/*") }
        binding.btnPickImage.setOnClickListener { pickImageLauncher.launch("image/*") }
        binding.etWatermarkText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (isSyncingUi) return
                val l = selectedLayer() ?: return
                l.text = s?.toString() ?: ""
                layerAdapter.notifyDataSetChanged()
                binding.watermarkOverlay.invalidate()
            }
        })

        binding.spFontFamily.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingUi) return
                val l = selectedLayer() ?: return
                l.fontIndex = position
                l.customTypeface = customTypefaces.getOrNull(position)
                binding.watermarkOverlay.invalidate()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.btnFontBold.setOnClickListener {
            val l = selectedLayer() ?: return@setOnClickListener
            l.bold = !l.bold
            syncInspectorFromSelected()
            binding.watermarkOverlay.invalidate()
        }
        binding.btnFontItalic.setOnClickListener {
            val l = selectedLayer() ?: return@setOnClickListener
            l.italic = !l.italic
            syncInspectorFromSelected()
            binding.watermarkOverlay.invalidate()
        }

        bindSeek(binding.seekFontSize) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.fontSize = (12 + p).toFloat()
            binding.tvFontSizeVal.text = "${l.fontSize.roundToInt()}px"
        }
        binding.cbStroke.setOnCheckedChangeListener { _, checked ->
            if (!isSyncingUi) selectedLayer()?.strokeEnabled = checked
            binding.watermarkOverlay.invalidate()
        }
        binding.cbShadow.setOnCheckedChangeListener { _, checked ->
            if (!isSyncingUi) selectedLayer()?.shadowEnabled = checked
            binding.watermarkOverlay.invalidate()
        }
        binding.cbBackground.setOnCheckedChangeListener { _, checked ->
            if (!isSyncingUi) selectedLayer()?.bgEnabled = checked
            binding.watermarkOverlay.invalidate()
        }

        bindSeek(binding.seekImageWidth) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.widthRatio = (3 + p) / 100f
            binding.tvImageWidthVal.text = "${(l.widthRatio * 100).roundToInt()}%"
        }
        bindSeek(binding.seekBorderRadius) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.borderRadiusPct = p.toFloat()
            binding.tvBorderRadiusVal.text = "${p}%"
        }

        // 位置与变换监听
        binding.btnResetTransform.setOnClickListener {
            val l = selectedLayer() ?: return@setOnClickListener
            l.x = 0.5f
            l.y = 0.5f
            l.rotation = 0f
            l.opacity = 0.90f
            syncInspectorFromSelected()
            binding.watermarkOverlay.invalidate()
        }
        bindSeek(binding.seekOpacity) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.opacity = (5 + p) / 100f
            binding.tvOpacityVal.text = "${(l.opacity * 100).roundToInt()}%"
            layerAdapter.notifyDataSetChanged()
        }
        bindSeek(binding.seekRotation) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.rotation = (p - 180).toFloat()
            binding.tvRotationVal.text = "${l.rotation.roundToInt()}°"
        }
        bindSeek(binding.seekPosX) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.x = p / 100f
            binding.tvPosXVal.text = "X 位置: ${p}%"
        }
        bindSeek(binding.seekPosY) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.y = p / 100f
            binding.tvPosYVal.text = "Y 位置: ${p}%"
        }

        // 动态模式与速度监听
        bindSeek(binding.seekSpeed) { p ->
            val l = selectedLayer() ?: return@bindSeek
            l.speed = (1 + p) / 10f
            binding.tvSpeedVal.text = String.format(Locale.US, "%.1fx", l.speed)
        }
        binding.cbDirectionFlip.setOnCheckedChangeListener { _, checked ->
            if (!isSyncingUi) selectedLayer()?.direction = if (checked) 1 else -1
        }
        binding.cbColorShift.setOnCheckedChangeListener { _, checked ->
            if (!isSyncingUi) selectedLayer()?.bounceColorShift = checked
        }
        binding.cbPulseOrFade.setOnCheckedChangeListener { _, checked ->
            if (!isSyncingUi) selectedLayer()?.pulseOrFade = checked
        }
        binding.btnReseed.setOnClickListener {
            val l = selectedLayer() ?: return@setOnClickListener
            l.seed = (100000..999999).random()
            Toast.makeText(this, "已切换随机路径参数", Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindSeek(seek: SeekBar, onChange: (Int) -> Unit) {
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (isSyncingUi || !fromUser) return
                onChange(progress)
                binding.watermarkOverlay.invalidate()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun selectTab(index: Int) {
        val tabs = arrayOf(binding.tabLayers, binding.tabContent, binding.tabTransform, binding.tabMotion)
        val panels = arrayOf(binding.panelLayers, binding.panelContent, binding.panelTransform, binding.panelMotion)
        for (i in tabs.indices) {
            tabs[i].isSelected = (i == index)
            tabs[i].setTextColor(
                ContextCompat.getColor(this, if (i == index) R.color.text_primary else R.color.text_secondary)
            )
            panels[i].visibility = if (i == index) View.VISIBLE else View.GONE
        }
        binding.panelScroll.scrollTo(0, 0)
    }

    private fun updateSwatchHighlight(activeColor: Int) {
        for ((color, view) in swatchViews) {
            view.scaleX = if (color == activeColor) 1.18f else 1.0f
            view.scaleY = if (color == activeColor) 1.18f else 1.0f
        }
    }

    private fun syncInspectorFromSelected() {
        val layer = selectedLayer() ?: return
        isSyncingUi = true
        try {
            val isText = layer.type == LayerType.TEXT
            binding.groupTextProps.visibility = if (isText) View.VISIBLE else View.GONE
            binding.groupImageProps.visibility = if (isText) View.GONE else View.VISIBLE

            if (isText) {
                if (binding.etWatermarkText.text.toString() != layer.text) {
                    binding.etWatermarkText.setText(layer.text)
                }
                binding.spFontFamily.setSelection(layer.fontIndex.coerceIn(0, customFontNames.lastIndex))
                binding.btnFontBold.isSelected = layer.bold
                binding.btnFontItalic.isSelected = layer.italic
                binding.seekFontSize.progress = (layer.fontSize.roundToInt() - 12).coerceIn(0, 188)
                binding.tvFontSizeVal.text = "${layer.fontSize.roundToInt()}px"
                updateSwatchHighlight(layer.color)
                binding.cbStroke.isChecked = layer.strokeEnabled
                binding.cbShadow.isChecked = layer.shadowEnabled
                binding.cbBackground.isChecked = layer.bgEnabled
            } else {
                binding.seekImageWidth.progress = ((layer.widthRatio * 100f).roundToInt() - 3).coerceIn(0, 85)
                binding.tvImageWidthVal.text = "${(layer.widthRatio * 100f).roundToInt()}%"
                binding.seekBorderRadius.progress = layer.borderRadiusPct.roundToInt().coerceIn(0, 50)
                binding.tvBorderRadiusVal.text = "${layer.borderRadiusPct.roundToInt()}%"
            }

            binding.seekOpacity.progress = ((layer.opacity * 100f).roundToInt() - 5).coerceIn(0, 95)
            binding.tvOpacityVal.text = "${(layer.opacity * 100f).roundToInt()}%"
            binding.seekRotation.progress = (layer.rotation.roundToInt() + 180).coerceIn(0, 360)
            binding.tvRotationVal.text = "${layer.rotation.roundToInt()}°"
            val px = (layer.x * 100f).roundToInt().coerceIn(0, 100)
            val py = (layer.y * 100f).roundToInt().coerceIn(0, 100)
            binding.seekPosX.progress = px
            binding.tvPosXVal.text = "X 位置: ${px}%"
            binding.seekPosY.progress = py
            binding.tvPosYVal.text = "Y 位置: ${py}%"

            for ((mode, tv) in motionButtons) {
                tv.isSelected = (mode == layer.motion)
            }
            binding.seekSpeed.progress = ((layer.speed * 10f).roundToInt() - 1).coerceIn(0, 49)
            binding.tvSpeedVal.text = String.format(Locale.US, "%.1fx", layer.speed)
            binding.cbDirectionFlip.isChecked = layer.direction >= 0
            binding.cbColorShift.isChecked = layer.bounceColorShift
            binding.cbPulseOrFade.isChecked = layer.pulseOrFade
        } finally {
            isSyncingUi = false
        }
    }

    private fun loadVideoUri(uri: Uri) {
        sourceVideoUri = uri
        isDemoMode = false
        binding.watermarkOverlay.demoMode = false
        binding.btnSwitchDemo.visibility = View.VISIBLE
        binding.tvStageHint.visibility = View.GONE
        exoPlayer?.apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
        Toast.makeText(this, "已导入视频", Toast.LENGTH_SHORT).show()
    }

    private fun switchToDemoMode() {
        sourceVideoUri = null
        isDemoMode = true
        isDemoPlaying = true
        demoTimeSec = 0f
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        binding.watermarkOverlay.demoMode = true
        binding.watermarkOverlay.mediaWidth = 1280
        binding.watermarkOverlay.mediaHeight = 720
        binding.btnSwitchDemo.visibility = View.GONE
        binding.tvStageHint.visibility = View.VISIBLE
        binding.tvMediaMeta.text = "演示 · 1280×720"
        binding.btnPlayPause.text = "⏸"
    }

    private fun loadImageWatermark(uri: Uri) {
        try {
            val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            if (bmp == null) {
                Toast.makeText(this, "图片解析失败", Toast.LENGTH_SHORT).show()
                return
            }
            val cur = selectedLayer()
            if (cur != null && cur.type == LayerType.IMAGE) {
                cur.bitmap = bmp
            } else {
                val imgLayer = WatermarkLayer(
                    name = "图片水印 ${layers.size + 1}",
                    type = LayerType.IMAGE,
                    bitmap = bmp,
                    motion = MotionMode.STATIC
                )
                layers.add(imgLayer)
                selectedLayerId = imgLayer.id
                binding.watermarkOverlay.selectedLayerId = imgLayer.id
            }
            layerAdapter.notifyDataSetChanged()
            syncInspectorFromSelected()
            selectTab(1)
            binding.watermarkOverlay.invalidate()
        } catch (e: Exception) {
            Toast.makeText(this, "导入图片出错: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadCustomFont(uri: Uri) {
        try {
            val tempFont = File(cacheDir, "custom_font_${System.currentTimeMillis()}.ttf")
            contentResolver.openInputStream(uri)?.use { input ->
                tempFont.outputStream().use { out -> input.copyTo(out) }
            }
            val tf = Typeface.createFromFile(tempFont)
            val label = "自定义字体 #${customFontNames.size - 3}"
            customFontNames.add(label)
            customTypefaces.add(tf)
            fontAdapter.notifyDataSetChanged()

            val idx = customFontNames.lastIndex
            selectedLayer()?.let {
                it.fontIndex = idx
                it.customTypeface = tf
            }
            syncInspectorFromSelected()
            binding.watermarkOverlay.invalidate()
            Toast.makeText(this, "已加载字体：$label", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "字体文件无效，请选择 TTF/OTF 字体", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showExportDialog() {
        val uri = sourceVideoUri
        if (isDemoMode || uri == null) {
            Toast.makeText(this, "请先点击右上角「导入视频」再导出 MP4", Toast.LENGTH_LONG).show()
            return
        }

        val dlgBinding = DialogExportBinding.inflate(LayoutInflater.from(this))
        val resLabels = arrayOf("720p (推荐 · 高清流畅)", "保持原视频尺寸", "1080p", "480p (极速省电)")
        val resHeights = intArrayOf(720, 0, 1080, 480)
        dlgBinding.spExportResolution.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, resLabels
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        val dialog = AlertDialog.Builder(this)
            .setView(dlgBinding.root)
            .setCancelable(false)
            .create()

        var shareTargetUri: Uri? = null

        dlgBinding.btnCancelExport.setOnClickListener {
            exporter.cancel()
            isExporting = false
            dialog.dismiss()
        }

        dlgBinding.btnShareExported.setOnClickListener {
            val outUri = shareTargetUri ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, outUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "分享或保存导出视频"))
        }

        dlgBinding.btnStartExport.setOnClickListener {
            exoPlayer?.pause()
            isExporting = true
            dlgBinding.exportConfigBox.visibility = View.GONE
            dlgBinding.exportProgressBox.visibility = View.VISIBLE
            dlgBinding.btnStartExport.visibility = View.GONE

            val targetH = resHeights[dlgBinding.spExportResolution.selectedItemPosition]
            val config = ExportConfig(targetHeight = targetH, includeAudio = dlgBinding.cbExportAudio.isChecked)

            exporter.startExport(
                sourceUri = uri,
                layers = layers,
                config = config,
                onProgress = { pct ->
                    dlgBinding.pbExport.progress = pct
                    dlgBinding.tvExportPct.text = "$pct%"
                },
                onComplete = { result ->
                    isExporting = false
                    shareTargetUri = result.shareUri
                    val mb = String.format(Locale.US, "%.2f MB", result.sizeBytes / (1024.0 * 1024.0))
                    dlgBinding.exportProgressBox.visibility = View.GONE
                    dlgBinding.exportDoneBox.visibility = View.VISIBLE
                    dlgBinding.tvExportResultInfo.text = "${result.displayName} · $mb"
                    dlgBinding.btnCancelExport.text = "完成"
                },
                onError = { errMsg ->
                    isExporting = false
                    Toast.makeText(this, errMsg, Toast.LENGTH_LONG).show()
                    dialog.dismiss()
                }
            )
        }

        dialog.show()
    }

    private fun formatTime(sec: Float): String {
        val s = sec.toInt().coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(frameTickRunnable)
        exporter.cancel()
        exoPlayer?.release()
        exoPlayer = null
    }

    inner class LayerAdapter : RecyclerView.Adapter<LayerAdapter.VH>() {
        inner class VH(val itemBinding: ItemLayerBinding) : RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemLayerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun getItemCount(): Int = layers.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val layer = layers[layers.size - 1 - position]
            val b = holder.itemBinding
            b.layerRoot.isSelected = (layer.id == selectedLayerId)
            b.tvLayerBadge.text = if (layer.type == LayerType.TEXT) "T" else "图"
            b.tvLayerName.text = if (layer.type == LayerType.TEXT) {
                layer.text.lineSequence().firstOrNull()?.ifEmpty { "空文字" } ?: "空文字"
            } else {
                layer.name
            }
            b.tvLayerSub.text = "${layer.motion.label} · ${(layer.opacity * 100).roundToInt()}%"
            b.btnLayerVis.text = if (layer.visible) "👁" else "🚫"

            b.layerRoot.setOnClickListener {
                selectedLayerId = layer.id
                binding.watermarkOverlay.selectedLayerId = layer.id
                notifyDataSetChanged()
                syncInspectorFromSelected()
                binding.watermarkOverlay.invalidate()
            }
            b.btnLayerVis.setOnClickListener {
                layer.visible = !layer.visible
                notifyDataSetChanged()
                binding.watermarkOverlay.invalidate()
            }
            b.btnLayerDup.setOnClickListener {
                val copy = layer.snapshot().copy(
                    id = java.util.UUID.randomUUID().toString(),
                    name = "${layer.name} 副本",
                    x = (layer.x + 0.04f).coerceAtMost(0.92f),
                    y = (layer.y + 0.04f).coerceAtMost(0.92f)
                )
                layers.add(copy)
                selectedLayerId = copy.id
                binding.watermarkOverlay.selectedLayerId = copy.id
                notifyDataSetChanged()
                syncInspectorFromSelected()
                binding.watermarkOverlay.invalidate()
            }
            b.btnLayerDel.setOnClickListener {
                layers.removeAll { it.id == layer.id }
                if (selectedLayerId == layer.id) {
                    selectedLayerId = layers.lastOrNull()?.id
                    binding.watermarkOverlay.selectedLayerId = selectedLayerId
                }
                notifyDataSetChanged()
                syncInspectorFromSelected()
                binding.watermarkOverlay.invalidate()
            }
        }
    }
}
