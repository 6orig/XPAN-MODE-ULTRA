package com.xpanmode.app

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * AI Enhancer chạy hoàn toàn trên máy (không gửi ảnh đi đâu, không tải model ngoài):
 * phân tích nội dung ảnh (nhiễu / mờ / phơi sáng / màu) rồi tự chọn thông số
 * khử nhiễu, làm nét, tương phản cục bộ và cân bằng màu cho phù hợp.
 * Không dùng thư viện ngoài để giữ APK nhẹ và build ổn định.
 */
object AiEnhancer {
    data class Analysis(
        val noise: Float,       // 0..1 (cao = nhiễu nhiều)
        val blur: Float,        // 0..1 (cao = mờ)
        val exposure: Float,    // mean luma 0..1
        val saturation: Float   // mean sat 0..1
    )

    private const val THUMB = 256

    /** Phân tích nhanh trên bản thu nhỏ (rẻ, không tốn RAM). */
    fun analyze(bmp: Bitmap): Analysis {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return Analysis(0f, 0f, 0.5f, 0.5f)
        val scale = THUMB.toFloat() / maxOf(w, h)
        val tw = (w * scale).toInt().coerceAtLeast(16)
        val th = (h * scale).toInt().coerceAtLeast(16)
        val thumb = if (tw == w && th == h) bmp else Bitmap.createScaledBitmap(bmp, tw, th, true)
        try {
            val px = IntArray(tw * th)
            thumb.getPixels(px, 0, tw, 0, 0, tw, th)
            var sumL = 0.0
            var sumS = 0.0
            var lapSum = 0.0
            var lapN = 0
            var hfSum = 0.0
            var hfN = 0
            fun luma(p: Int) = ((p shr 16) and 255) * 0.299 + ((p shr 8) and 255) * 0.587 + (p and 255) * 0.114
            for (y in 1 until th - 1) {
                for (x in 1 until tw - 1) {
                    val i = y * tw + x
                    val p = px[i]
                    val l = luma(p)
                    sumL += l
                    val mx = maxOf((p shr 16) and 255, (p shr 8) and 255, p and 255)
                    val mn = minOf((p shr 16) and 255, (p shr 8) and 255, p and 255)
                    sumS += if (mx == 0) 0.0 else (mx - mn).toDouble() / mx
                    val c = l
                    val lap = abs(4 * c - luma(px[i - 1]) - luma(px[i + 1]) - luma(px[i - tw]) - luma(px[i + tw]))
                    lapSum += lap
                    lapN++
                    // nhiễu: phần dư tần số cao sau khi làm mượt 3 điểm
                    val smooth = (luma(px[i - 1]) + l * 2 + luma(px[i + 1])) / 4.0
                    hfSum += abs(l - smooth)
                    hfN++
                }
            }
            val n = (tw * th).toDouble()
            val meanL = sumL / n / 255.0
            val meanS = sumS / n
            val lap = if (lapN > 0) lapSum / lapN / 255.0 else 0.0
            val hf = if (hfN > 0) hfSum / hfN / 255.0 else 0.0
            // lap thấp = mờ; hf cao so với lap = nhiễu
            val blur = (1.0 - (lap * 18.0).coerceIn(0.0, 1.0)).toFloat()
            val noise = (hf * 14.0).coerceIn(0.0, 1.0).toFloat()
            return Analysis(noise, blur, meanL.toFloat(), meanS.toFloat())
        } finally {
            if (thumb !== bmp) thumb.recycle()
        }
    }

    /**
     * Nâng chất lượng ảnh tại chỗ (bitmap mutable). strength 0..1.
     * Pipeline: gamma phơi sáng -> cân bằng trắng -> khử nhiễu song phương ->
     * làm nét unsharp -> tương phản/bão hoà thích ứng.
     * Mọi lỗi/OOM đều được nuốt để không làm hỏng ảnh gốc.
     */
    fun enhance(bmp: Bitmap, strength: Float = 0.7f) {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return
        val s = strength.coerceIn(0f, 1f)
        if (s <= 0.01f) return
        try {
            val a = analyze(bmp)
            val gamma = gammaFor(a.exposure, s)
            val wb = whiteBalanceGains(bmp, a, s)
            // ảnh quá lớn (cảm biến cao MP): bỏ khử nhiễu nặng để tránh chậm/OOM,
            // chỉ giữ LUT + làm nét nhẹ, vẫn nâng chất lượng mà ổn định.
            val big = bmp.width * bmp.height > 18_000_000
            val denoiseAmt = if (big) 0f else (0.25f + a.noise * 0.75f) * s
            val sharpenAmt = (0.35f + a.blur * 0.85f) * s
            val contrastAmt = (0.12f + a.blur * 0.2f) * s
            val satAmt = satFor(a.saturation, s)
            runPipeline(bmp, gamma, wb[0], wb[1], wb[2], denoiseAmt, sharpenAmt, contrastAmt, satAmt)
        } catch (_: Throwable) {
            // Giữ ảnh gốc, không crash.
        }
    }

    /**
     * Nâng chất lượng KHÔNG phân tích (dành cho video, xử lý từng khung nhanh):
     * dùng thông số cố định ổn định, chỉ chạy LUT + làm nét nhẹ, không khử nhiễu
     * nặng để giữ tốc độ khung. Mọi lỗi được nuốt.
     */
    fun enhanceFrame(bmp: Bitmap, strength: Float = 0.6f) {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return
        val s = strength.coerceIn(0f, 1f)
        if (s <= 0.01f) return
        try {
            // gamma nhẹ về 1.0, WB trung tính, tương phản + bão hoà + làm nét nhẹ
            runPipeline(bmp, 1.02f, 1f, 1f, 1f, 0f, 0.45f * s, 0.12f * s, 1.12f)
        } catch (_: Throwable) {
        }
    }

    private fun gammaFor(exposure: Float, s: Float): Float {
        // mean 0.5 là chuẩn; tối -> gamma < 1 (sáng lên), sáng -> gamma > 1
        val target = 0.5f
        val diff = (target - exposure) * 1.6f * s
        return (1f + diff).coerceIn(0.75f, 1.35f)
    }

    private fun satFor(meanSat: Float, s: Float): Float {
        // Ảnh nhạt -> tăng bão hoà; ảnh rực quá -> giảm nhẹ
        val want = 0.42f
        return (1f + (want - meanSat) * 0.9f * s).coerceIn(0.85f, 1.35f)
    }

    private fun whiteBalanceGains(bmp: Bitmap, a: Analysis, s: Float): FloatArray {
        // Gray-world trên bản thu nhỏ, clamp an toàn.
        val w = bmp.width
        val h = bmp.height
        val scale = 128f / maxOf(w, h)
        val tw = (w * scale).toInt().coerceAtLeast(8)
        val th = (h * scale).toInt().coerceAtLeast(8)
        val thumb = if (tw == w && th == h) bmp else Bitmap.createScaledBitmap(bmp, tw, th, true)
        try {
            val px = IntArray(tw * th)
            thumb.getPixels(px, 0, tw, 0, 0, tw, th)
            var sr = 0.0; var sg = 0.0; var sb = 0.0
            for (p in px) {
                sr += (p shr 16) and 255
                sg += (p shr 8) and 255
                sb += p and 255
            }
            val n = px.size.toDouble()
            val mr = sr / n; val mg = sg / n; val mb = sb / n
            val mean = (mr + mg + mb) / 3.0
            if (mean < 1.0) return floatArrayOf(1f, 1f, 1f)
            fun gain(m: Double): Float {
                val g = (mean / m).toFloat()
                // trộn với 1 theo strength để không đổi màu quá đà
                return (1f + (g - 1f) * 0.55f * s).coerceIn(0.85f, 1.18f)
            }
            return floatArrayOf(gain(mr), gain(mg), gain(mb))
        } finally {
            if (thumb !== bmp) thumb.recycle()
        }
    }

    private fun runPipeline(
        bmp: Bitmap, gamma: Float, wr: Float, wg: Float, wb: Float,
        denoiseAmt: Float, sharpenAmt: Float, contrastAmt: Float, satAmt: Float
    ) {
        val w = bmp.width
        val h = bmp.height
        // LUT gamma + WB + tương phản (S-curve nhẹ)
        val lutR = buildLut(gamma, wr, contrastAmt)
        val lutG = buildLut(gamma, wg, contrastAmt)
        val lutB = buildLut(gamma, wb, contrastAmt)
        val satQ = (satAmt * 256f).roundToInt()
        val rows = 128
        // đệm tái dụng theo luồng (tránh GC áp suất khi xử lý từng khung video)
        val buf = ensureBuf(bufTL, w * rows)
        var y = 0
        while (y < h) {
            val n = minOf(rows, h - y)
            bmp.getPixels(buf, 0, w, 0, y, w, n)
            // 1) LUT + bão hoà
            for (i in 0 until w * n) {
                val p = buf[i]
                var rr = lutR[(p shr 16) and 255]
                var gg = lutG[(p shr 8) and 255]
                var bb = lutB[p and 255]
                if (satQ != 256) {
                    val l = (rr * 54 + gg * 183 + bb * 19) shr 8
                    rr = (l + (((rr - l) * satQ) shr 8)).coerceIn(0, 255)
                    gg = (l + (((gg - l) * satQ) shr 8)).coerceIn(0, 255)
                    bb = (l + (((bb - l) * satQ) shr 8)).coerceIn(0, 255)
                }
                buf[i] = (p and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
            }
            // 2) Khử nhiễu song phương 3x3 (giữ cạnh) — chỉ khi cần
            if (denoiseAmt > 0.03f) bilateral(buf, w, n, denoiseAmt)
            // 3) Làm nét unsharp: out = in + amt*(in - blur(in))
            if (sharpenAmt > 0.03f) {
                val blur = ensureBuf(blurTL, w * n)
                boxBlur(buf, blur, w, n)
                val k = (sharpenAmt * 1.6f * 256f).roundToInt()
                for (i in 0 until w * n) {
                    val p = buf[i]
                    val bp = blur[i]
                    var rr = (p shr 16) and 255
                    var gg = (p shr 8) and 255
                    var bb = p and 255
                    rr += (((rr - ((bp shr 16) and 255)) * k) shr 8)
                    gg += (((gg - ((bp shr 8) and 255)) * k) shr 8)
                    bb += (((bb - (bp and 255)) * k) shr 8)
                    buf[i] = (p and 0xFF000000.toInt()) or
                        (rr.coerceIn(0, 255) shl 16) or (gg.coerceIn(0, 255) shl 8) or bb.coerceIn(0, 255)
                }
            }
            bmp.setPixels(buf, 0, w, 0, y, w, n)
            y += n
        }
    }

    private fun buildLut(gamma: Float, gain: Float, contrastAmt: Float): IntArray {
        val a = (contrastAmt * 1.4f).coerceIn(0f, 0.5f)
        return IntArray(256) { i ->
            var x = (i / 255f * gain).coerceIn(0f, 1f)
            x = Math.pow(x.toDouble(), gamma.toDouble()).toFloat().coerceIn(0f, 1f)
            val s = x * x * (3f - 2f * x)
            x = x * (1f - a) + s * a
            (x * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
    }

    /** Song phương 3x3: trung bình có trọng số theo chênh lệch sáng (giữ cạnh). */
    private fun bilateral(buf: IntArray, w: Int, n: Int, amt: Float) {
        val src = buf.copyOf()
        // sigma màu: càng nhiều nhiễu càng mạnh
        val sigma = 18f + amt * 42f
        val inv = 1f / (2f * sigma * sigma)
        val spatial = floatArrayOf(0.25f, 0.5f, 0.25f, 0.5f, 1f, 0.5f, 0.25f, 0.5f, 0.25f)
        for (ry in 0 until n) {
            for (rx in 0 until w) {
                val idx = ry * w + rx
                val cp = src[idx]
                val cr = (cp shr 16) and 255
                val cg = (cp shr 8) and 255
                val cb = cp and 255
                var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                var k = 0
                for (dy in -1..1) {
                    val yy = ry + dy
                    if (yy < 0 || yy >= n) { k += 3; continue }
                    for (dx in -1..1) {
                        val xx = rx + dx
                        if (xx < 0 || xx >= w) { k++; continue }
                        val np = src[yy * w + xx]
                        val dr = ((np shr 16) and 255) - cr
                        val dg = ((np shr 8) and 255) - cg
                        val db = (np and 255) - cb
                        val d2 = dr * dr + dg * dg + db * db
                        val weight = spatial[k] * Math.exp(-d2 * inv).toFloat()
                        sr += ((np shr 16) and 255) * weight
                        sg += ((np shr 8) and 255) * weight
                        sb += (np and 255) * weight
                        sw += weight
                        k++
                    }
                }
                if (sw > 0f) {
                    // trộn theo amt để không làm mờ quá
                    val mix = (0.35f + amt * 0.6f).coerceIn(0f, 1f)
                    val rr = (cr + (sr / sw - cr) * mix).toInt().coerceIn(0, 255)
                    val gg = (cg + (sg / sw - cg) * mix).toInt().coerceIn(0, 255)
                    val bb = (cb + (sb / sw - cb) * mix).toInt().coerceIn(0, 255)
                    buf[idx] = (cp and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
    }

    /** Mờ hộp 3x3 (tách kênh) — dùng cho unsharp, ghi vào đệm out được cung cấp. */
    private fun boxBlur(src: IntArray, out: IntArray, w: Int, n: Int) {
        for (ry in 0 until n) {
            for (rx in 0 until w) {
                var sr = 0; var sg = 0; var sb = 0; var c = 0
                for (dy in -1..1) {
                    val yy = ry + dy
                    if (yy < 0 || yy >= n) continue
                    for (dx in -1..1) {
                        val xx = rx + dx
                        if (xx < 0 || xx >= w) continue
                        val p = src[yy * w + xx]
                        sr += (p shr 16) and 255
                        sg += (p shr 8) and 255
                        sb += p and 255
                        c++
                    }
                }
                if (c > 0) {
                    val idx = ry * w + rx
                    out[idx] = (src[idx] and 0xFF000000.toInt()) or
                        ((sr / c) shl 16) or ((sg / c) shl 8) or (sb / c)
                }
            }
        }
    }

    // đệm tái dụng theo luồng
    private val bufTL = ThreadLocal.withInitial { IntArray(1) }
    private val blurTL = ThreadLocal.withInitial { IntArray(1) }
    private fun ensureBuf(tl: ThreadLocal<IntArray>, size: Int): IntArray {
        var b = tl.get()
        if (b.size < size) { b = IntArray(size); tl.set(b) }
        return b
    }
}
