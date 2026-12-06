package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.ColorMatrix

/**
 * Bộ lọc màu lấy cảm hứng từ phong cách "Natural Colour" của Hasselblad:
 * tương phản mềm, đen hơi nâng, bão hoà vừa phải, tông da trung thực.
 * Cùng một công thức được dùng cho ảnh xuất (LUT từng kênh) và xem trước (ColorMatrix xấp xỉ).
 *
 * Bộ "HB ..." là bản xấp xỉ gần nhất (inspired-by) của các look Hasselblad
 * (Natural / Vivid / Chrome / Mono / Film ...) — không phải LUT chính thức của hãng.
 * Các bộ gốc 0..6 giữ nguyên thứ tự để cài đặt cũ không bị lệch.
 */
data class XpanFilter(
    val name: String,
    val contrast: Float = 1f,   // 1 = giữ nguyên, >1 = đường cong chữ S mạnh hơn
    val lift: Float = 0f,       // nâng vùng tối (0..0.05)
    val sat: Float = 1f,
    val r: Float = 1f,          // cân bằng màu (gain từng kênh)
    val g: Float = 1f,
    val b: Float = 1f,
    val mono: Boolean = false,
    val temp: Float = 0f,       // -1 (lạnh) .. 1 (ấm)
    val tint: Float = 0f,       // -1 (xanh lá) .. 1 (tím hồng)
    val black: Float = 0f,      // điểm đen (0..0.08) — ép vùng tối
    val white: Float = 1f,      // điểm trắng (0.92..1) — nén vùng sáng
    val grain: Float = 0f,      // hạt film (0..1)
    val vignette: Float = 0f,   // tối góc (0..1)
    val sepia: Boolean = false
) {
    val isIdentity: Boolean
        get() = contrast == 1f && lift == 0f && sat == 1f && r == 1f && g == 1f && b == 1f && !mono &&
            temp == 0f && tint == 0f && black == 0f && white == 1f && grain == 0f && vignette == 0f && !sepia

    /** Gain hiệu dụng sau temp/tint (dùng chung cho ảnh + shader video). */
    fun effR(): Float = r * (1f + temp * 0.09f + tint * 0.05f)
    fun effG(): Float = g * (1f - tint * 0.05f)
    fun effB(): Float = b * (1f - temp * 0.09f + tint * 0.05f)

    private fun lut(gain: Float): IntArray {
        val a = ((contrast - 1f) * 2.5f).coerceIn(-1f, 1f)
        return IntArray(256) { i ->
            var x = (i / 255f * gain).coerceIn(0f, 1f)
            val s = x * x * (3f - 2f * x)
            x = x * (1f - a) + s * a
            x = black + x * (white - black)
            x = lift + x * (1f - lift)
            (x * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
    }

    /** Áp dụng trực tiếp lên bitmap (mutable), xử lý theo dải để tiết kiệm bộ nhớ. */
    fun apply(bmp: Bitmap) {
        if (isIdentity) return
        val lr = lut(effR())
        val lg = lut(effG())
        val lb = lut(effB())
        val satQ = (sat * 256f).toInt()
        val w = bmp.width
        val h = bmp.height
        val rows = 128
        val buf = IntArray(w * rows)
        val grainAmp = grain * 20f
        val hasGrain = grain > 0.001f
        val hasVig = vignette > 0.001f
        var y = 0
        while (y < h) {
            val n = minOf(rows, h - y)
            bmp.getPixels(buf, 0, w, 0, y, w, n)
            for (i in 0 until w * n) {
                val p = buf[i]
                var rr = lr[(p shr 16) and 255]
                var gg = lg[(p shr 8) and 255]
                var bb = lb[p and 255]
                val l = (rr * 54 + gg * 183 + bb * 19) shr 8
                if (sepia) {
                    rr = (l * 1.07f).toInt().coerceIn(0, 255)
                    gg = (l * 0.74f).toInt().coerceIn(0, 255)
                    bb = (l * 0.43f).toInt().coerceIn(0, 255)
                } else if (mono) {
                    rr = l; gg = l; bb = l
                } else if (satQ != 256) {
                    rr = (l + (((rr - l) * satQ) shr 8)).coerceIn(0, 255)
                    gg = (l + (((gg - l) * satQ) shr 8)).coerceIn(0, 255)
                    bb = (l + (((bb - l) * satQ) shr 8)).coerceIn(0, 255)
                }
                if (hasGrain || hasVig) {
                    val px = i % w
                    val py = y + i / w
                    var f = 1f
                    if (hasVig) {
                        val nx = (px.toFloat() / w - 0.5f) * 2f
                        val ny = (py.toFloat() / h - 0.5f) * 2f
                        val d2 = (nx * nx + ny * ny) * 0.5f
                        f = 1f - vignette * d2 * 0.55f
                    }
                    var noise = 0f
                    if (hasGrain) {
                        var hh = px * 374761393 + py * 668265263
                        hh = (hh xor (hh shr 13)) * 1274126177
                        noise = (((hh shr 8) and 255) / 255f - 0.5f) * grainAmp
                    }
                    rr = (rr * f + noise).toInt().coerceIn(0, 255)
                    gg = (gg * f + noise).toInt().coerceIn(0, 255)
                    bb = (bb * f + noise).toInt().coerceIn(0, 255)
                }
                buf[i] = (p and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
            }
            bmp.setPixels(buf, 0, w, 0, y, w, n)
            y += n
        }
    }

    /** Ma trận xấp xỉ để xem trước trực tiếp trên TextureView. */
    fun previewMatrix(): ColorMatrix {
        if (sepia) {
            val cm = ColorMatrix()
            cm.setSaturation(0f)
            val scale = (1f - lift) * (white - black) * contrast
            val off = 255f * (lift + black)
            val m = ColorMatrix(
                floatArrayOf(
                    scale * 0.393f, scale * 0.769f, scale * 0.189f, 0f, off,
                    scale * 0.349f, scale * 0.686f, scale * 0.168f, 0f, off,
                    scale * 0.272f, scale * 0.534f, scale * 0.131f, 0f, off,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(m)
            return cm
        }
        val cm = ColorMatrix()
        cm.setSaturation(if (mono) 0f else sat)
        val scale = (1f - lift) * (white - black) * contrast
        val off = 255f * (lift + black + (1f - lift) * 0.5f * (1f - contrast) * (white - black))
        val m = ColorMatrix(
            floatArrayOf(
                scale * effR(), 0f, 0f, 0f, off,
                0f, scale * effG(), 0f, 0f, off,
                0f, 0f, scale * effB(), 0f, off,
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(m)
        return cm
    }

    companion object {
        // 0..6 giữ nguyên (cài đặt cũ lưu theo index). Từ 7 trở đi là bộ HB bổ sung.
        val all: List<XpanFilter> = listOf(
            XpanFilter("Original"),
            XpanFilter("Natural", contrast = 1.06f, lift = 0.012f, sat = 0.94f, r = 1.01f, b = 0.985f),
            XpanFilter("Portrait", contrast = 1.02f, lift = 0.02f, sat = 0.92f, r = 1.03f, b = 0.97f),
            XpanFilter("Landscape", contrast = 1.10f, lift = 0.008f, sat = 1.06f, g = 1.01f, b = 1.01f),
            XpanFilter("XPan Chrome", contrast = 1.14f, lift = 0.025f, sat = 0.85f, r = 1.01f, b = 1.02f),
            XpanFilter("Golden Hour", contrast = 1.05f, lift = 0.01f, sat = 1.0f, r = 1.05f, g = 1.01f, b = 0.93f),
            XpanFilter("Mono", contrast = 1.18f, lift = 0.015f, mono = true),
            // ---- Bộ HB (xấp xỉ các look Hasselblad) ----
            XpanFilter("HB Vivid", contrast = 1.18f, lift = 0.005f, sat = 1.22f, r = 1.02f, b = 0.99f, temp = 0.1f),
            XpanFilter("HB Soft", contrast = 0.94f, lift = 0.035f, sat = 0.88f, r = 1.01f, b = 1.01f, temp = -0.05f),
            XpanFilter("HB Film Chrome", contrast = 1.05f, lift = 0.03f, sat = 0.78f, b = 1.03f, temp = -0.1f, white = 0.96f),
            XpanFilter("HB Night", contrast = 1.22f, sat = 0.92f, r = 0.98f, b = 1.04f, temp = -0.25f, black = 0.04f, white = 0.97f, vignette = 0.25f),
            XpanFilter("HB Vintage", contrast = 1.0f, lift = 0.04f, sat = 0.82f, r = 1.04f, b = 0.94f, temp = 0.35f, white = 0.95f, grain = 0.35f, vignette = 0.3f),
            XpanFilter("HB Film 400", contrast = 1.08f, lift = 0.015f, sat = 0.96f, r = 1.03f, b = 0.97f, temp = 0.15f, grain = 0.25f),
            XpanFilter("HB Film 800", contrast = 1.16f, lift = 0.01f, sat = 0.9f, b = 1.02f, temp = -0.1f, grain = 0.55f, vignette = 0.15f),
            XpanFilter("HB Teal Orange", contrast = 1.14f, lift = 0.01f, sat = 1.08f, r = 1.06f, g = 0.99f, b = 0.94f, temp = 0.3f, tint = -0.15f),
            XpanFilter("HB Arctic", contrast = 1.1f, lift = 0.02f, sat = 0.8f, r = 0.99f, g = 1.01f, b = 1.06f, temp = -0.4f),
            XpanFilter("HB Amber", contrast = 1.06f, lift = 0.015f, sat = 1.05f, r = 1.07f, g = 1.01f, b = 0.92f, temp = 0.5f),
            XpanFilter("HB Faded", contrast = 0.92f, lift = 0.055f, sat = 0.72f, b = 1.01f, white = 0.94f),
            XpanFilter("HB Punch", contrast = 1.28f, sat = 1.28f, r = 1.02f, b = 0.98f, black = 0.02f),
            XpanFilter("HB Skin", contrast = 0.98f, lift = 0.025f, sat = 0.9f, r = 1.05f, b = 0.96f, temp = 0.2f),
            XpanFilter("HB Detail", contrast = 1.12f, black = 0.01f, white = 0.99f),
            XpanFilter("HB Noir", contrast = 1.3f, lift = 0.01f, mono = true, black = 0.03f, vignette = 0.2f),
            XpanFilter("HB Sepia", contrast = 1.08f, lift = 0.02f, temp = 0.2f, grain = 0.2f, vignette = 0.2f, sepia = true),
            XpanFilter("HB Cool Mono", contrast = 1.15f, lift = 0.02f, mono = true, temp = -0.2f),
            XpanFilter("HB Sunset", contrast = 1.1f, lift = 0.01f, sat = 1.12f, r = 1.06f, g = 1.0f, b = 0.92f, temp = 0.45f, vignette = 0.12f)
        )

        /** Ma trận đảo âm bản dùng cho hiệu ứng màn trập. */
        fun invertMatrix(): ColorMatrix = ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }
}
