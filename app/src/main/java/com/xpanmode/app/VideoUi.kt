package com.xpanmode.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min

/**
 * Lớp giao diện của chế độ Video mới: mọi thứ vẽ bằng [Canvas] để đồng bộ phong cách Hasselblad (chữ mảnh, viền cam,
 * nền tối mờ) và để mượt ở 60fps mà không cần nhiều view.
 *
 * Các thành phần:
 *  • [IsoWheel]      – thang tốc độ màn trập / ISO của chế độ chuyên nghiệp (5F).
 *  • [FocusRingView] – vòng lấy nét + khoá phơi sáng (6F).
 *  • [GridOverlay]   – lưới 3×3 / đường chéo (8F) + đường chân trời ảo (7F).
 *  • [LevelGauge]    – thước nghiêng có vạch chia độ + vùng "khoá" (nâng cấp horizon lock, 1F).
 *  • [ReticleView]   – ngắm ngang / dọc + đọc độ nghiêng (9F).
 *  • [VideoHeader]   – thanh trên cùng: đóng, nhãn máy, chống rung, phân giải, fps (UI mới).
 *  • [VideoDock]     – thanh dưới cùng: thẻ horizon / nút chụp / thẻ chống rung + hàng nút nhanh (UI mới).
 */
object VideoUi {
    val ORANGE = 0xFFF47B20.toInt()
    val INK = 0xFFE9E9EB.toInt()
    val DIM = 0xFF8B888C.toInt()
    val PANEL = 0xF2151416.toInt()
    val CARD = 0xE8262427.toInt()
    val RED = 0xFFE53935.toInt()

    fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density
}


/** Khung ảnh thật trong khung ngắm: lớp phủ chỉ vẽ bên trong khung này (không tràn ra phần đen). */
interface PicClip {
    var pic: android.graphics.RectF?
    fun setPic(l: Float, t: Float, r: Float, b: Float)
}

private val picTmp = android.graphics.RectF()

/** Chuẩn bị canvas để vẽ trong khung ảnh [pic] (null = cả view); trả true nếu đã clip (phải restore). */
private fun Canvas.intoPic(pic: android.graphics.RectF?): Boolean {
    if (pic == null) return false
    save()
    clipRect(pic)
    translate(pic.left, pic.top)
    return true
}

/** Vẽ chữ một dòng, tự co cho vừa khung. */
private fun fitText(p: Paint, text: String, maxW: Float, start: Float): Float {
    p.textSize = start
    val w = p.measureText(text)
    if (w > maxW && maxW > 1f) p.textSize = start * maxW / w
    return p.textSize
}

/** Thước chọn giá trị kiểu bánh xe: cuộn dọc, dừng đúng nấc, sủi bọt ở nấc đang chọn. */
class IsoWheel(ctx: Context) : View(ctx) {
    var label: String = "SHUTTER"
        set(v) { field = v; invalidate() }
    var values: List<String> = emptyList()
        set(v) { field = v; if (index >= v.size) index = 0; invalidate() }
    var index = 0
        set(v) {
            if (v == field) return
            field = v
            onIndex?.invoke(v)
            invalidate()
        }
    var onIndex: ((Int) -> Unit)? = null
    var enabledNow = true
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private var lastY = 0f
    private var drag = 0f
    private val density = 22f

    init {
        isClickable = true
    }

    /** Cuộn từng mục một (dùng cho nút + / − hoặc bấm vào thước). */
    fun step(dir: Int) {
        if (values.isEmpty()) return
        val n = (index + dir).coerceIn(0, values.size - 1)
        if (n != index) index = n
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        // nền + viền
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, 0f, h, 0x3318181A, 0x00000000, Shader.TileMode.CLAMP)
        p.color = VideoUi.CARD
        p.shader = null
        val r = VideoUi.dp(getContext(), 20f)
        p.color = VideoUi.CARD
        c.drawRoundRect(RectF(1f, 1f, w - 1f, h - 1f), r, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = dn * 1.2f
        p.color = if (enabledNow) VideoUi.ORANGE else 0x663B3A3D
        c.drawRoundRect(RectF(1f, 1f, w - 1f, h - 1f), r, r, p)
        p.style = Paint.Style.FILL
        // nhãn
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.color = if (enabledNow) VideoUi.ORANGE else VideoUi.DIM
        p.textAlign = Paint.Align.CENTER
        fitText(p, label, w - dn * 16f, dn * 10.5f)
        c.drawText(label, cx, dn * 22f, p)
        if (values.isEmpty()) return
        // cửa sổ 3 mục quanh mục đang chọn (nấc dưới, đang chọn, nấc trên)
        val cy = h * 0.62f
        val lh = min(dn * 22f, h * 0.26f)
        for (k in -1..1) {
            val i = index + k
            if (i < 0 || i >= values.size) continue
            val y = cy + k * lh
            val sel = k == 0
            if (sel) {
                p.color = 0x33F47B20
                c.drawRoundRect(RectF(dn * 8f, y - lh * 0.42f, w - dn * 8f, y + lh * 0.42f), dn * 8f, dn * 8f, p)
                p.color = Color.WHITE
            } else {
                p.color = if (k < 0) 0x66E9E9EB.toInt() else 0x99E9E9EB.toInt()
            }
            p.typeface = if (sel) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            p.textAlign = Paint.Align.CENTER
            fitText(p, values[i], w - dn * 24f, dn * (if (sel) 15f else 12f))
            c.drawText(values[i], cx, y + p.textSize * 0.36f, p)
        }
        // vạch chia 2 bên
        p.strokeWidth = dn * 1.1f
        for (k in -2..2) {
            if (k == 0) continue
            p.color = 0x33FFFFFF
            val yy = cy + k * lh * 0.7f
            c.drawLine(dn * 4f, yy, dn * 10f, yy, p)
            c.drawLine(w - dn * 10f, yy, w - dn * 4f, yy, p)
        }
        p.textAlign = Paint.Align.LEFT
    }

    override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                lastY = ev.y; drag = 0f
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dy = ev.y - lastY
                lastY = ev.y
                drag += dy
                val step = -drag / (VideoUi.dp(getContext(), 22f))
                if (abs(step) >= 1f) {
                    val s = step.toInt()
                    drag += s * VideoUi.dp(getContext(), 22f)
                    val n = (index + s).coerceIn(0, values.size - 1)
                    if (n != index) {
                        index = n
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                return true
            }
            android.view.MotionEvent.ACTION_UP -> {
                if (abs(drag) < dn * 6f && ev.y > height * 0.35f) {
                    // bấm gần nấc trên / dưới để nhích một mục
                    step(if (ev.y < height * 0.62f) 1 else -1)
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/** Vòng lấy nét (chạm để lấy nét) – cũng là chỗ khoá phơi sáng khi chạm nhanh hai lần. */
class FocusRingView(ctx: Context) : View(ctx), PicClip {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    var cx = 0f
    var cy = 0f
    var locked = false
    var aeLock = false
    var pulse = 1f
    @Volatile override var pic: RectF? = null
    override fun setPic(l: Float, t: Float, r: Float, b: Float) {
        val p0 = pic ?: RectF().also { pic = it }
        p0.set(l, t, r, b)
    }

    fun place(x: Float, y: Float, isLocked: Boolean) {
        cx = x; cy = y; locked = isLocked
        invalidate()
    }

    fun clear() { cx = -999f; cy = -999f; invalidate() }

    fun tick() {
        if (cx < 0f) return
        pulse += 0.12f
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (cx < 0f || cy < 0f) return
        val pr = pic
        var x = cx
        var y = cy
        if (pr != null) {
            x = x.coerceIn(pr.left + dn * 30f, pr.right - dn * 30f)
            y = y.coerceIn(pr.top + dn * 30f, pr.bottom - dn * 30f)
        }
        val base = VideoUi.dp(getContext(), if (locked) 34f else 26f)
        val s = 1f + 0.04f * kotlin.math.sin(pulse)
        val r = base * s
        p.style = Paint.Style.STROKE
        p.strokeWidth = dn * (if (locked) 2.2f else 1.6f)
        p.color = if (aeLock) 0xFF7ED8FF.toInt() else VideoUi.ORANGE
        c.drawCircle(x, y, r, p)
        // bốn góc
        val c2 = r * 1.5f
        for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
            c.drawLine(x + sx * c2, y + sy * c2, x + sx * (c2 - dn * 7f), y + sy * c2, p)
            c.drawLine(x + sx * c2, y + sy * c2, x + sx * c2, y + sy * (c2 - dn * 7f), p)
        }
        if (aeLock) {
            p.style = Paint.Style.FILL
            p.color = 0xFF7ED8FF.toInt()
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            p.textSize = dn * 9f
            p.textAlign = Paint.Align.CENTER
            c.drawText("AE LOCK", x, y - r - dn * 8f, p)
        }
    }
}

/** Lưới bố cục 3×3 + đường chéo (đường mạnh) + đường chân trời ảo chạy theo góc nghiêng. */
class GridOverlay(ctx: Context) : View(ctx), PicClip {
    /** 0 = tắt, 1 = 3×3, 2 = 3×3 + đường chéo. */
    @Volatile var mode = 1
    /** Góc nghiêng hiện tại (độ) để vẽ đường chân trời. */
    @Volatile var roll = 0f
    /** Bật đường chân trời ảo. */
    @Volatile var horizon = true
    /** Khung ảnh thật trong khung ngắm (null = cả khung): lưới và đường chân trời chỉ vẽ trong khung này. */
    @Volatile override var pic: RectF? = null
    private val ownPic = RectF()
    override fun setPic(l: Float, t: Float, r: Float, b: Float) {
        ownPic.set(l, t, r, b)
        pic = ownPic
        invalidate()
    }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val pr = pic
        val w = pr?.width() ?: width.toFloat()
        val h = pr?.height() ?: height.toFloat()
        if (w < 2f || h < 2f) return
        val clipped = c.intoPic(pr)
        p.style = Paint.Style.STROKE
        if (mode > 0) {
            p.strokeWidth = dn * 0.8f
            p.color = 0x2EFFFFFF
            c.drawLine(w / 3f, 0f, w / 3f, h, p)
            c.drawLine(w * 2f / 3f, 0f, w * 2f / 3f, h, p)
            c.drawLine(0f, h / 3f, w, h / 3f, p)
            c.drawLine(0f, h * 2f / 3f, w, h * 2f / 3f, p)
            if (mode == 2) {
                p.color = 0x1FFFFFFF
                c.drawLine(0f, 0f, w, h, p)
                c.drawLine(w, 0f, 0f, h, p)
            }
        }
        // đường chân trời ảo: xoay đúng chiều với máy để người dùng thấy nó lệch bao nhiêu
        if (horizon) {
            val a = Math.toRadians(roll.toDouble())
            val len = kotlin.math.sqrt((w * w + h * h).toDouble()).toFloat() / 2f * 0.92f
            val cx = w / 2f
            val cy = h / 2f
            val dx = kotlin.math.cos(a).toFloat() * len
            val dy = kotlin.math.sin(a).toFloat() * len
            val level = abs(roll) < 0.6f
            p.strokeWidth = dn * (if (level) 1.8f else 1.2f)
            p.color = if (level) 0xCCC8F5A6.toInt() else 0x55FFFFFF
            // đường đứt ở giữa để không che hình
            c.drawLine(cx - dx, cy - dy, cx - dx * 0.28f, cy - dy * 0.28f, p)
            c.drawLine(cx + dx * 0.28f, cy + dy * 0.28f, cx + dx, cy + dy, p)
            // vạch ngang chuẩn ở giữa màn hình
            p.strokeWidth = dn * 1.4f
            p.color = if (level) 0xFFC8F5A6.toInt() else 0x88FFFFFF.toInt()
            val half = if (level) dn * 26f else dn * 14f
            c.drawLine(cx - half, cy, cx + half, cy, p)
        }
        if (clipped) c.restore()
    }
}

/**
 * Thước chân trời kiểu máy ảnh chuyên nghiệp: vạch chia độ, kim chỉ góc nghiêng hiện tại, vùng ±0,5° sáng lên
 * khi đã cân bằng. Thay cho chữ "LEVEL +3.4°" cũ (chữ này còn một lỗi: cộng dồn góc nên báo sai).
 */
class LevelGauge(ctx: Context) : View(ctx) {
    @Volatile var roll = 0f
    @Volatile var horizonOn = true
    var onZero: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private val path = Path()
    private val box = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 4f) return
        p.style = Paint.Style.FILL
        p.color = 0x99000000.toInt()
        val r = VideoUi.dp(getContext(), 12f)
        box.set(dn * 2f, dn * 2f, w - dn * 2f, h - dn * 2f)
        c.drawRoundRect(box, r, r, p)
        val cx = w / 2f
        val midY = h * 0.62f
        val span = w - dn * 20f          // bề rộng ứng với ±30°
        // khung hẹp (XPAN 65:24) chỉ hiện ±10° thay vì tràn ra ngoài
        val maxDeg = if (w < dn * 300f) 10 else 30
        val pxPerDeg = (span / 2f) / maxDeg
        val level = horizonOn && abs(roll) < 0.6f
        // thang chia độ
        p.style = Paint.Style.STROKE
        for (d in -maxDeg..maxDeg step (if (maxDeg > 20) 5 else 2)) {
            val x = cx + d * pxPerDeg
            if (x < dn * 8f || x > w - dn * 8f) continue
            val major = d % (if (maxDeg > 20) 15 else 4) == 0
            p.strokeWidth = dn * (if (major) 1.2f else 0.8f)
            p.color = if (d == 0) 0x99FFFFFF.toInt() else 0x44FFFFFF
            val len = if (major) dn * 7f else dn * 4f
            c.drawLine(x, midY - len, x, midY + len, p)
            if (major && d != 0) {
                p.style = Paint.Style.FILL
                p.color = 0x66FFFFFF
                p.typeface = Typeface.DEFAULT
                p.textSize = dn * 8f
                p.textAlign = Paint.Align.CENTER
                c.drawText(if (d > 0) "+$d" else "$d", x, midY - dn * 10f, p)
                p.style = Paint.Style.STROKE
            }
        }
        // vùng cân bằng ±0,5°
        p.style = Paint.Style.FILL
        p.color = if (level) 0x55C8F5A6.toInt() else 0x2AC8F5A6.toInt()
        val hw = 0.5f * pxPerDeg
        c.drawRoundRect(RectF(cx - hw, midY - dn * 9f, cx + hw, midY + dn * 9f), dn * 3f, dn * 3f, p)
        // kim
        val rl = roll.coerceIn(-(maxDeg + 2f), maxDeg + 2f)
        val x = cx + rl * pxPerDeg
        p.color = if (level) 0xFFC8F5A6.toInt() else VideoUi.ORANGE
        val drop = dn * 3.4f
        path.reset()
        path.moveTo(x, midY - dn * 2f)
        path.lineTo(x - drop, midY - dn * 9f)
        path.lineTo(x + drop, midY - dn * 9f)
        path.close()
        c.drawPath(path, p)
        c.drawCircle(x, midY + dn * 9f, dn * 2.2f, p)
        // số độ
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        p.textSize = dn * 10.5f
        p.color = if (level) 0xFFC8F5A6.toInt() else VideoUi.INK
        val txt = if (!horizonOn) tr("Level gauge") else String.format(java.util.Locale.US, "%+.1f\u00B0", roll)
        c.drawText(txt, cx, midY - dn * 13f, p)
        p.textAlign = Paint.Align.LEFT
    }

    init {
        isClickable = true
        setOnClickListener { onZero?.invoke() }
    }
}

/** Ngắm ngang + ngắm dọc (vạch đỏ chính giữa) cho khung vẽ. */
class ReticleView(ctx: Context) : View(ctx), PicClip {
    @Volatile var roll = 0f
    @Volatile override var pic: RectF? = null
    private val ownPic = RectF()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density

    override fun setPic(l: Float, t: Float, r: Float, b: Float) {
        ownPic.set(l, t, r, b)
        pic = ownPic
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val pr = pic
        val w = pr?.width() ?: width.toFloat()
        val h = pr?.height() ?: height.toFloat()
        if (w < 10f) return
        val clipped = c.intoPic(pr)
        val cx = w / 2f
        val cy = h / 2f
        val arm = dn * 10f
        p.style = Paint.Style.STROKE
        p.strokeWidth = dn * 1.6f
        p.color = 0xCCFFFFFF.toInt()
        p.strokeCap = Paint.Cap.ROUND
        c.drawLine(cx - arm * 1.6f, cy, cx - arm * 0.5f, cy, p)
        c.drawLine(cx + arm * 0.5f, cy, cx + arm * 1.6f, cy, p)
        c.drawLine(cx, cy - arm * 1.6f, cx, cy - arm * 0.5f, p)
        c.drawLine(cx, cy + arm * 0.5f, cx, cy + arm * 1.6f, p)
        c.drawCircle(cx, cy, dn * 2.4f, p)
        // góc nghiêng nhỏ ngay dưới tâm: cảnh báo nhanh khi đang nghiêng
        if (abs(roll) >= 0.6f) {
            p.style = Paint.Style.FILL
            p.color = VideoUi.ORANGE
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            p.textSize = dn * 9.5f
            p.textAlign = Paint.Align.CENTER
            c.drawText(String.format(java.util.Locale.US, "%+.1f\u00B0", roll), cx, cy + arm * 2.6f, p)
            p.textAlign = Paint.Align.LEFT
        }
        if (clipped) c.restore()
    }
}

/** Một chip nhỏ trong thanh trên cùng (chống rung / phân giải / fps / ống kính). */
class VideoChip(ctx: Context, private val label: String) : View(ctx) {
    var value: String = ""
        set(v) { field = v; invalidate() }
    var active = false
        set(v) { field = v; invalidate() }
    var onClick: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private val box = RectF()

    init {
        isClickable = true
        setOnClickListener { onClick?.invoke() }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(1f, 1f, w - 1f, h - 1f)
        val r = h / 2f
        p.style = Paint.Style.FILL
        p.color = if (active) 0x33F47B20 else 0x66111113
        c.drawRoundRect(box, r, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = dn * 1.1f
        p.color = if (active) VideoUi.ORANGE else 0x55FFFFFF
        c.drawRoundRect(box, r, r, p)
        p.style = Paint.Style.FILL
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.color = if (active) VideoUi.ORANGE else VideoUi.INK
        fitText(p, value, w - dn * 12f, dn * 10.5f)
        c.drawText(value, w / 2f, h / 2f + p.textSize * 0.36f, p)
    }
}

/** Thanh trên cùng của chế độ Video: đóng, HASSELBLAD, LENS, chống rung, phân giải, fps. */
class VideoHeader(ctx: Context) : LinearLayout(ctx) {
    private val dn = resources.displayMetrics.density
    val close = TextView(ctx)
    val brand = TextView(ctx)
    val lens = VideoChip(ctx, "LENS")
    val stab = VideoChip(ctx, "STAB")
    val res = VideoChip(ctx, "RES")
    val fps = VideoChip(ctx, "FPS")

    var onClose: (() -> Unit)? = null
    var onLens: (() -> Unit)? = null
    var onStab: (() -> Unit)? = null
    var onRes: (() -> Unit)? = null
    var onFps: (() -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding((dn * 12).toInt(), (dn * 8).toInt(), (dn * 10).toInt(), (dn * 4).toInt())
        close.text = "\u2715"
        close.setTextColor(VideoUi.INK)
        close.textSize = 16f
        close.gravity = android.view.Gravity.CENTER
        close.typeface = Typeface.DEFAULT_BOLD
        val bg = android.graphics.drawable.GradientDrawable()
        bg.shape = android.graphics.drawable.GradientDrawable.OVAL
        bg.setColor(0xFF2A282B.toInt())
        bg.setStroke((dn * 1).toInt(), 0x44FFFFFF)
        close.background = bg
        close.setOnClickListener { onClose?.invoke() }
        addView(close, LayoutParams((dn * 34).toInt(), (dn * 34).toInt()))
        brand.text = "HASSELBLAD"
        brand.setTextColor(0xFFEDEDEF.toInt())
        brand.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC))
        brand.letterSpacing = 0.10f
        brand.textSize = 12.5f
        brand.gravity = android.view.Gravity.CENTER
        addView(brand, LayoutParams(0, (dn * 34).toInt(), 1f))
        lens.onClick = { onLens?.invoke() }
        stab.onClick = { onStab?.invoke() }
        res.onClick = { onRes?.invoke() }
        fps.onClick = { onFps?.invoke() }
        // thứ tự: ống kính · chống rung · phân giải · khung hình/giây (phân giải + fps sát mép phải)
        val gap = (dn * 5).toInt()
        for ((v, wdp) in listOf(lens to 42, stab to 46, res to 46, fps to 38)) {
            addView(v, LayoutParams((dn * wdp).toInt(), (dn * 30).toInt()))
            (v.layoutParams as LayoutParams).rightMargin = gap
        }
        (fps.layoutParams as LayoutParams).rightMargin = 0
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        // màn hình hẹp: ẩn bớt chip để không đè lên tên máy
        val tight = w < (dn * 380).toInt()
        lens.visibility = if (tight) GONE else VISIBLE
        brand.textSize = if (tight) 11.5f else 12.5f
    }
}

/** Thẻ lớn ở đáy (HORIZON LOCK / STABILIZE) – viền cam chạy quanh khi bật. */
class VideoTile(ctx: Context) : View(ctx) {
    var title: String = ""
        set(v) { field = v; invalidate() }
    var value: String = ""
        set(v) { field = v; invalidate() }
    var active = false
        set(v) { field = v; animate().cancel(); animate().scaleX(if (v) 1.03f else 1f).scaleY(if (v) 1.03f else 1f).setDuration(160).start(); invalidate() }
    var onClick: (() -> Unit)? = null
    var onLong: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private val box = RectF()

    init {
        isClickable = true
        isLongClickable = true
        setOnClickListener { onClick?.invoke() }
        setOnLongClickListener { onLong?.invoke(); true }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(dn * 2f, dn * 2f, w - dn * 2f, h - dn * 2f)
        val r = VideoUi.dp(getContext(), 16f)
        p.style = Paint.Style.FILL
        p.color = 0xFF262427.toInt()
        c.drawRoundRect(box, r, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = dn * (if (active) 1.8f else 1f)
        p.color = if (active) VideoUi.ORANGE else 0x664C494D
        c.drawRoundRect(box, r, r, p)
        p.style = Paint.Style.FILL
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.color = VideoUi.INK
        fitText(p, title, w - dn * 20f, dn * 10.5f)
        c.drawText(title, w / 2f, h / 2f - dn * 3f, p)
        p.color = if (active) VideoUi.ORANGE else VideoUi.DIM
        p.typeface = Typeface.DEFAULT
        fitText(p, value, w - dn * 20f, dn * 9.5f)
        c.drawText(value, w / 2f, h / 2f + dn * 13f, p)
        // chấm báo bật
        p.color = if (active) VideoUi.ORANGE else 0x553B3A3D
        c.drawCircle(w - dn * 12f, dn * 12f, dn * 2.6f, p)
    }
}

/** Nút phím tròn nhỏ (mic, đèn, đổi cam, ổ khoá…). */
class RoundKey(ctx: Context) : View(ctx) {
    var glyph: String = ""
        set(v) { field = v; invalidate() }
    var active = false
        set(v) { field = v; invalidate() }
    var onClick: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density

    init {
        isClickable = true
        setOnClickListener { onClick?.invoke() }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = min(w, h) / 2f - dn * 2f
        p.style = Paint.Style.FILL
        p.color = if (active) 0x33F47B20 else 0xFF232124.toInt()
        c.drawCircle(w / 2f, h / 2f, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = dn * 1.2f
        p.color = if (active) VideoUi.ORANGE else 0x664C494D
        c.drawCircle(w / 2f, h / 2f, r, p)
        p.style = Paint.Style.FILL
        p.color = if (active) VideoUi.ORANGE else VideoUi.INK
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        fitText(p, glyph, w - dn * 14f, dn * 13f)
        c.drawText(glyph, w / 2f, h / 2f + p.textSize * 0.36f, p)
    }
}

/** Bảng trượt từ dưới lên (menu nhanh của chế độ Video) – dùng chung cho các menu cài đặt. */
class VideoSheet(ctx: Context) : FrameLayout(ctx) {
    private val dn = resources.displayMetrics.density
    private val card = LinearLayout(ctx)
    private val scrim = View(ctx)
    var onClosed: (() -> Unit)? = null

    init {
        scrim.setBackgroundColor(0xB3000000.toInt())
        scrim.setOnClickListener { hide() }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        card.orientation = LinearLayout.VERTICAL
        card.setPadding((dn * 18).toInt(), (dn * 14).toInt(), (dn * 18).toInt(), (dn * 22).toInt())
        val bg = android.graphics.drawable.GradientDrawable()
        bg.cornerRadii = floatArrayOf(VideoUi.dp(context, 22f), VideoUi.dp(context, 22f), VideoUi.dp(context, 22f), VideoUi.dp(context, 22f), 0f, 0f, 0f, 0f)
        bg.setColor(0xFF1B1A1C.toInt())
        bg.setStroke((dn * 1).toInt(), 0x33FFFFFF)
        card.background = bg
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM))
        visibility = GONE
    }

    fun title(t: String) {
        card.removeAllViews()
        val v = TextView(context)
        v.text = t
        v.setTextColor(VideoUi.INK)
        v.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        v.textSize = 15f
        v.letterSpacing = 0.08f
        card.addView(v, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also {
            it.bottomMargin = (dn * 10).toInt()
        })
    }

    /** Thêm một dòng chọn: [options] các nhãn, [selected] chỉ số đang chọn; bấm chọn một cái rồi đóng bảng. */
    fun option(label: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.VERTICAL
        val t = TextView(context)
        t.text = label
        t.setTextColor(VideoUi.DIM)
        t.textSize = 10.5f
        t.letterSpacing = 0.12f
        t.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        row.addView(t)
        val chips = LinearLayout(context)
        chips.orientation = LinearLayout.HORIZONTAL
        val views = ArrayList<TextView>()
        for ((i, o) in options.withIndex()) {
            val tv = TextView(context)
            tv.text = o
            tv.gravity = android.view.Gravity.CENTER
            tv.textSize = 12f
            tv.typeface = Typeface.create(Typeface.DEFAULT, if (i == selected) Typeface.BOLD else Typeface.NORMAL)
            tv.setTextColor(if (i == selected) VideoUi.ORANGE else VideoUi.INK)
            val bg = android.graphics.drawable.GradientDrawable()
            bg.cornerRadius = VideoUi.dp(context, 10f)
            bg.setColor(if (i == selected) 0x33F47B20 else 0xFF262427.toInt())
            bg.setStroke((dn * 1).toInt(), if (i == selected) VideoUi.ORANGE else 0x334C494D)
            tv.background = bg
            tv.setPadding((dn * 10).toInt(), (dn * 7).toInt(), (dn * 10).toInt(), (dn * 7).toInt())
            tv.setOnClickListener {
                for ((j, v) in views.withIndex()) {
                    val on = j == i
                    v.setTextColor(if (on) VideoUi.ORANGE else VideoUi.INK)
                    val b = v.background as android.graphics.drawable.GradientDrawable
                    b.setColor(if (on) 0x33F47B20 else 0xFF262427.toInt())
                    b.setStroke((dn * 1).toInt(), if (on) VideoUi.ORANGE else 0x334C494D)
                }
                onPick(i)
            }
            views.add(tv)
            chips.addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).also {
                it.rightMargin = (dn * 8).toInt()
            })
        }
        row.addView(chips)
        card.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).also {
            it.bottomMargin = (dn * 14).toInt()
        })
    }

    /** Thêm một công tắc (bật/tắt) gọn: [get] trả trạng thái hiện tại, [set] áp trạng thái mới. */
    fun toggle(label: String, get: () -> Boolean, set: (Boolean) -> Unit) {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.setPadding(0, (dn * 6).toInt(), 0, (dn * 6).toInt())
        val t = TextView(context)
        t.text = label
        t.setTextColor(VideoUi.INK)
        t.textSize = 13f
        row.addView(t, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val sw = TextView(context)
        fun style() {
            val on = get()
            sw.text = if (on) "ON" else "OFF"
            sw.setTextColor(if (on) VideoUi.ORANGE else VideoUi.DIM)
            sw.typeface = Typeface.DEFAULT_BOLD
            val bg = android.graphics.drawable.GradientDrawable()
            bg.cornerRadius = VideoUi.dp(context, 10f)
            bg.setColor(if (on) 0x33F47B20 else 0xFF262427.toInt())
            bg.setStroke((dn * 1).toInt(), if (on) VideoUi.ORANGE else 0x334C494D)
            sw.background = bg
        }
        style()
        sw.gravity = android.view.Gravity.CENTER
        sw.textSize = 11.5f
        sw.setPadding((dn * 16).toInt(), (dn * 6).toInt(), (dn * 16).toInt(), (dn * 6).toInt())
        sw.setOnClickListener { set(!get()); style() }
        row.addView(sw)
        card.addView(row)
    }

    fun show() {
        if (visibility == VISIBLE) return
        visibility = VISIBLE
        card.translationY = card.height.toFloat().takeIf { it > 0f } ?: (dn * 300)
        card.animate().cancel()
        card.animate().translationY(0f).alpha(1f).setDuration(220).start()
        alpha = 1f
    }

    fun hide() {
        if (visibility != VISIBLE) return
        card.animate().cancel()
        card.animate().translationY(card.height.toFloat()).alpha(0.6f).setDuration(180)
            .withEndAction {
                visibility = GONE
                card.translationY = 0f
                alpha = 1f
                onClosed?.invoke()
            }.start()
    }

    val open: Boolean get() = visibility == VISIBLE
}
