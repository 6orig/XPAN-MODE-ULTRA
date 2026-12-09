package com.xpanmode.app

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * GL pipeline của chế độ Video: Camera → texture OES → (khung xem trước, khung ghi hình).
 *
 * Nguyên tắc số một: **không bao giờ kéo giãn hình**. Khung xuất luôn có đúng tỉ lệ của vùng ảnh lấy từ cảm biến
 * và mỗi khung được vẽ trong một viewport đồng tỉ lệ (tô đen phần thừa) thay vì phóng một trục. Zoom chỉ là
 * lấy vùng nhỏ hơn ở giữa cảm biến, không phải phóng to ảnh theo một chiều.
 *
 *  • Khung dọc / ngang / vuông (1:1) / điện ảnh / XPAN (65:24) – luôn cắt từ giữa cảm biến.
 *  • Horizon lock: xoay ngược theo roll của máy, hệ số zoom tự tính theo góc xoay nên không bao giờ hở góc.
 *  • Bù phơi sáng khi zoom để hình không bị tối dần.
 *  • Bộ lọc màu (LUT 3D hoá thành texture 1D 256 mục) + hạt phim + quầng sáng, chuyển mượt khi đổi bộ lọc.
 *
 * Mọi lời gọi GL chạy trên một luồng nền duy nhất.
 */
class VideoGl(
    private val handler: Handler,
    private val sensorOrientation: Int,
    private val camW: Int,
    private val camH: Int,
    private val tiltProvider: () -> Float,
    private val horizonOn: () -> Boolean
) {
    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var cfg: EGLConfig? = null
    private var previewEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var recEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var tex = 0
    private var prog = 0
    private var aPos = 0
    private var aTex = 0
    private var uLut = 0
    private var uEmpty = 0
    private var uMix = 0
    private var uB = 0
    private var uGrain = 0
    private var uHalo = 0
    private var uHaloColor = 0
    private var uSeed = 0
    private var uExpo = 0
    private var lutTex = 0
    private var camSt: SurfaceTexture? = null
    private var camSurface: Surface? = null
    private val st = FloatArray(16)
    private val posBuf: FloatBuffer = buf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texBuf: FloatBuffer = buf(FloatArray(8))

    /** Kích thước khung "đứng máy" của cảm biến, tính bằng pixel nguồn. */
    val wp: Float = (if (sensorOrientation % 180 == 90) camH else camW).toFloat()
    val hp: Float = (if (sensorOrientation % 180 == 90) camW else camH).toFloat()

    /** Đang ghi hình. */
    @Volatile var recording = false
        private set

    /** Zoom số 1 = không zoom. Vùng lấy nhỏ hơn ở giữa, ảnh không bị kéo giãn. */
    @Volatile var zoom = 1f

    /** Tỉ lệ khung xuất (rộng/cao) khi không ghi hình. 0 = tràn đầy khung nhìn (cắt từ giữa). */
    @Volatile var aspect = 0f

    /** Tỉ lệ khung ghi, cố định lúc bắt đầu ghi. */
    @Volatile var recAspect = 0f
        private set

    /**
     * Vùng ảnh thật (điểm ảnh của khung nhìn) ứng với [Ar] hiện tại: trả (trái, trên, rộng, cao).
     * Dùng cho các lớp phủ (lưới, chân trời) để vẽ đúng trong hình, không tràn ra phần đen.
     */
    fun pictureRect(viewW: Int, viewH: Int, ar: Float): IntArray {
        if (viewW <= 0 || viewH <= 0) return intArrayOf(0, 0, viewW, viewH)
        if (ar <= 0f) return intArrayOf(0, 0, viewW, viewH)
        var ow = viewW.toFloat()
        var oh = viewW / ar
        if (oh > viewH) { oh = viewH.toFloat(); ow = viewH * ar }
        return intArrayOf(((viewW - ow) / 2).toInt(), ((viewH - oh) / 2).toInt(), ow.toInt(), oh.toInt())
    }

    /** Bù phơi sáng khi zoom (tắt được trong menu). */
    @Volatile var expoComp = true

    /** Lật ngang khi dùng camera trước (giống gương, đúng như những gì đang thấy). */
    @Volatile var mirror = false

    /** Bù sáng của người dùng (EV, −2..+2) áp lên cả khung xem trước lẫn khung ghi. */
    @Volatile var userEv = 0f

    private var recW = 0
    private var recH = 0
    private var recExpo = 1f
    private var frameNo = 0

    /** LUT hiện tại (A) và LUT chuyển tới (B) để hoà màu mượt. */
    @Volatile private var lutA: FloatArray? = null
    @Volatile private var lutB: FloatArray? = null
    @Volatile private var useB = false
    @Volatile private var emptyNow = true
    @Volatile private var grainNow = 0f
    @Volatile private var haloNow = 0f
    private var seedNow = 0f
    private val haloColor = floatArrayOf(0.9f, 0.3f, 0.12f)

    /**
     * Đặt bộ lọc màu. [animate] = true để hoà màu từ bộ lọc cũ sang bộ lọc mới (~200ms, vẽ bằng shader
     * với texture thứ hai) thay vì đổi tức thì.
     */
    fun setLook(p: VideoLook.LookParams?, animate: Boolean = false) {
        val target = p ?: VideoLook.EMPTY
        if (animate && lutA != null && lutB == null) {
            lutB = target.lut
            useB = true
            crossfading = true
            mixStart = System.currentTimeMillis()
            grainNow = target.grain
            haloNow = target.halo
            haloColor[0] = target.haloR
            haloColor[1] = target.haloG
            haloColor[2] = target.haloB
            emptyNow = false
        } else {
            lutA = if (target.empty) null else target.lut
            lutB = null
            useB = false
            emptyNow = target.empty
            grainNow = target.grain
            haloNow = target.halo
            haloColor[0] = target.haloR
            haloColor[1] = target.haloG
            haloColor[2] = target.haloB
        }
        if (dpy != EGL14.EGL_NO_DISPLAY) makeCurrent()
        uploadLut()
    }

    /** Đảm bảo EGL của pipeline đang là hiện hành (dùng khi cập nhật texture LUT từ thread khác). */
    private fun makeCurrent() {
        try { EGL14.eglMakeCurrent(dpy, previewEgl, previewEgl, ctx) } catch (_: Throwable) {}
    }

    private fun buf(a: FloatArray): FloatBuffer {
        val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        b.put(a).position(0)
        return b
    }

    /** Tạo EGL trên bề mặt xem trước và trả về Surface để camera ghi vào. */
    fun init(preview: SurfaceTexture): Surface {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(dpy, v, 0, v, 1)
        val attr = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1,   // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, attr, 0, cfgs, 0, 1, n, 0)
        cfg = cfgs[0]
        ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        previewEgl = EGL14.eglCreateWindowSurface(dpy, cfg, preview, intArrayOf(EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, previewEgl, previewEgl, ctx)

        val vs = "attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex; void main(){ gl_Position = aPos; vTex = aTex; }"
        val fs = "#extension GL_OES_EGL_image_external : require\n" +
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n" +
            "varying vec2 vTex;\n" +
            "uniform samplerExternalOES sTex;\n" +
            "uniform sampler2D uLut;\n" +
            "uniform float uEmpty;\n" +
            "uniform float uMix;\n" +
            "uniform float uB;\n" +
            "uniform float uGrain;\n" +
            "uniform float uHalo;\n" +
            "uniform vec3 uHaloColor;\n" +
            "uniform float uSeed;\n" +
            "uniform float uExpo;\n" +
            "float rnd(vec2 p){ return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }\n" +
            "vec3 ca(vec3 c){ return vec3(texture2D(uLut, vec2(c.r, 0.25)).r, texture2D(uLut, vec2(c.g, 0.25)).g, texture2D(uLut, vec2(c.b, 0.25)).b); }\n" +
            "vec3 cb(vec3 c){ return vec3(texture2D(uLut, vec2(c.r, 0.75)).r, texture2D(uLut, vec2(c.g, 0.75)).g, texture2D(uLut, vec2(c.b, 0.75)).b); }\n" +
            "float lumOf(vec3 c){ return dot(c, vec3(0.2113, 0.7148, 0.0742)); }\n" +
            "void main(){\n" +
            "  vec3 c = clamp(texture2D(sTex, vTex).rgb, 0.0, 1.0);\n" +
            "  if (abs(uExpo - 1.0) > 0.001) c = clamp(c * uExpo, 0.0, 1.0);\n" +
            "  if (uEmpty < 0.5) {\n" +
            "    vec3 a = ca(c);\n" +
            "    if (uMix > 0.001 && uB > 0.5) a = mix(a, cb(c), uMix);\n" +
            "    if (uHalo > 0.001) { float lv = lumOf(a); float w = lv * lv; a += uHaloColor * (uHalo * 0.55 * w * w); }\n" +
            "    c = a;\n" +
            "  }\n" +
            "  if (uGrain > 0.001) {\n" +
            "    float n = rnd(gl_FragCoord.xy * 1.35 + uSeed);\n" +
            "    float w = 0.35 + 0.65 * (1.0 - abs(2.0 * lumOf(c) - 1.0));\n" +
            "    c += (n - 0.5) * 0.10 * uGrain * w;\n" +
            "  }\n" +
            "  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n" +
            "}"
        prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(prog, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(prog)
        aPos = GLES20.glGetAttribLocation(prog, "aPos")
        aTex = GLES20.glGetAttribLocation(prog, "aTex")
        uLut = GLES20.glGetUniformLocation(prog, "uLut")
        uEmpty = GLES20.glGetUniformLocation(prog, "uEmpty")
        uMix = GLES20.glGetUniformLocation(prog, "uMix")
        uB = GLES20.glGetUniformLocation(prog, "uB")
        uGrain = GLES20.glGetUniformLocation(prog, "uGrain")
        uHalo = GLES20.glGetUniformLocation(prog, "uHalo")
        uHaloColor = GLES20.glGetUniformLocation(prog, "uHaloColor")
        uSeed = GLES20.glGetUniformLocation(prog, "uSeed")
        uExpo = GLES20.glGetUniformLocation(prog, "uExpo")

        // texture nguồn OES (phải có tên trước khi tạo SurfaceTexture)
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val s = SurfaceTexture(tex)
        s.setDefaultBufferSize(camW, camH)
        s.setOnFrameAvailableListener({ onFrame() }, handler)
        camSt = s
        val surf = Surface(s)
        camSurface = surf

        // texture LUT 256×2, lọc LINEAR để nội suy mượt: hàng trên = LUT đang dùng, hàng dưới = LUT để hoà màu
        GLES20.glGenTextures(1, t, 0)
        lutTex = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        uploadLut()
        return surf
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    private fun wrap180(a: Float): Float {
        var x = a % 360f
        if (x > 180f) x -= 360f
        if (x <= -180f) x += 360f
        return x
    }

    private fun theta(): Float = if (horizonOn()) wrap180(tiltProvider()) else 0f

    /**
     * Cỡ vùng lấy từ cảm biến cho khung có tỉ lệ [ar] (rộng/cao của HÌNH, 0 = tràn khung nhìn [vw]×[vh]).
     *
     * Vì cảm biến có thể bị xoay 90° so với hình đứng, trục "rộng" của hình có thể là trục dọc của cảm biến.
     * Trả về (sw, sh) theo **trục cảm biến** (sw cùng trục với [wp], sh cùng trục với [hp]) để phép chia khi
     * chuẩn hoá toạ độ là đúng – nếu không, hình sẽ bị kéo giãn theo một chiều.
     */
    private fun sourceDims(ar: Float, vw: Int, vh: Int): Pair<Float, Float> {
        // hình đứng (ar <= 1) thì trục dọc của cảm biến là chiều cao hình
        val rotated = sensorOrientation % 180 == 90
        if (ar <= 0f) {
            // tràn khung nhìn: lấy đúng tỉ lệ cửa sổ, tối đa bằng cảm biến
            val z = min(wp / vw, hp / vh)
            return Pair(vw * z, vh * z)
        }
        // hình cao (ar < 1) ↔ cạnh ngắn của hình là trục X cảm biến (khi cảm biến xoay 90°)
        val tall = ar < 1f
        val xIsShort = (rotated == tall)
        return if (xIsShort) {
            val hImg = min(hp, wp / ar)     // chiều cao hình (trục Y cảm biến)
            Pair(hImg * ar, hImg)
        } else {
            val wImg = min(wp, hp * ar)     // chiều rộng hình (trục Y cảm biến)
            Pair(wImg, wImg / ar)
        }
    }

    /** Hệ số zoom nhỏ nhất để khung [wo]×[ho] sau khi xoay [thetaDeg] vẫn phủ kín vùng [sw]×[sh]. */
    private fun bridge(wo: Float, ho: Float, sw: Float, sh: Float, thetaDeg: Float): Float {
        val th = Math.toRadians(thetaDeg.toDouble())
        val c = abs(cos(th)).toFloat()
        val s = abs(sin(th)).toFloat()
        return min(sw / (wo * c + ho * s), sh / (wo * s + ho * c))
    }

    /** Ghi LUT vào texture (hàng trên = [a], hàng dưới = [b] nếu đang hoà màu). */
    private fun uploadLut() {
        if (dpy == EGL14.EGL_NO_DISPLAY || lutTex == 0) return
        val n = VideoLook.LUT_N
        val a = lutA ?: neutralLut()
        val b = lutB
        // 257 mục theo chiều ngang: mục thứ 256 lặp lại mục cuối để toạ độ 1.0 không bị lẫn sang hàng khác
        val data = FloatArray((n + 1) * 2 * 4)
        for (i in 0 until n) {
            data[i * 4] = a[i]
            data[i * 4 + 1] = a[n + i]
            data[i * 4 + 2] = a[2 * n + i]
            data[i * 4 + 3] = 1f
        }
        val bb = b ?: a
        for (i in 0 until n) {
            val o = (n + 1) * 4 + i * 4
            data[o] = bb[i]
            data[o + 1] = bb[n + i]
            data[o + 2] = bb[2 * n + i]
            data[o + 3] = 1f
        }
        // mục đệm cuối hàng = mục cuối
        for (r in 0 until 2) {
            val src = r * (n + 1) * 4 + (n - 1) * 4
            val dst = r * (n + 1) * 4 + n * 4
            for (k in 0 until 4) data[dst + k] = data[src + k]
        }
        val fb = buf(data)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n + 1, 2, 0, GLES20.GL_RGBA, GLES20.GL_FLOAT, fb)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private var neutralCache: FloatArray? = null
    private fun neutralLut(): FloatArray {
        neutralCache?.let { return it }
        val n = VideoLook.LUT_N
        val a = FloatArray(n * 4)
        for (i in 0 until n) {
            val v = i / 255f
            a[i] = v; a[n + i] = v; a[2 * n + i] = v; a[3 * n + i] = v
        }
        neutralCache = a
        return a
    }

    private var mixStart = 0L
    private var crossfading = false

    /** Chốt xong một lần hoà màu: LUT mới thành LUT hiện tại. */
    private fun checkCrossfade() {
        if (!crossfading) return
        if (System.currentTimeMillis() - mixStart >= 260) {
            lutA = lutB
            lutB = null
            useB = false
            crossfading = false
            uploadLut()
        }
    }

    private fun mixAmount(): Float =
        ((System.currentTimeMillis() - mixStart) / 260f).coerceIn(0f, 1f)

    /**
     * Vẽ cảnh vào khung đích [vw]×[vh] (điểm ảnh của khung đó), tỉ lệ xuất [ar] (0 = tràn khung nhìn).
     * Viewport luôn đồng tỉ lệ nên hình không bao giờ bị kéo giãn; phần thừa tô đen.
     */
    private fun drawScene(vw: Int, vh: Int, ar: Float, expo: Float) {
        val th = theta()
        val (sw, sh) = sourceDims(ar, vw, vh)
        // khung đích: đúng tỉ lệ của HÌNH (ar), không phải tỉ lệ của vùng cắt trên cảm biến
        var ow = vw.toFloat()
        var oh = vh.toFloat()
        if (ar > 0f) {
            oh = vw / ar
            if (oh > vh) { oh = vh.toFloat(); ow = vh * ar }
        }
        // Hệ số zoom: khung ow×oh (điểm ảnh nguồn) sau khi xoay phải nằm gọn trong vùng lấy sw×sh
        val kz = bridge(ow, oh, sw, sh, th) / zoom.coerceIn(1f, 12f)
        val thRad = Math.toRadians(th.toDouble())
        val c = cos(thRad).toFloat()
        val s = sin(thRad).toFloat()
        val so = sensorOrientation
        val xs = floatArrayOf(-1f, 1f, -1f, 1f)
        val ys = floatArrayOf(-1f, -1f, 1f, 1f)
        for (i in 0 until 4) {
            val qx = xs[i] * ow / 2f * kz
            val qy = ys[i] * oh / 2f * kz
            // xoay khung theo góc nghiêng của máy để đường chân trời nằm ngang
            val rx = qx * c + qy * s
            val ry = -qx * s + qy * c
            // chuẩn hoá theo CẢ cảm biến (không theo vùng lấy) → cắt giữa đúng tỉ lệ, không kéo giãn
            var nu = rx / (wp / 2f)
            var nv = ry / (hp / 2f)
            if (mirror) nu = -nu
            // gắn hướng cảm biến (như bản trước đã chạy đúng)
            var a: Float
            var b: Float
            when (so) {
                90 -> { a = -nv; b = nu }
                270 -> { a = nv; b = -nu }
                180 -> { a = -nu; b = -nv }
                else -> { a = nu; b = nv }
            }
            val u = (a + 1f) / 2f
            val v = (b + 1f) / 2f
            texBuf.put(i * 2, st[0] * u + st[4] * v + st[12])
            texBuf.put(i * 2 + 1, st[1] * u + st[5] * v + st[13])
        }
        texBuf.position(0)
        GLES20.glViewport((vw - ow.toInt()) / 2, (vh - oh.toInt()) / 2, max(2, ow.toInt()), max(2, oh.toInt()))
        GLES20.glUseProgram(prog)
        GLES20.glUniform1i(uLut, 1)
        GLES20.glUniform1f(uEmpty, if (emptyNow) 1f else 0f)
        GLES20.glUniform1f(uMix, mixAmount())
        GLES20.glUniform1f(uB, if (useB) 1f else 0f)
        GLES20.glUniform1f(uGrain, grainNow)
        GLES20.glUniform1f(uHalo, haloNow)
        GLES20.glUniform3f(uHaloColor, haloColor[0], haloColor[1], haloColor[2])
        GLES20.glUniform1f(uSeed, (frameNo % 61) * 0.37f)
        GLES20.glUniform1f(uExpo, expo)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 8, posBuf)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 8, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun onFrame() {
        val s = camSt ?: return
        if (previewEgl == EGL14.EGL_NO_SURFACE) return
        try {
            checkCrossfade()
            EGL14.eglMakeCurrent(dpy, previewEgl, previewEgl, ctx)
            s.updateTexImage()
            s.getTransformMatrix(st)
            val ts = s.timestamp
            val sw = IntArray(1)
            val sh = IntArray(1)
            EGL14.eglQuerySurface(dpy, previewEgl, EGL14.EGL_WIDTH, sw, 0)
            EGL14.eglQuerySurface(dpy, previewEgl, EGL14.EGL_HEIGHT, sh, 0)
            GLES20.glViewport(0, 0, sw[0], sh[0])
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            drawScene(sw[0], sh[0], if (recording) recAspect else aspect, previewExpo())
            EGL14.eglSwapBuffers(dpy, previewEgl)
            if (recording && recEgl != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(dpy, recEgl, recEgl, ctx)
                GLES20.glViewport(0, 0, recW, recH)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                drawScene(recW, recH, recAspect, recExpo * Math.pow(2.0, (userEv / 2f).toDouble()).toFloat())
                EGLExt.eglPresentationTimeANDROID(dpy, recEgl, ts)
                EGL14.eglSwapBuffers(dpy, recEgl)
                EGL14.eglMakeCurrent(dpy, previewEgl, previewEgl, ctx)
                checkCrossfade()
            }
            frameNo++
        } catch (_: Throwable) {
        }
    }

    /**
     * Bù sáng khi zoom: giữ độ sáng gần như không đổi (zoom 2× ≈ +1/3 EV, 4× ≈ +1 EV), rồi cộng thêm
     * bù sáng tay của người dùng ([userEv], mỗi EV ×√2).
     */
    private fun expoFor(zoomNow: Float): Float {
        val z = if (expoComp) (1f + (zoomNow.coerceIn(1f, 12f) - 1f) * 0.36f).coerceIn(1f, 3.4f) else 1f
        val ev = Math.pow(2.0, (userEv / 2f).toDouble()).toFloat()
        return (z * ev).coerceIn(0.25f, 4f)
    }

    private fun previewExpo(): Float = expoFor(zoom)

    /**
     * Bắt đầu ghi. [ar] = tỉ lệ khung ghi, [w]×[h] = cỡ khung ghi (phải đúng tỉ lệ [ar]),
     * [zoomAt] = zoom lúc bắt đầu (dùng để tính bù sáng cho toàn bộ clip).
     */
    @Synchronized
    fun startRecording(recSurface: Surface, ar: Float, w: Int, h: Int, zoomAt: Float) {
        recAspect = ar
        recW = w
        recH = h
        recExpo = expoFor(zoomAt)
        recEgl = EGL14.eglCreateWindowSurface(dpy, cfg, recSurface, intArrayOf(EGL14.EGL_NONE), 0)
        recording = true
    }

    fun stopRecording() {
        recording = false
        try { EGL14.eglMakeCurrent(dpy, previewEgl, previewEgl, ctx) } catch (_: Throwable) {}
        if (recEgl != EGL14.EGL_NO_SURFACE) {
            try { EGL14.eglDestroySurface(dpy, recEgl) } catch (_: Throwable) {}
            recEgl = EGL14.EGL_NO_SURFACE
        }
    }

    /**
     * Kích thước khung ghi (số chẵn) cho tỉ lệ hình [ar] và cạnh ngắn [shortSide] (~720/1080/2160).
     * Khung ghi nằm trong khung cảm biến đúng như khung xem trước nên hình ra khớp màn hình.
     */
    fun recordSize(ar: Float, shortSide: Int): Pair<Int, Int> {
        // cạnh ngắn của hình = shortSide, cạnh còn lại theo đúng tỉ lệ
        val dW: Float
        val dH: Float
        if (ar >= 1f) { dH = shortSide.toFloat(); dW = shortSide * ar }
        else { dW = shortSide.toFloat(); dH = shortSide / ar }
        var w = ((dW).toInt() / 2 * 2)
        var h = ((dH).toInt() / 2 * 2)
        // không vượt quá vùng cảm biến lấy được (theo cả hai trục)
        val maxW = wp.toInt() / 2 * 2
        val maxH = hp.toInt() / 2 * 2
        if (w > maxW || h > maxH) {
            val k = min(maxW.toFloat() / w, maxH.toFloat() / h)
            w = (w * k).toInt() / 2 * 2
            h = (h * k).toInt() / 2 * 2
        }
        return Pair(max(2, w), max(2, h))
    }

    fun release() {
        recording = false
        try { camSt?.setOnFrameAvailableListener(null) } catch (_: Throwable) {}
        try {
            if (recEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, recEgl)
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (previewEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, previewEgl)
            if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
            EGL14.eglReleaseThread()
        } catch (_: Throwable) {
        }
        try { if (lutTex != 0) { val a = intArrayOf(lutTex); GLES20.glDeleteTextures(1, a, 0) } } catch (_: Throwable) {}
        lutTex = 0
        recEgl = EGL14.EGL_NO_SURFACE
        previewEgl = EGL14.EGL_NO_SURFACE
        ctx = EGL14.EGL_NO_CONTEXT
        try { camSurface?.release() } catch (_: Throwable) {}
        try { camSt?.release() } catch (_: Throwable) {}
        camSurface = null
        camSt = null
    }
}
