package com.xpanmode.app

import android.os.Build
import android.util.Size

/**
 * Tối ưu cho Xiaomi 15 / 17 (HyperOS): nhận diện máy rồi chọn thông số
 * video/AI/zoom phù hợp. Máy khác vẫn chạy bình thường với giá trị mặc định.
 */
object DeviceProfile {
    fun manufacturer(): String = (Build.MANUFACTURER ?: "").lowercase()

    fun isXiaomi(): Boolean {
        val m = manufacturer()
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")
    }

    fun model(): String = (Build.MODEL ?: "").lowercase()

    fun device(): String = (Build.DEVICE ?: "").lowercase()

    /** Xiaomi 15 / 15 Pro / 15 Ultra / 17 / 17 Pro ... (model hoặc codename chứa 15/17). */
    fun isXiaomi15or17(): Boolean {
        if (!isXiaomi()) return false
        val m = model()
        val d = device()
        return m.contains("15") || m.contains("17") || d.contains("15") || d.contains("17") ||
            d.contains("houji") || d.contains("haotian") || d.contains("dada") ||
            d.contains("xuanyuan") || d.contains("pudding") || d.contains("nezha")
    }

    /** Độ mạnh AI: Xiaomi 15/17 chip mạnh -> tăng để tận dụng. */
    fun aiStrength(): Float = if (isXiaomi15or17()) 1.0f else 0.7f

    /** Bitrate video (bps) theo độ phân giải — Xiaomi cho bitrate cao hơn để giữ chi tiết. */
    fun videoBitrate(width: Int, height: Int, fps: Int): Int {
        val boost = if (isXiaomi()) 1.25f else 1.0f
        val base = when {
            width >= 3840 && height >= 2160 -> if (fps >= 50) 80_000_000 else 45_000_000
            width >= 2560 -> 30_000_000
            width >= 1920 && height >= 1080 -> if (fps >= 50) 32_000_000 else 18_000_000
            else -> 10_000_000
        }
        return (base * boost).toInt()
    }

    /**
     * Chọn kích thước video tối ưu từ danh sách camera hỗ trợ.
     * Giới hạn ở 720p để pipeline xử lý từng khung (ổn định + lọc + AI) chạy
     * đủ 30fps ổn định trên mọi máy, kể cả khi chip mạnh. Không chọn 1080p/4K
     * vì xử lý phần mềm từng khung (YUV↔RGB + vẽ matrix) sẽ tụt khung và nóng máy.
     */
    fun preferredVideoSize(sizes: List<Size>): Size? {
        if (sizes.isEmpty()) return null
        val sorted = sizes.sortedByDescending { it.width.toLong() * it.height }
        sorted.firstOrNull { it.width <= 1280 && it.height <= 720 }?.let { return it }
        sorted.firstOrNull { it.width <= 1280 }?.let { return it }
        return sorted.first()
    }

    /** Giới hạn zoom số an toàn theo megapixel (tele 200MP của 15 Ultra cho zoom xa hơn). */
    fun maxZoom(megapixels: Float): Float {
        val base = kotlin.math.sqrt((megapixels / 3f).toDouble()).toFloat().coerceAtLeast(1f)
        return if (isXiaomi15or17() && megapixels >= 100f) minOf(10f, base * 1.3f) else minOf(5f, base)
    }

    fun info(): String {
        val tag = when {
            isXiaomi15or17() -> "Xiaomi 15/17 (tối ưu: 4K + AI mạnh + EIS/OIS)"
            isXiaomi() -> "Xiaomi/Redmi/POCO (tối ưu: bitrate cao)"
            else -> "Thiết bị khác (chế độ tương thích)"
        }
        return "$tag\nMáy: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.SDK_INT}"
    }
}
