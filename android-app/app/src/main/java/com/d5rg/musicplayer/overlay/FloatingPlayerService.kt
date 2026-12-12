package com.d5rg.musicplayer.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.d5rg.musicplayer.BuildConfig
import com.d5rg.musicplayer.ITouchInjectorService
import com.d5rg.musicplayer.TouchInjectorService
import com.d5rg.musicplayer.calibration.CalibrationProfile
import com.d5rg.musicplayer.calibration.CalibrationStore
import com.d5rg.musicplayer.model.CompiledScore
import com.d5rg.musicplayer.model.HandMode
import com.d5rg.musicplayer.model.KeyMode
import com.d5rg.musicplayer.model.PianoScore
import com.d5rg.musicplayer.model.PlaybackConfig
import com.d5rg.musicplayer.model.TouchEngineMode
import com.d5rg.musicplayer.parser.ScoreCompiler
import com.d5rg.musicplayer.parser.ScoreStorage
import com.d5rg.musicplayer.touch.PianoAccessibilityService
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Production floating overlay controller for Identity V Piano:
 *   - Collapsible mini floating ball (♪) <-> full dark-gold control deck
 *   - True Pause / Resume + Seekable Progress Bar + 3-2-1 Countdown + Loop
 *   - Real-time Quick-Tune Drawer (Transpose, Auto-Key, Sustain %, Hand Filter, Humanize, 36/21 Key)
 *   - Interactive Calibration Drawer (2-Point Tap Capture, Nudge, Scale, 1-Tap Scale Test 1-7)
 *   - Dual Touch Engine support (Shizuku 10-finger hardware MotionEvent OR Accessibility fallback)
 */
class FloatingPlayerService : Service() {

    companion object {
        const val EXTRA_SCORE_PATH = "extra_score_path"
        private const val CHANNEL_ID = "d5rg_piano_overlay_v1"
        private const val NOTIF_ID = 3001
    }

    private lateinit var wm: WindowManager
    private lateinit var store: CalibrationStore
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: LinearLayout? = null
    private var rootParams: WindowManager.LayoutParams? = null
    private var miniBallView: TextView? = null
    private var expandedDeck: LinearLayout? = null
    private var songDrawer: LinearLayout? = null
    private var songListContainer: LinearLayout? = null
    private var tuneDrawer: LinearLayout? = null
    private var calibDrawer: LinearLayout? = null

    private var calibrationView: InteractiveCalibrationView? = null
    private var calibrationParams: WindowManager.LayoutParams? = null

    private var titleTv: TextView? = null
    private var statusTv: TextView? = null
    private var timeTv: TextView? = null
    private var seekBar: SeekBar? = null
    private var playPauseBtn: Button? = null
    private var speedBtn: Button? = null
    private var countdownBtn: Button? = null
    private var loopBtn: Button? = null

    // Quick-tune labels
    private var transposeTv: TextView? = null
    private var sustainBtn: Button? = null
    private var handBtn: Button? = null
    private var humanizeBtn: Button? = null
    private var keyModeBtn: Button? = null

    private var injector: ITouchInjectorService? = null
    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, TouchInjectorService::class.java.name))
            .daemon(false)
            .processNameSuffix("touch_injector")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val shizukuConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            injector = ITouchInjectorService.Stub.asInterface(service)
            val uid = runCatching { injector?.uid ?: -1 }.getOrDefault(-1)
            mainHandler.post { updateStatus("Shizuku 已连接 (UID $uid) · 10指引擎就绪") }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            injector = null
            mainHandler.post { updateStatus("Shizuku 已断开") }
        }
    }

    private var scoreFiles: List<File> = emptyList()
    private var scoreIndex = 0
    private var currentScore: PianoScore? = null
    private var compiledScore: CompiledScore? = null

    private var calibration = CalibrationProfile.S25_PLUS_DEFAULT
    private var config = PlaybackConfig()
    private val speedPresets = floatArrayOf(0.65f, 0.80f, 0.90f, 1.00f, 1.10f, 1.25f, 1.40f)
    private var speedIdx = 3
    private val sustainPresets = floatArrayOf(0.70f, 0.85f, 0.94f, 1.00f)
    private var sustainIdx = 2

    private val isPlaying = AtomicBoolean(false)
    private val pauseRequested = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private var pausedAtMs = 0L
    private var playbackThread: Thread? = null
    private var isCollapsed = false

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        store = CalibrationStore(this)
        calibration = store.loadCalibration()
        config = config.copy(keyMode = calibration.keyMode)

        startForegroundCompat()
        if (store.getTouchEngineMode() == TouchEngineMode.SHIZUKU) {
            bindShizuku()
        }
        loadLibrary(null)
        attachOverlayPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val path = intent?.getStringExtra(EXTRA_SCORE_PATH)
        if (!path.isNullOrBlank()) {
            stopPlayback(resetPosition = true)
            loadLibrary(path)
        }
        if (store.getTouchEngineMode() == TouchEngineMode.SHIZUKU && injector == null) {
            bindShizuku()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopPlayback(resetPosition = false)
        runCatching { injector?.releaseAll() }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopPlayback(resetPosition = true)
        runCatching { injector?.releaseAll() }
        runCatching { Shizuku.unbindUserService(userServiceArgs, shizukuConn, true) }
        detachCalibrationOverlay()
        rootView?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "第五人格钢琴悬浮窗", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("第五人格钢琴助手运行中")
            .setContentText("点击悬浮球可随时控制演奏与校准")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        startForeground(NOTIF_ID, notif)
    }

    private fun bindShizuku() {
        if (!Shizuku.pingBinder()) {
            updateStatus("未检测到 Shizuku，请先启动或切至无障碍模式")
            return
        }
        runCatching { Shizuku.bindUserService(userServiceArgs, shizukuConn) }
            .onFailure { updateStatus("Shizuku 绑定失败: ${it.message}") }
    }

    private fun loadLibrary(preferredPath: String?) {
        val favs = store.getFavorites()
        scoreFiles = ScoreStorage.listScoreFiles(this)
            .sortedWith(compareByDescending<File> { favs.contains(it.name) }.thenBy { it.name.lowercase() })
        if (scoreFiles.isEmpty()) {
            currentScore = null
            compiledScore = null
            titleTv?.text = "暂无曲谱（请先在主界面导入）"
            refreshSongPickerRows()
            return
        }
        scoreIndex = if (preferredPath != null) {
            scoreFiles.indexOfFirst { it.absolutePath == preferredPath }.coerceAtLeast(0)
        } else {
            scoreIndex.coerceIn(0, scoreFiles.lastIndex)
        }
        loadScoreAt(scoreIndex)
        refreshSongPickerRows()
    }

    private fun loadScoreAt(index: Int) {
        if (scoreFiles.isEmpty()) return
        scoreIndex = ((index % scoreFiles.size) + scoreFiles.size) % scoreFiles.size
        val file = scoreFiles[scoreIndex]
        runCatching { ScoreStorage.loadScore(file) }
            .onSuccess { sc ->
                currentScore = sc
                pausedAtMs = 0L
                recompileScore()
                titleTv?.text = "♪ ${sc.title} (${scoreIndex + 1}/${scoreFiles.size})"
                refreshTuneLabels()
            }
            .onFailure { Toast.makeText(this, "读取曲谱失败: ${it.message}", Toast.LENGTH_SHORT).show() }
    }

    private fun recompileScore() {
        val sc = currentScore ?: return
        val c = ScoreCompiler.compile(sc, config, calibration)
        compiledScore = c
        mainHandler.post {
            seekBar?.max = c.durationMs.toInt().coerceAtLeast(1)
            seekBar?.progress = pausedAtMs.toInt().coerceIn(0, c.durationMs.toInt().coerceAtLeast(1))
            timeTv?.text = "${fmtMs(pausedAtMs)} / ${fmtMs(c.durationMs)}"
            val eng = if (store.getTouchEngineMode() == TouchEngineMode.SHIZUKU) {
                if (injector != null) "Shizuku" else "Shizuku未连"
            } else {
                if (PianoAccessibilityService.isConnected()) "无障碍" else "无障碍未开"
            }
            updateStatus("$eng · ${c.activeNoteCount}音 · 峰值${c.peakPolyphony}指 · 折叠${c.foldedNotes}")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOverlayPanel() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 36
            y = 36
        }
        rootParams = params

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 1. Collapsed Mini Floating Ball (♪)
        val ball = TextView(this).apply {
            text = "♪"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#FFE3A3"))
            width = dp(46)
            height = dp(46)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(225, 22, 26, 36))
                setStroke(dp(2), Color.parseColor("#D6B26E"))
            }
            visibility = View.GONE
        }
        attachDragAndClick(ball) { setCollapsed(false) }
        miniBallView = ball

        // 2. Expanded Control Deck
        val deck = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 18, 21, 30))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.argb(190, 214, 178, 110))
            }
        }

        // Header row (draggable)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleTv = TextView(this).apply {
            text = currentScore?.let { "♪ ${it.title}" } ?: "第五人格钢琴助手"
            setTextColor(Color.parseColor("#FFE3A3"))
            textSize = 12.5f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(dp(190), LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val collapseBtn = makeChip("—") { setCollapsed(true) }
        val closeBtn = makeChip("✕", Color.parseColor("#5C242A")) { stopSelf() }
        header.addView(titleTv)
        header.addView(collapseBtn)
        header.addView(closeBtn)
        attachDragAndClick(header) { toggleSongDrawer() }

        statusTv = TextView(this).apply {
            text = "就绪"
            setTextColor(Color.parseColor("#9BA5B8"))
            textSize = 10.5f
            setPadding(0, dp(3), 0, dp(5))
        }

        // Progress SeekBar row
        val progRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        seekBar = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(170), LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        pausedAtMs = progress.toLong()
                        timeTv?.text = "${fmtMs(pausedAtMs)} / ${fmtMs(compiledScore?.durationMs ?: 0L)}"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    if (isPlaying.get()) pausePlayback()
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        timeTv = TextView(this).apply {
            text = "00:00 / 00:00"
            setTextColor(Color.parseColor("#C7CEDB"))
            textSize = 10f
            setPadding(dp(6), 0, 0, 0)
        }
        progRow.addView(seekBar)
        progRow.addView(timeTv)

        // Primary Transport Controls
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playPauseBtn = makeChip("▶ 弹奏", Color.parseColor("#A3762C")) {
            if (isPlaying.get()) pausePlayback() else startPlayback()
        }
        val stopBtn = makeChip("⏹") { stopPlayback(resetPosition = true) }
        val songsBtn = makeChip("🎵 选曲", Color.parseColor("#2E4057")) { toggleSongDrawer() }
        speedBtn = makeChip("1.00x") {
            speedIdx = (speedIdx + 1) % speedPresets.size
            config = config.copy(speed = speedPresets[speedIdx])
            speedBtn?.text = String.format("%.2fx", config.speed)
            val wasPlaying = isPlaying.get()
            if (wasPlaying) pausePlayback()
            recompileScore()
        }
        val tuneToggle = makeChip("⚙ 调音") { toggleDrawer(tuneDrawer) }
        val calibToggle = makeChip("🎯 校准") { toggleCalibrationDrawer() }

        row1.addView(playPauseBtn)
        row1.addView(stopBtn)
        row1.addView(songsBtn)
        row1.addView(speedBtn)
        row1.addView(tuneToggle)
        row1.addView(calibToggle)

        // Drawer 0: In-Game Song Picker
        songDrawer = buildSongDrawer()
        // Drawer 1: Real-time Quick Tune
        tuneDrawer = buildTuneDrawer()
        // Drawer 2: Interactive Calibration
        calibDrawer = buildCalibDrawer()

        deck.addView(header)
        deck.addView(statusTv)
        deck.addView(progRow)
        deck.addView(row1)
        deck.addView(songDrawer)
        deck.addView(tuneDrawer)
        deck.addView(calibDrawer)

        expandedDeck = deck
        root.addView(ball)
        root.addView(deck)
        rootView = root
        wm.addView(root, params)

        recompileScore()
        refreshTuneLabels()
    }

    private fun buildSongDrawer(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        topBar.addView(TextView(this).apply {
            text = "选择演奏曲目（★收藏置顶）"
            textSize = 11f
            setTextColor(Color.parseColor("#FFE3A3"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBar.addView(makeChip("🔄 刷新") {
            val currPath = scoreFiles.getOrNull(scoreIndex)?.absolutePath
            loadLibrary(currPath)
            Toast.makeText(this, "已刷新曲库 (${scoreFiles.size} 首)", Toast.LENGTH_SHORT).show()
        })
        topBar.addView(makeChip("下一首 ⏭") {
            stopPlayback(resetPosition = true)
            loadScoreAt(scoreIndex + 1)
            refreshSongPickerRows()
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(175)
            )
            background = GradientDrawable().apply {
                setColor(Color.argb(180, 12, 14, 20))
                cornerRadius = dp(10).toFloat()
                setStroke(1, Color.parseColor("#2B3245"))
            }
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        songListContainer = listBox
        scroll.addView(listBox)

        box.addView(topBar)
        box.addView(scroll)
        refreshSongPickerRows()
        return box
    }

    private fun refreshSongPickerRows() {
        val container = songListContainer ?: return
        mainHandler.post {
            container.removeAllViews()
            if (scoreFiles.isEmpty()) {
                container.addView(TextView(this).apply {
                    text = "曲库为空，请先在主界面导入 .mid / .mxl / .pdf / .json"
                    textSize = 11f
                    setTextColor(Color.parseColor("#8B95A8"))
                    setPadding(dp(8), dp(14), dp(8), dp(14))
                })
                return@post
            }

            val favs = store.getFavorites()
            scoreFiles.forEachIndexed { idx, file ->
                val parsed = runCatching { ScoreStorage.loadScore(file) }.getOrNull()
                val title = parsed?.title ?: file.nameWithoutExtension
                val meta = if (parsed != null) {
                    "${parsed.notes.size}音 · ${fmtMs(parsed.durationMs)} · ${parsed.bpm.toInt()} BPM"
                } else {
                    file.name
                }
                val isCurrent = idx == scoreIndex
                val isFav = favs.contains(file.name)

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(7), dp(8), dp(7))
                    background = GradientDrawable().apply {
                        setColor(if (isCurrent) Color.parseColor("#2B3144") else Color.parseColor("#181C27"))
                        cornerRadius = dp(8).toFloat()
                        setStroke(
                            1,
                            if (isCurrent) Color.parseColor("#E2C17A") else Color.parseColor("#252B3B")
                        )
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, 0, dp(5)) }
                    setOnClickListener {
                        stopPlayback(resetPosition = true)
                        loadScoreAt(idx)
                        songDrawer?.visibility = View.GONE
                        refreshSongPickerRows()
                    }
                }

                val starTv = TextView(this).apply {
                    text = if (isFav) "★" else "☆"
                    textSize = 14f
                    setTextColor(if (isFav) Color.parseColor("#FBBF24") else Color.parseColor("#64748B"))
                    setPadding(0, 0, dp(8), 0)
                    setOnClickListener {
                        store.toggleFavorite(file.name)
                        val currPath = scoreFiles.getOrNull(scoreIndex)?.absolutePath
                        loadLibrary(currPath)
                    }
                }

                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(this).apply {
                    text = if (isCurrent) "▶ $title" else title
                    textSize = 12f
                    maxLines = 1
                    setTextColor(if (isCurrent) Color.parseColor("#FFE3A3") else Color.WHITE)
                })
                textCol.addView(TextView(this).apply {
                    text = meta
                    textSize = 10f
                    setTextColor(Color.parseColor("#8B95A8"))
                })

                row.addView(starTv)
                row.addView(textCol)
                container.addView(row)
            }
        }
    }

    private fun toggleSongDrawer() {
        val show = songDrawer?.visibility != View.VISIBLE
        songDrawer?.visibility = View.GONE
        tuneDrawer?.visibility = View.GONE
        calibDrawer?.visibility = View.GONE
        detachCalibrationOverlay()
        if (show) {
            val currPath = scoreFiles.getOrNull(scoreIndex)?.absolutePath
            loadLibrary(currPath)
            songDrawer?.visibility = View.VISIBLE
        }
    }

    private fun buildTuneDrawer(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        // Transpose row
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        transposeTv = TextView(this).apply {
            setTextColor(Color.parseColor("#FFE3A3"))
            textSize = 11f
            setPadding(0, 0, dp(6), 0)
        }
        val tDown = makeChip("-1") { updateTranspose(config.transpose - 1) }
        val tUp = makeChip("+1") { updateTranspose(config.transpose + 1) }
        val tAuto = makeChip("✨最佳调") {
            val sc = currentScore ?: return@makeChip
            val best = ScoreCompiler.recommendBestTranspose(sc.notes, config.keyMode)
            updateTranspose(best)
            Toast.makeText(this, "已切换最佳移调: ${if (best >= 0) "+$best" else "$best"} 半音", Toast.LENGTH_SHORT).show()
        }
        r1.addView(transposeTv)
        r1.addView(tDown)
        r1.addView(tUp)
        r1.addView(tAuto)

        // Sustain / Hand / Humanize / Countdown / Loop row
        val r2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        sustainBtn = makeChip("延音94%") {
            sustainIdx = (sustainIdx + 1) % sustainPresets.size
            config = config.copy(sustainScale = sustainPresets[sustainIdx])
            refreshTuneLabels(); recompileScore()
        }
        handBtn = makeChip("双手") {
            val next = HandMode.entries[(config.handMode.ordinal + 1) % HandMode.entries.size]
            config = config.copy(handMode = next)
            refreshTuneLabels(); recompileScore()
        }
        humanizeBtn = makeChip("拟人:关") {
            config = config.copy(humanizeLevel = (config.humanizeLevel + 1) % 3)
            refreshTuneLabels(); recompileScore()
        }
        countdownBtn = makeChip("倒计:0s") {
            config = config.copy(countdownSec = if (config.countdownSec == 0) 3 else 0)
            refreshTuneLabels()
        }
        loopBtn = makeChip("循环:关") {
            config = config.copy(loop = !config.loop)
            refreshTuneLabels()
        }
        r2.addView(sustainBtn)
        r2.addView(handBtn)
        r2.addView(humanizeBtn)
        r2.addView(countdownBtn)
        r2.addView(loopBtn)

        box.addView(r1)
        box.addView(r2)
        return box
    }

    private fun buildCalibDrawer(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val twoPtBtn = makeChip("📍两点定位", Color.parseColor("#2B5B84")) { startTwoPointCapture() }
        val testScaleBtn = makeChip("🎹测音阶", Color.parseColor("#2D6A4F")) { playTestScale() }
        keyModeBtn = makeChip(if (calibration.keyMode == KeyMode.KEYS_36) "36键" else "21键") {
            val next = if (calibration.keyMode == KeyMode.KEYS_36) KeyMode.KEYS_21 else KeyMode.KEYS_36
            calibration = calibration.copy(keyMode = next)
            config = config.copy(keyMode = next)
            store.saveCalibration(calibration)
            calibrationView?.profile = calibration
            refreshTuneLabels(); recompileScore()
        }
        val resetBtn = makeChip("重置") {
            calibration = store.resetCalibration()
            config = config.copy(keyMode = calibration.keyMode)
            calibrationView?.profile = calibration
            refreshTuneLabels(); recompileScore()
        }
        r1.addView(twoPtBtn)
        r1.addView(testScaleBtn)
        r1.addView(keyModeBtn)
        r1.addView(resetBtn)

        // Fine nudge & scale row
        val r2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        r2.addView(makeChip("←") { applyCalib(calibration.nudge(-0.004f, 0f)) })
        r2.addView(makeChip("→") { applyCalib(calibration.nudge(0.004f, 0f)) })
        r2.addView(makeChip("↑") { applyCalib(calibration.nudge(0f, -0.004f)) })
        r2.addView(makeChip("↓") { applyCalib(calibration.nudge(0f, 0.004f)) })
        r2.addView(makeChip("宽-") { applyCalib(calibration.scale(0.985f, 1f)) })
        r2.addView(makeChip("宽+") { applyCalib(calibration.scale(1.015f, 1f)) })
        r2.addView(makeChip("高-") { applyCalib(calibration.scale(1f, 0.985f)) })
        r2.addView(makeChip("高+") { applyCalib(calibration.scale(1f, 1.015f)) })

        box.addView(r1)
        box.addView(r2)
        return box
    }

    private fun applyCalib(next: CalibrationProfile) {
        calibration = next
        store.saveCalibration(next)
        calibrationView?.profile = next
        recompileScore()
    }

    private fun updateTranspose(newVal: Int) {
        val clamped = newVal.coerceIn(-12, 12)
        config = config.copy(transpose = clamped)
        refreshTuneLabels()
        recompileScore()
    }

    private fun refreshTuneLabels() {
        val tStr = if (config.transpose >= 0) "+${config.transpose}" else "${config.transpose}"
        transposeTv?.text = "移调: $tStr"
        sustainBtn?.text = "延音${(config.sustainScale * 100).toInt()}%"
        handBtn?.text = config.handMode.label
        humanizeBtn?.text = when (config.humanizeLevel) {
            1 -> "拟人:轻"
            2 -> "拟人:强"
            else -> "拟人:关"
        }
        countdownBtn?.text = "倒计:${config.countdownSec}s"
        loopBtn?.text = if (config.loop) "循环:开" else "循环:关"
        keyModeBtn?.text = if (calibration.keyMode == KeyMode.KEYS_36) "36键" else "21键"
    }

    private fun toggleDrawer(target: LinearLayout?) {
        if (target == null) return
        val show = target.visibility != View.VISIBLE
        songDrawer?.visibility = View.GONE
        tuneDrawer?.visibility = View.GONE
        calibDrawer?.visibility = View.GONE
        detachCalibrationOverlay()
        if (show) target.visibility = View.VISIBLE
    }

    private fun toggleCalibrationDrawer() {
        val show = calibDrawer?.visibility != View.VISIBLE
        songDrawer?.visibility = View.GONE
        tuneDrawer?.visibility = View.GONE
        calibDrawer?.visibility = if (show) View.VISIBLE else View.GONE
        if (show) attachCalibrationOverlay(capture = false) else detachCalibrationOverlay()
    }

    private fun startTwoPointCapture() {
        stopPlayback(resetPosition = false)
        attachCalibrationOverlay(capture = true)
        Toast.makeText(this, "请依次点击左下角【低音1】和右上角【高音7】", Toast.LENGTH_SHORT).show()
    }

    private fun attachCalibrationOverlay(capture: Boolean) {
        detachCalibrationOverlay()
        val view = InteractiveCalibrationView(this).apply {
            profile = calibration
            captureMode = capture
            onTwoPointsCaptured = { x1, y1, x2, y2 ->
                val updated = CalibrationProfile.fromTwoPoints(x1, y1, x2, y2, calibration)
                applyCalib(updated)
                attachCalibrationOverlay(capture = false)
                Toast.makeText(this@FloatingPlayerService, "✓ 两点校准完成并已保存！", Toast.LENGTH_SHORT).show()
            }
        }
        val flags = if (capture) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(view, lp)
        // Re-order control deck above calibration overlay
        rootView?.let { rv ->
            rootParams?.let { rp ->
                runCatching { wm.removeView(rv); wm.addView(rv, rp) }
            }
        }
        calibrationView = view
        calibrationParams = lp
    }

    private fun detachCalibrationOverlay() {
        calibrationView?.let { runCatching { wm.removeView(it) } }
        calibrationView = null
        calibrationParams = null
    }

    private fun setCollapsed(collapse: Boolean) {
        isCollapsed = collapse
        miniBallView?.visibility = if (collapse) View.VISIBLE else View.GONE
        expandedDeck?.visibility = if (collapse) View.GONE else View.VISIBLE
        if (collapse) detachCalibrationOverlay()
    }

    private fun getScreenBounds(): Pair<Float, Float> {
        val b = wm.maximumWindowMetrics.bounds
        return b.width().toFloat() to b.height().toFloat()
    }

    private fun playTestScale() {
        val (sw, sh) = getScreenBounds()
        val lookup = calibration.buildMidiLookup()
        val scaleMidis = intArrayOf(60, 62, 64, 65, 67, 69, 71) // C4..B4 (中音 1..7)
        val engine = store.getTouchEngineMode()

        Thread {
            if (engine == TouchEngineMode.SHIZUKU) {
                val svc = injector
                if (svc == null) {
                    mainHandler.post { Toast.makeText(this, "Shizuku 尚未连接", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                for (m in scaleMidis) {
                    val kp = lookup[m] ?: continue
                    svc.pointerDown(0, kp.nx * sw, kp.ny * sh)
                    Thread.sleep(190)
                    svc.pointerUp(0)
                    Thread.sleep(60)
                }
            } else {
                val a11y = PianoAccessibilityService.instance
                if (a11y == null) {
                    mainHandler.post { Toast.makeText(this, "请先开启无障碍演奏引擎", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                for (m in scaleMidis) {
                    val kp = lookup[m] ?: continue
                    a11y.tapPoint(kp.nx * sw, kp.ny * sh, 170L)
                    Thread.sleep(60)
                }
            }
        }.start()
    }

    private fun startPlayback() {
        val compiled = compiledScore
        if (compiled == null || compiled.events.isEmpty()) {
            Toast.makeText(this, "请先在主界面导入曲谱", Toast.LENGTH_SHORT).show()
            return
        }
        val engine = store.getTouchEngineMode()
        if (engine == TouchEngineMode.SHIZUKU && injector == null) {
            Toast.makeText(this, "Shizuku 未连接，正在尝试重连...", Toast.LENGTH_SHORT).show()
            bindShizuku()
            return
        }
        if (engine == TouchEngineMode.ACCESSIBILITY && !PianoAccessibilityService.isConnected()) {
            Toast.makeText(this, "请先在系统设置中开启「第五人格钢琴助手无障碍引擎」", Toast.LENGTH_LONG).show()
            return
        }
        if (isPlaying.getAndSet(true)) return
        stopRequested.set(false)
        pauseRequested.set(false)
        detachCalibrationOverlay()
        songDrawer?.visibility = View.GONE
        calibDrawer?.visibility = View.GONE

        if (pausedAtMs >= compiled.durationMs - 100L) pausedAtMs = 0L
        val resumeOffsetMs = pausedAtMs
        val (sw, sh) = getScreenBounds()

        mainHandler.post { playPauseBtn?.text = "⏸ 暂停" }

        playbackThread = Thread {
            try {
                // Optional 3-2-1 countdown on fresh start
                if (config.countdownSec > 0 && resumeOffsetMs == 0L) {
                    for (sec in config.countdownSec downTo 1) {
                        if (stopRequested.get() || pauseRequested.get()) return@Thread
                        mainHandler.post { updateStatus("准备弹奏... $sec") }
                        Thread.sleep(1000)
                    }
                } else {
                    Thread.sleep(220)
                }

                var loopStartOffset = resumeOffsetMs
                do {
                    if (engine == TouchEngineMode.SHIZUKU) {
                        playViaShizuku(compiled, loopStartOffset, sw, sh)
                    } else {
                        PianoAccessibilityService.instance?.playEvents(
                            compiled.events, loopStartOffset, sw, sh, stopRequested, pauseRequested
                        ) { ms ->
                            pausedAtMs = ms
                            mainHandler.post {
                                seekBar?.progress = ms.toInt()
                                timeTv?.text = "${fmtMs(ms)} / ${fmtMs(compiled.durationMs)}"
                            }
                        }
                    }
                    if (stopRequested.get() || pauseRequested.get()) break
                    pausedAtMs = 0L
                    loopStartOffset = 0L
                    if (config.loop) Thread.sleep(600)
                } while (config.loop && !stopRequested.get() && !pauseRequested.get())
            } catch (t: Throwable) {
                mainHandler.post { updateStatus("演奏异常: ${t.message}") }
            } finally {
                runCatching { injector?.releaseAll() }
                isPlaying.set(false)
                mainHandler.post {
                    playPauseBtn?.text = if (pauseRequested.get()) "▶ 继续" else "▶ 弹奏"
                    updateStatus(
                        when {
                            stopRequested.get() -> "已停止"
                            pauseRequested.get() -> "已暂停 (${fmtMs(pausedAtMs)})"
                            else -> "演奏完成 ✓"
                        }
                    )
                }
            }
        }.apply {
            name = "D5RGPlaybackThread"
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun playViaShizuku(compiled: CompiledScore, startFromMs: Long, sw: Float, sh: Float) {
        val svc = injector ?: return
        val originNs = System.nanoTime()
        var lastUiMs = -1L

        for (ev in compiled.events) {
            if (stopRequested.get() || pauseRequested.get()) break
            if (ev.tMs < startFromMs) continue

            val relMs = ev.tMs - startFromMs
            val targetNs = originNs + relMs * 1_000_000L
            while (!stopRequested.get() && !pauseRequested.get()) {
                val rem = targetNs - System.nanoTime()
                if (rem <= 0L) break
                if (rem > 3_000_000L) {
                    Thread.sleep((rem - 1_500_000L) / 1_000_000L)
                } else {
                    Thread.onSpinWait()
                }
            }
            if (stopRequested.get() || pauseRequested.get()) break

            if (ev.isDown) {
                svc.pointerDown(ev.pointerId, ev.nx * sw, ev.ny * sh)
            } else {
                svc.pointerUp(ev.pointerId)
            }
            pausedAtMs = ev.tMs

            if (ev.tMs - lastUiMs >= 200L) {
                lastUiMs = ev.tMs
                val cur = ev.tMs
                mainHandler.post {
                    seekBar?.progress = cur.toInt()
                    timeTv?.text = "${fmtMs(cur)} / ${fmtMs(compiled.durationMs)}"
                    updateStatus("演奏中 ${fmtMs(cur)} / ${fmtMs(compiled.durationMs)}")
                }
            }
        }
    }

    private fun pausePlayback() {
        pauseRequested.set(true)
        playbackThread?.interrupt()
        runCatching { injector?.releaseAll() }
    }

    private fun stopPlayback(resetPosition: Boolean) {
        stopRequested.set(true)
        pauseRequested.set(false)
        playbackThread?.interrupt()
        playbackThread = null
        runCatching { injector?.releaseAll() }
        isPlaying.set(false)
        if (resetPosition) {
            pausedAtMs = 0L
            mainHandler.post {
                seekBar?.progress = 0
                timeTv?.text = "00:00 / ${fmtMs(compiledScore?.durationMs ?: 0L)}"
                playPauseBtn?.text = "▶ 弹奏"
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragAndClick(view: View, onClick: (() -> Unit)?) {
        var initX = 0
        var initY = 0
        var downX = 0f
        var downY = 0f
        var moved = false
        view.setOnTouchListener { _, ev ->
            val p = rootParams ?: return@setOnTouchListener false
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = p.x; initY = p.y
                    downX = ev.rawX; downY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    p.x = initX + dx
                    p.y = initY + dy
                    rootView?.let { wm.updateViewLayout(it, p) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    private fun makeChip(label: String, bgColor: Int = Color.parseColor("#2A3042"), onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            minWidth = 0; minimumWidth = 0
            minHeight = 0; minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(9).toFloat()
                setStroke(1, Color.argb(120, 214, 178, 110))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, dp(5), 0) }
            setOnClickListener { onClick() }
        }
    }

    private fun updateStatus(msg: String) {
        statusTv?.text = msg
    }

    private fun fmtMs(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return String.format("%02d:%02d", sec / 60, sec % 60)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
