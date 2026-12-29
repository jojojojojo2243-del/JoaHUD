package com.joassam.hud2

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.kakaomobility.knsdk.KNSDK
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { KNSDK.install(this, "$filesDir/knsdk") }
            .onFailure { Log2.add("길안내 준비 실패: ${it.javaClass.simpleName} ${it.message}") }
    }
}

/** 설정값. 카카오 키는 이 앱 전용 저장 공간에만 두고 백업·기록·화면에 내보내지 않음 */
class Prefs(c: Context) {
    private val p: SharedPreferences = c.applicationContext.getSharedPreferences("hud2", Context.MODE_PRIVATE)
    /** 예전 조아 HUD(v102까지)의 설정. 좌우 뒤집기와 시동 연동은 쓰던 대로 이어받음 */
    private val old = c.applicationContext.getSharedPreferences("hud", Context.MODE_PRIVATE)
    var nativeKey by Str("native_key")
    var restKey by Str("rest_key")
    /** 자유 대화용 제미나이 무료 키. 없으면 자유 대화만 안 됨 */
    var geminiKey by Str("gemini_key")
    /** 자주 가는 곳: 한 줄에 하나씩 "집=주소" */
    var favorites by Str("favorites")
    init {
        // 예전 앱에서 엑셀로 넣은 목록을 한 번만 이어받음. 예전 저장분은 지우지 않고 그대로 둠
        if (!p.getBoolean("favs_taken", false)) {
            val before = Favs.parse(old.getString("favs", "") ?: "")
            val all = if (before.isEmpty()) favorites else Favs.merge(Favs.merge("", before), Favs.parse(favorites))
            p.edit().putString("favorites", all).putBoolean("favs_taken", true).apply()
            if (before.isNotEmpty()) Log2.add("예전 앱의 자주 가는 곳 ${before.size}곳을 이어받음")
        }
    }
    /** 지도를 그리는 두 방법 가운데 이 폰에서 그림이 나온 것 */
    var mapWay: Int
        get() = p.getInt("map_way", 1).coerceIn(1, 2)
        set(v) = p.edit().putInt("map_way", v).apply()
    /** 지도를 켜는 중. 켜다가 앱이 꺼지면 남아 있어서 다음에 알 수 있도록 바로 적음 */
    var mapTrying: Boolean
        get() = p.getBoolean("map_trying", false)
        set(v) { p.edit().putBoolean("map_trying", v).commit() }
    var mirror: Boolean
        get() = p.getBoolean("mirror", old.getBoolean("mirror_h", true))
        set(v) = p.edit().putBoolean("mirror", v).apply()
    var ignition: Boolean
        get() = p.getBoolean("ignition", old.getBoolean("auto_mode", false))
        set(v) = p.edit().putBoolean("ignition", v).apply()

    /** 운전 화면 글씨 크기 단계 (HudView.SIZES). 말로 바꾼 값을 다음에도 씀 */
    var size: Int
        get() = p.getInt("size", 1)
        set(v) = p.edit().putInt("size", v).apply()

    /** 운전 화면 글씨 색 (HudView.COLORS의 자리) */
    var color: Int get() = p.getInt("color", 0); set(v) = p.edit().putInt("color", v).apply()
    /** 운전이 끝난 뒤 스스로 설치하는 중 */
    var updating: Boolean
        get() = p.getBoolean("updating", false)
        @android.annotation.SuppressLint("ApplySharedPref") set(v) { p.edit().putBoolean("updating", v).commit() }

    private inner class Str(val k: String) {
        operator fun getValue(o: Any?, q: kotlin.reflect.KProperty<*>): String = p.getString(k, "") ?: ""
        operator fun setValue(o: Any?, q: kotlin.reflect.KProperty<*>, v: String) = p.edit().putString(k, v.trim()).apply()
    }
}

/** 최근 기록 300줄 (폰 안에만, 앱을 끄면 사라짐) */
object Log2 {
    private val lines = ArrayDeque<String>()
    @Synchronized fun add(s: String) {
        lines.addLast(SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date()) + "  " + s)
        while (lines.size > 300) lines.removeFirst()
    }
    @Synchronized fun text(): String = if (lines.isEmpty()) "아직 기록이 없습니다" else lines.reversed().joinToString("\n")
}
