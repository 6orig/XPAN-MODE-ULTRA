package com.xpanmode.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Động cơ con quay thật (gyroscope + rotation vector + gia tốc):
 * - Horizon Lock: giữ đường chân trời luôn ngang (chỉ sửa roll).
 * - Stabilization: chống rung 3 trục (dịch + xoay), vẫn cho pan chủ ý.
 * - StabHorizonLock: khoá mạnh nhất — horizon + chống rung, chịu cả xoay nhanh
 *   và rung mạnh (crop lớn hơn, lọc mạnh hơn, kẹp góc hiệu chỉnh).
 * Mọi hiệu chỉnh đều được ghi log theo thời gian để hậu xử lý video sau quay.
 */
class GyroEngine(ctx: Context, listener: (Correction) -> Unit = {}) : SensorEventListener {
    enum class Mode { OFF, NORMAL, HORIZON_LOCK, STABILIZATION, STAB_HORIZON_LOCK }

    /** Nơi nhận hiệu chỉnh (có thể đổi sau khi khởi tạo). */
    var listener: ((Correction) -> Unit)? = listener

    /** Hiệu chỉnh tại một thời điểm (đơn vị: độ cho góc, pixel cho dịch). */
    data class Correction(
        val timestampNs: Long,  // SystemClock.elapsedRealtimeNanos()
        val rollDeg: Float,     // xoay để giữ horizon ngang
        val pitchDeg: Float,    // xoay bù pitch (chỉ Stabilization+)
        val dxPx: Float,        // dịch ngang bù rung
        val dyPx: Float         // dịch dọc bù rung
    )

    var mode: Mode = Mode.NORMAL
        set(v) { field = v; resetFilters() }

    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val thread = HandlerThread("xpan-gyro").also { it.start() }
    private val handler = Handler(thread.looper)

    private var running = false
    private var logging = false
    private val log = ArrayList<Correction>()
    private val logLock = Object()

    // Trạng thái lọc
    private var smoothRoll = 0f
    private var smoothPitch = 0f
    private var smoothDx = 0f
    private var smoothDy = 0f
    private var baseRoll = 0f
    private var basePitch = 0f
    private var lastGyroNs = 0L
    private var intDx = 0f   // tích phân rung (độ)
    private var intDy = 0f
    private var lastCorrection = Correction(0L, 0f, 0f, 0f, 0f)

    private val rotVec: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    fun hasSensors(): Boolean = rotVec != null || gyro != null || accel != null

    fun start() {
        if (running) return
        running = true
        resetFilters()
        handler.post {
            rotVec?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            accel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        handler.post { sm.unregisterListener(this) }
    }

    fun release() {
        stop()
        thread.quitSafely()
    }

    fun startLog() {
        synchronized(logLock) { log.clear() }
        logging = true
    }

    fun stopLog(): List<Correction> {
        logging = false
        synchronized(logLock) { return ArrayList(log) }
    }

    fun clearLog() {
        synchronized(logLock) { log.clear() }
    }

    private fun resetFilters() {
        smoothRoll = 0f; smoothPitch = 0f; smoothDx = 0f; smoothDy = 0f
        baseRoll = 0f; basePitch = 0f; intDx = 0f; intDy = 0f; lastGyroNs = 0L
    }

    private fun alpha(): Float = when (mode) {
        Mode.HORIZON_LOCK -> 0.18f
        Mode.STABILIZATION -> 0.28f
        Mode.STAB_HORIZON_LOCK -> 0.38f
        else -> 0.5f
    }

    private fun maxRoll(): Float = when (mode) {
        Mode.HORIZON_LOCK -> 18f
        Mode.STABILIZATION -> 22f
        Mode.STAB_HORIZON_LOCK -> 32f
        else -> 0f
    }

    private fun maxTrans(): Float = when (mode) {
        Mode.STABILIZATION -> 90f
        Mode.STAB_HORIZON_LOCK -> 140f
        else -> 0f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (!running || mode == Mode.OFF || mode == Mode.NORMAL) return
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> onRotationVector(e)
            Sensor.TYPE_GYROSCOPE -> onGyro(e)
            Sensor.TYPE_ACCELEROMETER -> onAccel(e)
        }
    }

    private val rotMat = FloatArray(9)

    private fun onRotationVector(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotMat, e.values)
        val ori = SensorManager.getOrientation(rotMat, FloatArray(3))
        // ori[1] = pitch, ori[2] = roll (rad). Đổi sang độ.
        val pitchDeg = Math.toDegrees(ori[1].toDouble()).toFloat()
        val rollDeg = Math.toDegrees(ori[2].toDouble()).toFloat()
        // Baseline: trung bình trượt chậm để phân biệt pan chủ ý vs rung.
        val bAlpha = 0.015f
        baseRoll += (rollDeg - baseRoll) * bAlpha
        basePitch += (pitchDeg - basePitch) * bAlpha
        // Hiệu chỉnh horizon = -(góc hiện tại - baseline) -> giữ nguyên hướng quay,
        // chỉ triệt tiêu phần lệch khỏi hướng ban đầu. Với Horizon Lock, baseline
        // được cập nhật chậm nên pan vẫn được, rung bị triệt.
        // Tuy nhiên để "khoá horizon" tuyệt đối, dùng góc tuyệt đối khi ở chế độ mạnh:
        val targetRoll = if (mode == Mode.STAB_HORIZON_LOCK) -rollDeg else -(rollDeg - baseRoll)
        val targetPitch = if (mode == Mode.STAB_HORIZON_LOCK) -pitchDeg else -(pitchDeg - basePitch)
        val a = alpha()
        smoothRoll += (targetRoll - smoothRoll) * a
        smoothPitch += (targetPitch - smoothPitch) * a
        emit(e.timestamp)
    }

    private fun onAccel(e: SensorEvent) {
        // Dự phòng khi không có rotation vector: tính roll/pitch từ trọng lực.
        if (rotVec != null) return
        val ax = e.values[0]; val ay = e.values[1]; val az = e.values[2]
        val mag = sqrt(ax * ax + ay * ay + az * az)
        if (mag < 0.1f) return
        val rollDeg = Math.toDegrees(atan2(ax.toDouble(), az.toDouble())).toFloat()
        val pitchDeg = Math.toDegrees(atan2(ay.toDouble(), az.toDouble())).toFloat()
        val a = alpha()
        smoothRoll += (-rollDeg - smoothRoll) * a
        smoothPitch += (-pitchDeg - smoothPitch) * a
        emit(e.timestamp)
    }

    private fun onGyro(e: SensorEvent) {
        if (mode != Mode.STABILIZATION && mode != Mode.STAB_HORIZON_LOCK) return
        val now = e.timestamp
        if (lastGyroNs == 0L) { lastGyroNs = now; return }
        val dt = (now - lastGyroNs) / 1e9f
        lastGyroNs = now
        if (dt <= 0f || dt > 0.1f) return
        // e.values: rad/s quanh x/y/z của máy. Tích phân -> góc rung (độ).
        // Xoay nhanh chủ ý (>~2.5 rad/s) được bỏ qua để không chống lại pan.
        val gx = e.values[0]; val gy = e.values[1]
        val mag = sqrt(gx * gx + gy * gy)
        val fastPan = mag > 2.5f && mode == Mode.STABILIZATION
        if (!fastPan) {
            intDx += Math.toDegrees((gx * dt).toDouble()).toFloat()
            intDy += Math.toDegrees((gy * dt).toDouble()).toFloat()
            // Rò rỉ về 0 để tránh trôi (high-pass): rung là dao động, pan là tích lũy.
            val leak = if (mode == Mode.STAB_HORIZON_LOCK) 0.985f else 0.97f
            intDx *= leak; intDy *= leak
        }
        // Dịch pixel: 1 độ ~ 6px (tỉ lệ với crop margin, MainActivity nhân thêm).
        val tDx = (-intDx * 6f).coerceIn(-maxTrans(), maxTrans())
        val tDy = (-intDy * 6f).coerceIn(-maxTrans(), maxTrans())
        val a = alpha()
        smoothDx += (tDx - smoothDx) * a
        smoothDy += (tDy - smoothDy) * a
        emit(now)
    }

    private fun emit(sensorTs: Long) {
        val roll = smoothRoll.coerceIn(-maxRoll(), maxRoll())
        val pitch = if (mode == Mode.HORIZON_LOCK) 0f else smoothPitch.coerceIn(-maxRoll(), maxRoll())
        val dx = if (mode == Mode.HORIZON_LOCK) 0f else smoothDx
        val dy = if (mode == Mode.HORIZON_LOCK) 0f else smoothDy
        // Dùng đồng hồ boot để đồng bộ với timestamp video.
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val c = Correction(nowNs, roll, pitch, dx, dy)
        lastCorrection = c
        if (logging) synchronized(logLock) { log.add(c) }
        try { listener?.invoke(c) } catch (_: Throwable) {}
    }

    fun last(): Correction = lastCorrection

    /** Crop margin (hệ số zoom thêm) cần cho từng chế độ để không lộ viền đen. */
    fun cropMargin(): Float = when (mode) {
        Mode.HORIZON_LOCK -> 1.12f
        Mode.STABILIZATION -> 1.18f
        Mode.STAB_HORIZON_LOCK -> 1.25f
        else -> 1.05f
    }
}
