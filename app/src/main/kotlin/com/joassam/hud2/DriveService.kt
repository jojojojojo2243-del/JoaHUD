package com.joassam.hud2

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** 화면에 보일 모든 것 */
data class Screen(
    val nav: Nav = Nav(), val speed: Int = -1, val ear: String = "음성 꺼짐", val message: String = "",
    val listening: Boolean = false, val list: List<Place> = emptyList()
)

/**
 * 운전 중에 도는 단 하나의 서비스. 듣기, 장소 찾기, 길안내를 여기서만 켜고 끔.
 * 운전 화면이 보일 때만 마이크를 켜고(안드로이드 14 규칙), 시동이 꺼지면 모두 끔.
 */
class DriveService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var guide: Guide
    private var ear: Ear? = null
    private var tts: TextToSpeech? = null
    private var here: Location? = null
    private var answerUntil = 0L
    private var search = 0

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = this
        prefs = Prefs(this)
        guide = Guide({
            val m = getSystemService(ConnectivityManager::class.java)
            m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }, { n -> set { copy(nav = n) } }, { m -> tell(m, false) }, { tell("목적지에 도착해서 안내를 마칩니다") })
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("drive", "운전 화면", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(power, IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) })
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            DRIVE -> startDrive()
            OFF -> stopDrive("닫기를 누름")
            else -> { if (!driving) foreground(false); if (!prefs.ignition && !driving) stopSelf() }
        }
        return if (prefs.ignition) START_STICKY else START_NOT_STICKY
    }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun foreground(drive: Boolean): Boolean {
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (android.os.Build.VERSION.SDK_INT >= 34) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (drive) {
            if (has(Manifest.permission.ACCESS_FINE_LOCATION)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (has(Manifest.permission.RECORD_AUDIO) && android.os.Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, if (drive) HudActivity::class.java else MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, "drive").setSmallIcon(R.drawable.ic_fg).setContentIntent(open).setOngoing(true)
            .setContentTitle(if (drive) "조아 HUD: 운전 중" else "조아 HUD: 시동을 기다리는 중")
        if (drive) b.addAction(Notification.Action.Builder(null, "모두 끄기",
            PendingIntent.getService(this, 1, Intent(this, DriveService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)).build())
        return try { startForeground(1, b.build(), type); true } catch (e: Exception) {
            Log2.add("서비스 시작 오류: ${e.javaClass.simpleName} ${e.message}"); false
        }
    }

    // ───── 켜기와 끄기 ─────

    private fun startDrive() {
        main.removeCallbacks(offLater)
        val ok = foreground(true)
        if (driving) { startEar(); if (has(Manifest.permission.ACCESS_FINE_LOCATION)) guide.open(prefs::nativeKey, BuildConfig.VERSION_NAME); return }
        driving = true
        Log2.add("운전 시작")
        main.removeCallbacks(install); main.postDelayed(lookUpdate, UPDATE_FIRST)
        screen = Screen(); changed()
        if (!ok) { tell("서비스를 시작하지 못했습니다. 기록 보기를 확인해 주세요", false); return }
        startLocation()
        if (tts == null) tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale.KOREA else Log2.add("말하기 기능을 못 씀 ($it)") }
        tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { ear?.deafUntil = System.currentTimeMillis() + 15_000 }
            override fun onDone(id: String) { spoken() }
            @Deprecated("") override fun onError(id: String) { spoken() }
            override fun onStop(id: String, i: Boolean) { spoken() }
        })
        startEar()
        if (has(Manifest.permission.ACCESS_FINE_LOCATION)) guide.open(prefs::nativeKey, BuildConfig.VERSION_NAME)
        else tell("위치 권한이 필요합니다", false)
    }

    /** 권한이나 음성 자료가 아직 없으면, 준비될 때까지 3초마다 다시 보고 듣기를 시작함 */
    private val startEar: Runnable = Runnable { startEar() }
    private fun startEar() {
        main.removeCallbacks(startEar)
        if (!driving || ear != null) return
        val wait = when {
            !has(Manifest.permission.RECORD_AUDIO) -> "마이크 권한 없음"
            !EarModel.ready(this) -> if (EarModel.busy) "음성 자료 ${EarModel.status}" else "음성 자료를 먼저 받아 주세요"
            else -> null
        }
        if (wait == null) { ear = Ear(this, ::heard) { s -> set { copy(ear = s) } }.also { it.start() }; return }
        if (screen.ear != wait) set { copy(ear = wait) }
        main.postDelayed(startEar, 3000)
    }

    /** 듣기, 안내, 위치, 화면을 한꺼번에 끔. 다음 시동에 아무것도 남지 않게 함 */
    private fun stopDrive(why: String) {
        main.removeCallbacks(offLater); main.removeCallbacks(clearMessage); main.removeCallbacks(endAnswer)
        main.removeCallbacks(lookUpdate); main.removeCallbacks(startEar)
        if (driving) { Log2.add("운전 끝: $why"); main.postDelayed(install, INSTALL_WAIT) }
        driving = false; search++; answerUntil = 0
        ear?.stop(); ear = null
        guide.close()
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(where) }
        here = null
        tts?.shutdown(); tts = null
        screen = Screen()
        HudActivity.closeAll()
        if (prefs.ignition) foreground(false) else { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    }

    /** 운전 중에는 새 버전을 받아 두기만 하고, 설치는 운전이 끝난 뒤에 함 */
    private val lookUpdate: Runnable = Runnable {
        Update.check(this) { ok -> if (!ok) main.post { if (driving) { main.removeCallbacks(lookUpdate); main.postDelayed(lookUpdate, UPDATE_RETRY) } } }
    }
    private val install = Runnable { if (!driving) Update.install(this, true) }

    override fun onDestroy() {
        if (driving) stopDrive("서비스 종료")
        unregisterReceiver(power)
        if (live === this) live = null
        super.onDestroy()
    }

    // ───── 시동 (충전 시작 = 켜짐, 충전 끝 = 꺼짐) ─────

    private val offLater = Runnable { if (!plugged(this)) stopDrive("시동 꺼짐") }
    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!prefs.ignition) return
            main.removeCallbacks(offLater)
            if (i.action == Intent.ACTION_POWER_DISCONNECTED) { main.postDelayed(offLater, OFF_WAIT); return }
            Log2.add("시동 켜짐")
            if (!Settings.canDrawOverlays(c)) { Log2.add("'다른 앱 위에 표시' 권한이 없어 화면을 띄우지 못함"); return }
            HudActivity.open(c)
        }
    }

    // ───── 위치와 속도 ─────

    private val where = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            here = l
            set { copy(speed = if (l.hasSpeed()) Math.round(l.speed * 3.6f) else speed) }
            main.removeCallbacks(noGps); main.postDelayed(noGps, 5000)
        }
        override fun onProviderDisabled(p: String) {}
        override fun onProviderEnabled(p: String) {}
    }
    private val noGps = Runnable { set { copy(speed = -1) } }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) return
        val m = getSystemService(LocationManager::class.java)
        try {
            here = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).mapNotNull { m.getLastKnownLocation(it) }
                .filter { System.currentTimeMillis() - it.time < 30 * 60_000 }.maxByOrNull { it.time }
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500, 0f, where, Looper.getMainLooper())
        } catch (e: Exception) { Log2.add("위치 오류: ${e.message}") }
    }

    // ───── 말로 하기 ─────

    internal fun heard(t: String) {
        if (!driving) return
        val waiting = System.currentTimeMillis() < answerUntil
        val call = Words.afterCall(t)
        Log2.add("들음: $t" + if (call != null) " → 부름" else if (waiting) " → 대답" else "")
        when {
            call == "" -> ask("네, 어디로 갈까요?")
            call != null -> act(order(call))
            waiting && screen.list.isNotEmpty() -> Words.pick(t)?.let { choose(it - 1) } ?: when (val c = order(t, strict = true)) {
                null -> {}
                else -> act(c)
            }
            waiting -> act(order(t))
        }
    }

    /** 저장한 이름이 먼저. "본가"의 "가"를 "가자"로 잘못 떼거나 한 글자 "집"을 흘려듣지 않게 함 */
    internal fun order(t: String, strict: Boolean = false): Cmd? {
        val c = Words.command(t, strict)
        if (c !is Cmd.Go && (c != null || strict)) return c
        return Favs.exact(t, Favs.parse(prefs.favorites))?.let { Cmd.Go(it.name) } ?: c
    }

    private fun ask(q: String) {
        set { copy(list = emptyList(), listening = true) }
        answerUntil = System.currentTimeMillis() + 20_000
        tell(q); waitAnswer()
    }

    private val endAnswer = Runnable { answerUntil = 0; set { copy(listening = false, list = emptyList()) } }
    private fun waitAnswer(ms: Long = 20_000) { answerUntil = System.currentTimeMillis() + ms; main.removeCallbacks(endAnswer); main.postDelayed(endAnswer, ms) }
    private fun answered() { main.removeCallbacks(endAnswer); endAnswer.run() }

    private fun act(c: Cmd?) {
        answered()
        when (c) {
            is Cmd.Go -> find(c.place)
            is Cmd.Pick -> choose(c.n - 1)
            Cmd.StopGuide -> endTrip()
            Cmd.Cancel -> { search++; tell("취소했습니다") }
            Cmd.Louder -> volume(AudioManager.ADJUST_RAISE)
            Cmd.Quieter -> volume(AudioManager.ADJUST_LOWER)
            null -> {}
        }
    }

    private fun volume(d: Int) {
        getSystemService(AudioManager::class.java).adjustStreamVolume(AudioManager.STREAM_MUSIC, d, 0)
        tell(if (d == AudioManager.ADJUST_RAISE) "소리를 키웠습니다" else "소리를 줄였습니다")
    }

    fun endTrip() { search++; if (screen.nav.guiding) { guide.endTrip(); tell("안내를 마칩니다") } else tell("지금은 길안내 중이 아닙니다") }

    fun find(place: String) {
        val my = ++search
        val favs = Favs.parse(prefs.favorites)
        val fav = Favs.exact(place, favs)
        val key = prefs.restKey
        if (key.isEmpty()) { tell("카카오 REST API 키를 설정에 넣어 주세요", false); return }
        set { copy(message = "'$place' 찾는 중", list = emptyList()) }
        Log2.add("장소 찾기: $place")
        val lat = here?.latitude; val lon = here?.longitude
        Thread {
            val r = runCatching {
                look(Places(key), place, fav, favs, lat, lon)
            }
            main.post {
                if (my != search || !driving) return@post
                val (one, l) = r.getOrElse { e ->
                    Log2.add("장소 찾기 오류: ${e.javaClass.simpleName} ${e.message}")
                    tell(if (e is PlaceError) e.message!! else "인터넷 연결이 안 되어 찾지 못했습니다", e !is PlaceError); return@post
                }
                when {
                    l.isEmpty() && fav != null -> tell("저장한 '${fav.name}'의 주소를 카카오에서 찾지 못했습니다. 설정에서 주소를 확인해 주세요")
                    l.isEmpty() -> tell("'$place'를 찾지 못했습니다. 다시 불러서 말씀해 주세요")
                    one != null -> go(one)
                    else -> { set { copy(list = l, listening = true) }; tell("몇 번으로 갈까요?"); waitAnswer(30_000) }
                }
            }
        }.start()
    }

    fun choose(i: Int) { val p = screen.list.getOrNull(i) ?: return; answered(); go(p) }

    private fun go(p: Place) {
        val h = here ?: run { tell("아직 위치를 잡지 못했습니다. 하늘이 보이는 곳에서 다시 해 주세요"); return }
        if (!guide.connected) { tell("카카오 길안내가 아직 연결되지 않았습니다", false); return }
        tell("${p.name}, 안내를 시작합니다")
        guide.go(h.latitude to h.longitude, p)
    }

    // ───── 알리기 ─────

    private val clearMessage = Runnable { set { copy(message = "") } }

    /** 화면에 보이고 소리로도 말함 */
    private fun tell(m: String, voice: Boolean = true) {
        Log2.add("알림: ${m.replace("\n", " ")}")
        set { copy(message = m) }
        main.removeCallbacks(clearMessage); main.postDelayed(clearMessage, if (voice) 8000 else 20_000)
        if (voice && driving) {
            ear?.deafUntil = System.currentTimeMillis() + 3000
            if (tts?.speak(m, TextToSpeech.QUEUE_FLUSH, null, "m") != TextToSpeech.SUCCESS) spoken()
        }
    }

    private fun spoken() { ear?.deafUntil = System.currentTimeMillis() + 250 }

    private fun set(f: Screen.() -> Screen) { screen = screen.f(); changed() }

    companion object {
        /** (바로 떠날 곳, 고를 목록). 저장한 이름 그대로면 바로, 비슷하면 저장한 곳을 목록 맨 위에 놓고 물어봄 */
        internal fun look(p: Places, said: String, fav: Fav?, favs: List<Fav>, lat: Double?, lon: Double?): Pair<Place?, List<Place>> {
            if (fav != null) {
                Favs.place(p, fav)?.let { return it to listOf(it) }
                // 주소로 못 찾으면 비슷한 곳을 보여 주고 고르게 함
                val l = p.find(fav.address, lat, lon)
                return Places.sure(fav.address, l) to l
            }
            val near = Favs.near(said, favs).mapNotNull { Favs.place(p, it) }
            val l = p.find(said, lat, lon)
            return if (near.isEmpty()) Places.sure(said, l) to l else null to (near + l).take(4)
        }

        const val DRIVE = "drive"; const val OFF = "off"
        const val OFF_WAIT = 5000L // 시동 걸 때 전기가 잠깐 끊겨도 꺼지지 않게 기다림
        @Volatile var driving = false; private set
        const val UPDATE_FIRST = 60_000L; const val UPDATE_RETRY = 300_000L; const val INSTALL_WAIT = 5000L
        @Volatile var live: DriveService? = null; private set
        var screen = Screen(); internal set
        var onChange: (() -> Unit)? = null
        private fun changed() { onChange?.invoke() }

        fun plugged(c: Context) = (c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        fun send(c: Context, action: String?) {
            runCatching { c.startForegroundService(Intent(c, DriveService::class.java).setAction(action)) }
                .onFailure { Log2.add("서비스 시작 오류: ${it.message}") }
        }
    }
}
