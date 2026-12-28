package com.joassam.hud2

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings

/**
 * 햇빛이 강한지 봄. 폰은 햇빛에서 평소 최대보다 더 밝아지는 기능이 있지만 "자동 밝기"가 켜져 있고
 * 앱이 밝기를 직접 정하지 않을 때만 씀. 그래서 햇빛이 강할 때만 밝기를 폰에 맡기고, 나머지는 앱이 최대로 고정함.
 */
class Daylight(private val c: Context, private val changed: () -> Unit) : SensorEventListener {
    var sunny = false; private set
    private var since = 0L
    private val sensors get() = c.getSystemService(SensorManager::class.java)

    fun start() { sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } ?: Log2.add("밝기: 이 폰은 빛 센서를 못 씀") }
    fun stop() { sensors?.unregisterListener(this); sunny = false; since = 0 }

    override fun onSensorChanged(e: SensorEvent) { light(e.values[0], SystemClock.elapsedRealtime()) }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    /** 나무 그늘이나 굴다리에서 깜빡이지 않게, 바뀐 채로 잠시 이어져야 바꿈 */
    fun light(lux: Float, now: Long) {
        val want = if (sunny) lux > DIM else lux >= SUN
        if (want == sunny) { since = 0; return }
        if (since == 0L) { since = now; return }
        if (now - since < (if (want) 2000 else 4000)) return
        sunny = want; since = 0
        Log2.add("밝기: ${if (want) "햇빛 강함" else "햇빛 약함"} (빛 ${lux.toInt()}), 자동 밝기 ${if (auto(c)) "켜짐" else "꺼짐"}, 폰 열 단계 ${c.getSystemService(PowerManager::class.java).currentThermalStatus}")
        changed()
    }

    companion object {
        const val SUN = 10_000f; const val DIM = 5_000f
        fun auto(c: Context) = Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        /** 화면에 줄 밝기. -1 = 폰에 맡김 */
        fun level(bright: Float, sunny: Boolean, auto: Boolean) = if (bright >= 1f && sunny && auto) -1f else bright
    }
}
