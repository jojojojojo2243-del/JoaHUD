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
    val listening: Boolean = false, val list: List<Place> = emptyList(),
    /** 글씨 크기 단계, 화면 밝기(1 = 최대). 밝기는 저장하지 않아 시동을 걸 때마다 최대로 시작함 */
    val size: Int = 1, val bright: Float = 1f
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
    /** 찾은 곳 전체와 지금 보여 주는 첫 자리 (세 곳씩) */
    private var found: List<Place> = emptyList()
    private var page = 0
    /** 위치나 길안내 연결을 기다리는 목적지. 준비되면 스스로 떠남 */
    private var later: Place? = null
    private var askOff = false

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
        screen = Screen(size = prefs.size); changed()
        if (!ok) { tell("서비스를 시작하지 못했습니다. 기록 보기를 확인해 주세요", false); return }
        startLocation()
        if (tts == null) tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale.KOREA else Log2.add("말하기 기능을 못 씀 ($it)") }
        tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { ear?.deafUntil = System.currentTimeMillis() + 25_000 }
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
        driving = false; search++; answerUntil = 0; later = null; askOff = false; found = emptyList()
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
            later?.let { if (guide.connected) go(it) }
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
            waiting && askOff -> if (Words.yes(t)) stopDrive("말로 끔") else act(Words.command(t, strict = true) ?: Cmd.Cancel)
            waiting && screen.list.isNotEmpty() -> pick(t)
            waiting -> act(order(t))
        }
    }

    /** 목록에서 고르기: 번호, "네"(한 곳일 때), 이름, 그 밖의 명령 */
    private fun pick(t: String) {
        val l = screen.list
        val n = Words.pick(t) ?: if (l.size == 1 && Words.yes(t)) 1 else null
        if (n != null) { if (n <= l.size) choose(n - 1) else { tell("${l.size}번까지 있습니다"); waitAnswer(LIST_WAIT) }; return }
        val c = order(t, strict = true)
        val name = if (c is Cmd.Go) c.place else t
        val near = l.indices.maxByOrNull { Words.similar(name, l[it].name) }!!
        when {
            (c == null || c is Cmd.Go) && Words.similar(name, l[near].name) >= 0.8 -> choose(near)
            c != null -> act(c)
        }
    }

    /** 찾은 곳을 세 곳씩 보여 주고 소리로도 읽어 줌. 화면을 보지 않고 고를 수 있게 함 */
    internal fun offer(l: List<Place>, from: Int) {
        found = l; page = from
        val now = l.drop(from).take(PAGE)
        set { copy(list = now, listening = true) }
        val names = now.withIndex().joinToString(" ") { (i, p) -> "${i + 1}번, ${p.name}." }
        tell("몇 번으로 갈까요?", speech = if (now.size == 1) "${now[0].name}, 맞으면 네, 아니면 다시라고 말씀해 주세요"
            else names + " 몇 번으로 갈까요?" + if (l.size > from + PAGE) " 없으면 다음이라고 말씀해 주세요" else "")
        waitAnswer(LIST_WAIT)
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

    private val endAnswer = Runnable { answerUntil = 0; askOff = false; set { copy(listening = false, list = emptyList()) } }
    private fun waitAnswer(ms: Long = 20_000) { answerUntil = System.currentTimeMillis() + ms; main.removeCallbacks(endAnswer); main.postDelayed(endAnswer, ms) }
    private fun answered() { main.removeCallbacks(endAnswer); endAnswer.run() }

    private fun act(c: Cmd?) {
        val listed = screen.list.isNotEmpty()
        if (listed && c == Cmd.Reread) { offer(found, page); return }
        if (listed && c == Cmd.More) { if (found.size > page + PAGE) offer(found, page + PAGE) else ask("더 찾은 곳이 없습니다. 어디로 갈까요?"); return }
        answered()
        when (c) {
            is Cmd.Go -> find(c.place)
            Cmd.StopGuide -> endTrip()
            Cmd.Cancel -> { search++; later = null; tell("취소했습니다") }
            Cmd.Again, Cmd.More, Cmd.Reread -> { search++; ask("네, 어디로 갈까요?") }
            Cmd.Louder -> volume(1)
            Cmd.Quieter -> volume(-1)
            Cmd.Loudest -> volume(100)
            Cmd.Bigger -> size(screen.size + 1)
            Cmd.Smaller -> size(screen.size - 1)
            Cmd.Biggest -> size(HudView.SIZES.lastIndex)
            Cmd.NormalSize -> size(1)
            Cmd.Brighter -> bright(1)
            Cmd.Darker -> bright(-1)
            Cmd.Brightest -> bright(100)
            Cmd.Flip -> { prefs.mirror = !prefs.mirror; tell("좌우를 뒤집었습니다") }
            Cmd.AllOff -> { askOff = true; tell("모두 끌까요? 끄면 다음 시동 때까지 말로 켤 수 없습니다. 네, 아니요로 말씀해 주세요"); set { copy(listening = true) }; waitAnswer() }
            Cmd.Left -> screen.nav.let { n ->
                tell(if (!n.guiding || n.leftMeters < 0) "지금은 길안내 중이 아닙니다" else "${HudView.meters(n.leftMeters)}, ${HudView.time(n.leftSeconds)} 남았습니다",
                    speech = if (!n.guiding || n.leftMeters < 0) null else "${HudView.meters(n.leftMeters).replace("km", "킬로미터").replace(Regex("m$"), "미터")}, ${HudView.time(n.leftSeconds)} 남았습니다")
            }
            Cmd.Help -> tell("가고 싶은 곳, 안내 종료, 얼마나 남았어, 소리 크게, 글씨 크게, 화면 밝게, 좌우 뒤집기, 모두 꺼, 라고 말씀하시면 됩니다")
            null -> {}
        }
    }

    /** 안내 소리 크기. 줄여도 안내가 아주 안 들리게 하지는 않음 */
    private fun volume(d: Int) {
        val a = getSystemService(AudioManager::class.java); val s = AudioManager.STREAM_MUSIC
        val top = a.getStreamMaxVolume(s); val was = a.getStreamVolume(s)
        val to = (was + d * maxOf(1, top / 6)).coerceIn(maxOf(1, top / 6), top)
        runCatching { a.setStreamVolume(s, to, 0) }.onFailure { Log2.add("소리 크기 오류: ${it.message}"); tell("소리 크기를 바꾸지 못했습니다"); return }
        tell(when { to == top -> "소리가 가장 큽니다"; d > 0 -> "소리를 키웠습니다"; to == was -> "더 줄일 수 없습니다"; else -> "소리를 줄였습니다" })
    }

    private fun size(to: Int) {
        val n = to.coerceIn(0, HudView.SIZES.lastIndex); val was = screen.size
        prefs.size = n; set { copy(size = n) }
        tell(when { n == HudView.SIZES.lastIndex -> "글씨가 가장 큽니다"; n > was -> "글씨를 키웠습니다"; n < was -> "글씨를 줄였습니다"; n == 0 -> "글씨가 가장 작습니다"; else -> "보통 글씨입니다" })
    }

    private fun bright(d: Int) {
        val i = (BRIGHT.indexOf(screen.bright) + d).coerceIn(0, BRIGHT.lastIndex)
        set { copy(bright = BRIGHT[i]) }
        tell(when { i == BRIGHT.lastIndex -> "화면이 가장 밝습니다"; i == 0 -> "화면이 가장 어둡습니다"; d > 0 -> "화면을 밝게 했습니다"; else -> "화면을 어둡게 했습니다" })
    }

    fun endTrip() { search++; later = null; if (screen.nav.guiding) { guide.endTrip(); tell("안내를 마칩니다") } else tell("지금은 길안내 중이 아닙니다") }

    fun find(place: String) {
        val my = ++search
        later = null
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
                    tell(if (e is PlaceError) e.message!! else "인터넷 연결이 안 되어 찾지 못했습니다", speech = if (e is PlaceError) e.message!!.lines().first() else null); return@post
                }
                when {
                    l.isEmpty() && fav != null -> tell("저장한 '${fav.name}'의 주소를 카카오에서 찾지 못했습니다. 설정에서 주소를 확인해 주세요")
                    l.isEmpty() -> ask("'$place'를 찾지 못했습니다. 다시 말씀해 주세요")
                    one != null -> go(one)
                    else -> offer(l, 0)
                }
            }
        }.start()
    }

    fun choose(i: Int) { val p = screen.list.getOrNull(i) ?: return; answered(); go(p) }

    private fun go(p: Place) {
        val h = here
        if (h == null || !guide.connected) {
            later = p
            tell("${p.name}, " + if (h == null) "위치를 잡으면 바로 안내하겠습니다" else "카카오 길안내가 연결되면 바로 안내하겠습니다"); return
        }
        later = null
        tell("${p.name}, 안내를 시작합니다")
        guide.go(h.latitude to h.longitude, p)
    }

    // ───── 알리기 ─────

    private val clearMessage = Runnable { set { copy(message = "") } }

    /** 화면에 보이고 소리로도 말함 */
    private fun tell(m: String, voice: Boolean = true, speech: String? = null) {
        Log2.add("알림: ${m.replace("\n", " ")}")
        set { copy(message = m) }
        main.removeCallbacks(clearMessage); main.postDelayed(clearMessage, if (voice) 8000 else 20_000)
        if (voice && driving) {
            ear?.deafUntil = System.currentTimeMillis() + 3000
            if (tts?.speak(speech ?: m, TextToSpeech.QUEUE_FLUSH, null, "m") != TextToSpeech.SUCCESS) spoken()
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
            return if (near.isEmpty()) Places.sure(said, l) to l else null to (near + l).take(9)
        }

        private const val PAGE = 3; private const val LIST_WAIT = 45_000L
        private val BRIGHT = listOf(0.15f, 0.35f, 0.65f, 1f)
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
