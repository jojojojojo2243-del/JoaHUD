package com.joassam.hud2

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.RequiresApi
import com.kakaomobility.knsdk.KNSDK
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val p = getSharedPreferences("hud2", Context.MODE_PRIVATE) // Prefs를 만들면 옛 목록 이어받기까지 해 버림
        Log2.open(File(filesDir, "log.txt")) { listOf("native_key", "rest_key", "gemini_key").map { p.getString(it, "") ?: "" } }
        Ended.watch(this)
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

    /**
     * 안내하던 곳. 운전 중에 앱이 죽어도 이어 가려고 적어 두고, 시동을 끄거나 안내를 끝내면 지움 (폰 안에만).
     * done: 이미 도착해서 이름만 보여 주던 중
     */
    class Trip(val to: Place, val done: Boolean)
    var trip: Trip? by Going("trip")
    /** 시동을 끌 때 아직 가던 중이던 곳과 끈 때. 다음 시동에 이어 갈지 물어봄 */
    var paused: Trip? by Going("paused")
    var pausedAt: Long get() = p.getLong("paused_at", 0); set(v) = p.edit().putLong("paused_at", v).apply()
    private inner class Going(val k: String) {
        operator fun getValue(o: Any?, q: kotlin.reflect.KProperty<*>): Trip? = runCatching { JSONObject(p.getString(k, "") ?: "").let { Trip(Place(it.getString("name"), it.getString("address"), it.getDouble("lat"), it.getDouble("lon"), -1), it.getBoolean("done")) } }.getOrNull()
        @android.annotation.SuppressLint("ApplySharedPref") operator fun setValue(o: Any?, q: kotlin.reflect.KProperty<*>, v: Trip?) {
            val s = v?.let { JSONObject().put("name", it.to.name).put("address", it.to.address).put("lat", it.to.lat).put("lon", it.to.lon).put("done", it.done).toString() } ?: ""
            if (s != p.getString(k, "")) p.edit().putString(k, s).commit()
        }
    }
    /** 운전 중이던 마지막 때. 0 = 제대로 끝남 */
    var alive: Long get() = p.getLong("alive", 0); set(v) = p.edit().putLong("alive", v).apply()
    /** 사람이 껐음. 시동이 다시 걸릴 때까지 스스로 켜지 않음 */
    var closed: Boolean get() = p.getBoolean("closed", false); set(v) = p.edit().putBoolean("closed", v).apply()
    /** 죽었다가 스스로 켠 때들. 죽기를 되풀이하는지 보려고 셈 */
    var revived: List<Long>
        get() = (p.getString("revived", "") ?: "").split(",").mapNotNull { it.toLongOrNull() }
        set(v) = p.edit().putString("revived", v.joinToString(",")).apply()

    private inner class Str(val k: String) {
        operator fun getValue(o: Any?, q: kotlin.reflect.KProperty<*>): String = p.getString(k, "") ?: ""
        operator fun setValue(o: Any?, q: kotlin.reflect.KProperty<*>, v: String) = p.edit().putString(k, v.trim()).apply()
    }
}

/**
 * 최근 기록. 보기에는 [SHOW]줄까지 나오고, 파일(폰 안, 이 앱만 읽음)에도 적어 앱이 죽거나 업데이트돼도 남음.
 * 파일에는 들은 말과 장소 이름을 적지 않고, 키·주소창 뒷부분·좌표처럼 보이는 것은 지우고 적음.
 */
object Log2 {
    private const val SHOW = 600; private const val MOST = 200_000L; private const val KEEP = 1000
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private val early = ArrayList<String>() // 파일을 열기 전에 나온 줄
    private var secrets: () -> List<String> = { emptyList() }

    /** 지난 기록을 이어 붙이고 파일에 적기 시작함. 파일을 못 쓰면 예전처럼 메모리에만 남음 */
    @Synchronized fun open(f: File, secrets: () -> List<String>) {
        this.secrets = secrets
        runCatching {
            val old = if (f.exists()) f.readLines() else emptyList()
            if (f.length() > MOST) f.writeText(old.takeLast(KEEP).joinToString("") { it + "\n" })
            val now = lines.toList(); lines.clear(); lines.addAll(old.takeLast(SHOW)); lines.addAll(now)
            file = f
            early.forEach { save(it) }; early.clear()
        }
    }

    /** kept: 들은 말이나 장소 이름이 든 줄이면 그것을 뺀 글. 파일에는 이것만 적음 */
    @Synchronized fun add(s: String, kept: String = s) {
        val at = SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date()) + "  "
        lines.addLast(at + s)
        while (lines.size > SHOW) lines.removeFirst()
        if (file == null) { if (early.size < 50) early.add(at + kept) } else save(at + kept)
    }
    private fun save(l: String) { file?.let { f -> runCatching { f.appendText(clean(l).replace("\n", " ") + "\n"); if (f.length() > MOST * 2) f.writeText(f.readLines().takeLast(KEEP).joinToString("") { it + "\n" }) } } }

    internal fun clean(l: String): String {
        var t = l
        for (k in runCatching(secrets).getOrDefault(emptyList())) if (k.length >= 4) t = t.replace(k, "(지움)")
        return t.replace(Regex("(https?://[^\\s/?#]+)[^\\s]*"), "$1/…")
            .replace(Regex("\\b(3[3-9]|12[4-9]|13[0-2])\\.\\d{3,}"), "(위치)").replace(Regex("[A-Za-z0-9_-]{28,}"), "(지움)")
    }
    @Synchronized fun text(): String = if (lines.isEmpty()) "아직 기록이 없습니다" else lines.reversed().joinToString("\n")
}

/** 앱이 왜 꺼졌는지 남김. 앱 잘못은 죽는 순간에, 폰이 끈 것은 다음에 켜질 때 안드로이드에 물어봄 */
object Ended {
    fun watch(c: Context) {
        val was = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> runCatching { Log2.add("앱이 죽음: " + story(e)) }; was?.uncaughtException(t, e) }
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val p = c.getSharedPreferences("ended", Context.MODE_PRIVATE); val seen = p.getLong("at", 0)
            val l = c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(c.packageName, 0, 5).filter { it.timestamp > seen && it.processName == c.packageName }
            l.sortedBy { it.timestamp }.forEach { Log2.add("지난번 꺼진 이유: ${why(it.reason)}, ${SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date(it.timestamp))} ${it.description.orEmpty()}".trim()) }
            l.maxOfOrNull { it.timestamp }?.let { p.edit().putLong("at", it).apply() }
        }
    }
    /** 오류 종류와 난 자리만. 오류에 딸린 글에는 들은 말이나 주소가 섞일 수 있어 적지 않음 */
    internal fun story(e: Throwable): String = generateSequence(e) { it.cause }.take(4).joinToString(" ← ") { x ->
        x.javaClass.simpleName + x.stackTrace.take(6).joinToString(" ", " (", ")") { "${it.fileName}:${it.lineNumber}" } }
    @RequiresApi(30) internal fun why(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "앱 오류"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "앱 안쪽 부품(음성·지도) 오류"
        ApplicationExitInfo.REASON_ANR -> "앱이 멈춰서 폰이 끔"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "폰 메모리 부족"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "폰을 너무 많이 써서 폰이 끔"
        ApplicationExitInfo.REASON_SIGNALED -> "폰이 강제로 끔"
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "사람이 끔"
        ApplicationExitInfo.REASON_EXIT_SELF -> "스스로 꺼짐"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "권한이 바뀌어 꺼짐"
        else -> "그 밖 ($r)"
    }
}
