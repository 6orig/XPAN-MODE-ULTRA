package com.xpanmode.app

import android.annotation.TargetApi
import android.graphics.BitmapShader
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build

/**
 * Xem trước LUT chính xác bằng GPU (Android 13+): shader AGSL nội suy ba tuyến trong LUT 3D thật, gắn vào khung ngắm bằng RenderEffect.
 * Trước đây xem trước chỉ là ma trận màu 4×5 xấp xỉ nên LUT có đường cong tương phản / tông màu mạnh (vd. Cinematic Rec709) lên màu
 * rất khác ảnh lưu. Máy dưới Android 13 hoặc lỗi shader thì quay về ma trận xấp xỉ.
 */
object LutGpu {
    private val IDENT = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)

    private const val AGSL = """
uniform shader image;
uniform shader lut;
uniform float n;
uniform float cols;
uniform float2 dom;
uniform float amt;
uniform float3 pr;
uniform float3 pg;
uniform float3 pb;
uniform float3 po;

float3 slice(float b, float2 rg) {
    float2 o = float2(mod(b, cols), floor(b / cols)) * n;
    return lut.eval(o + rg + 0.5).rgb;
}

half4 main(float2 xy) {
    half4 c = image.eval(xy);
    float3 src = float3(c.rgb);
    float3 t = clamp((src - dom.x) * dom.y, 0.0, 1.0) * (n - 1.0);
    float b0 = floor(t.b);
    float b1 = min(b0 + 1.0, n - 1.0);
    float fb = t.b - b0;
    float3 res = mix(slice(b0, t.rg), slice(b1, t.rg), fb);
    res = mix(src, res, amt);
    float3 o = float3(dot(pr, res) + po.x, dot(pg, res) + po.y, dot(pb, res) + po.z);
    return half4(half3(clamp(o, 0.0, 1.0)), c.a);
}
"""

    private val cache = object : LinkedHashMap<String, LutStrip>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LutStrip>?): Boolean = size > 3
    }
    @Volatile private var broken = false

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 33 && !broken

    /** Dựng ảnh LUT cho GPU. CHỈ gọi ở luồng nền. Trả về true nếu đã sẵn sàng. */
    fun prepare(id: String): Boolean {
        if (!supported) return false
        synchronized(cache) { if (cache.containsKey(id)) return true }
        val lut = LutStore.get(id) ?: return false
        val strip = try { lut.toStrip() } catch (t: Throwable) { return false }
        synchronized(cache) { cache[id] = strip }
        return true
    }

    fun isReady(id: String): Boolean = synchronized(cache) { cache.containsKey(id) }

    fun forget(id: String) { synchronized(cache) { cache.remove(id) } }

    /**
     * Hiệu ứng áp LUT `id` (trộn `amt` 0..1) rồi tới ma trận bảng màu `pal` (ColorMatrix 4×5, thang 0..255; null = không có).
     * Null nếu chưa dựng xong ảnh LUT hoặc máy không hỗ trợ.
     */
    @TargetApi(33)
    fun effect(id: String, amt: Float, pal: FloatArray?): RenderEffect? {
        if (!supported) return null
        val t = synchronized(cache) { cache[id] } ?: return null
        return try {
            val rt = RuntimeShader(AGSL)
            val bs = BitmapShader(t.bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            bs.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
            rt.setInputShader("lut", bs)
            rt.setFloatUniform("n", t.n.toFloat())
            rt.setFloatUniform("cols", t.cols.toFloat())
            rt.setFloatUniform("dom", t.dMin, t.inv)
            rt.setFloatUniform("amt", amt.coerceIn(0f, 1f))
            val m = if (pal != null && pal.size >= 20) pal else IDENT
            rt.setFloatUniform("pr", m[0], m[1], m[2])
            rt.setFloatUniform("pg", m[5], m[6], m[7])
            rt.setFloatUniform("pb", m[10], m[11], m[12])
            rt.setFloatUniform("po", m[4] / 255f, m[9] / 255f, m[14] / 255f)
            RenderEffect.createRuntimeShaderEffect(rt, "image")
        } catch (e: Throwable) {
            broken = true
            null
        }
    }
}
