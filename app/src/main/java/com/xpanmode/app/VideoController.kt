package com.xpanmode.app

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioSource
import android.media.CodecCapabilities
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Chế độ quay video với toàn bộ UI vẫn là UI của Xpan-Mode:
 * - Camera2 + ImageReader(YUV) thu từng khung thật.
 * - Xử lý từng khung: ổn định theo con quay thật (roll + dịch x/y), bộ lọc
 *   Hasselblad (ColorMatrix), AI enhance (AiEnhancer.enhanceFrame) — REAL AI.
 * - Codec H.264 + MediaMuxer ghi MP4; âm thanh AAC (có trừ khi lỗi thì quay thuần video).
 * - 3 chế độ ổn định từ GyroEngine: Horizon Lock / Stabilization / StabHorizonLock.
 * Mọi lỗi đều được xử lý để không crash; nếu xử lý khung lỗi thì giữ khung gốc.
 */
class VideoController(
    private val ctx: Context,
    private val repo: LensRepository,
    private val gyro: GyroEngine,
    private val cb: Callback
) {
    interface Callback {
        fun onStarted()
        fun onSaved(uri: Uri, file: File)
        fun onError(msg: String)
    }

    private val thread = HandlerThread("xpan-video").also { it.start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { handler.post(it) }

    private var gen = 0
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var imageReader: android.media.ImageReader? = null
    private var chars: CameraCharacteristics? = null
    private var lens: LensInfo? = null
    private var physicalId: String? = null

    private var encoding = false
    private var muxer: MediaMuxer? = null
    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var muxerStarted = false
    private var videoTrack = -1
    private var audioTrack = -1
    private var inputIndex = -1
    private var outputIndex = -1
    private var audioInputIndex = -1
    private var audioOutputIndex = -1

    private var videoW = 1920
    private var videoH = 1080
    private var fps = 30
    private var bitrate = 18_000_000
    private var filter: XpanFilter = XpanFilter.all[0]
    private var zoom = 1f
    private var ev = 0
    private var outFile: File? = null
    private var recordStartNs = 0L
    private var pendingStop = false

    // đệm xử lý khung (tái dụng để không GC áp suất)
    private var yuvOut = ByteArray(0)
    private var yArr = ByteArray(0)
    private var uArr = ByteArray(0)
    private var vArr = ByteArray(0)
    private var pxArr = IntArray(0)
    private var srcBitmap: Bitmap? = null
    private val stabMatrix = Matrix()
    private val colorPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // lịch sử correction để nội suy theo timestamp khung (ổn định mượt)
    private val corrHistory = ArrayDeque<GyroEngine.Correction>()
    private val corrLock = Object()

    /** Nhận hiệu chỉnh từ GyroEngine, lưu vào lịch sử để nội suy theo timestamp khung. */
    fun onCorrection(c: GyroEngine.Correction) {
        synchronized(corrLock) {
            corrHistory.addLast(c)
            if (corrHistory.size > 400) corrHistory.removeFirst()
        }
    }

    fun isRecording(): Boolean = encoding
    private var cameraReady = false
    private var disposed = false

    /** Camera video đã mở và sẵn sàng quay. */
    fun isCameraReady(): Boolean = cameraReady

    /** Cập nhật bộ lọc Hasselblad áp dụng cho khung quay (kể cả khi đang xem trước). */
    fun setFilter(flt: XpanFilter) { filter = flt }

    /** Mở camera video cho xem trước (không encoding). Gọi khi vào chế độ video. */
    @SuppressLint("MissingPermission")
    fun openCamera(lensInfo: LensInfo, st: SurfaceTexture, size: Size, rate: Int, flt: XpanFilter, mode: GyroEngine.Mode, z: Float, evIndex: Int): Boolean {
        if (encoding) return false
        gyro.mode = mode
        videoW = size.width; videoH = size.height; fps = rate.coerceIn(24, 60)
        filter = flt
        zoom = z.coerceAtLeast(1f)
        ev = evIndex
        bitrate = DeviceProfile.videoBitrate(videoW, videoH, fps)

        val g = gen
        handler.post {
            closeNow(Runnable {
                this.lens = lensInfo
                chars = repo.chars[lensInfo.id]
                physicalId = if (lensInfo.standalone) null else lensInfo.id
                val parent = if (lensInfo.parentId != null) lensInfo.parentId else lensInfo.id
                tryOpen(g, lensInfo, parent, st)
            })
        }
        return true
    }

    /** Bắt đầu ENCODING (bắt đầu quay thật): khởi động encoder + con quay + log. */
    fun beginRecord() {
        if (encoding || !cameraReady) return
        encoding = true
        gyro.clearLog()
        gyro.startLog()
        gyro.start()
        synchronized(corrLock) { corrHistory.clear() }
        recordStartNs = SystemClock.elapsedRealtimeNanos()
        // khởi động encoder trên luồng handler để thống nhất với xử lý khung
        handler.post {
            startEncoder()
            main.post { cb.onStarted() }
        }
    }

    private fun tryOpen(g: Int, l: LensInfo, camId: String, st: SurfaceTexture) {
        try {
            repo.manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (g != gen) { d.close(); return }
                    device = d
                    createSession(g, d, l, st)
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (g == gen) device = null }
                override fun onClosed(d: CameraDevice) {}
                override fun onError(d: CameraDevice, error: Int) {
                    d.close()
                    if (g != gen) return
                    device = null
                    fail("Không mở được camera quay video (lỗi $error)")
                }
            }, handler)
        } catch (e: Exception) {
            fail("Không mở được camera quay video: ${e.message}")
        }
    }

    private fun outCfg(s: Surface): OutputConfiguration {
        val c = OutputConfiguration(s)
        physicalId?.let { c.setPhysicalCameraId(it) }
        return c
    }

    private fun createSession(g: Int, d: CameraDevice, l: LensInfo, st: SurfaceTexture) {
        try {
            st.setDefaultBufferSize(videoW, videoH)
            val ps = Surface(st)
            previewSurface = ps
            val ir = android.media.ImageReader.newInstance(videoW, videoH, android.graphics.ImageFormat.YUV_420_888, 2)
            ir.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
            imageReader = ir

            val outs = ArrayList<OutputConfiguration>(2)
            outs.add(outCfg(ps))
            outs.add(outCfg(ir.surface))
            val cfg = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, outs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (g != gen) { s.close(); return }
                        session = s
                        startRepeating(d, s, ps)
                        cameraReady = true
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        if (g != gen) return
                        fail("Không tạo được phiên quay video")
                    }
                })
            d.createCaptureSession(cfg)
        } catch (e: Exception) {
            fail("Lỗi tạo phiên quay video: ${e.message}")
        }
    }

    private fun activeArray(): Rect = chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)

    private fun crop(z: Float): Rect {
        val a = activeArray()
        val w = (a.width() / z).toInt()
        val h = (a.height() / z).toInt()
        val l = a.centerX() - w / 2
        val t = a.centerY() - h / 2
        return Rect(l, t, l + w, t + h)
    }

    private fun applyCommon(b: CaptureRequest.Builder) {
        val c = chars ?: return
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        val afm = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        if (afm.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO))
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        else if (afm.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE))
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
        b.set(CaptureRequest.CONTROL_AE_LOCK, CameraMetadata.CONTROL_AE_LOCK_UNLOCK)
        c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.let {
            val want = fps
            var best = it[0]
            var bestDist = Integer.MAX_VALUE
            for (r in it) {
                val mid = (r.lower + r.upper) / 2
                val d = abs(mid - want)
                if (d < bestDist) { bestDist = d; best = r }
            }
            if (best.upper >= fps) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, best)
        }
        // khử nhiễu/nét ở camera nếu hỗ trợ
        fun hq(key: CameraCharacteristics.Key<IntArray>, req: CaptureRequest.Key<Int>, mode: Int) {
            if (c.get(key)?.contains(mode) == true) b.set(req, mode)
        }
        hq(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
            CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        hq(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
            CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
        hq(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES,
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
    }

    private fun startRepeating(d: CameraDevice, s: CameraCaptureSession, ps: Surface) {
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(ps)
            b.addTarget(imageReader!!.surface)
            applyCommon(b)
            b.set(CaptureRequest.SCALER_CROP_REGION, crop(zoom))
            if (Build.VERSION.SDK_INT >= 26) {
                b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            }
            previewBuilder = b
            s.setRepeatingRequest(b.build(), null, handler)
        } catch (e: Exception) {
            fail("Lỗi xem trước video: ${e.message}")
        }
    }

    /** Cập nhật zoom số cho camera video (pinch-zoom trong chế độ video). */
    fun setZoom(z: Float) {
        handler.post {
            zoom = z.coerceAtLeast(1f)
            val b = previewBuilder ?: return@post
            val s = session ?: return@post
            try {
                b.set(CaptureRequest.SCALER_CROP_REGION, crop(zoom))
                s.setRepeatingRequest(b.build(), null, handler)
            } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- encoder

    /** Chọn định dạng YUV mà encoder H.264 hỗ trợ (đủ kế hoạch YUV420 ta tạo). */
    private fun pickVideoColorFormat(): Int {
        val prefs = intArrayOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
        )
        return try {
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val caps = enc.getCodecInfo().getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            enc.release()
            prefs.firstOrNull { caps.isFormatSupported(it) }
                ?: MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        } catch (_: Throwable) {
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        }
    }

    private fun startEncoder() {
        try {
            outFile = File(ctx.cacheDir, "video_${System.nanoTime()}.mp4")
            muxer = MediaMuxer(outFile!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, videoW, videoH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, pickVideoColorFormat())
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                if (Build.VERSION.SDK_INT >= 26) setInteger(MediaFormat.KEY_BITRATE_MODE, MediaFormat.BITRATE_MODE_VBR)
            }
            videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            videoTrack = muxer!!.addTrack(vf)

            // âm thanh: thử bắt micro; lỗi thì quay thuần video
            try {
                startAudio()
            } catch (_: Throwable) {
                audioTrack = -1
            }

            muxer.setOutputFormat(outFile!!.absolutePath)
            muxer.prepare()
            muxer.start()
            muxerStarted = true
            recordStartNs = SystemClock.elapsedRealtimeNanos()
        } catch (e: Exception) {
            fail("Không khởi tạo encoder video: ${e.message}")
            cleanupEncoders()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudio() {
        val srcRate = 44100
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat(AudioFormat.ENCODING_PCM_16BIT, srcRate, channelConfig)
        val minBuf = AudioRecord.getMinBufferSize(srcRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return
        val bufSize = max(minBuf * 2, srcRate / 2)
        audioRecord = AudioRecord(AudioSource.MIC, srcRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT, bufSize)
        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord?.release(); audioRecord = null; return
        }
        try {
            noiseSuppressor = NoiseSuppressor.create(audioRecord!!.audioSessionId)
            noiseSuppressor?.enabled = true
        } catch (_: Throwable) {}

        val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, srcRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevels.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufSize)
        }
        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
        audioTrack = muxer!!.addTrack(af)

        // luồng âm thanh riêng (độc lập, vì AudioRecord.read() chặn — không để
        // chiếm luồng handler của video)
        Thread { startAudioLoop() }.start()
    }

    private var audioRunning = false
    @SuppressLint("MissingPermission")
    private fun startAudioLoop() {
        if (audioRecord == null || audioEncoder == null || !muxerStarted) return
        audioRunning = true
        audioRecord!!.startRecording()
        val buf = ByteArray(4096)
        try {
            while (audioRunning && encoding) {
                val read = audioRecord!!.read(buf, 0, buf.size)
                if (read > 0) {
                    val idx = audioEncoder!!.dequeueInputBuffer(0)
                    if (idx >= 0) {
                        val ob = audioEncoder!!.getInputBuffer(idx)!!
                        ob.clear(); ob.put(buf, 0, read)
                        val pts = (SystemClock.elapsedRealtimeNanos() - recordStartNs) / 1000L
                        audioEncoder!!.queueInputBuffer(idx, 0, read, pts, 0)
                        drainAudio()
                    }
                }
            }
            val idx = audioEncoder!!.dequeueInputBuffer(0)
            if (idx >= 0) {
                audioEncoder!!.getInputBuffer(idx)!!.clear()
                audioEncoder!!.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drainAudio()
        } catch (_: Throwable) {
        } finally {
            try { audioRecord?.stop() } catch (_: Throwable) {}
            audioRunning = false
        }
    }

    private fun drainAudio() {
        try {
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                val idx = audioEncoder?.dequeueOutputBuffer(info, 0) ?: -1
                if (idx < 0) break
                val ob = audioEncoder!!.getOutputBuffer(idx)
                if (ob != null && muxerStarted && audioTrack >= 0 && info.size > 0) {
                    muxer!!.writeSampleData(audioTrack, ob, ob.position, info.size, info.presentationTimeUs, info.flags)
                }
                audioEncoder!!.releaseOutputBuffer(idx, false)
            }
        } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- xử lý khung

    private fun onFrame(r: android.media.ImageReader) {
        if (!encoding) return
        val img = r.acquireLatestImage() ?: return
        try {
            if (!encoding) return
            val c = interpCorrection(img.timestamp)
            val src = yuvToBitmap(img) ?: return
            // src là srcBitmap tái dụng — không recycle ở đây
            val processed = stabilizeAndProcess(src, c)
            val target = processed ?: src
            try {
                // chuyển RGB -> YUV cho encoder (đã ổn định + lọc + AI nếu processed != null)
                val yuv = argbToYuv(target)
                feedVideo(yuv)
            } catch (_: Throwable) {
                // khung lỗi: đẩy khung gốc (chưa xử lý) để không mất khung
                try { val yuv = argbToYuv(src); feedVideo(yuv) } catch (_: Throwable) {}
            }
        } finally {
            img.close()
        }
    }

    /** Nội suy correction tại timestamp của khung từ lịch sử con quay. */
    private fun interpCorrection(tsNs: Long): GyroEngine.Correction {
        synchronized(corrLock) {
            if (corrHistory.isEmpty()) return gyro.last()
            // giữ một hồi nhỏ để nội suy mượt
            corrHistory.removeAll { (SystemClock.elapsedRealtimeNanos() - it.timestampNs) > 1_200_000_000L }
            if (corrHistory.size == 1) return corrHistory.first()
            if (tsNs <= corrHistory.first().timestampNs) return corrHistory.first()
            if (tsNs >= corrHistory.last().timestampNs) return corrHistory.last()
            var lo = corrHistory.first(); var hi = corrHistory.last()
            for (i in 0 until corrHistory.size - 1) {
                val a = corrHistory[i]; val b = corrHistory[i + 1]
                if (tsNs >= a.timestampNs && tsNs <= b.timestampNs) { lo = a; hi = b; break }
            }
            val t = ((tsNs - lo.timestampNs).toFloat() / (hi.timestampNs - lo.timestampNs).coerceAtLeast(1))
            return GyroEngine.Correction(
                tsNs,
                lo.rollDeg + (hi.rollDeg - lo.rollDeg) * t,
                lo.pitchDeg + (hi.pitchDeg - lo.pitchDeg) * t,
                lo.dxPx + (hi.dxPx - lo.dxPx) * t,
                lo.dyPx + (hi.dyPx - lo.dyPx) * t
            )
        }
    }

    /**
     * Ổn định (xoay roll + dịch x/y theo correction) -> lọc Hasselblad -> AI enhance.
     * Ảnh được phóng trước margin để tránh viền đen khi xoay/dịch. Trả về bitmap
     * đã xử lý (outBitmap, được tái dụng) hoặc null nếu xử lý lỗi.
     */
    private fun stabilizeAndProcess(src: Bitmap, c: GyroEngine.Correction): Bitmap? {
        val w = videoW; val h = videoH
        if (src.width != w || src.height != h) return src
        val margin = gyro.cropMargin()
        val cx = w / 2f; val cy = h / 2f
        stabMatrix.reset()
        stabMatrix.setScale(margin, margin, cx, cy)
        stabMatrix.postRotate(-c.rollDeg - c.pitchDeg * 0.5f, cx, cy)
        // dịch ngược lại rung (đơn vị px đã ở khung video)
        stabMatrix.postTranslate(-c.dxPx.coerceIn(-w * 0.18f, w * 0.18f),
            -c.dyPx.coerceIn(-h * 0.18f, h * 0.18f))

        if (!outBitmapSame(w, h)) outBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        colorPaint.colorFilter = ColorMatrixColorFilter(filter.previewMatrix())
        val canvas = android.graphics.Canvas(outBitmap!!)
        canvas.drawBitmap(src, stabMatrix, colorPaint)

        // AI enhance trên outBitmap (nhanh, không phân tích từng khung)
        AiEnhancer.enhanceFrame(outBitmap!!, DeviceProfile.aiStrength())
        return outBitmap
    }

    private var outBitmap: Bitmap? = null
    private fun outBitmapSame(w: Int, h: Int): Boolean {
        val b = outBitmap
        return b != null && !b.isRecycled && b.width == w && b.height == h
    }

    /** YUV420_888 (Image) -> Bitmap ARGB_8888 (BT.601 limited-range, đệm tái dụng). */
    private fun yuvToBitmap(img: android.media.Image): Bitmap? {
        val w = img.width; val h = img.height
        if (w <= 0 || h <= 0) return null
        try {
            val planes = img.planes
            val yB = planes[0].buffer
            val uB = planes[1].buffer
            val vB = planes[2].buffer
            val yStride = planes[0].rowStride
            val uStride = planes[1].rowStride
            val vStride = planes[2].rowStride
            val yPx = planes[0].pixelStride
            val uPx = planes[1].pixelStride
            val vPx = planes[2].pixelStride
            // chỉ xử lý layout phổ biến (pixelStride=1); nếu khác -> fallback
            if (yPx != 1 || uPx != 1 || vPx != 1) return yuvToBitmapSlow(img)
            if (yB.remaining() < (h - 1) * yStride + w) return null
            val cw = w / 2; val ch = h / 2
            if (yArr.size < w * h) yArr = ByteArray(w * h)
            if (uArr.size < cw * ch) uArr = ByteArray(cw * ch)
            if (vArr.size < cw * ch) vArr = ByteArray(cw * ch)
            if (pxArr.size < w * h) pxArr = IntArray(w * h)
            for (row in 0 until h) {
                yB.position(row * yStride)
                yB.get(yArr, row * w, w)
            }
            for (row in 0 until ch) {
                uB.position(row * uStride)
                uB.get(uArr, row * cw, cw)
                vB.position(row * vStride)
                vB.get(vArr, row * cw, cw)
            }
            var bmp = srcBitmap
            if (bmp == null || bmp.isRecycled || bmp.width != w || bmp.height != h) {
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                srcBitmap = bmp
            }
            val px = pxArr
            for (row in 0 until h) {
                val ro = row * w
                val uo = (row shr 1) * cw
                for (col in 0 until w) {
                    val Y = yArr[ro + col].toInt() and 0xFF
                    val ui = uo + (col shr 1)
                    val U = (uArr[ui].toInt() and 0xFF) - 128
                    val V = (vArr[ui].toInt() and 0xFF) - 128
                    val c = Y - 16
                    val r = ((298 * c + 409 * V + 128) shr 8).coerceIn(0, 255)
                    val g = ((298 * c - 100 * U - 208 * V + 128) shr 8).coerceIn(0, 255)
                    val b = ((298 * c + 516 * U + 128) shr 8).coerceIn(0, 255)
                    px[ro + col] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                }
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            return bmp
        } catch (_: Throwable) {
            return null
        }
    }

    /** Fallback chung cho layout U/V xen kẽ (pixelStride != 1), tái dụng srcBitmap. */
    private fun yuvToBitmapSlow(img: android.media.Image): Bitmap? {
        val w = img.width; val h = img.height
        try {
            val planes = img.planes
            val yB = planes[0].buffer
            val uB = planes[1].buffer
            val vB = planes[2].buffer
            val yStride = planes[0].rowStride
            val uStride = planes[1].rowStride
            val vStride = planes[2].rowStride
            val uPx = planes[1].pixelStride
            val vPx = planes[2].pixelStride
            if (pxArr.size < w * h) pxArr = IntArray(w * h)
            var bmp = srcBitmap
            if (bmp == null || bmp.isRecycled || bmp.width != w || bmp.height != h) {
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                srcBitmap = bmp
            }
            val px = pxArr
            for (row in 0 until h) {
                for (col in 0 until w) {
                    yB.position(row * yStride + col)
                    val Y = yB.get() and 0xFF
                    val ui = (row / 2) * uStride + (col / 2) * uPx
                    val vi = (row / 2) * vStride + (col / 2) * vPx
                    uB.position(ui); vB.position(vi)
                    val U = (uB.get() and 0xFF) - 128
                    val V = (vB.get() and 0xFF) - 128
                    val c = Y - 16
                    val r = ((298 * c + 409 * V + 128) shr 8).coerceIn(0, 255)
                    val g = ((298 * c - 100 * U - 208 * V + 128) shr 8).coerceIn(0, 255)
                    val b = ((298 * c + 516 * U + 128) shr 8).coerceIn(0, 255)
                    px[row * w + col] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                }
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h)
            return bmp
        } catch (_: Throwable) {
            return null
        }
    }

    /** ARGB -> YUV420 planar (Y, U, V) cho encoder (đệm tái dụng). */
    private fun argbToYuv(bmp: Bitmap): ByteArray {
        val w = bmp.width; val h = bmp.height
        val need = w * h * 3 / 2
        if (yuvOut.size < need) yuvOut = ByteArray(need)
        if (pxArr.size < w * h) pxArr = IntArray(w * h)
        val px = pxArr
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val y = yuvOut
        var i = 0
        for (row in 0 until h) {
            for (col in 0 until w) {
                val p = px[row * w + col]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                y[i++] = yy.coerceIn(0, 255).toByte()
            }
        }
        var ui = w * h
        var vi = w * h + (w / 2) * (h / 2)
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                // lấy trung bình 2x2
                var sr = 0; var sg = 0; var sb = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val p = px[((row * 2 + dy) * w + (col * 2 + dx))]
                    sr += (p shr 16) and 255
                    sg += (p shr 8) and 255
                    sb += p and 255
                }
                sr /= 4; sg /= 4; sb /= 4
                val uu = ((-38 * sr - 74 * sg + 112 * sb + 128) shr 8) + 128
                val vv = ((112 * sr - 94 * sg - 18 * sb + 128) shr 8) + 128
                y[ui++] = uu.coerceIn(0, 255).toByte()
            }
        }
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                var sr = 0; var sg = 0; var sb = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val p = px[((row * 2 + dy) * w + (col * 2 + dx))]
                    sr += (p shr 16) and 255
                    sg += (p shr 8) and 255
                    sb += p and 255
                }
                sr /= 4; sg /= 4; sb /= 4
                val uu = ((-38 * sr - 74 * sg + 112 * sb + 128) shr 8) + 128
                val vv = ((112 * sr - 94 * sg - 18 * sb + 128) shr 8) + 128
                y[vi++] = vv.coerceIn(0, 255).toByte()
            }
        }
        return yuvOut
    }

    private fun feedVideo(yuvData: ByteArray) {
        val enc = videoEncoder ?: return
        try {
            val idx = enc.dequeueInputBuffer(0)
            if (idx < 0) return
            val buf = enc.getInputBuffer(idx)!!
            buf.clear()
            buf.put(yuvData, 0, videoW * videoH * 3 / 2)
            val pts = (SystemClock.elapsedRealtimeNanos() - recordStartNs) / 1000L
            enc.queueInputBuffer(idx, 0, videoW * videoH * 3 / 2, pts, 0)
            drainVideo()
        } catch (_: Throwable) {}
    }

    private fun drainVideo() {
        try {
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                val idx = videoEncoder?.dequeueOutputBuffer(info, 0) ?: -1
                if (idx < 0) break
                val ob = videoEncoder!!.getOutputBuffer(idx)
                if (ob != null && muxerStarted && videoTrack >= 0 && info.size > 0) {
                    muxer!!.writeSampleData(videoTrack, ob, ob.position, info.size, info.presentationTimeUs, info.flags)
                }
                videoEncoder!!.releaseOutputBuffer(idx, false)
            }
        } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- dừng / đóng

    fun stop() {
        if (!encoding) return
        encoding = false
        pendingStop = true
        gyro.stopLog()
        handler.post { finalizeRecording() }
    }

    private fun finalizeRecording() {
        if (disposed) { cleanupEncoders(); return }
        try {
            // kết thúc encoder video
            if (videoEncoder != null) {
                val idx = videoEncoder!!.dequeueInputBuffer(0)
                if (idx >= 0) {
                    videoEncoder!!.getInputBuffer(idx)!!.clear()
                    videoEncoder!!.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                drainVideo()
                // đẩy nốt dữ liệu còn đọng
                val info = android.media.MediaCodec.BufferInfo()
                val micros = 50000
                for (i in 0 until 40) {
                    val o = videoEncoder!!.dequeueOutputBuffer(info, micros)
                    if (o < 0) break
                    val ob = videoEncoder!!.getOutputBuffer(o)
                    if (ob != null && muxerStarted && videoTrack >= 0 && info.size > 0) {
                        muxer!!.writeSampleData(videoTrack, ob, ob.position, info.size, info.presentationTimeUs, info.flags)
                    }
                    videoEncoder!!.releaseOutputBuffer(o, false)
                }
                videoEncoder!!.stop()
                videoEncoder!!.release()
                videoEncoder = null
            }
            if (audioEncoder != null) {
                audioRunning = false
                try { audioRecord?.stop() } catch (_: Throwable) {}
                val info = android.media.MediaCodec.BufferInfo()
                val o = audioEncoder!!.dequeueOutputBuffer(info, 10000)
                if (o >= 0) {
                    val ob = audioEncoder!!.getOutputBuffer(o)
                    if (ob != null && muxerStarted && audioTrack >= 0 && info.size > 0)
                        muxer!!.writeSampleData(audioTrack, ob, ob.position, info.size, info.presentationTimeUs, info.flags)
                    audioEncoder!!.releaseOutputBuffer(o, false)
                }
                audioEncoder!!.stop()
                audioEncoder!!.release()
                audioEncoder = null
            }
            if (muxer != null) {
                if (muxerStarted) muxer!!.stop()
                muxer!!.release()
                muxer = null
            }
            val f = outFile
            if (f != null && f.exists() && f.length() > 0) {
                val uri = saveVideo(f)
                main.post { cb.onSaved(uri, f) }
            } else {
                fail("Quay video thất bại: không tạo được file")
            }
        } catch (e: Exception) {
            fail("Lỗi finalize video: ${e.message}")
        } finally {
            // chỉ làm sạch encoder; KET THÚC camera mở để xem trước và quay tiếp
            cleanupEncoders()
        }
    }

    private fun cleanupEncoders() {
        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null
        try { noiseSuppressor?.release() } catch (_: Throwable) {}
        noiseSuppressor = null
        try { videoEncoder?.stop() } catch (_: Throwable) {}
        videoEncoder = null
        try { audioEncoder?.stop() } catch (_: Throwable) {}
        audioEncoder = null
        try { muxer?.release() } catch (_: Throwable) {}
        muxer = null
        muxerStarted = false
        try { outFile?.delete() } catch (_: Throwable) {}
        outFile = null
    }

    private fun saveVideo(f: File): Uri {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "XPAN_VIDEO_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Xpan-Mode")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Không tạo được file video")
        cr.openOutputStream(uri)!!.use { os -> FileInputStream(f).use { it.copyTo(os) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        cr.update(uri, values, null, null)
        return uri
    }

    private fun closeCamera() {
        gen++
        cameraReady = false
        try { session?.close() } catch (_: Exception) {}
        session = null
        previewBuilder = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        val d = device
        device = null
        if (d != null) { try { d.close() } catch (_: Exception) {} }
        try { srcBitmap?.recycle() } catch (_: Throwable) {}
        srcBitmap = null
        try { outBitmap?.recycle() } catch (_: Throwable) {}
        outBitmap = null
    }

    fun release() {
        disposed = true
        if (encoding) stop()
        gyro.stop()
        gyro.release()
        closeCamera()
        cleanupEncoders()
        thread.quitSafely()
    }

    /** Đóng camera video (kể cả khi đang quay) để chuyển sang chụp ảnh hoặc trả surface. */
    fun close() {
        if (encoding) stop()
        handler.post { closeCamera() }
    }

    private fun fail(msg: String) {
        if (disposed) return
        main.post { cb.onError(msg) }
    }
}
