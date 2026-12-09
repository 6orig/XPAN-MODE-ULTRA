package com.xpanmode.app

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Size
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

data class LensInfo(
    val id: String,
    val parentId: String?,      // camera logic chứa ống kính này (nếu là camera vật lý ẩn)
    val standalone: Boolean,    // có trong cameraIdList (mở trực tiếp được)
    val focalMm: Float,
    val eq35: Float,
    val aperture: Float,
    val sensorW: Float,
    val sensorH: Float,
    val megapixels: Float,
    val jpegSize: Size,
    val hasOis: Boolean,
    val minFocusDiopter: Float,
    val rawSize: Size?
) {
    var hidden: Boolean = false
    var note: String = ""
}

data class ZoomEntry(
    val lens: LensInfo,
    val zoom: Float,
    val ratio: Float,
    val ratioLabel: String,
    val mmLabel: String
) {
    val key: String get() = "${lens.id}@${zoom}"
}

/**
 * Đọc đầy đủ ống kính: gộp camera trong cameraIdList + camera vật lý nằm trong camera logic
 * (nhiều máy giấu tele ở đây nên app khác không thấy) + dò thêm ID 0..99.
 */
class LensRepository(ctx: Context) {
    val manager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val chars = HashMap<String, CameraCharacteristics>()
    val lenses = ArrayList<LensInfo>()
    var listedIds: List<String> = emptyList()
    var logicalIds: List<String> = emptyList()
    /** ID bị bỏ qua kèm lý do (hiện trong báo cáo ở Cài đặt để dễ tìm lỗi trên từng máy). */
    val skipped = ArrayList<String>()
    private var why = ""

    private fun tryChars(id: String): CameraCharacteristics? =
        try { manager.getCameraCharacteristics(id) } catch (e: Exception) { null }

    private fun isLogical(c: CameraCharacteristics): Boolean =
        c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true

    fun scan() {
        lenses.clear()
        chars.clear()
        skipped.clear()
        val listed = try { manager.cameraIdList.toList() } catch (e: Exception) { emptyList() }
        listedIds = listed
        val parentOf = HashMap<String, String>()
        val logical = ArrayList<String>()
        val ids = LinkedHashSet<String>()

        for (id in listed) {
            val c = tryChars(id) ?: continue
            chars[id] = c
            ids.add(id)
            if (isLogical(c) && c.physicalCameraIds.size >= 2) {
                logical.add(id)
                for (p in c.physicalCameraIds) {
                    ids.add(p)
                    if (!parentOf.containsKey(p)) parentOf[p] = id
                }
            }
        }
        // Dò thêm các ID mà hãng không liệt kê
        for (n in 0..99) {
            val id = n.toString()
            if (ids.contains(id)) continue
            val c = tryChars(id) ?: continue
            chars[id] = c
            ids.add(id)
        }
        logicalIds = logical

        for (id in ids) {
            if (logical.contains(id)) continue
            val c = chars[id] ?: tryChars(id)?.also { chars[id] = it }
            if (c == null) { skipped.add("ID $id: " + tr("máy không cho đọc thông số")); continue }
            why = ""
            val lens = build(id, c, parentOf[id], listed.contains(id))
            if (lens != null) lenses.add(lens) else skipped.add("ID $id: $why")
        }
        // Camera logic: trước đây chỉ lấy các ống kính vật lý bên trong. Nếu máy không cho đọc thông số ống kính vật lý (hoặc thiếu ống 1x)
        // thì camera chính biến mất -> thêm chính camera logic làm một ống kính (mở trực tiếp, zoom 1x = ống kính chính) khi chưa có ống nào tương đương.
        for (id in logical) {
            val c = chars[id] ?: continue
            why = ""
            val lg = build(id, c, null, listed.contains(id))
            if (lg == null) { skipped.add("ID $id (logic): $why"); continue }
            val covered = lenses.any { it.parentId == id && abs(it.eq35 - lg.eq35) / lg.eq35 < 0.15f }
            if (!covered) lenses.add(lg)
        }
        // Máy không đọc được ống nào (hiếm): lấy bất kỳ camera sau mở được thay vì để trống
        if (lenses.isEmpty()) {
            for (id in listed) {
                val c = chars[id] ?: continue
                why = ""
                build(id, c, null, true, true)?.let { lenses.add(it) }
                if (lenses.isNotEmpty()) break
            }
        }
        markHidden()
    }

    private fun build(id: String, c: CameraCharacteristics, parent: String?, standalone: Boolean, lax: Boolean = false): LensInfo? {
        // Ống kính vật lý nằm trong camera logic: nhiều hãng không ghi LENS_FACING / BACKWARD_COMPATIBLE cho chúng -> chỉ loại khi ghi rõ là camera trước
        val facing = c.get(CameraCharacteristics.LENS_FACING) ?: parent?.let { chars[it]?.get(CameraCharacteristics.LENS_FACING) }
        if (facing == CameraCharacteristics.LENS_FACING_FRONT || (facing == null && parent == null && !lax)) { why = tr("camera trước / không rõ hướng"); return null }
        if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL && !lax) { why = tr("camera ngoài"); return null }
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        if (parent == null && !lax && caps.isNotEmpty() && !caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) {
            why = tr("không hỗ trợ chụp thường (BACKWARD_COMPATIBLE)"); return null
        }
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: run { why = tr("không có bảng luồng ảnh"); return null }
        val jpeg = map.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height } ?: run { why = tr("không có kích thước JPEG"); return null }
        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: run { why = tr("không có tiêu cự"); return null }
        val ss = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val diag = if (ss != null) hypot(ss.width, ss.height) else 0f
        val eq = if (diag > 0f) focal * 43.267f / diag else focal * 6f
        val ap = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 0f
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val raw = if (caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW))
            map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height } else null
        return LensInfo(
            id = id, parentId = parent, standalone = standalone,
            focalMm = focal, eq35 = eq, aperture = ap,
            sensorW = ss?.width ?: 0f, sensorH = ss?.height ?: 0f,
            megapixels = jpeg.width.toLong() * jpeg.height / 1_000_000f,
            jpegSize = jpeg, hasOis = ois, minFocusDiopter = minFocus, rawSize = raw
        )
    }

    private fun markHidden() {
        // ống tele (≥ 40mm tương đương) giữ lại từ 2MP: nhiều máy tele chỉ báo vài MP; mono/macro/depth thường nằm ở góc rộng
        for (l in lenses) if (l.megapixels < (if (l.eq35 >= 40f) 2f else 5f)) {
            l.hidden = true
            l.note = tr("ẩn: dưới 5MP (mono/macro/depth)")
        }
        val vis = lenses.filter { !it.hidden }.sortedBy { it.eq35 }
        for (i in vis.indices) for (j in i + 1 until vis.size) {
            val a = vis[i]
            val b = vis[j]
            if (!a.hidden && !b.hidden && abs(a.eq35 - b.eq35) / b.eq35 < 0.08f) {
                val drop = if (a.megapixels >= b.megapixels) b else a
                drop.hidden = true
                drop.note = tr("ẩn: trùng tiêu cự")
            }
        }
    }

    fun entries(): List<ZoomEntry> {
        val vis = lenses.filter { !it.hidden }.sortedBy { it.eq35 }
        if (vis.isEmpty()) return emptyList()
        val main = vis.minByOrNull { abs(it.eq35 - 24f) }!!
        val out = ArrayList<ZoomEntry>()
        for (l in vis) out.add(entry(l, 1f, main))
        val hasTwo = out.any { it.ratio in 1.7f..2.4f }
        if (!hasTwo && main.megapixels >= 24f) out.add(entry(main, 2f, main))
        return out.sortedBy { it.ratio }
    }

    private fun entry(l: LensInfo, zoom: Float, main: LensInfo): ZoomEntry {
        val ratio = l.eq35 * zoom / main.eq35
        return ZoomEntry(l, zoom, ratio, fmtRatio(ratio), (l.eq35 * zoom).roundToInt().toString())
    }

    fun fmtRatio(r: Float): String {
        if (r >= 0.95f) {
            val n = r.roundToInt()
            if (abs(r - n) <= 0.35f) return n.toString()
        }
        return String.format(Locale.US, "%.1f", r).replace('.', ',')
    }

    fun previewSize(lens: LensInfo): Size = previewSizeFor(chars[lens.id], lens.jpegSize)

    /** Kích thước luồng YUV cho Live Art: cùng tỉ lệ ảnh JPEG, rộng ≤ 1280, lớn nhất có thể. */
    fun liveSizeFor(c: CameraCharacteristics?, jpeg: Size): Size {
        val map = c?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1280, 960)
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888) ?: return Size(1280, 960)
        val target = jpeg.width.toFloat() / jpeg.height
        return sizes.filter { it.width <= 1280 && it.width >= 640 && abs(it.width.toFloat() / it.height - target) < 0.02f }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.filter { it.width <= 1280 }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.first()
    }

    fun previewSizeFor(c: CameraCharacteristics?, jpeg: Size): Size {
        val map = c?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1280, 720)
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1280, 720)
        val target = jpeg.width.toFloat() / jpeg.height
        val ok = sizes.filter {
            it.width <= 1920 && it.height <= 1440 && abs(it.width.toFloat() / it.height - target) < 0.02f
        }
        return ok.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.first()
    }

    /**
     * Kích thước JPEG tối đa để chụp HQ (vd. 50MP; mặc định máy gộp điểm ảnh xuống ~12,5MP). Trả về (kích thước, cần chế độ cảm biến
     * "độ phân giải tối đa"?). Tìm theo thứ tự:
     *  1) danh sách "độ phân giải cao" của bản đồ luồng thường (getHighResolutionOutputSizes) — nhiều máy giấu 50MP ở đây, chụp bình thường;
     *  2) bản đồ độ phân giải tối đa (Android 12+, cần SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION).
     */
    fun hqPick(lens: LensInfo): Pair<Size, Boolean>? {
        val c = chars[lens.id] ?: return null
        val base = lens.jpegSize.width.toLong() * lens.jpegSize.height * 3L / 2L
        return try {
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val hi = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
            if (hi != null && hi.width.toLong() * hi.height >= base) return hi to false
            if (Build.VERSION.SDK_INT < 31) return null
            val big = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                ?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height } ?: return null
            if (c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION) == null) return null
            if (big.width.toLong() * big.height >= base) big to true else null
        } catch (_: Throwable) { null }
    }

    fun hqSize(lens: LensInfo): Size? = hqPick(lens)?.first

    fun hqSupported(): Boolean = lenses.any { !it.hidden && hqSize(it) != null }

    fun maxJpeg(c: CameraCharacteristics?): Size? =
        c?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }

    /** Camera sau "chính" có thể mở được (thường là camera logic) – dùng để zoom tới tele/ultra-wide bị ẩn. */
    fun fallbackBackId(): String? {
        val cands = listedIds.filter { id ->
            val c = chars[id]
            c != null && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) == true
        }
        return cands.maxByOrNull { id ->
            if (Build.VERSION.SDK_INT >= 30)
                chars[id]?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1f
            else 1f
        } ?: cands.firstOrNull()
    }

    private fun f1(v: Float) = String.format(Locale.US, "%.1f", v)

    private fun roleOf(eq: Float) = when {
        eq < 19f -> "Ultra-wide"
        eq < 40f -> "Wide / Main"
        eq < 90f -> "Tele"
        else -> "Periscope tele"
    }

    fun report(): String {
        val sb = StringBuilder()
        sb.append(tr("Camera ID hệ thống: ")).append(listedIds.joinToString()).append('\n')
        sb.append("Camera logic (multi-cam): ")
            .append(if (logicalIds.isEmpty()) tr("không có") else logicalIds.joinToString()).append('\n')
        sb.append(tr("Ống kính đọc được: ")).append(lenses.size).append('\n')
        sb.append(tr("Mức phần cứng Camera2: "))
        sb.append(listedIds.joinToString { id ->
            val lv = when (chars[id]?.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                else -> "?"
            }
            "$id=$lv"
        }).append('\n')
        if (skipped.isNotEmpty()) sb.append(tr("Bỏ qua: ")).append(skipped.joinToString("; ")).append('\n')
        sb.append('\n')
        for (l in lenses.sortedBy { it.eq35 }) {
            sb.append("• ID ").append(l.id).append("  ").append(roleOf(l.eq35))
            if (l.hidden) sb.append("  [").append(l.note).append(']')
            sb.append('\n')
            sb.append("   f=").append(f1(l.focalMm)).append("mm (≈").append(l.eq35.roundToInt())
                .append("mm) f/").append(f1(l.aperture)).append('\n')
            sb.append(tr("   Cảm biến ")).append(f1(l.sensorW)).append('×').append(f1(l.sensorH)).append("mm · ")
                .append(f1(l.megapixels)).append("MP (").append(l.jpegSize.width).append('×')
                .append(l.jpegSize.height).append(")\n")
            sb.append("   OIS: ").append(if (l.hasOis) tr("có") else tr("không"))
                .append(" · RAW: ").append(if (l.rawSize != null) tr("có") else tr("không"))
                .append(tr(" · Mở: ")).append(if (l.standalone) tr("trực tiếp") else if (l.parentId != null) "qua camera logic ${l.parentId}" else "qua zoom camera ${fallbackBackId()}")
                .append("\n")
            val hz = hqSize(l)
            sb.append(tr("   HQ (độ phân giải tối đa): "))
                .append(if (hz != null) "${hz.width}×${hz.height}" + (if (hqPick(l)?.second == true) tr(" (chế độ tối đa)") else tr(" (danh sách độ phân giải cao)")) else tr("máy không mở cho app"))
                .append("\n\n")
        }
        return sb.toString()
    }
}
