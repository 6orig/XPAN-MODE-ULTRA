package com.xpanmode.app

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.SurfaceControl
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Chế độ Video (mở từ danh sách chế độ của máy ảnh chính).
 *
 * Điểm đáng chú ý:
 *  • **Không kéo giãn hình**: khung xuất luôn đúng tỉ lệ vùng ảnh lấy từ cảm biến, vẽ trong viewport đồng tỉ lệ
 *    (tỉ lệ khung do người dùng chọn: 9:16, 1:1, 16:9, 2.39:1, 65:24 hoặc "tràn khung"), phần thừa tô đen.
 *    Khung xem trước khớp từng điểm ảnh với khung ghi (cùng tỉ lệ, cùng bộ lọc, cùng bù sáng).
 *  • **Horizon lock** dùng bộ lọc góc tự viết ([HorizonEngine]: gia tốc kế + con quay + từ kế) nên số LEVEL đúng,
 *    không trôi, không giật; có đường chân trời ảo, thước chia độ và nút cân bằng lại.
 *  • Ống kính: nhiều ống kính (siêu rộng / chính / tele) và zoom số mượt, bù sáng khi zoom.
 *  • 60fps, chống rung quang + điện tử, đèn pin, mic, đổi camera trước/sau.
 *  • Bộ lọc màu 20 kiểu áp thẳng vào video (kể cả hạt phim / quầng sáng), bảng Tone × Color, chuyển màu mượt.
 *  • Chế độ chuyên nghiệp: tốc độ màn trập / ISO, lấy nét tay, khoá AE/AF, phơi sáng EV.
 *  • Vạch kẻ bố cục, ngắm ngang/dọc, đếm ngược, ổn định khi quay dọc, tua nhanh timelapse, mở album.
 */
private class SessionOutput(val surface: Surface, val physicalId: String?)

@Suppress("DEPRECATION")
class VideoActivity : Activity(), TextureView.SurfaceTextureListener {

    private val ORANGE = 0xFFF47B20.toInt()
    private val INK = 0xFFE9E9EB.toInt()
    private val DIM = 0xFF8B888C.toInt()

    // ---------- khung hình ----------
    private lateinit var root: FrameLayout
    private lateinit var tv: TextureView
    private lateinit var holder: FrameLayout
    private lateinit var grid: GridOverlay
    private lateinit var reticle: ReticleView
    private lateinit var focusRing: FocusRingView
    private lateinit var level: LevelGauge
    private lateinit var header: VideoHeader
    private lateinit var timerTv: TextView
    private lateinit var recDot: View
    private lateinit var proPanel: LinearLayout
    private lateinit var shutterIso: IsoWheel
    private lateinit var shutterSpeed: IsoWheel
    private lateinit var isoWheel: IsoWheel
    private lateinit var focusWheel: IsoWheel
    private lateinit var dock: LinearLayout
    private lateinit var tileHorizon: VideoTile
    private lateinit var tileStab: VideoTile
    private lateinit var ring: View
    private lateinit var stopSq: View
    private lateinit var zoomTv: TextView
    private lateinit var zoomRow: LinearLayout
    private lateinit var quickRow: LinearLayout
    private lateinit var keyMic: RoundKey
    private lateinit var keyFlash: RoundKey
    private lateinit var keyFlip: RoundKey
    private lateinit var keyLock: RoundKey
    private lateinit var keyMore: RoundKey
    private lateinit var filterCard: X2dFilterCard
    private lateinit var filterPopup: X2dFilterPopup
    private lateinit var padCard: X2dPaletteCard
    private lateinit var albumThumb: ImageView
    private lateinit var sheet: VideoSheet
    private lateinit var galleryBtn: RoundKey

    // ---------- trạng thái ----------
    private val sp by lazy { getSharedPreferences("xpan_video", Context.MODE_PRIVATE) }
    private val sm by lazy { getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val engine = HorizonEngine()

    private var horizon = true
    private var stab = true
    @Volatile private var zoom = 1f
    private val MAX_ZOOM = 12f
    private var filterIdx = 0
    private var pal = PaletteSel()
    private var look: VideoLook.LookParams? = null

    /** tỉ lệ khung đang chọn (rộng/cao), 0 = tràn khung nhìn */
    private var aspectAr = 0f
    private var aspectName = "FULL"
    private var fps60 = false
    private var front = false
    @Volatile private var micOn = true
    private var gridMode = 1
    private var pro = false
    private var reticleOn = false
    private var timerSec = 0
    private var expoComp = true

    @Volatile private var exposureEv = 0
    @Volatile private var aeLock = false
    @Volatile private var afLock = false
    @Volatile private var manualFocus = 0f
    @Volatile private var shutterNs = 0L
    @Volatile private var isoIso = 0

    private var timerStart = 0L
    private var frames = 0
    private var fpsShown = 0

    // camera
    private var thread: HandlerThread? = null
    private var bg: Handler? = null
    private var chars: CameraCharacteristics? = null
    @Volatile private var device: CameraDevice? = null
    @Volatile private var session: CameraCaptureSession? = null
    @Volatile private var recorder: MediaRecorder? = null
    @Volatile private var recording = false
    @Volatile private var opening = false
    private var gl: VideoGl? = null
    private var builder: CaptureRequest.Builder? = null
    private var videoSizes: List<Size> = emptyList()
    private var videoSize = Size(1920, 1080)
    private var recStart = 0L
    private var tmpFile: File? = null
    private var askedPerm = false
    private var camId: String? = null

    // ống kính
    private class LensEntry(val id: String, val label: String, val eq: Float) {
        var standalone = false
    }
    private var lenses: List<LensEntry> = emptyList()
    private var lensIdx = 0
    private var savedVideoRes = 1920
    /** Cần dò lại danh sách ống kính khi mở camera kế tiếp (đổi camera trước/sau). */
    private var rebuildLenses = false
    /** Camera vật lý đang chọn (null = camera logic). */
    private var physicalId: String? = null

    private val saveExec = Executors.newSingleThreadExecutor()

    // ===========================================================================================
    //  Vòng đời
    // ===========================================================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        I18n.init(Prefs(this).lang)
        loadPrefs()
        look = VideoLook.params(filterIdx, 100, pal)
        buildUi()
        setContentView(root)
        refreshLabels()
        refreshFilterUi()
    }

    private fun loadPrefs() {
        horizon = sp.getBoolean("horizon", true)
        stab = sp.getBoolean("stab", true)
        zoom = sp.getFloat("zoom", 1f).coerceIn(1f, MAX_ZOOM)
        filterIdx = sp.getInt("vf", 0).coerceIn(0, XpanFilter.all.size - 1)
        pal = PaletteSel(sp.getInt("vf_tone", 0), sp.getInt("vf_color", 0))
        aspectAr = sp.getFloat("aspect_ar", 0f)
        aspectName = sp.getString("aspect_name", "FULL") ?: "FULL"
        fps60 = sp.getBoolean("fps60", false)
        gridMode = sp.getInt("grid", 1)
        timerSec = sp.getInt("timer", 0)
        pro = sp.getBoolean("pro", false)
        reticleOn = sp.getBoolean("reticle", false)
        micOn = sp.getBoolean("mic", true)
        expoComp = sp.getBoolean("expo_comp", true)
        manualFocus = sp.getFloat("focus_manual", 0f)
        savedVideoRes = sp.getInt("res_h", 1920)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ===========================================================================================
    //  Giao diện
    // ===========================================================================================
    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(0xFF080708.toInt())
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        header = VideoHeader(this)
        header.onClose = { finish() }
        header.onLens = { cycleLens() }
        header.onStab = { toggleStab() }
        header.onRes = { cycleRes() }
        header.onFps = { cycleFps() }
        col.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))

        // khung ngắm: TextureView + các lớp phủ, mọi thứ nằm trong holder nên khung luôn đúng tỉ lệ
        holder = FrameLayout(this)
        tv = TextureView(this)
        tv.surfaceTextureListener = this
        tv.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(18).toFloat())
            }
        }
        tv.clipToOutline = true
        holder.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        grid = GridOverlay(this)
        holder.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        reticle = ReticleView(this)
        reticle.visibility = if (reticleOn) View.VISIBLE else View.GONE
        holder.addView(reticle, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        focusRing = FocusRingView(this)
        holder.addView(focusRing, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // thước nghiêng (nâng cấp horizon lock) + camera trước
        level = LevelGauge(this)
        level.onZero = { zeroLevel() }
        val lpLevel = FrameLayout.LayoutParams(dp(252), dp(42), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        lpLevel.leftMargin = dp(10)
        lpLevel.rightMargin = dp(10)
        holder.addView(level, lpLevel)

        // đếm ngược khi chụp còn vài giây
        timerTv = TextView(this)
        timerTv.setTextColor(Color.WHITE)
        timerTv.textSize = 14f
        timerTv.typeface = Typeface.DEFAULT_BOLD
        timerTv.gravity = Gravity.CENTER
        timerTv.setPadding(dp(12), dp(4), dp(12), dp(4))
        val tbg = GradientDrawable()
        tbg.setColor(0xCCE53935.toInt())
        tbg.cornerRadius = dp(12).toFloat()
        timerTv.background = tbg
        timerTv.visibility = View.GONE
        holder.addView(timerTv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).also {
            it.topMargin = dp(10); it.rightMargin = dp(10)
        })

        // thẻ bộ lọc + danh sách + bảng Tone × Color (giống chế độ ảnh)
        filterCard = X2dFilterCard(this)
        filterCard.onToggle = { toggleFilterList() }
        holder.addView(filterCard, FrameLayout.LayoutParams(dp(138), dp(46), Gravity.TOP or Gravity.START).also {
            it.leftMargin = dp(10); it.topMargin = dp(10)
        })
        filterPopup = X2dFilterPopup(this)
        holder.addView(filterPopup, FrameLayout.LayoutParams(dp(196), dp(280), Gravity.TOP or Gravity.START).also {
            it.leftMargin = dp(10); it.topMargin = dp(62)
        })
        padCard = X2dPaletteCard(this)
        holder.addView(padCard, FrameLayout.LayoutParams(dp(120), dp(120), Gravity.TOP or Gravity.END).also {
            it.rightMargin = dp(10); it.topMargin = dp(8)
        })
        val items = XpanFilter.all.map { PaletteItem(it.name, filterCaption(it.name), filterAccent(it)) }
        for (pp in listOf(filterPopup.panel, padCard.panel)) {
            pp.setItems(items, items.size)
            pp.setState(filterIdx, pal.tone, pal.color, 100)
        }
        filterPopup.panel.onItem = { i -> selectFilter(i) }
        padCard.panel.onPad = { color, tone -> setPalette(PaletteSel(tone, color)) }

        // cử chỉ: chụm hai ngón = zoom, chạm = lấy nét / đo sáng, chạm hai lần = khoá AE, kéo một ngón = bù sáng
        val scaleDet = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                setZoom(zoom * d.scaleFactor)
                return true
            }
        })
        var downX = 0f
        var downY = 0f
        var downT = 0L
        var dragging = false
        var lastTap = 0L
        tv.setOnTouchListener { _, e ->
            scaleDet.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; downT = SystemClock.elapsedRealtime(); dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaleDet.isInProgress && abs(e.x - downX) + abs(e.y - downY) > dp(10)) dragging = true
                }
                MotionEvent.ACTION_UP -> {
                    val dt = SystemClock.elapsedRealtime() - downT
                    if (!dragging && !scaleDet.isInProgress && dt < 320 && e.x < tv.width * 0.82f && e.y > dp(52)) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastTap < 300) {
                            aeLock = !aeLock
                            toast(if (aeLock) tr("AE/AF locked") else tr("AE/AF unlocked"))
                            applyMetering(e.x / tv.width, e.y / tv.height)
                            keyLock.active = aeLock
                            lastTap = 0
                        } else {
                            lastTap = now
                            if (filterPopup.shown) closeFilterUi()
                            else {
                                focusRing.place(e.x, e.y, aeLock)
                                if (manualFocus > 0f) { manualFocus = 0f; focusWheel.index = 0 }
                                applyMetering(e.x / tv.width, e.y / tv.height)
                                uiHandler.postDelayed({ focusRing.place(e.x, e.y, aeLock) }, 900)
                            }
                        }
                    }
                }
            }
            true
        }
        holder.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val lpH = filterPopup.layoutParams as FrameLayout.LayoutParams
            val want = min(dp(300), (b - t) - dp(80)).coerceAtLeast(dp(120))
            if (lpH.height != want) { lpH.height = want; filterPopup.layoutParams = lpH }
        }

        col.addView(holder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).also {
            it.setMargins(dp(8), dp(2), dp(8), dp(2))
        })

        // ---- bảng chuyên nghiệp (tốc / ISO) chỉ hiện khi bật PRO
        proPanel = LinearLayout(this)
        proPanel.orientation = LinearLayout.HORIZONTAL
        proPanel.gravity = Gravity.CENTER
        shutterSpeed = IsoWheel(this).also { it.label = "SHUTTER" }
        shutterIso = IsoWheel(this).also { it.label = "EV" }
        isoWheel = IsoWheel(this).also { it.label = "ISO" }
        shutterSpeed.values = listOf("1/2000", "1/1000", "1/500", "1/250", "1/120", "1/60", "1/30", "1/15", "1/8", "1/4", "1/2", "1\"")
        shutterSpeed.index = 4
        isoWheel.values = listOf("50", "100", "200", "400", "800", "1600", "3200")
        isoWheel.index = 2
        shutterIso.values = listOf("-2", "-1", "0", "+1", "+2")
        shutterIso.index = 2
        focusWheel = IsoWheel(this).also { it.label = "FOCUS" }
        focusWheel.values = listOf("\u221E", "5m", "2m", "1m", "0.5m", "0.3m", "0.15m")
        focusWheel.index = 0
        focusWheel.onIndex = { i -> setManualFocus(i) }
        proPanel.addView(focusWheel, LinearLayout.LayoutParams(0, dp(86), 1f).also { it.setMargins(dp(4), dp(2), dp(4), dp(2)) })
        for (w in listOf(shutterSpeed, isoWheel, shutterIso)) {
            proPanel.addView(w, LinearLayout.LayoutParams(0, dp(86), 1f).also { it.setMargins(dp(4), dp(2), dp(4), dp(2)) })
        }
        shutterSpeed.onIndex = { i -> setShutter(i) }
        isoWheel.onIndex = { i -> setIso(i) }
        shutterIso.onIndex = { i ->
            exposureEv = i - 2
            bg?.post {
                gl?.userEv = exposureEv.toFloat()
                updateRepeating()
            }
        }
        proPanel.visibility = if (pro) View.VISIBLE else View.GONE
        col.addView(proPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(90)))

        // ---- thanh dưới cùng: hàng nút nhanh, 3 phần [Horizon] [nút chụp] [Stab], hàng zoom
        dock = LinearLayout(this)
        dock.orientation = LinearLayout.VERTICAL
        dock.setPadding(dp(12), dp(8), dp(12), dp(10))
        val pbg = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF1E1C1E.toInt(), 0xFF121112.toInt()))
        pbg.cornerRadii = floatArrayOf(
            dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f
        )
        dock.background = pbg

        quickRow = LinearLayout(this)
        quickRow.orientation = LinearLayout.HORIZONTAL
        quickRow.gravity = Gravity.CENTER_VERTICAL
        keyMic = RoundKey(this).also { it.glyph = "MIC"; it.active = micOn }
        keyFlash = RoundKey(this).also { it.glyph = "LIGHT" }
        keyFlip = RoundKey(this).also { it.glyph = "FLIP" }
        keyLock = RoundKey(this).also { it.glyph = "LOCK" }
        keyMore = RoundKey(this).also { it.glyph = "MORE" }
        galleryBtn = RoundKey(this).also { it.glyph = "ALBUM" }
        for ((i, k) in listOf(keyMic, keyFlash, keyFlip, keyLock, keyMore, galleryBtn).withIndex()) {
            quickRow.addView(k, LinearLayout.LayoutParams(0, dp(42), 1f).also { if (i < 5) it.rightMargin = dp(6) })
        }
        dock.addView(quickRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        // hàng chính: thẻ Horizon, nút chụp tròn, thẻ Stab
        val mainRow = LinearLayout(this)
        mainRow.orientation = LinearLayout.HORIZONTAL
        mainRow.gravity = Gravity.CENTER_VERTICAL
        tileHorizon = VideoTile(this).also {
            it.title = "HORIZON LOCK"
            it.onClick = { toggleHorizon() }
            it.onLong = { zeroLevel() }
        }
        tileStab = VideoTile(this).also {
            it.title = "STABILIZE"
            it.onClick = { toggleStab() }
        }
        val shutterBox = FrameLayout(this)
        shutterBox.isClickable = true
        val img = ImageView(this)
        try {
            img.setImageBitmap(android.graphics.BitmapFactory.decodeResource(resources, R.drawable.x2d_shutter))
        } catch (_: Throwable) {}
        img.scaleType = ImageView.ScaleType.FIT_CENTER
        img.isClickable = false
        shutterBox.addView(img, FrameLayout.LayoutParams(dp(94), dp(94), Gravity.CENTER))
        ring = View(this)
        val rg = GradientDrawable()
        rg.shape = GradientDrawable.OVAL
        rg.setColor(Color.TRANSPARENT)
        rg.setStroke(dp(4), ORANGE)
        ring.background = rg
        ring.visibility = View.GONE
        shutterBox.addView(ring, FrameLayout.LayoutParams(dp(94), dp(94), Gravity.CENTER))
        stopSq = View(this)
        val sg = GradientDrawable()
        sg.setColor(0xFFE53935.toInt())
        sg.cornerRadius = dp(6).toFloat()
        stopSq.background = sg
        stopSq.visibility = View.GONE
        shutterBox.addView(stopSq, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        shutterBox.setOnClickListener { onShutterClick() }
        shutterBox.setOnLongClickListener {
            if (!recording) toggleRecord()
            true
        }
        mainRow.addView(tileHorizon, LinearLayout.LayoutParams(0, dp(60), 1f).also { it.setMargins(dp(4), 0, dp(12), 0) })
        mainRow.addView(shutterBox, LinearLayout.LayoutParams(dp(100), dp(100)))
        mainRow.addView(tileStab, LinearLayout.LayoutParams(0, dp(60), 1f).also { it.setMargins(dp(12), 0, dp(4), 0) })
        dock.addView(mainRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(102)))

        // hàng zoom: các nấc + nhãn zoom hiện tại
        zoomRow = LinearLayout(this)
        zoomRow.orientation = LinearLayout.HORIZONTAL
        zoomRow.gravity = Gravity.CENTER_VERTICAL
        dock.addView(zoomRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30)).also {
            it.topMargin = dp(2)
        })
        col.addView(dock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // chấm đỏ báo đang ghi (nháy)
        recDot = View(this)
        val dg = GradientDrawable()
        dg.shape = GradientDrawable.OVAL
        dg.setColor(0xFFE53935.toInt())
        recDot.background = dg
        recDot.visibility = View.GONE
        holder.addView(recDot, FrameLayout.LayoutParams(dp(10), dp(10), Gravity.TOP or Gravity.CENTER_HORIZONTAL).also {
            it.topMargin = dp(12)
        })

        setupKeys()
        sheet = VideoSheet(this)
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        updateZoomRow()
    }

    private fun setupKeys() {
        keyMic.onClick = {
            micOn = !micOn
            keyMic.active = micOn
            sp.edit().putBoolean("mic", micOn).apply()
            toast(if (micOn) tr("Microphone on") else tr("Microphone muted"))
            bg?.post { updateRepeating() }
        }
        keyFlash.onClick = { toggleTorch() }
        keyFlip.onClick = flip@{
            if (recording) { toast(tr("Stop recording first")); return@flip }
            front = !front
            rebuildLenses = true
            physicalId = null
            bg?.post { closeCamera(); openCameraNow() }
        }
        keyLock.onClick = {
            aeLock = !aeLock
            afLock = aeLock
            keyLock.active = aeLock
            bg?.post { updateRepeating() }
            toast(if (aeLock) tr("AE/AF locked") else tr("AE/AF unlocked"))
        }
        keyMore.onClick = { openMoreSheet() }
        galleryBtn.onClick = { openAlbum() }
        zoomTv.setOnClickListener { setZoom(if (zoom > 1.02f) 1f else 2f) }
    }

    // ===========================================================================================
    //  Nhãn / trạng thái
    // ===========================================================================================
    private fun refreshLabels() {
        tileHorizon.value = if (horizon) "ON" else "OFF"
        tileHorizon.active = horizon
        tileStab.value = if (stab) (if (stabSupported()) "ON" else "ON \u00B7 OIS") else "OFF"
        tileStab.active = stab
        header.stab.value = "STAB"
        header.stab.active = stab
        header.res.value = resLabel()
        header.fps.value = if (fps60) "60" else "30"
        header.fps.active = fps60
        header.lens.value = lenses.getOrNull(lensIdx)?.label ?: "1\u00D7"
        level.horizonOn = horizon
        if (::level.isInitialized) level.visibility = if (horizon) View.VISIBLE else View.GONE
        grid.mode = gridMode
        grid.horizon = horizon && !pro
        reticle.visibility = if (reticleOn) View.VISIBLE else View.GONE
        proPanel.visibility = if (pro) View.VISIBLE else View.GONE
        keyFlash.active = torchOn
        keyMic.active = micOn
        keyLock.active = aeLock
        timerTv.visibility = if (recording) View.VISIBLE else View.GONE
        zoomTv.text = String.format(Locale.US, "%.1f\u00D7", zoom)
        zoomTv.setTextColor(if (zoom > 1.05f) ORANGE else Color.WHITE)
        grid.invalidate()
        level.invalidate()
        updateZoomRow()
    }

    private fun updateZoomRow() {
        if (!::zoomRow.isInitialized) return
        zoomRow.removeAllViews()
        val steps = when {
            lenses.size >= 3 -> listOf(0.6f, 1f, 2f, 3f)
            else -> listOf(1f, 2f, 3f, 5f)
        }
        for (s in steps) {
            val b = TextView(this)
            b.text = if (s < 1f) String.format(Locale.US, "%.1f\u00D7", s) else "${s.roundToInt()}\u00D7"
            b.textSize = 11f
            b.typeface = Typeface.DEFAULT_BOLD
            b.gravity = Gravity.CENTER
            b.setTextColor(if (abs(zoom - s) < 0.06f) ORANGE else INK)
            val bg = GradientDrawable()
            bg.cornerRadius = dp(9).toFloat()
            bg.setColor(if (abs(zoom - s) < 0.06f) 0x33F47B20 else 0x1FFFFFFF)
            b.background = bg
            b.setOnClickListener { setZoom(s) }
            zoomRow.addView(b, LinearLayout.LayoutParams(0, dp(26), 1f).also { it.rightMargin = dp(6) })
        }
        val cur = TextView(this)
        cur.text = String.format(Locale.US, "%.1f\u00D7", zoom)
        cur.textSize = 11f
        cur.typeface = Typeface.DEFAULT_BOLD
        cur.gravity = Gravity.CENTER
        cur.setTextColor(if (zoom > 1.05f) ORANGE else Color.WHITE)
        val cbg = GradientDrawable()
        cbg.cornerRadius = dp(10).toFloat()
        cbg.setColor(0xFF242225.toInt())
        cbg.setStroke(dp(1), 0x44FFFFFF)
        cur.background = cbg
        cur.setOnClickListener { setZoom(if (zoom > 1.05f) 1f else 2f) }
        zoomRow.addView(cur, LinearLayout.LayoutParams(dp(66), dp(26)))
    }

    private fun resLabel(): String = when {
        videoSize.height >= 2160 -> "4K"
        videoSize.height >= 1080 -> "1080P"
        videoSize.height >= 720 -> "720P"
        else -> "${videoSize.height}P"
    }

    private fun toast(m: String) {
        runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() }
    }

    // ===========================================================================================
    //  Bộ lọc
    // ===========================================================================================
    private fun refreshFilterUi() {
        val f = XpanFilter.all[filterIdx]
        filterCard.setItem(f.name, filterCaption(f.name), filterAccent(f))
        for (pp in listOf(filterPopup.panel, padCard.panel)) pp.setState(filterIdx, pal.tone, pal.color, 100)
    }

    private fun applyLook(animate: Boolean = true) {
        val m = VideoLook.params(filterIdx, 100, pal)
        look = m
        bg?.post { gl?.setLook(m, animate) }
        sp.edit().putInt("vf", filterIdx).putInt("vf_tone", pal.tone).putInt("vf_color", pal.color).apply()
    }

    private fun selectFilter(i: Int) {
        filterIdx = i.coerceIn(0, XpanFilter.all.size - 1)
        pal = PaletteSel()
        applyLook(true)
        refreshFilterUi()
        window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun setPalette(p: PaletteSel) {
        pal = p
        applyLook(true)
    }

    private fun toggleFilterList() { if (filterPopup.shown) closeFilterUi() else openFilterUi() }

    private fun openFilterUi() {
        filterCard.open = true
        filterPopup.show()
        padCard.show()
    }

    private fun closeFilterUi() {
        if (!filterPopup.shown) return
        filterCard.open = false
        filterPopup.hide()
        padCard.hide()
    }

    // ===========================================================================================
    //  Bật / tắt nhanh
    // ===========================================================================================
    private fun toggleHorizon() {
        horizon = !horizon
        sp.edit().putBoolean("horizon", horizon).apply()
        refreshLabels()
    }

    private fun zeroLevel() {
        engine.zero()
        sp.edit().putFloat("level_zero", 0f).apply()
        toast(tr("Level set to 0°"))
        window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun toggleStab() {
        stab = !stab
        sp.edit().putBoolean("stab", stab).apply()
        refreshLabels()
        if (stab && !stabSupported()) toast(tr("This camera has no stabilization"))
        bg?.post { updateRepeating() }
    }

    private fun cycleFps() {
        fps60 = !fps60
        sp.edit().putBoolean("fps60", fps60).apply()
        refreshLabels()
        bg?.post { applyFps() }
    }

    private fun cycleRes() {
        if (recording) { toast(tr("Stop recording first")); return }
        if (videoSizes.size < 2) return
        val i = videoSizes.indexOf(videoSize)
        videoSize = videoSizes[(i + 1) % videoSizes.size]
        sp.edit().putInt("res_h", videoSize.height).apply()
        refreshLabels()
        bg?.post { closeCamera(); openCameraNow() }
    }

    private fun cycleLens() {
        if (recording) { toast(tr("Stop recording first")); return }
        if (lenses.isEmpty()) { toast(tr("No other lens")); return }
        lensIdx = (lensIdx + 1) % lenses.size
        val l = lenses[lensIdx]
        zoom = 1f
        sp.edit().putFloat("zoom", 1f).putString("lens", l.id).apply()
        refreshLabels()
        bg?.post {
            closeCamera()
            if (l.standalone) {
                // ống kính hiện trong cameraIdList: mở thẳng
                camId = l.id
                rebuildLenses = true
            } else {
                // ống kính vật lý nằm trong camera logic: mở camera logic và ép luồng qua ống đó
                physicalId = if (physicalId == l.id) null else l.id
            }
            openCameraNow()
        }
        toast(tr("Lens {0}", l.label))
    }

    private var torchOn = false
    private fun toggleTorch() {
        val has = chars?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        if (!has) { toast(tr("No flash on this camera")); return }
        torchOn = !torchOn
        keyFlash.active = torchOn
        bg?.post { updateRepeating() }
    }

    // ===========================================================================================
    //  Phơi sáng / lấy nét thủ công
    // ===========================================================================================
    private fun setShutter(i: Int) {
        val ns = listOf(500_000L, 1_000_000L, 2_000_000L, 4_000_000L, 8_333_333L, 16_666_666L,
            33_333_333L, 66_666_666L, 125_000_000L, 250_000_000L, 500_000_000L, 1_000_000_000L)[i.coerceIn(0, 11)]
        shutterNs = ns
        bg?.post { updateRepeating() }
    }

    /** Lấy nét tay: Infinity = 0 diop, 0.15m = 6.67 diop. */
    private fun setManualFocus(i: Int) {
        val diopters = listOf(0f, 0.2f, 0.5f, 1f, 2f, 3.33f, 6.67f)[i.coerceIn(0, 6)]
        manualFocus = diopters
        sp.edit().putFloat("focus_manual", manualFocus).apply()
        bg?.post { updateRepeating() }
    }

    private fun setIso(i: Int) {
        val iso = listOf(50, 100, 200, 400, 800, 1600, 3200)[i.coerceIn(0, 6)]
        isoIso = iso
        bg?.post { updateRepeating() }
    }

    private fun applyMetering(nx: Float, ny: Float) {
        // chuyển toạ độ màn hình sang toạ độ cảm biến (0..1)
        bg?.post {
            val b = builder ?: return@post
            val c = chars ?: return@post
            try {
                val ax = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)!!
                val w = ax.width(); val h = ax.height()
                val size = dp(80)
                val mx = (nx.coerceIn(0.1f, 0.9f) * w).toInt()
                val my = (ny.coerceIn(0.1f, 0.9f) * h).toInt()
                b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(
                    android.hardware.camera2.params.MeteringRectangle(mx - size / 2, my - size / 2, size, size, 1000)
                ))
                if (!afLock) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(
                    android.hardware.camera2.params.MeteringRectangle(mx - size / 2, my - size / 2, size, size, 1000)
                ))
            } catch (_: Throwable) {}
        }
    }

    // ===========================================================================================
    //  Ghi hình
    // ===========================================================================================
    private fun onShutterClick() {
        if (recording) { stopRecording(); return }
        if (device == null || gl == null) { toast(tr("Camera not ready")); return }
        if (timerSec > 0) countdownAndStart() else startRecording()
    }

    private fun countdownAndStart() {
        var left = timerSec
        val r = object : Runnable {
            override fun run() {
                if (left <= 0) {
                    timerTv.visibility = View.GONE
                    startRecording()
                    return
                }
                timerTv.visibility = View.VISIBLE
                timerTv.text = left.toString()
                window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                left--
                uiHandler.postDelayed(this, 1000)
            }
        }
        uiHandler.post(r)
    }

    private fun toggleRecord() {
        if (recording) stopRecording() else onShutterClick()
    }

    private fun startRecording() {
        bg?.post {
            val g = gl
            if (recording || g == null) return@post
            try {
                val ar = if (aspectAr > 0f) aspectAr else previewWindowAr()
                val (w, h) = recSize(ar)
                val r = newRecorder(w, h)
                recorder = r
                g.aspect = aspectAr
                g.startRecording(r.surface, ar, w, h, zoom)
                recording = true
                r.start()
                recStart = SystemClock.elapsedRealtime()
                frames = 0
                runOnUiThread { onRecordingStarted() }
            } catch (t: Throwable) {
                toast(tr("Can't start recording: {0}", t.message))
                try { gl?.stopRecording() } catch (_: Throwable) {}
                try { recorder?.release() } catch (_: Throwable) {}
                recorder = null
                recording = false
                runOnUiThread { onRecordingStopped() }
            }
        }
    }

    /** Tỉ lệ khung nhìn hiện tại của máy (để ghi "tràn khung"). */
    private fun previewWindowAr(): Float {
        val w = tv.width
        val h = tv.height
        if (w <= 0 || h <= 0) return 9f / 16f
        return w.toFloat() / h
    }

    /**
     * Cỡ khung ghi: đúng tỉ lệ [ar], cạnh ngắn = độ phân giải đã chọn (720/1080/2160) và không vượt
     * vùng cảm biến lấy được. Tính bằng [VideoGl.recordSize] nên khớp chính xác với khung xem trước.
     */
    private fun recSize(ar: Float): Pair<Int, Int> {
        val g = gl ?: return Pair(videoSize.width, videoSize.height)
        val shortSide = min(videoSize.width, videoSize.height)
        return g.recordSize(ar, shortSide)
    }

    private fun newRecorder(w: Int, h: Int): MediaRecorder {
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        val audio = micOn && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val f = File(cacheDir, "xpan_rec.mp4")
        if (f.exists()) f.delete()
        tmpFile = f
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setOutputFile(f.absolutePath)
        r.setVideoEncodingBitRate(
            when {
                videoSize.height >= 2160 -> 55_000_000
                videoSize.height >= 1080 -> if (fps60) 24_000_000 else 16_000_000
                else -> if (fps60) 12_000_000 else 8_000_000
            }
        )
        r.setVideoFrameRate(if (fps60) 60 else 30)
        r.setVideoSize(w, h)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(160_000)
            r.setAudioSamplingRate(48_000)
        }
        r.prepare()
        return r
    }

    private fun stopRecording() {
        bg?.post { finishRecording() }
    }

    private fun finishRecording() {
        val r = recorder
        val was = recording
        recording = false
        try { gl?.stopRecording() } catch (_: Throwable) {}
        var ok = false
        if (r != null) {
            try { r.stop(); ok = was } catch (_: Throwable) { ok = false }
            try { r.reset() } catch (_: Throwable) {}
            try { r.release() } catch (_: Throwable) {}
        }
        recorder = null
        runOnUiThread { onRecordingStopped() }
        if (ok) saveToGallery() else if (was) toast(tr("Clip too short, not saved"))
    }

    private fun saveToGallery() {
        val f = tmpFile ?: return
        val name = "XPAN_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val ctx = this@VideoActivity
        saveExec.execute {
            try {
                val cv = ContentValues()
                cv.put(MediaStore.Video.Media.DISPLAY_NAME, name)
                cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Xpan-Mode")
                cv.put(MediaStore.Video.Media.IS_PENDING, 1)
                val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                if (uri == null) { toast(tr("Can't save video")); return@execute }
                val out = ctx.contentResolver.openOutputStream(uri)
                if (out != null) out.use { o -> FileInputStream(f).use { it.copyTo(o) } }
                val done = ContentValues()
                done.put(MediaStore.Video.Media.IS_PENDING, 0)
                ctx.contentResolver.update(uri, done, null, null)
                f.delete()
                runOnUiThread {
                    toast(tr("Saved to Movies/Xpan-Mode"))
                    showAlbumThumb(uri)
                }
            } catch (t: Throwable) {
                toast(tr("Save failed: {0}", t.message))
            }
        }
    }

    private fun showAlbumThumb(uri: Uri) {
        albumThumb.visibility = View.VISIBLE
        albumThumb.setImageURI(uri)
    }

    private fun openAlbum() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("content://media/internal/images/media")))
        } catch (_: Throwable) {
            toast(tr("Open Gallery to view videos"))
        }
    }

    // ===========================================================================================
    //  Đếm giờ / fps
    // ===========================================================================================
    private val tick = object : Runnable {
        override fun run() {
            if (!recording) return
            val s = (SystemClock.elapsedRealtime() - recStart) / 1000
            timerTv.text = String.format(Locale.US, "\u25CF %02d:%02d  \u00B7  %d FPS", s / 60, s % 60, fpsShown)
            uiHandler.postDelayed(this, 500)
        }
    }

    private val fpsCounter = object : Runnable {
        override fun run() {
            fpsShown = frames
            frames = 0
            uiHandler.postDelayed(this, 1000)
        }
    }

    private fun onRecordingStarted() {
        ring.visibility = View.VISIBLE
        stopSq.visibility = View.VISIBLE
        timerTv.visibility = View.VISIBLE
        recDot.visibility = View.VISIBLE
        uiHandler.post(tick)
        uiHandler.post(fpsCounter)
        dock.alpha = 0.9f
    }

    private fun onRecordingStopped() {
        ring.visibility = View.GONE
        stopSq.visibility = View.GONE
        timerTv.visibility = View.GONE
        recDot.visibility = View.GONE
        uiHandler.removeCallbacks(tick)
        uiHandler.removeCallbacks(fpsCounter)
        dock.alpha = 1f
    }

    // ===========================================================================================
    //  Quyền
    // ===========================================================================================
    private fun ensurePerms(): Boolean {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.CAMERA)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO)
        if (need.isNotEmpty() && !askedPerm) {
            askedPerm = true
            requestPermissions(need.toTypedArray(), 71)
            return false
        }
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
        else { toast(tr("Camera permission is needed for video")); finish() }
    }

    // ===========================================================================================
    //  Vòng đời camera
    // ===========================================================================================
    override fun onResume() {
        super.onResume()
        val t = HandlerThread("xpan-video")
        t.start()
        thread = t
        bg = Handler(t.looper)
        engine.start(sm)
        uiHandler.post(levelDriver)
        if (ensurePerms()) openCamera()
    }

    override fun onPause() {
        engine.stop(sm)
        uiHandler.removeCallbacks(levelDriver)
        val h = bg
        if (h != null) {
            val latch = CountDownLatch(1)
            h.post {
                try {
                    if (recording) finishRecording()
                    closeCamera()
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }
            try { latch.await(4, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
        }
        thread?.quitSafely()
        thread = null
        bg = null
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        saveExec.shutdown()
    }

    private val levelDriver = object : Runnable {
        override fun run() {
            val rl = engine.corrected()
            grid.roll = rl
            reticle.roll = rl
            // khung ảnh thật (cùng cách tính với GL) → lưới / chân trời nằm gọn trong hình
            val g = gl
            if (g != null && tv.width > 0 && tv.height > 0) {
                val r = g.pictureRect(tv.width, tv.height, if (recording) g.recAspect else aspectAr)
                grid.setPic(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat())
                reticle.setPic(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat())
                focusRing.setPic(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat())
                // thước nghiêng nằm ngay dưới khung ảnh (trong dải đen), không đè lên hình
                val lp = level.layoutParams as FrameLayout.LayoutParams
                val top0 = (r[1] + r[3] + dp(6)).coerceAtMost(tv.height - dp(46)).coerceAtLeast(0)
                if (lp.topMargin != top0) { lp.topMargin = top0; level.layoutParams = lp }
            }
            level.roll = engine.displayRoll()
            grid.invalidate()
            reticle.invalidate()
            level.invalidate()
            uiHandler.postDelayed(this, 33)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.let {
                    it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
            }
        }
    }

    // ===========================================================================================
    //  TextureView
    // ===========================================================================================
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) { openCamera() }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        frames++
        if (fpsShown == 0) frames++
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val h = bg
        if (h != null) {
            val latch = CountDownLatch(1)
            h.post { try { if (recording) finishRecording(); closeCamera() } catch (_: Throwable) {} finally { latch.countDown() } }
            try { latch.await(3, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
        }
        return true
    }

    // ===========================================================================================
    //  Camera2
    // ===========================================================================================
    private fun openCamera() { bg?.post { openCameraNow() } }

    private fun buildLensList() {
        val list = ArrayList<LensEntry>()
        try {
            val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val logicalId = mgr.cameraIdList.firstOrNull {
                val c = mgr.getCameraCharacteristics(it)
                c.get(CameraCharacteristics.LENS_FACING) == (if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK)
            } ?: mgr.cameraIdList.firstOrNull()
            if (logicalId == null) return
            camId = logicalId
            val c = mgr.getCameraCharacteristics(logicalId)
            chars = c
            val phys = c.physicalCameraIds
            for (p in phys) {
                try {
                    val pc = mgr.getCameraCharacteristics(p)
                    val focal = pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                    val ss = pc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    val diag = if (ss != null) kotlin.math.hypot(ss.width, ss.height) else 0f
                    val eq = if (diag > 0f) focal * 43.267f / diag else focal * 6f
                    list.add(LensEntry(p, eqLabel(eq), eq).also { it.standalone = false })
                } catch (_: Throwable) {}
            }
            if (list.size < 2) {
                // máy không lộ ống kính vật lý: dùng nút tiêu cự như zoom số
                list.clear()
                list.add(LensEntry(logicalId, "1\u00D7", 24f).also { it.standalone = true })
                list.add(LensEntry(logicalId, "2\u00D7", 48f).also { it.standalone = false })
                list.add(LensEntry(logicalId, "3\u00D7", 72f).also { it.standalone = false })
            } else {
                list.sortBy { it.eq }
            }
        } catch (_: Throwable) {}
        if (list.isEmpty()) list.add(LensEntry("0", "1\u00D7", 24f).also { it.standalone = true })
        lenses = list
        lensIdx = 0
        physicalId = null
    }

    private fun eqLabel(eq: Float): String = when {
        eq <= 30f -> "0.6\u00D7"
        eq <= 45f -> "1\u00D7"
        eq <= 60f -> "1.5\u00D7"
        eq <= 95f -> "2\u00D7"
        eq <= 135f -> "3\u00D7"
        else -> "5\u00D7"
    }

    private fun openCameraNow() {
        if (device != null || opening) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        if (!tv.isAvailable) return
        try {
            if (rebuildLenses || lenses.isEmpty()) {
                rebuildLenses = false
                buildLensList()
            }
            val id = camId ?: return
            val c = chars ?: return
            pickVideoSizes(c)
            runOnUiThread { refreshLabels() }
            opening = true
            val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    opening = false
                    device = d
                    startSession()
                }
                override fun onDisconnected(d: CameraDevice) {
                    opening = false
                    d.close(); device = null
                }
                override fun onError(d: CameraDevice, error: Int) {
                    opening = false
                    d.close(); device = null
                    toast(tr("Camera error {0}", error))
                }
            }, bg)
        } catch (t: Throwable) {
            opening = false
            toast(tr("Can't open camera: {0}", t.message))
        }
    }

    private fun pickVideoSizes(c: CameraCharacteristics) {
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val all = map?.getOutputSizes(SurfaceTexture::class.java)?.toList() ?: emptyList()
        // chọn theo chiều cao: máy thường chỉ có khung ngang 16:9, khi ghi dọc sẽ hoán đổi cạnh
        val wanted = listOf(720, 1080, 2160)
        var list = wanted.mapNotNull { hgt -> all.firstOrNull { min(it.width, it.height) == hgt } ?: all.firstOrNull { it.height == hgt } }
        if (list.isEmpty()) list = all.sortedByDescending { it.width.toLong() * it.height }.take(1)
        videoSizes = list.ifEmpty { listOf(Size(1280, 720)) }
        videoSize = videoSizes.firstOrNull { min(it.width, it.height) == savedVideoRes || it.height == savedVideoRes }
            ?: videoSizes.firstOrNull { min(it.width, it.height) == 1080 }
            ?: videoSizes[0]
    }

    private fun stabSupported(): Boolean {
        val c = chars ?: return true
        val eis = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        return eis || ois
    }

    private fun applyCommon(b: CaptureRequest.Builder) {
        val c = chars
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val afs = c?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        if (afs != null) {
            if (afLock) b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            else if (afs.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
        }
        val afOffOk = c?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?.contains(CaptureRequest.CONTROL_AF_MODE_OFF) == true
        if (manualFocus > 0f && afOffOk) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, manualFocus)
        }
        val manualCaps = c?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(android.hardware.camera2.CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        val manual = manualCaps && shutterNs > 0 && isoIso > 0
        if (manual && !aeLock) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, isoIso)
        } else {
            val aeModes = c?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
            if (aeLock) {
                b.set(CaptureRequest.CONTROL_AE_LOCK, true)
            } else if (aeModes != null && aeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON)) {
                b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                b.set(CaptureRequest.CONTROL_AE_LOCK, false)
            }
        }
        val eisOk = c?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
        val oisOk = c?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        if (stab) {
            if (oisOk) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            if (eisOk) b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
        } else {
            if (eisOk) b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            if (oisOk) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        }
        if (torchOn) b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
        else b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
    }

    private fun applyFps() {
        val b = builder ?: return
        val c = chars ?: return
        val target = if (fps60) 60 else 30
        val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        val ranged = ranges?.firstOrNull { it.upper == target && it.lower == target }
            ?: ranges?.firstOrNull { it.upper == target }
            ?: ranges?.maxByOrNull { it.upper }
        if (ranged != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, ranged)
        bg?.post { updateRepeating() }
    }

    private fun updateRepeating() {
        val b = builder ?: return
        val s = session ?: return
        try {
            applyCommon(b)
            applyFpsInternal(b)
            s.setRepeatingRequest(b.build(), null, bg)
        } catch (_: Throwable) {}
    }

    private fun applyFpsInternal(b: CaptureRequest.Builder) {
        val c = chars ?: return
        val target = if (fps60) 60 else 30
        val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        val ranged = ranges?.firstOrNull { it.upper == target && it.lower == target }
            ?: ranges?.firstOrNull { it.upper == target }
            ?: ranges?.maxByOrNull { it.upper }
        if (ranged != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, ranged)
    }

    private fun startSession() {
        val d = device ?: return
        val h = bg ?: return
        val st = tv.surfaceTexture ?: return
        try {
            val soCam = chars?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            // camera trước bị gương: xoay 180° để hình cùng chiều với camera sau
            val so = if (front) (soCam + 180) % 360 else soCam
            val g = VideoGl(h, so, videoSize.width, videoSize.height,
                { engine.corrected() }, { horizon })
            g.aspect = aspectAr
            g.zoom = zoom
            g.expoComp = expoComp
            g.mirror = front
            g.setLook(look)
            val surf = g.init(st)
            gl = g
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(surf)
            // ống kính vật lý đang chọn (siêu rộng / tele): ép luồng đi qua đúng cảm biến đó
            // (đặt trên OutputConfiguration; nếu máy không cho thì giữ ống kính mặc định)
            val phys = physicalId
            val outputs = listOf(SessionOutput(surf, phys))
            applyCommon(b)
            applyFpsInternal(b)
            builder = b
            val cfg = mutableListOf<android.hardware.camera2.params.OutputConfiguration>()
            for (o in outputs) {
                try {
                    val oc = android.hardware.camera2.params.OutputConfiguration(o.surface)
                    o.physicalId?.let { oc.setPhysicalCameraId(it) }   // API 29+
                    cfg.add(oc)
                } catch (_: Throwable) {
                    cfg.add(android.hardware.camera2.params.OutputConfiguration(o.surface))
                }
            }
            @Suppress("DEPRECATION")
            d.createCaptureSessionByOutputConfigurations(cfg, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device == null) return
                    session = s
                    try { s.setRepeatingRequest(b.build(), null, h) }
                    catch (t: Throwable) { toast(tr("Preview error: {0}", t.message)) }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { toast(tr("Camera session failed")) }
            }, h)
        } catch (t: Throwable) {
            toast(tr("Camera error: {0}", t.message))
        }
    }

    private fun closeCamera() {
        try { session?.close() } catch (_: Throwable) {}
        session = null
        try { device?.close() } catch (_: Throwable) {}
        device = null
        opening = false
        try { gl?.release() } catch (_: Throwable) {}
        gl = null
    }

    // ===========================================================================================
    //  Zoom
    // ===========================================================================================
    private fun setZoom(z: Float) {
        val lim = if (lenses.size >= 3) 8f else 10f
        zoom = z.coerceIn(0.6f, lim)
        gl?.zoom = zoom
        sp.edit().putFloat("zoom", zoom).apply()
        zoomTv.text = String.format(Locale.US, "%.1f\u00D7", zoom)
        zoomTv.setTextColor(if (zoom > 1.05f) ORANGE else Color.WHITE)
        updateZoomRow()
        root.postDelayed({ bg?.post { updateRepeating() } }, 60)
    }

    // ===========================================================================================
    //  Menu thêm
    // ===========================================================================================
    private fun openMoreSheet() {
        sheet.title(tr("VIDEO SETTINGS"))
        sheet.option(tr("FORMAT"), listOf("FULL", "9:16", "1:1", "16:9", "2.39:1", "65:24"), aspectIndex(), onPick = { i ->
            setAspect(i)
            sheet.hide()
        })
        sheet.toggle(tr("Professional controls"), { pro }, { pro = it; sp.edit().putBoolean("pro", pro).apply(); refreshLabels() })
        sheet.toggle(tr("Composition grid"), { gridMode > 0 }, {
            gridMode = if (it) 1 else 0; sp.edit().putInt("grid", gridMode).apply(); refreshLabels()
        })
        sheet.toggle(tr("Spirit level / horizon line"), { horizon }, { horizon = it; sp.edit().putBoolean("horizon", horizon).apply(); refreshLabels() })
        sheet.toggle(tr("Center reticle"), { reticleOn }, { reticleOn = it; sp.edit().putBoolean("reticle", reticleOn).apply(); refreshLabels() })
        sheet.toggle(tr("Microphone"), { micOn }, { micOn = it; sp.edit().putBoolean("mic", micOn).apply(); refreshLabels() })
        sheet.toggle(tr("Auto exposure comp. on zoom"), { expoComp }, { expoComp = it; sp.edit().putBoolean("expo_comp", expoComp).apply(); gl?.expoComp = expoComp })
        sheet.option(tr("SELF TIMER"), listOf("OFF", "3s", "10s"), timerIndex(), onPick = { i ->
            timerSec = listOf(0, 3, 10)[i]; sp.edit().putInt("timer", timerSec).apply(); sheet.hide()
        })
        sheet.option(tr("QUALITY"), videoSizes.map { resLabelFor(it) }, videoSizes.indexOf(videoSize), onPick = { i ->
            if (videoSizes.getOrNull(i) != null) {
                videoSize = videoSizes[i]
                sp.edit().putInt("res_h", videoSize.height).apply()
                refreshLabels()
                bg?.post { closeCamera(); openCameraNow() }
            }
            sheet.hide()
        })
        sheet.show()
    }

    private fun resLabelFor(s: Size): String = when {
        min(s.width, s.height) >= 2160 -> "4K"
        min(s.width, s.height) >= 1080 -> "1080p"
        min(s.width, s.height) >= 720 -> "720p"
        else -> "${min(s.width, s.height)}p"
    }

    private fun aspectIndex(): Int = when (aspectName) {
        "FULL" -> 0; "9:16" -> 1; "1:1" -> 2; "16:9" -> 3; "2.39:1" -> 4; "65:24" -> 5; else -> 0
    }

    private fun timerIndex(): Int = when (timerSec) { 0 -> 0; 3 -> 1; else -> 2 }

    private fun setAspect(i: Int) {
        val prev = aspectAr
        when (i) {
            0 -> { aspectAr = 0f; aspectName = "FULL" }
            1 -> { aspectAr = 9f / 16f; aspectName = "9:16" }
            2 -> { aspectAr = 1f; aspectName = "1:1" }
            3 -> { aspectAr = 16f / 9f; aspectName = "16:9" }
            4 -> { aspectAr = 2.39f; aspectName = "2.39:1" }
            5 -> { aspectAr = 65f / 24f; aspectName = "65:24" }
        }
        sp.edit().putFloat("aspect_ar", aspectAr).putString("aspect_name", aspectName).apply()
        gl?.aspect = aspectAr
        toast(tr("Format: {0}", aspectName))
        refreshLabels()
        // khung ghi lấy tỉ lệ mới ngay (GL chuyển giữa hai khung, không cần khởi động lại camera);
        // chỉ khởi động lại khi đổi giữa "tràn khung" và tỉ lệ cố định (kích thước bộ đệm khác nhau)
        if (prev > 0f != aspectAr > 0f && !recording) {
            bg?.post { closeCamera(); openCameraNow() }
        }
    }
}
