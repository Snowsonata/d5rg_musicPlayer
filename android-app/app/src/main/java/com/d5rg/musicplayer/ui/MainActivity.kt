package com.d5rg.musicplayer.ui

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.d5rg.musicplayer.BuildConfig
import com.d5rg.musicplayer.calibration.CalibrationStore
import com.d5rg.musicplayer.model.PianoScore
import com.d5rg.musicplayer.model.TouchEngineMode
import com.d5rg.musicplayer.network.OmrClient
import com.d5rg.musicplayer.overlay.FloatingPlayerService
import com.d5rg.musicplayer.parser.ScoreStorage
import com.d5rg.musicplayer.touch.PianoAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        private const val SHIZUKU_REQ_CODE = 2001
    }

    private lateinit var store: CalibrationStore

    private lateinit var engineBadgeTv: TextView
    private lateinit var engineSwitchBtn: Button
    private lateinit var shizukuPillTv: TextView
    private lateinit var a11yPillTv: TextView
    private lateinit var overlayPillTv: TextView
    private lateinit var omrUrlTv: TextView
    private lateinit var searchInput: EditText
    private lateinit var scoreCardsContainer: LinearLayout

    private var allScores: List<Pair<File, PianoScore>> = emptyList()
    private var selectedFile: File? = null
    private var searchQuery: String = ""

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { code, res ->
        if (code == SHIZUKU_REQ_CODE) {
            refreshStatus()
            val ok = res == PackageManager.PERMISSION_GRANTED
            Toast.makeText(this, if (ok) "Shizuku 授权成功！" else "Shizuku 授权被拒绝", Toast.LENGTH_SHORT).show()
        }
    }

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) handleImportUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = CalibrationStore(this)
        Shizuku.addRequestPermissionResultListener(shizukuPermListener)

        buildDarkGoldUi()
        refreshStatus()
        refreshLibrary()

        if (!store.isDisclaimerAccepted()) {
            showDisclaimerDialog()
        }
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshLibrary()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { handleImportUri(it) }
        }
    }

    private fun buildDarkGoldUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D0F16"))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(26), dp(18), dp(36))
        }

        // Top Header
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "第五人格钢琴助手"
            textSize = 22f
            setTextColor(Color.parseColor("#FFE3A3"))
        })
        titleCol.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME} · 36/21键真延音演奏 · 开源免费"
            textSize = 12f
            setTextColor(Color.parseColor("#8B95A8"))
        })
        val helpBtn = makeButton("新手向导", Color.parseColor("#242938")) { showOnboardingDialog() }
        headerRow.addView(titleCol)
        headerRow.addView(helpBtn)
        root.addView(headerRow)

        // Card 1: Engine & Permissions
        val engineCard = makeCard()
        val engTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        engineBadgeTv = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#FFE3A3"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        engineSwitchBtn = makeButton("切换引擎", Color.parseColor("#2B3245")) {
            val next = if (store.getTouchEngineMode() == TouchEngineMode.SHIZUKU) {
                TouchEngineMode.ACCESSIBILITY
            } else {
                TouchEngineMode.SHIZUKU
            }
            store.setTouchEngineMode(next)
            refreshStatus()
            Toast.makeText(this, "已切换为：${next.label}", Toast.LENGTH_SHORT).show()
        }
        engTop.addView(engineBadgeTv)
        engTop.addView(engineSwitchBtn)
        engineCard.addView(engTop)

        shizukuPillTv = TextView(this).apply { textSize = 12.5f; setPadding(0, dp(8), 0, dp(2)) }
        a11yPillTv = TextView(this).apply { textSize = 12.5f; setPadding(0, dp(2), 0, dp(2)) }
        overlayPillTv = TextView(this).apply { textSize = 12.5f; setPadding(0, dp(2), 0, dp(10)) }
        engineCard.addView(shizukuPillTv)
        engineCard.addView(a11yPillTv)
        engineCard.addView(overlayPillTv)

        val permRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        permRow.addView(makeButton("授权 Shizuku", Color.parseColor("#283044")) { requestShizuku() })
        permRow.addView(makeButton("开启无障碍", Color.parseColor("#283044")) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        permRow.addView(makeButton("开启悬浮窗", Color.parseColor("#283044")) { requestOverlay() })
        engineCard.addView(permRow)

        val launchBtn = makeButton("▶ 启动游戏悬浮窗（支持两点校准与实时调音）", Color.parseColor("#B58435")) {
            launchFloatingPlayer(selectedFile)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(12), 0, 0) }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            textSize = 14f
        }
        engineCard.addView(launchBtn)
        root.addView(engineCard)

        // Card 2: Score Import & PDF OMR Server
        val importCard = makeCard()
        importCard.addView(TextView(this).apply {
            text = "导入曲谱（离线直导 MIDI / MusicXML / JSON，或联网识别 PDF）"
            textSize = 13.5f
            setTextColor(Color.parseColor("#FFE3A3"))
            setPadding(0, 0, 0, dp(8))
        })
        val impRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        impRow.addView(makeButton("📂 选择文件", Color.parseColor("#2F5A84")) {
            filePicker.launch(arrayOf("*/*"))
        })
        impRow.addView(makeButton("🔗 链接/扫码导入", Color.parseColor("#2B4C59")) {
            showUrlImportDialog()
        })
        impRow.addView(makeButton("🌐 PDF服务设置", Color.parseColor("#283044")) {
            showOmrServerDialog()
        })
        importCard.addView(impRow)

        omrUrlTv = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#8B95A8"))
            setPadding(0, dp(8), 0, 0)
        }
        importCard.addView(omrUrlTv)
        root.addView(importCard)

        // Section 3: Song Library
        val libHeader = TextView(this).apply {
            text = "本地曲库（点击卡片选中，或直接点右侧「弹奏」）"
            textSize = 14f
            setTextColor(Color.parseColor("#FFE3A3"))
            setPadding(dp(4), dp(8), 0, dp(8))
        }
        root.addView(libHeader)

        searchInput = EditText(this).apply {
            hint = "搜索曲名..."
            setHintTextColor(Color.parseColor("#6D7689"))
            setTextColor(Color.WHITE)
            textSize = 13.5f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#171B26"))
                cornerRadius = dp(12).toFloat()
                setStroke(1, Color.parseColor("#2D3548"))
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    renderScoreCards()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        root.addView(searchInput)

        scoreCardsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        root.addView(scoreCardsContainer)

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun refreshStatus() {
        val mode = store.getTouchEngineMode()
        engineBadgeTv.text = "当前引擎：${mode.label}"

        val shizukuRunning = Shizuku.pingBinder()
        val shizukuGranted = shizukuRunning && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        shizukuPillTv.text = when {
            shizukuGranted -> "● Shizuku 10指底层引擎：已就绪 ✓"
            shizukuRunning -> "● Shizuku：已运行，请点下方「授权 Shizuku」"
            else -> "● Shizuku：未启动（可在 Shizuku App 无线调试启动）"
        }
        shizukuPillTv.setTextColor(if (shizukuGranted) Color.parseColor("#4ADE80") else Color.parseColor("#FBBF24"))

        val a11yOk = PianoAccessibilityService.isConnected()
        a11yPillTv.text = if (a11yOk) "● 无障碍备选引擎：已开启 ✓" else "● 无障碍备选引擎：未开启（免 Shizuku 模式需要）"
        a11yPillTv.setTextColor(if (a11yOk) Color.parseColor("#4ADE80") else Color.parseColor("#8B95A8"))

        val ovOk = Settings.canDrawOverlays(this)
        overlayPillTv.text = if (ovOk) "● 悬浮窗权限：已开启 ✓" else "● 悬浮窗权限：未开启（必须开启）"
        overlayPillTv.setTextColor(if (ovOk) Color.parseColor("#4ADE80") else Color.parseColor("#F87171"))

        val url = store.getOmrServerUrl()
        omrUrlTv.text = if (url.isBlank()) {
            "PDF 识谱服务：未配置（点「PDF服务设置」填入电脑局域网或云端地址即可直选 PDF）"
        } else {
            "PDF 识谱服务：$url"
        }
    }

    private fun refreshLibrary() {
        val files = ScoreStorage.listScoreFiles(this)
        val favs = store.getFavorites()
        allScores = files.mapNotNull { f ->
            runCatching { f to ScoreStorage.loadScore(f) }.getOrNull()
        }.sortedWith(compareByDescending<Pair<File, PianoScore>> { favs.contains(it.first.name) }
            .thenByDescending { it.first.lastModified() })

        if (selectedFile == null && allScores.isNotEmpty()) {
            selectedFile = allScores.first().first
        }
        renderScoreCards()
    }

    private fun renderScoreCards() {
        scoreCardsContainer.removeAllViews()
        val favs = store.getFavorites()
        val shown = if (searchQuery.isBlank()) allScores else {
            allScores.filter { it.second.title.contains(searchQuery, ignoreCase = true) }
        }
        if (shown.isEmpty()) {
            scoreCardsContainer.addView(TextView(this).apply {
                text = "暂无曲谱，点击上方「📂 选择文件」导入 .mid / .mxl / .pdf / .json 曲谱吧！"
                setTextColor(Color.parseColor("#8B95A8"))
                textSize = 13f
                setPadding(dp(8), dp(20), dp(8), dp(20))
            })
            return
        }

        for ((file, sc) in shown) {
            val isSelected = selectedFile?.absolutePath == file.absolutePath
            val isFav = favs.contains(file.name)

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(if (isSelected) Color.parseColor("#222838") else Color.parseColor("#171B26"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(
                        if (isSelected) dp(2) else 1,
                        if (isSelected) Color.parseColor("#E2C17A") else Color.parseColor("#293042")
                    )
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(8)) }
                setOnClickListener {
                    selectedFile = file
                    renderScoreCards()
                }
            }

            val favBtn = TextView(this).apply {
                text = if (isFav) "★" else "☆"
                textSize = 18f
                setTextColor(if (isFav) Color.parseColor("#FBBF24") else Color.parseColor("#64748B"))
                setPadding(0, 0, dp(10), 0)
                setOnClickListener {
                    store.toggleFavorite(file.name)
                    refreshLibrary()
                }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(this).apply {
                text = sc.title
                textSize = 14.5f
                setTextColor(Color.WHITE)
            })
            val durSec = sc.durationMs / 1000L
            val durStr = String.format("%02d:%02d", durSec / 60, durSec % 60)
            infoCol.addView(TextView(this).apply {
                text = "${sc.notes.size} 音 · ${sc.bpm.toInt()} BPM · $durStr · ${sc.sourceFormat}"
                textSize = 11.5f
                setTextColor(Color.parseColor("#8B95A8"))
            })

            val playBtn = makeButton("弹奏", Color.parseColor("#9C7028")) {
                selectedFile = file
                launchFloatingPlayer(file)
            }
            val delBtn = makeButton("删", Color.parseColor("#47222A")) {
                AlertDialog.Builder(this)
                    .setTitle("删除曲谱")
                    .setMessage("确定删除「${sc.title}」吗？")
                    .setPositiveButton("删除") { _, _ ->
                        file.delete()
                        if (selectedFile?.absolutePath == file.absolutePath) selectedFile = null
                        refreshLibrary()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }

            card.addView(favBtn)
            card.addView(infoCol)
            card.addView(playBtn)
            card.addView(delBtn)
            scoreCardsContainer.addView(card)
        }
    }

    private fun handleImportUri(uri: Uri) {
        val name = resolveDisplayName(uri) ?: "imported_score"
        if (name.lowercase().endsWith(".pdf")) {
            val serverUrl = store.getOmrServerUrl()
            if (serverUrl.isBlank()) {
                Toast.makeText(this, "识别 PDF 需要先配置 OMR 服务地址（局域网电脑或云端）", Toast.LENGTH_LONG).show()
                showOmrServerDialog()
                return
            }
            val progress = AlertDialog.Builder(this)
                .setTitle("正在识别五线谱 PDF...")
                .setMessage("正在上传「$name」至 $serverUrl 识别（双页钢琴谱约需 15~35 秒，请稍候）...")
                .setCancelable(false)
                .show()

            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = contentResolver.openInputStream(uri) ?: error("无法读取 PDF 文件")
                        stream.use {
                            val parsed = OmrClient.uploadPdfForRecognition(serverUrl, it, name)
                            ScoreStorage.saveScore(this@MainActivity, parsed)
                        }
                    }
                }
                progress.dismiss()
                res.onSuccess { (file, sc) ->
                    selectedFile = file
                    refreshLibrary()
                    Toast.makeText(this@MainActivity, "✓ PDF 识别成功：${sc.title}（${sc.notes.size} 音）", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("PDF 识别失败")
                        .setMessage(err.message ?: "未知错误")
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
            return
        }

        // Pure offline local parsing for .mid / .mxl / .musicxml / .xml / .json!
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = contentResolver.openInputStream(uri) ?: error("无法读取文件")
                    stream.use { ScoreStorage.importStreamOffline(this@MainActivity, it, name) }
                }
            }
            res.onSuccess { (file, sc) ->
                selectedFile = file
                refreshLibrary()
                Toast.makeText(this@MainActivity, "✓ 离线导入成功：${sc.title}（${sc.notes.size} 音）", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "导入失败: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showUrlImportDialog() {
        val input = EditText(this).apply {
            hint = "粘贴电脑工作台二维码链接，如 http://192.168.1.5:8765/api/download/xxxx"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        AlertDialog.Builder(this)
            .setTitle("链接 / 扫码结果导入曲谱")
            .setView(input)
            .setPositiveButton("下载导入") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val sc = OmrClient.downloadScoreFromUrl(url)
                            ScoreStorage.saveScore(this@MainActivity, sc)
                        }
                    }
                    res.onSuccess { (file, sc) ->
                        selectedFile = file
                        refreshLibrary()
                        Toast.makeText(this@MainActivity, "✓ 下载导入成功：${sc.title}", Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        Toast.makeText(this@MainActivity, "下载失败: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showOmrServerDialog() {
        val input = EditText(this).apply {
            hint = "例如 http://192.168.1.10:8765 或云端地址"
            setText(store.getOmrServerUrl())
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        AlertDialog.Builder(this)
            .setTitle("配置五线谱 PDF 识别服务地址")
            .setMessage("填入你在电脑启动的 omr-server 局域网地址，或云端 Docker/HuggingFace Space 地址，即可在手机上直接点选 PDF 识谱。")
            .setView(input)
            .setPositiveButton("保存并测试") { _, _ ->
                val url = input.text.toString().trim()
                store.setOmrServerUrl(url)
                refreshStatus()
                if (url.isNotBlank()) {
                    lifecycleScope.launch {
                        val h = withContext(Dispatchers.IO) { OmrClient.checkHealth(url) }
                        Toast.makeText(this@MainActivity, h.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDisclaimerDialog() {
        AlertDialog.Builder(this)
            .setTitle("使用声明与合规提示")
            .setMessage(
                "1. 本软件为完全免费开源的《第五人格》归宿自由演奏钢琴辅助工具。\n" +
                    "2. 本软件仅模拟屏幕触控，绝不读取游戏内存、不修改任何游戏文件、不含广告与收费项。\n" +
                    "3. 请仅在归宿自由演奏等纯娱乐场景使用，合理遵守游戏用户协议。"
            )
            .setCancelable(false)
            .setPositiveButton("我已知晓并同意") { _, _ -> store.setDisclaimerAccepted() }
            .show()
    }

    private fun showOnboardingDialog() {
        AlertDialog.Builder(this)
            .setTitle("新手 3 步快速上手")
            .setMessage(
                "【第 1 步 · 选择演奏引擎】\n" +
                    "• 推荐 Shizuku 引擎：安装 Shizuku 并通过无线调试启动，支持 10 指独立长按真延音。\n" +
                    "• 免折腾无障碍引擎：点「切换引擎」→「开启无障碍」即可 1 分钟开弹。\n" +
                    "  *若系统提示「受限制的设置」，请去手机「设置 → 应用 → 第五人格钢琴助手 → 右上角三点 → 允许受限制的设置」。\n\n" +
                    "【第 2 步 · 首次任意机型两点校准】\n" +
                    "进入游戏自由演奏界面 → 点悬浮窗「🎯 校准」→ 点「📍 两点定位」→ 依次点击左下角【低音 1̣】和右上角【高音 7̇】，全部 36 键即刻精准对齐！\n\n" +
                    "【第 3 步 · 导谱】\n" +
                    "• .mid / .mxl / .json 文件手机 100% 离线直接导入；\n" +
                    "• 五线谱 .pdf 可在电脑启动 omr-server 拖拽识别并扫码，或在手机配置服务地址后直选 PDF！"
            )
            .setPositiveButton("明白了", null)
            .show()
    }

    private fun requestShizuku() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "请先打开 Shizuku App 并启动服务（或切换为免 Shizuku 无障碍模式）", Toast.LENGTH_LONG).show()
            return
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Shizuku 已授权", Toast.LENGTH_SHORT).show()
            return
        }
        Shizuku.requestPermission(SHIZUKU_REQ_CODE)
    }

    private fun requestOverlay() {
        if (Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "悬浮窗权限已开启", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun launchFloatingPlayer(targetFile: File?) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先开启悬浮窗权限", Toast.LENGTH_SHORT).show()
            requestOverlay()
            return
        }
        val mode = store.getTouchEngineMode()
        if (mode == TouchEngineMode.SHIZUKU &&
            (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED)
        ) {
            Toast.makeText(this, "请先启动并授权 Shizuku，或点击「切换引擎」改用无障碍模式", Toast.LENGTH_LONG).show()
            return
        }
        if (mode == TouchEngineMode.ACCESSIBILITY && !PianoAccessibilityService.isConnected()) {
            Toast.makeText(this, "请先开启无障碍演奏引擎", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }

        val intent = Intent(this, FloatingPlayerService::class.java).apply {
            targetFile?.let { putExtra(FloatingPlayerService.EXTRA_SCORE_PATH, it.absolutePath) }
        }
        startForegroundService(intent)
        Toast.makeText(this, "悬浮窗已启动！请切回第五人格自由演奏界面", Toast.LENGTH_SHORT).show()
    }

    private fun resolveDisplayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
        }
        return uri.lastPathSegment
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#171B26"))
            cornerRadius = dp(14).toFloat()
            setStroke(1, Color.parseColor("#2A3144"))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, dp(12)) }
    }

    private fun makeButton(label: String, bgColor: Int, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(Color.WHITE)
        setPadding(dp(11), dp(7), dp(11), dp(7))
        minWidth = 0; minimumWidth = 0
        minHeight = 0; minimumHeight = 0
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(10).toFloat()
            setStroke(1, Color.argb(110, 226, 193, 122))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, dp(7), 0) }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
