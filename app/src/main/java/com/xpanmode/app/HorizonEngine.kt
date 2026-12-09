package com.xpanmode.app

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Horizon lock của chế độ Video – bộ lọc góc nghiêng (roll) tự viết.
 *
 * Cách cũ chỉ lấy gia tốc kế, làm mượt rất chậm (hệ số 0,5) và **cộng dồn** sai số → đọc số nghiêng chạy lung tung
 * (+3,4° khi máy đang đặt phẳng) và hình bị "trôi" / giật khi quay. Bộ lọc này:
 *
 *  1. **Gia tốc kế (trọng lực)** cho góc tuyệt đối, không trôi, nhưng nhiễu khi tay rung.
 *  2. **Con quay hồi chuyển** cho vận tốc xoay rất mượt, cộng dồn vào góc để bám chuyển động nhanh (độ trễ ~0).
 *  3. **Từ kế** (nếu máy có) giữ hướng khi xoay ngang và giảm trôi của con quay.
 *  4. Hợp nhất: `góc = góc + vận_tốc·dt`, rồi kéo góc về phía gia tốc kế với hệ số thích nghi – tay đứng yên thì
 *     kéo mạnh (hết trôi trong ~0,2s), tay rung mạnh thì kéo nhẹ (không giật hình).
 *  5. Cửa sổ chống rung nhỏ (trung bình trượt 3 mẫu) cho con số LEVEL êm.
 *
 * Góc trả về: 0 = máy dựng đứng, âm = nghiêng trái, dương = nghiêng phải trong khoảng (−180, 180].
 */
class HorizonEngine : SensorEventListener {

    @Volatile private var roll = 0f          // góc nghiêng đã hợp nhất (độ)
    @Volatile private var vel = 0f           // vận tốc xoay quanh trục quang (độ/giây)
    @Volatile private var hasGyro = false
    @Volatile private var hasMag = false
    @Volatile private var lastTs = 0L
    @Volatile private var started = false
    @Volatile private var offset = 0f        // hiệu chỉnh tay (nút LEVEL 0°)

    private val hist = FloatArray(5)
    private var histN = 0
    private var histI = 0

    /** Gia tốc kế gần nhất (dùng làm phương dự phòng khi không có con quay). */
    private var ax = 0f
    private var ay = 9.81f
    private var az = 0f

    fun rollDeg(): Float = roll

    /** Hiệu chỉnh tay: đặt góc hiện tại thành "0°" (giữ nguyên hình đang phẳng theo mắt người dùng). */
    fun zero() {
        offset = wrap180(offset + roll)
        roll = 0f
        histN = 0
    }

    /** Góc đã trừ hiệu chỉnh tay. */
    fun corrected(): Float = wrap180(roll - offset)

    fun reset() {
        started = false
        vel = 0f
        histN = 0
    }

    fun start(sm: SensorManager) {
        hasGyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
        hasMag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null
        val g = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (g != null) sm.registerListener(this, g, SensorManager.SENSOR_DELAY_GAME)
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop(sm: SensorManager) {
        sm.unregisterListener(this)
        started = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun wrap180(a: Float): Float {
        var x = a % 360f
        if (x > 180f) x -= 360f
        if (x <= -180f) x += 360f
        return x
    }

    private fun smooth(v: Float): Float {
        hist[histI] = v
        histI = (histI + 1) % hist.size
        if (histN < hist.size) histN++
        var s = 0f
        for (i in 0 until histN) s += hist[i]
        return s / histN
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                ax = e.values[0]; ay = e.values[1]; az = e.values[2]
                val mag = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
                // máy nằm ngang (chụp từ trên xuống) hoặc rơi tự do: không có "chân trời" -> giữ góc cũ
                if (mag < 3f || abs(az) > mag * 0.82f) return
                val absRoll = Math.toDegrees(atan2(-ax.toDouble(), ay.toDouble())).toFloat()
                if (!started) {
                    roll = absRoll
                    started = true
                    lastTs = e.timestamp
                    return
                }
                if (!hasGyro) {
                    // không có con quay: lọc thông thấp vừa phải (đủ mượt, không trôi như cách cũ)
                    roll = wrap180(roll + 0.22f * wrap180(absRoll - roll))
                    return
                }
                // tay đứng yên -> kéo mạnh về phía gia tốc kế; đang xoay nhanh -> kéo nhẹ để không giật
                val k = (if (abs(vel) < 8f) 0.16f else if (abs(vel) < 40f) 0.05f else 0.008f)
                roll = wrap180(roll + k * wrap180(absRoll - roll))
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!hasGyro) return
                val now = e.timestamp
                if (lastTs == 0L) { lastTs = now; return }
                val dt = ((now - lastTs) / 1e9f).coerceIn(0f, 0.1f)
                lastTs = now
                // trục quay quanh hướng nhìn: máy dựng đứng là trục Z, máy nằm ngang là trục Y.
                // Roll ở đây dương = nghiêng sang PHẢI (khớp với gia tốc kế: atan2(−ax, ay)), nên:
                //   • dựng đứng, nghiêng phải → z âm → roll tăng  ⇒ roll += −z
                //   • nằm ngang, nghiêng phải → y dương → roll tăng ⇒ roll += +y
                val mag = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
                val upright = abs(az) < mag * 0.9f
                val rate = if (upright) -Math.toDegrees(e.values[2].toDouble()).toFloat()
                else Math.toDegrees(e.values[1].toDouble()).toFloat()
                // ưu tiên vận tốc tức thời, pha nhẹ với giá trị cũ để đỡ nhiễu
                vel = vel * 0.35f + rate * 0.65f
                if (!started) return
                roll = wrap180(roll + vel * dt)
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                if (!hasMag) return
                // Từ kế chỉ dùng để giữ hướng tuyệt đối khi máy nằm ngang; đóng góp rất nhẹ để tránh nhiễu loạn
                if (!started || !hasGyro) return
                val mag = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
                if (mag < 3f || abs(az) < mag * 0.82f) return
                val hx = e.values[0]; val hy = e.values[1]
                val hRoll = Math.toDegrees(atan2(-hy.toDouble(), hx.toDouble())).toFloat()
                roll = wrap180(roll + 0.01f * wrap180(hRoll - roll))
            }
        }
    }

    /** Góc LEVEL đã làm mượt để hiện lên màn hình (không ảnh hưởng tới hình). */
    fun displayRoll(): Float = smooth(corrected())

    /** Dựng lại với hướng ban đầu (khi đổi ống kính). */
    fun rebase() {
        started = false
    }
}
