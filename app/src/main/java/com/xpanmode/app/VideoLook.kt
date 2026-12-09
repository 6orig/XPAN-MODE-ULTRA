package com.xpanmode.app

/**
 * Nhãn phụ của từng bộ lọc dựng sẵn (dùng chung cho chế độ ảnh và chế độ Video).
 */
fun filterCaption(name: String): String = when (name) {
    "Original" -> tr("Gốc")
    "Natural" -> tr("Tự nhiên")
    "Portrait" -> tr("Chân dung")
    "Landscape" -> tr("Phong cảnh")
    "XPan Chrome" -> "Chrome"
    "Golden Hour" -> tr("Hoàng hôn")
    "Mono" -> tr("Đen trắng")
    "Fuji Film" -> "Fuji"
    "Leica M9" -> "Leica"
    "Vivo Zeiss" -> tr("Trong trẻo")
    "Portra 400" -> tr("Da đào, mềm")
    "Ektar 100" -> tr("Rực, mịn")
    "Velvia 50" -> tr("Slide đậm")
    "Tri-X 400" -> tr("Đen trắng, hạt")
    "CineStill 800T" -> tr("Đèn đêm, quầng đỏ")
    "Kodak Gold 200" -> tr("Vàng ấm, hoài cổ")
    "Teal Orange" -> tr("Điện ảnh")
    "Cross Process" -> tr("Rửa lệch màu")
    "Faded Matte" -> tr("Mờ phẳng")
    "Blue Hour" -> tr("Nhá nhem, lạnh")
    else -> ""
}

/**
 * Bộ lọc màu của chế độ Video: dùng đúng 20 bộ lọc dựng sẵn + bảng Tone × Color + thanh cường độ như chế độ ảnh,
 * và áp lên CẢ khung xem trước lẫn video đang ghi ngay trong shader GL, nên video trong máy khớp màu với màn hình.
 *
 * Đường cong màu ở đây khớp với bộ xử lý ảnh ([XpanFilter.processor] / [PaletteSel.processor]):
 *  • mỗi kênh: LUT 256 mục (contrast dạng S-curve → lift) theo gain đã cộng nhiệt độ / tint,
 *  • trộn độ sáng theo Rec.601, độ bão hoà hoặc đen trắng,
 *  • nhuộm vùng tối / vùng sáng (sh·hi) với trọng số bình phương,
 *  • bảng Tone × Color (gamma theo Tone + bão hoà theo Color).
 * Kèm theo là hạt phim và quầng sáng (halation) cho các bộ lọc phim – trước đây hai hiệu ứng này chỉ có ở ảnh tĩnh.
 * Toàn bộ được đóng gói thành [LookParams] để shader đọc qua texture LUT.
 */
object VideoLook {

    /** Số mục của mỗi kênh trong texture LUT. */
    const val LUT_N = 256

    /** Kênh R, G, B và kênh "độ sáng sau nhuộm vùng" (dùng cho hạt / quầng sáng). */
    const val LUT_CHANNELS = 5

    /** Vị trí (0..1) theo trục Y trên texture LUT của từng kênh. */
    const val ROW_R = 0.1f
    const val ROW_G = 0.3f
    const val ROW_B = 0.5f
    const val ROW_L = 0.7f

    /** Texture 512×2: hàng 0 = LUT, hàng 1 = nhiễu ngẫu nhiên cho hạt phim. */
    const val NOISE_ROW = 0.75f

    /**
     * Tham số đưa xuống shader. [lut] có [LUT_CHANNELS] × [LUT_N] mục (tra cứu theo toạ độ x = giá trị kênh);
     * [empty] = bộ lọc không chỉnh gì, shader bỏ qua LUT cho nhẹ.
     */
    class LookParams(
        val lut: FloatArray,
        val empty: Boolean,
        val grain: Float,
        val halo: Float,
        val haloR: Float,
        val haloG: Float,
        val haloB: Float
    )

    val EMPTY: LookParams by lazy { build(XpanFilter("Original"), 100, PaletteSel()) }

    /**
     * Dựng tham số cho bộ lọc [index] của [XpanFilter.all], cường độ 0..100 và bảng màu [pal] – đúng công thức
     * của chế độ ảnh: cường độ × trục Color của bảng màu đưa vào [XpanFilter.scaled], sau đó gắn bảng màu.
     */
    fun params(index: Int, strength: Int, pal: PaletteSel): LookParams {
        val all = XpanFilter.all
        val f = all[index.coerceIn(0, all.size - 1)]
            .scaled(strength.coerceIn(0, 100) / 100f * pal.colorCharacter)
            .withPalette(pal)
        return build(f, strength, pal)
    }

    /** Dựng tham số từ một bộ lọc bất kỳ. */
    fun build(f: XpanFilter, strength: Int, pal: PaletteSel): LookParams {
        val lut = FloatArray(LUT_CHANNELS * LUT_N)
        // đúng như XpanFilter.lut(): S-curve theo contrast rồi lift
        val a = ((f.contrast - 1f) * 2.5f).coerceIn(-1f, 1f)
        val lift = f.lift.coerceIn(0f, 1f)
        val mono = f.mono
        val sat = f.sat
        val sr = f.shR; val sg = f.shG; val sb = f.shB
        val hr = f.hiR; val hg = f.hiG; val hb = f.hiB
        val split = sr != 0f || sg != 0f || sb != 0f || hr != 0f || hg != 0f || hb != 0f
        // bảng Tone × Color (PaletteSel.processor): gamma theo Tone, bão hoà cộng thêm theo Color
        val color = pal.color / 100f
        val gamma = Math.pow(2.0, (-0.5 * (pal.tone / 100.0))).toFloat()
        val satTotal = (sat + color * 0.5f).coerceAtLeast(0f)
        fun curve(gain: Float): Float {
            var x = gain.coerceIn(0f, 1f)
            val s = x * x * (3f - 2f * x)
            x = x * (1f - a) + s * a
            x = lift + x * (1f - lift)
            return Math.pow(x.toDouble(), gamma.toDouble()).toFloat().coerceIn(0f, 1f)
        }
        for (i in 0 until LUT_N) {
            val v = i / 255f
            var rr = curve(v * f.er) * 255f
            var gg = curve(v * f.eg) * 255f
            var bb = curve(v * f.eb) * 255f
            val l = (rr * 54f + gg * 183f + bb * 19f) / 256f
            if (mono) {
                rr = l; gg = l; bb = l
            } else if (satTotal != 1f) {
                // vibrance kiểu PaletteSel: màu đã đậm thì tăng ít hơn
                var k = satTotal
                if (satTotal > 1f) {
                    val mx = maxOf(rr, gg, bb)
                    val mn = minOf(rr, gg, bb)
                    val s = if (mx > 1f) (mx - mn) / mx else 0f
                    k = 1f + (satTotal - 1f) * (1f - 0.5f * s)
                }
                rr = l + (rr - l) * k
                gg = l + (gg - l) * k
                bb = l + (bb - l) * k
            }
            var lum = (rr * 54f + gg * 183f + bb * 19f) / 256f
            if (split) {
                val ws = ((255f - lum) * (255f - lum)) / 256f
                val wh = (lum * lum) / 256f
                rr += (ws * sr + wh * hr) / 256f
                gg += (ws * sg + wh * hg) / 256f
                bb += (ws * sb + wh * hb) / 256f
                lum = (rr * 54f + gg * 183f + bb * 19f) / 256f
            }
            lut[i] = (rr / 255f).coerceIn(0f, 1f)
            lut[LUT_N + i] = (gg / 255f).coerceIn(0f, 1f)
            lut[2 * LUT_N + i] = (bb / 255f).coerceIn(0f, 1f)
            lut[3 * LUT_N + i] = (lum / 255f).coerceIn(0f, 1f)
            lut[4 * LUT_N + i] = v
        }
        val s01 = strength.coerceIn(0, 100) / 100f
        val changed = split || mono || sat != 1f || f.contrast != 1f || f.lift != 0f || !pal.isNeutral ||
            f.grain > 0f || f.halo > 0f || f.er != 1f || f.eg != 1f || f.eb != 1f
        return LookParams(
            lut = lut,
            empty = !changed,
            grain = (f.grain * s01).coerceIn(0f, 1f),
            halo = (f.halo * s01).coerceIn(0f, 1f),
            haloR = f.haloR, haloG = f.haloG, haloB = f.haloB
        )
    }
}
