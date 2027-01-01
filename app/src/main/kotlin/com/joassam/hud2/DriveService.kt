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
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** 도착한 뒤 시동을 끌 때까지 보여 줄 목적지. angle: 차가 보는 쪽에서 목적지까지의 각도 (움직일 때만) */
data class Goal(val name: String, val address: String, val meters: Int = -1, val angle: Int? = null)

/** 화면에 보일 모든 것 */
data class Screen(
    val nav: Nav = Nav(), val speed: Int = -1, val ear: String = "음성 꺼짐", val message: String = "",
    val listening: Boolean = false, val list: List<Place> = emptyList(),
    val goal: Goal? = null,
    /** 글씨 크기 단계, 화면 밝기(1 = 최대). 밝기는 저장하지 않아 시동을 걸 때마다 최대로 시작함 */
    val size: Int = 1, val bright: Float = 1f, val color: Int = 0,
    /** 목록이 떴을 때 위에 적는 물음 */
    val ask: String = "몇 번으로 갈까요?",
    /** 지도를 보여 주는 중, 가까이(-)·멀리(+). 저장하지 않아 시동을 걸 때마다 꺼진 채로 시작함 */
    val map: Boolean = false, val zoom: Int = 0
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
    /** 물어보고 대답을 기다리는 중. tries: 못 알아듣거나 말이 없어 다시 물은 횟수 */
    private var waiting = false
    private var tries = 0
    /** 흔한 말("좋아")일 수도 있는 부름: 대답은 하되, 말이 없으면 조용히 그만두고 길안내 소리도 막지 않음 */
    private var maybe = false
    /** 앱이 방금 소리 낸 말, 그 말의 번호, 끝난 때. 자기 목소리를 사람 말로 착각하지 않으려고 씀 */
    private var prompt = ""
    @Volatile private var said = 0
    @Volatile private var spokenAt = 0L
    /** 뒷말을 기다리는 앞말 ("성심당" … "본점 가자") */
    private var held = ""
    private var halfAt = 0L
    /** 떠난 직후 잠깐은 부르지 않고 "아니, 거기 말고"라고 해도 들음 */
    private var fixUntil = 0L
    private var search = 0
    /** 찾은 곳 전체와 지금 보여 주는 첫 자리 (세 곳씩) */
    private var found: List<Place> = emptyList()
    private var page = 0
    /** 위치나 길안내 연결을 기다리는 목적지. 준비되면 스스로 떠남 */
    private var later: Place? = null
    private var askOff = false
    /** 대답한 뒤 다시 부르지 않고 이어 묻기를 기다리는 중. chatAll = "대화하자"라고 해서 아무 말이나 받는 중 */
    private var talk = false
    private var chatAll = false
    /** 늦게 온 대답이 그 사이의 다른 말을 덮지 않게 하는 번호 */
    private var chatNo = 0
    /** 지금 소리 내는 대화 대답. 카카오 안내가 나오면 멈췄다가 안내가 끝난 뒤 다시 말함 */
    private var chatting = ""
    private var guideTalking = false
    private var guideAt = 0L
    internal var chat = Chat({ prefs.geminiKey })
    /** 자주 가는 곳을 말로 등록하는 중. address가 비면 아직 어디인지 모름, name이 비면 이름을 물을 차례 */
    private data class Saving(val address: String = "", val label: String = "", val name: String = "")
    private var saving: Saving? = null
    /** 안내 중인 목적지 */
    private var target: Place? = null
        set(v) { field = v; prefs.trip = v?.let { Prefs.Trip(it, false) } }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = this
        prefs = Prefs(this)
        guide = Guide({
            val m = getSystemService(ConnectivityManager::class.java)
            m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }, { n -> set { copy(nav = n) } }, { m -> tell(m, false) }, { arrived() },
            { on -> ear?.guideVoice(on); main.post { guideVoice(on) } }, { waiting && !maybe && screen.list.isEmpty() }, { here?.let { it.latitude to it.longitude } })
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("drive", "운전 화면", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(power, IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) })
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            DRIVE -> startDrive()
            OFF -> { closed(); stopDrive("닫기를 누름") }
            else -> {
                if (!driving) foreground(false)
                if (!prefs.ignition && !driving) stopSelf()
                if (i?.action == BOOT) { Log2.add("폰이 켜짐"); prefs.closed = false; prefs.revived = emptyList(); revive() }
                if (i == null) { Log2.add("앱이 꺼졌다가 다시 켜짐"); revive() } // 안드로이드가 되살린 것
            }
        }
        return if (prefs.ignition) START_STICKY else START_NOT_STICKY
    }

    // ───── 꺼졌을 때 스스로 다시 켜기 ─────

    /** 사람이 껐으면 시동이 다시 걸릴 때까지 켜지 않음 */
    private fun closed() { prefs.closed = true; main.removeCallbacks(open) }

    /** 충전 중(시동 걸림)인데 운전 화면이 없으면 띄움. 죽기를 되풀이하면 그만둠 */
    private fun revive() {
        if (driving || !prefs.ignition) return
        if (!plugged(this)) { prefs.closed = false; prefs.trip = null; prefs.alive = 0; return } // 꺼져 있는 사이 시동도 꺼짐
        if (prefs.closed) return
        val now = System.currentTimeMillis(); val l = prefs.revived.filter { now - it in 0..REVIVE_TIME } + now
        prefs.revived = l
        if (l.size > REVIVE_MOST) { Log2.add("짧은 사이 ${l.size - 1}번 꺼져서 다음 시동까지 쉼"); return }
        if (l.size > REVIVE_TRIP) { Log2.add("자꾸 꺼져서 목적지 없이 켬"); prefs.trip = null }
        opens = 0; open.run()
    }
    private var opens = 0
    /** 화면이 안 떴으면 몇 번 더 띄워 봄 */
    private val open: Runnable = Runnable { openAgain() }
    private fun openAgain() {
        main.removeCallbacks(open)
        if (driving || prefs.closed || !prefs.ignition || !plugged(this) || opens++ >= OPENS) return
        if (!Settings.canDrawOverlays(this)) { Log2.add("'다른 앱 위에 표시' 권한이 없어 화면을 띄우지 못함"); return }
        Log2.add("운전 화면을 다시 띄움"); runCatching { HudActivity.open(this) }.onFailure { Log2.add("화면 띄우기 오류: ${it.javaClass.simpleName}") }
        main.postDelayed(open, OPEN_WAIT)
    }
    private val beat: Runnable = Runnable { beat() }
    private fun beat() { main.removeCallbacks(beat); if (driving) { prefs.alive = System.currentTimeMillis(); main.postDelayed(beat, BEAT) } }

    /** 죽기 전에 안내하던 곳으로 이어 감. 지도는 죽은 까닭일 수 있어 꺼진 채로 둠 */
    private fun resume(t: Prefs.Trip) {
        target = t.to
        Log2.add("안내를 이어 감: ${t.to.name}", "안내를 이어 감")
        if (t.done) { prefs.trip = t; showGoal(); return }
        later = t.to
        tell("${t.to.name}, 안내를 이어 가겠습니다", voice = false) // 위치와 카카오가 준비되면 go()가 소리로 알림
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
            .setContentTitle(if (drive) "조아 HUD: 켜짐" else "조아 HUD: 꺼짐")
            .setContentText(if (drive) "듣기와 길안내가 켜져 있습니다" else "마이크와 길안내는 멈췄습니다. 시동을 걸면 켜집니다")
        if (drive) b.addAction(Notification.Action.Builder(null, "모두 끄기",
            PendingIntent.getService(this, 1, Intent(this, DriveService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)).build())
        return try { startForeground(1, b.build(), type); true } catch (e: Exception) {
            Log2.add("서비스 시작 오류: ${e.javaClass.simpleName} ${e.message.orEmpty()}"); false
        }
    }

    // ───── 켜기와 끄기 ─────

    private fun startDrive() {
        main.removeCallbacks(offLater)
        val ok = foreground(true)
        if (driving) { startEar(); if (has(Manifest.permission.ACCESS_FINE_LOCATION)) guide.open(prefs::nativeKey, BuildConfig.VERSION_NAME); return }
        val back = prefs.trip?.takeIf { System.currentTimeMillis() - prefs.alive in 0..TRIP_KEEP }
        driving = true; prefs.closed = false; main.removeCallbacks(open)
        Log2.add("운전 시작")
        beat(); target = null
        main.removeCallbacks(install); main.postDelayed(lookUpdate, UPDATE_FIRST)
        screen = Screen(size = prefs.size, color = prefs.color); changed()
        if (!ok) { tell("서비스를 시작하지 못했습니다. 기록 보기를 확인해 주세요", false); return }
        runCatching { getSystemService(PowerManager::class.java).addThermalStatusListener(mainExecutor, heat) }.onFailure { Log2.add("폰 열을 볼 수 없음: ${it.message.orEmpty()}") }
        startLocation()
        if (tts == null) tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) { tts?.language = Locale.KOREA; canTalk = true } else Log2.add("말하기 기능을 못 씀 ($it)") }
        tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            // 끊긴 옛 말의 알림이 늦게 와도 지금 하는 말과 헷갈리지 않게 번호를 봄
            override fun onStart(id: String) { if (id == "$said") ear?.appVoice(true) }
            override fun onDone(id: String) { if (id == "$said") spoken() }
            @Deprecated("") override fun onError(id: String) { if (id == "$said") spoken() }
            override fun onStop(id: String, i: Boolean) { if (id == "$said") spoken() }
        })
        startEar()
        if (has(Manifest.permission.ACCESS_FINE_LOCATION)) guide.open(prefs::nativeKey, BuildConfig.VERSION_NAME)
        else tell("위치 권한이 필요합니다", false)
        if (back != null) { prefs.paused = null; resume(back) } else { resumeTries = 0; main.postDelayed(askResume, 3000) }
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
        if (wait == null) { ear = Ear(this, { w -> if (w.partial) maybeCutIn(w.text) else heard(w.text, w.during, w.took) }) { s -> set { copy(ear = s) } }.also { it.start() }; return }
        if (screen.ear != wait) set { copy(ear = wait) }
        main.postDelayed(startEar, 3000)
    }

    /** 듣기, 안내, 위치, 화면을 한꺼번에 끔. 다음 시동에 아무것도 남지 않게 함 */
    private fun stopDrive(why: String) {
        main.removeCallbacks(offLater); main.removeCallbacks(clearMessage); main.removeCallbacks(silent); main.removeCallbacks(release)
        main.removeCallbacks(lookUpdate); main.removeCallbacks(startEar); main.removeCallbacks(beat); main.removeCallbacks(askResume); prefs.alive = 0; canTalk = false
        if (driving) { Log2.add("운전 끝: $why"); main.postDelayed(install, INSTALL_WAIT) }
        driving = false; search++; waiting = false; maybe = false; tries = 0; held = ""; prompt = ""; halfAt = 0; fixUntil = 0; later = null; target = null; askOff = false; talk = false; chatAll = false; chatNo++; chatting = ""; guideTalking = false; chat.clear(); saving = null; found = emptyList()
        ear?.stop(); ear = null
        runCatching { getSystemService(PowerManager::class.java).removeThermalStatusListener(heat) }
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

    private val offLater = Runnable { if (!plugged(this)) { pause(); stopDrive("시동 꺼짐") } }
    /** 가던 중에 시동을 끄면(주유소, 휴게소) 기억해 두었다가 다음 시동에 물어봄. 도착했거나 스스로 끝낸 안내는 아님 */
    private fun pause() { if (driving) { prefs.paused = prefs.trip?.takeIf { !it.done }; prefs.pausedAt = System.currentTimeMillis() } }
    private var resumeTries = 0
    private val askResume: Runnable = Runnable { askResume() }
    /** 듣기와 말하기가 준비되면 한 번만 물음. 그사이 다른 목적지를 말했으면 묻지 않음. 대답이 없으면 조용히 그만둠 */
    private fun askResume() {
        main.removeCallbacks(askResume)
        val t = prefs.paused ?: return
        if (!driving || target != null || later != null || System.currentTimeMillis() - prefs.pausedAt !in 0..PAUSE_KEEP || resumeTries++ > 120) { prefs.paused = null; return }
        if (waiting || guideTalking || !canTalk || screen.ear != "듣는 중") { main.postDelayed(askResume, 1000); return }
        prefs.paused = null; offerResume(t.to)
    }
    internal fun offerResume(p: Place) {
        Log2.add("가던 곳을 이어 갈지 물음")
        found = listOf(p); page = 0; tries = 0; saving = null
        set { copy(list = found, listening = true, ask = "이어서 갈까요?") }
        val m = "아까 가던 ${p.name}, 이어서 갈까요? 네, 아니요로 말씀해 주세요"
        tell("이어서 갈까요?", speech = m); waitAnswer(m); maybe = true
    }
    private var canTalk = false
    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!prefs.ignition) return
            main.removeCallbacks(offLater); main.removeCallbacks(open); prefs.closed = false; prefs.revived = emptyList()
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
            if (screen.goal != null) showGoal()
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
        } catch (e: Exception) { Log2.add("위치 오류: ${e.message.orEmpty()}") }
    }

    // ───── 말로 하기 ─────

    internal fun heard(raw: String, during: Sound = Sound.NONE, took: String = "") {
        if (!driving) return
        val now = System.currentTimeMillis()
        val t = when {
            during == Sound.APP -> Words.withoutEcho(raw, prompt)
            during == Sound.GUIDE -> Words.callInside(raw) ?: ""
            now - spokenAt < ECHO_TAIL -> Words.withoutTail(raw, prompt)
            else -> raw
        }
        val half = !waiting && Words.half(t)
        // "하이 / 다시 부름"이 이어지면 부른 것으로 봄
        val call = if (half && now - halfAt < HALF_WAIT) "" else Words.afterCall(t)
        halfAt = if (half && call == null) now else 0
        val note = listOf(took, if (during == Sound.APP) "앱이 말하는 중" else if (during == Sound.GUIDE) "안내 소리 중" else "").filter { it.isNotEmpty() }
        val tail = (if (note.isEmpty()) "" else " (${note.joinToString()})") + if (call != null) " → 부름" else if (waiting && t.isNotEmpty()) " → 대답" else ""
        Log2.add("들음: $raw$tail", "들음: ${raw.length}글자$tail")
        if (Words.flat(t).isEmpty()) return
        if (during == Sound.APP && call == null && !clear(t)) return // 앱 목소리가 잘못 적힌 것일 수 있음
        val yes = waiting && saving?.address.isNullOrEmpty() && (askOff && Words.yes(t) && !Words.flat(t).contains("좋아") || screen.list.size == 1 && Words.yes(t))
        val fix = if (saving != null && waiting) null else if (waiting && !askOff && !talk || now < fixUntil && !talk) Words.wrong(if (call.isNullOrEmpty()) t else call) else null
        when {
            yes && askOff -> { closed(); stopDrive("말로 끔") }
            yes -> choose(0)
            maybe && waiting && screen.list.size == 1 && Words.no(t) -> { answered(); tell("네, 필요하면 불러 주세요") } // "이어서 갈까요?"에 아니요
            fix != null && !(waiting && screen.list.isEmpty() && Words.no(t)) -> correct(fix)
            call == "" -> called(Words.unsure(t))
            call != null -> { hush(); act(order(call)) }
            !waiting -> {}
            talk -> talked(t)
            saving != null -> saveTalk(t)
            askOff -> act(Words.command(t, strict = true) ?: Cmd.Cancel)
            screen.list.isNotEmpty() -> pick(t)
            else -> answer(t)
        }
    }

    /** 불렀을 때. 짧게 답해서 바로 이어 말할 수 있게 함. 이미 이어서 말하는 중이면 소리 없이 들음 */
    private fun called(unsure: Boolean) {
        hush(); maybe = unsure; tries = 0; search++; chatNo++; talk = false; chatAll = false; chatting = ""
        set { copy(list = emptyList(), listening = true) }
        askOff = false; saving = null; found = emptyList(); stopping = false
        tell("네, 어디로 갈까요?", voice = ear?.talking != true, speech = "네?")
        waitAnswer("")
    }

    /** 목적지를 물은 뒤의 대답. 끝맺는 말이 없으면 뒷말을 조금 더 기다렸다가 이어 붙임 */
    private fun answer(t: String) {
        main.removeCallbacks(release); maybe = false
        val all = (held + " " + t).trim()
        val c = order(t, strict = true)
        when {
            c != null && c !is Cmd.Go -> { held = ""; act(c) } // "소리 크게" 같은 조작
            c is Cmd.Go && held.isEmpty() || Words.ended(all) || Favs.exact(all, Favs.parse(prefs.favorites)) != null -> { held = ""; place(all) }
            else -> { held = all; main.postDelayed(release, HOLD) }
        }
    }

    private val release: Runnable = Runnable { release() }
    private fun release() {
        if (!waiting || held.isEmpty()) return
        if (ear?.busy == true) { main.postDelayed(release, 200); return } // 아직 말하는 중
        val t = held; held = ""; place(t)
    }

    /** 어디인지 분명하지 않으면 찾지 않고 다시 물음 */
    private fun place(t: String) {
        val c = order(t) ?: Cmd.Go(t) // 한 글자 ("지"): 비슷한 저장 이름이 있을 때만 찾아서 물어봄
        val n = (c as? Cmd.Go)?.let { Words.flat(it.place) }
        val favs = Favs.parse(prefs.favorites)
        when {
            c == Cmd.Where -> again("어디인지 못 들었어요.")
            n == "집" && Favs.exact(n, favs) == null -> again("집 주소가 저장되어 있지 않아요.")
            n != null && (n in FILLER || n.length < 2 && Favs.exact(n, favs) == null && Favs.near(n, favs).isEmpty()) -> again("못 알아들었어요.")
            else -> act(c)
        }
    }

    /** 못 알아들었거나 말이 없을 때: 그렇다고 말하고 계속 들음. 두 번 넘게 안 되면 그만둠 */
    private fun again(why: String) {
        if (++tries > TRIES) { answered(); tell("필요하면 다시 불러 주세요"); return }
        val v = saving
        val q = when {
            v != null && screen.list.isNotEmpty() -> "몇 번을 저장할까요?"
            v != null && v.address.isEmpty() -> "어디를 저장할까요?"
            v != null && v.name.isEmpty() -> "뭐라고 부를까요?"
            v != null -> "'${v.name}', 이 이름으로 저장할까요?"
            screen.list.isEmpty() -> "어디로 갈까요?"
            else -> "몇 번으로 갈까요?"
        }
        set { copy(listening = true) }
        tell("$why $q"); waitAnswer("$why $q")
    }

    /** "아니, 거기 말고 …" */
    private fun correct(rest: String) {
        fixUntil = 0; search++; later = null; tries = 0; held = ""
        if (target != null || screen.nav.guiding) { target = null; set { copy(goal = null) }; guide.endTrip() }
        val c = if (Words.flat(rest).isEmpty()) null else order(rest)
        if (c == null || c == Cmd.Where) ask("그럼 어디로 갈까요?") else act(c)
    }

    /** 앱 말에 섞여도 틀림없는 말인지. 앱 목소리를 사람 말로 착각해 엉뚱한 일을 하지 않게 함 */
    private fun clear(t: String) = Words.afterCall(t) != null || waiting && (order(t, strict = true) != null || Words.wrong(t) != null || screen.list.isNotEmpty() && Words.pick(t) != null)

    /** 앱이 말하는 도중에 미리 들어 본 말. 사람이 끼어든 것이면 앱은 말을 멈추고 끝까지 들음 */
    internal fun maybeCutIn(raw: String) {
        if (!driving) return
        val t = Words.withoutEcho(raw, prompt)
        if (!clear(t)) return
        Log2.add("끼어듦: $t → 앱이 말을 멈춤", "끼어듦 → 앱이 말을 멈춤")
        ear?.keepListening(); tts?.stop()
    }

    // ───── 자주 가는 곳을 말로 등록 ─────

    private fun startSave(where: String, name: String) {
        when (where) {
            "" -> { saving = Saving(); ask("어디를 저장할까요? 여기, 목적지, 아니면 장소 이름이나 주소를 말씀해 주세요") }
            Words.HERE -> {
                val h = here
                if (h == null || System.currentTimeMillis() - h.time > 60_000 || h.hasAccuracy() && h.accuracy > 60) { tell("지금 위치를 정확히 몰라서 저장할 수 없습니다. 하늘이 보이는 곳에서 다시 말씀해 주세요"); return }
                named(Saving(Favs.at(h.latitude, h.longitude), "여기", name))
            }
            Words.GOAL -> target?.let { named(Saving(it.address, it.name)) } ?: tell("지금은 안내 중인 목적지가 없습니다. 먼저 목적지를 말씀하시거나, 여기 저장해라고 해 주세요")
            else -> { saving = Saving(); find(where, save = true) }
        }
    }

    /** 자리는 정해졌으니 이름을 묻고, 이름까지 있으면 되읽어 확인받음 */
    private fun named(v: Saving) {
        saving = v; tries = 0
        if (v.name.isEmpty()) { ask("${v.label}, 뭐라고 부를까요?"); return }
        // 띄어쓰기만 다른 이름은 같은 곳으로 봄
        val old = Favs.parse(prefs.favorites).firstOrNull { Words.flat(it.name) == Words.flat(v.name) }
        if (old != null) saving = v.copy(name = old.name)
        ask(if (old != null) "'${v.name}'은 이미 있습니다. ${v.label}로 바꿀까요? 네, 아니요로 말씀해 주세요" else "${v.label}, '${v.name}'으로 저장할까요? 맞으면 네, 아니면 이름을 다시 말씀해 주세요")
    }

    private fun saveTalk(t: String) {
        val v = saving ?: return
        val c = Words.command(t, strict = true)
        if (c == Cmd.Cancel && !Words.no(t)) { answered(); tell("저장하지 않았습니다"); return }
        when {
            screen.list.isNotEmpty() -> if (Words.wrong(t) == "") startAgain() else pick(t)
            v.address.isEmpty() -> when {
                Words.here(t) || c is Cmd.Save && c.where == Words.HERE -> { answered(); startSave(Words.HERE, "") }
                Words.goal(t) || c is Cmd.Save && c.where == Words.GOAL -> { answered(); startSave(Words.GOAL, "") }
                Words.no(t) || Words.flat(t).length < 2 -> again("못 알아들었어요.")
                else -> { val p = (c as? Cmd.Save)?.where?.ifEmpty { null } ?: (c as? Cmd.Go)?.place ?: t; answered(); startSave(p, "") }
            }
            v.name.isNotEmpty() && Words.yes(t) -> {
                answered()
                val before = Favs.parse(prefs.favorites).size
                prefs.favorites = Favs.merge(prefs.favorites, listOf(Fav(v.name, v.address)))
                val now = Favs.parse(prefs.favorites)
                if (now.none { it.name == v.name }) { tell("저장하지 못했습니다. 다른 이름으로 다시 해 주세요"); return }
                Log2.add("자주 가는 곳 등록: 전체 ${before}곳 → ${now.size}곳")
                tell("'${v.name}' 저장했습니다. 다음부터 ${v.name} 가자라고 하시면 됩니다")
            }
            Words.no(t) -> named(v.copy(name = ""))
            else -> {
                val n = if (Regex("^(그대로|그이름|그이름대로|그냥그대로)(으로|로)?(해|해줘|저장해)?$").matches(Words.flat(t)) && v.label != "여기") v.label else Words.commonName(Words.callName(Words.wrong(t)?.ifEmpty { null } ?: t))
                val f = Words.flat(n)
                if (f.isEmpty() || f in FILLER || f == "요" || FavImport.broken(n)) again("못 알아들었어요.") else named(v.copy(name = n))
            }
        }
    }
    internal fun saveFrom(l: List<Place>) { saving = Saving(); offer(l, 0) }
    private fun startAgain() { answered(); startSave("", "") }

    private fun hush() { main.removeCallbacks(release); held = "" }

    /** 목록에서 고르기: 번호, "네"(한 곳일 때), 이름, 그 밖의 명령 */
    private fun pick(t: String) {
        val l = screen.list
        val n = Words.pick(t)
        if (n != null) { if (n <= l.size) choose(n - 1) else { val m = "${l.size}번까지 있습니다. 몇 번으로 갈까요?"; tell(m); waitAnswer(m) }; return }
        val c = order(t, strict = true)
        val name = if (c is Cmd.Go) c.place else t
        val near = l.indices.maxByOrNull { Words.similar(name, l[it].name) }!!
        when {
            (c == null || c is Cmd.Go) && Words.similar(name, l[near].name) >= 0.8 -> choose(near)
            c != null -> act(c)
            else -> again("못 알아들었어요.")
        }
    }

    /** 찾은 곳을 세 곳씩 보여 주고 소리로도 읽어 줌. 화면을 보지 않고 고를 수 있게 함 */
    internal fun offer(l: List<Place>, from: Int) {
        found = l; page = from
        val now = l.drop(from).take(PAGE)
        val q = if (saving != null) "몇 번을 저장할까요?" else "몇 번으로 갈까요?"
        set { copy(list = now, listening = true, ask = q) }
        val names = now.withIndex().joinToString(" ") { (i, p) -> "${i + 1}번, ${p.name}." }
        val m = if (now.size == 1) "${now[0].name}, 맞으면 네, 아니면 아니라고 말씀해 주세요"
            else names + " $q" + if (l.size > from + PAGE) " 없으면 다음이라고 말씀해 주세요" else ""
        tell(q, speech = m)
        waitAnswer(m)
    }

    /** 저장한 이름이 먼저. "본가"의 "가"를 "가자"로 잘못 떼거나 한 글자 "집"을 흘려듣지 않게 함 */
    internal fun order(t: String, strict: Boolean = false): Cmd? {
        val c = Words.command(t, strict)
        if (c !is Cmd.Go && (c != null || strict)) return c
        return Favs.exact(t, Favs.parse(prefs.favorites))?.let { Cmd.Go(it.name) } ?: c
    }

    private fun ask(q: String) {
        found = emptyList(); set { copy(list = emptyList(), listening = true) }
        tell(q); waitAnswer(q)
    }

    /** 말하는 데 걸리는 시간 + 8초 동안 아무 말이 없으면 */
    private val silent: Runnable = Runnable { silent() }
    private fun silent() {
        if (!waiting) return
        if (ear?.busy == true || held.isNotEmpty() || guideTalking && android.os.SystemClock.elapsedRealtime() - guideAt < GUIDE_MAX) { main.postDelayed(silent, 700); return }
        if (askOff) { answered(); tell("끄지 않았습니다"); return }
        if (maybe) { val was = chatAll; chatAll = false; answered(); if (was) tell("대화를 마칩니다"); return }
        again("못 들었어요.")
    }
    private fun waitAnswer(speech: String) { waiting = true; main.removeCallbacks(silent); main.postDelayed(silent, SILENCE + speech.length * 170L) }
    private fun answered() { main.removeCallbacks(silent); hush(); waiting = false; maybe = false; talk = false; askOff = false; saving = null; set { copy(listening = false, list = emptyList()) } }

    private fun act(c: Cmd?) {
        val listed = screen.list.isNotEmpty()
        if (listed && c == Cmd.Reread) { offer(found, page); return }
        if (listed && c == Cmd.More && saving != null && found.size <= page + PAGE) { startAgain(); return }
        if (listed && c == Cmd.More) { if (found.size > page + PAGE) offer(found, page + PAGE) else ask("더 찾은 곳이 없습니다. 어디로 갈까요?"); return }
        answered(); tries = 0; chatNo++
        when (c) {
            is Cmd.Tell -> tellAbout(c.q)
            is Cmd.Talk -> talkTo(c.said)
            Cmd.Where -> ask("어디로 갈까요?")
            is Cmd.Go -> find(c.place)
            is Cmd.Via -> if (target == null || !guide.connected) find(c.place) else find(c.place, via = true)
            is Cmd.Road -> road(c.kind)
            is Cmd.Save -> startSave(c.where, c.name)
            Cmd.StopGuide -> endTrip()
            Cmd.Cancel -> { search++; if (later != null && later == target) target = null; later = null; tell("취소했습니다") }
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
            is Cmd.Color -> color(c.n)
            Cmd.MapOn -> map(true)
            Cmd.MapOff -> map(false)
            Cmd.MapFlip -> map(!screen.map)
            Cmd.MapNear -> zoom(-1)
            Cmd.MapFar -> zoom(1)
            Cmd.Flip -> { prefs.mirror = !prefs.mirror; tell("좌우를 뒤집었습니다") }
            Cmd.AllOff -> { askOff = true; val m = "모두 끌까요? 끄면 다음 시동 때까지 말로 켤 수 없습니다. 네, 아니요로 말씀해 주세요"; tell(m); set { copy(listening = true) }; waitAnswer(m) }
            Cmd.Left -> screen.nav.let { n ->
                tell(if (!n.guiding || n.leftMeters < 0) "지금은 길안내 중이 아닙니다" else "${HudView.meters(n.leftMeters)}, ${HudView.time(n.leftSeconds)} 남았습니다",
                    speech = if (!n.guiding || n.leftMeters < 0) null else "${HudView.meters(n.leftMeters).replace("km", "킬로미터").replace(Regex("m$"), "미터")}, ${HudView.time(n.leftSeconds)} 남았습니다")
            }
            Cmd.Help -> tell("가고 싶은 곳, 주유소 들렀다 가자, 무료 도로로, 아니 거기 말고, 여기 저장해, 안내 종료, 지도 보여줘, 얼마나 남았어, 버전 몇이야, 대화하자, 소리 크게, 글씨 크게, 글씨 녹색, 화면 밝게, 좌우 뒤집기, 모두 꺼, 라고 말씀하시면 됩니다")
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

    fun color(to: Int) {
        val n = if (to < 0) (screen.color + 1) % HudView.COLORS.size else to.coerceIn(0, HudView.COLORS.lastIndex)
        prefs.color = n; set { copy(color = n) }
        tell("글씨를 ${HudView.COLORS[n].name}으로 바꿨습니다")
    }

    // ───── 묻고 답하기 ─────

    /** 대답하고, 다시 부르지 않아도 이어서 물을 수 있게 잠깐 들음. 말이 없으면 조용히 끝남. 그동안 카카오 안내 소리는 막지 않음 */
    private fun reply(m: String, short: String = m) {
        tell(short, speech = m)
        maybe = true; talk = true; set { copy(listening = true) }; waitAnswer(m)
    }

    /** 이어 묻기를 기다리는 동안 들린 말. 옆 사람과 하는 말일 수 있어, 물음이나 명령이 분명할 때만 답함 */
    private fun talked(t: String) {
        val c = order(t, strict = true)
        when {
            Asks.end(t) -> { chatAll = false; answered(); chatNo++; tell("네, 필요하면 불러 주세요") }
            c != null -> act(c)
            chatAll && Words.flat(t).length >= 2 || Asks.chatty(t) -> act(Cmd.Talk(t))
        }
    }

    private fun tellAbout(q: Ask) {
        val n = screen.nav; val v = "${BuildConfig.VERSION_CODE} 버전"
        fun far(m: Int) = HudView.meters(m).replace("km", "킬로미터").replace(Regex("m$"), "미터")
        when (q) {
            Ask.VERSION -> reply("지금 ${v}입니다. " + updateState())
            Ask.UPDATE -> {
                if (Update.waiting(this) > 0) { reply("지금 ${v}입니다. " + updateState()); return }
                val no = chatNo; var done = false
                val say = Runnable { if (!done && driving && no == chatNo && !waiting) { done = true; reply("지금 ${v}입니다. " + updateState()) } }
                tell("확인해 보겠습니다")
                Update.check(this) { main.post(say) }
                main.postDelayed(say, 5000)
            }
            Ask.NEWS -> reply(NEWS)
            Ask.GOAL -> reply(target?.let { "${it.name}입니다" + if (n.guiding && n.leftMeters >= 0) ". ${far(n.leftMeters)} 남았습니다" else "" } ?: "지금은 정해진 목적지가 없습니다")
            Ask.ARRIVE -> reply(if (n.guiding && n.leftSeconds >= 0) "${clock(System.currentTimeMillis() + n.leftSeconds * 1000L)}쯤 도착합니다" else "지금은 길안내 중이 아닙니다")
            Ask.CLOCK -> reply("지금 ${clock(System.currentTimeMillis())}입니다")
            Ask.BATTERY -> {
                val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val p = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                reply(if (p < 0) "배터리를 알 수 없습니다" else "폰 배터리는 ${p}퍼센트입니다. " + if (plugged(this)) "충전 중입니다" else "충전 중이 아닙니다")
            }
            Ask.NEXT -> reply(when { !n.guiding -> "지금은 길안내 중이 아닙니다"; n.turn.isEmpty() -> "아직 다음 길을 알 수 없습니다"; else -> (if (n.turnMeters >= 0) "${far(n.turnMeters)} 앞에서 " else "") + n.turn + "입니다" })
            Ask.LIMIT -> reply(if (n.limit > 0) "앞 단속 구간의 제한 속도는 ${n.limit}킬로미터입니다" else "제한 속도는 단속 카메라가 가까울 때만 알 수 있습니다")
            Ask.CAMERA -> reply(if (n.camera.isEmpty()) "지금 알려진 단속은 없습니다" else (if (n.cameraMeters >= 0) "${far(n.cameraMeters)} 앞에 " else "") + n.camera + "이 있습니다" + if (n.limit > 0) ". 제한 속도 ${n.limit}킬로미터입니다" else "")
            Ask.STATE -> reply("지금 ${v}이고, " + (if (guide.connected) "길안내가 연결되어 있고, " else "길안내가 아직 연결되지 않았고, ") + if (here != null) "위치도 잡혔습니다" else "위치를 찾는 중입니다")
            Ask.WHAT -> reply("버전, 업데이트, 바뀐 것, 도착 시각, 다음 길, 단속, 배터리를 물어보실 수 있습니다. 다른 말은 도움말이라고 해 보세요")
        }
    }
    private fun clock(t: Long) = java.util.Calendar.getInstance().apply { timeInMillis = t }.let { c ->
        val h = c.get(java.util.Calendar.HOUR); val m = c.get(java.util.Calendar.MINUTE)
        (if (c.get(java.util.Calendar.AM_PM) == 0) "오전 " else "오후 ") + "${if (h == 0) 12 else h}시" + if (m == 0) "" else " ${m}분" }
    private fun updateState(): String {
        val w = Update.waiting(this); val s = Update.status
        return when {
            w > 0 -> "새로 나온 $w 버전을 받아 두었고, 시동을 끄면 설치됩니다"
            s == Update.LATEST -> "가장 새 버전입니다"
            s.contains("받는 중") -> "$s 입니다. 다 받으면 시동을 끈 뒤 설치됩니다"
            s.contains("실패") -> "새 버전이 있는지는 지금 확인하지 못했습니다"
            else -> "새 버전이 있는지는 아직 확인 중입니다"
        }
    }

    /** 자유 대화. 대답을 기다리는 동안에도 길안내와 다른 명령은 그대로 됨 */
    private fun talkTo(said: String) {
        if (prefs.geminiKey.isEmpty()) { chatAll = false; reply(Chat.NO_KEY); return }
        if (Asks.live(said)) { reply("날씨나 뉴스, 남은 기름처럼 지금 알아봐야 하는 것은 제가 알 수 없습니다"); return }
        if (said.isEmpty()) { chatAll = true; reply("네, 말씀하세요. 그만하려면 그만이라고 해 주세요"); return }
        val no = chatNo
        tell("생각하는 중입니다", voice = false)
        Thread {
            val r = chat.ask(said)
            main.post { if (driving && no == chatNo) chatSay(r.text, no, 0) }
        }.start()
    }
    private fun chatSay(m: String, no: Int, waited: Int) {
        if (!driving || no != chatNo) return
        if ((guideTalking || ear?.busy == true) && waited < 40) { main.postDelayed({ chatSay(m, no, waited + 1) }, 300); return }
        reply(m, if (m.length > 44) m.take(43).substringBeforeLast(' ') + "…" else m)
        chatting = m
    }
    /** 길안내 소리가 먼저: 대화 대답을 말하던 중이면 멈추고, 안내가 끝나면 처음부터 다시 말함 */
    internal fun guideVoice(on: Boolean) {
        guideTalking = on; if (on) guideAt = android.os.SystemClock.elapsedRealtime()
        if (waiting && !maybe) { asking(on); return }
        if (!on || !driving || chatting.isEmpty()) return
        val m = chatting; val no = chatNo; chatting = ""
        tts?.stop(); chatSay(m, no, 0)
    }

    /** 목적지를 묻는 중에 급한 안내가 나오면: 앱은 말을 멈추고, 안내가 끝나면 다시 묻고 처음부터 기다림. 안내에 묻힌 대답은 못 듣기 때문 */
    private fun asking(on: Boolean) {
        if (on) { tts?.stop(); return }
        if (ear?.busy != true && held.isEmpty()) speak(prompt)
        waitAnswer(prompt)
    }

    // ───── 지도 ─────

    private fun map(on: Boolean) {
        when {
            !on && !screen.map -> tell("지도는 꺼져 있습니다")
            !on -> { set { copy(map = false) }; tell("지도를 껐습니다") }
            screen.map -> tell("지도가 켜져 있습니다")
            !guide.connected -> tell("카카오 길안내가 아직 연결되지 않아 지도를 켤 수 없습니다")
            hot(getSystemService(PowerManager::class.java).currentThermalStatus) -> tell("폰이 뜨거워서 지도를 켤 수 없습니다. 식은 뒤에 다시 말씀해 주세요")
            else -> { set { copy(map = true, zoom = 0) }; tell("지도를 켰습니다") }
        }
    }
    private fun zoom(d: Int) {
        if (!screen.map) { tell("지도가 꺼져 있습니다. 지도 보여줘라고 말씀해 주세요"); return }
        val z = (screen.zoom + d).coerceIn(-MapPane.START, MapPane.ZOOMS.lastIndex - MapPane.START)
        val same = z == screen.zoom
        set { copy(zoom = z) }
        tell(if (d < 0) (if (same) "지도가 가장 큽니다" else "지도를 크게 했습니다") else if (same) "지도가 가장 작습니다" else "지도를 작게 했습니다")
    }
    internal fun mapFailed(why: String) { if (screen.map) { set { copy(map = false) }; tell(why) } }
    private fun hot(s: Int) = s >= PowerManager.THERMAL_STATUS_SEVERE
    /** 지도는 폰을 더 뜨겁게 하므로, 폰이 많이 뜨거워지면 지도부터 끔 */
    internal val heat = PowerManager.OnThermalStatusChangedListener { s ->
        Log2.add("폰 열 단계 $s" + if (screen.map) " (지도 켜짐)" else "")
        if (hot(s) && screen.map) { set { copy(map = false) }; tell("폰이 뜨거워서 지도를 껐습니다") }
    }

    private fun bright(d: Int) {
        val i = (BRIGHT.indexOf(screen.bright) + d).coerceIn(0, BRIGHT.lastIndex)
        set { copy(bright = BRIGHT[i]) }
        tell(when { i == BRIGHT.lastIndex -> "화면이 가장 밝습니다"; i == 0 -> "화면이 가장 어둡습니다"; d > 0 -> "화면을 밝게 했습니다"; else -> "화면을 어둡게 했습니다" })
    }

    internal fun aim(p: Place) { target = p }

    /** 카카오는 목적지 가까이 오면 안내를 끝냄. 그 뒤에도 시동을 끄거나 새 목적지로 갈 때까지 목적지를 보여 줌 */
    internal fun arrived() {
        val t = target
        if (t != null) { prefs.trip = Prefs.Trip(t, true); showGoal() }
        tell("목적지 근처입니다")
    }

    private fun showGoal() {
        val t = target ?: return
        val h = here ?: run { set { copy(goal = Goal(t.name, t.address)) }; return }
        val to = Location("").apply { latitude = t.lat; longitude = t.lon }
        val angle = if (h.hasBearing() && h.hasSpeed() && h.speed > 1f) Math.floorMod(Math.round(h.bearingTo(to) - h.bearing), 360) else null
        set { copy(goal = Goal(t.name, t.address, Math.round(h.distanceTo(to)), angle ?: goal?.angle)) }
    }

    fun endTrip() { search++; val soon = later != null; later = null; if (screen.nav.guiding || screen.goal != null || soon) { target = null; set { copy(goal = null) }; guide.endTrip(); tell("안내를 마칩니다") } else tell("지금은 길안내 중이 아닙니다") }

    fun find(place: String, save: Boolean = false, via: Boolean = false) {
        val my = ++search
        if (!via) later = null
        stopping = via
        val favs = Favs.parse(prefs.favorites)
        val fav = if (save) null else Favs.exact(place, favs)
        // 긴 이야기를 장소로 찾으면 카카오가 오류 400을 냄(실제 폰 기록). 혼잣말이 밖으로 나가지 않게도 함
        if (fav == null && Words.flat(place).length > LONG) { Log2.add("말이 길어 장소로 찾지 않음"); again("말이 길어서 못 알아들었어요. 이름만 짧게 말씀해 주세요."); return }
        val key = prefs.restKey
        if (key.isEmpty()) { saving = null; tell("카카오 REST API 키를 설정에 넣어 주세요", false); return }
        set { copy(message = "'$place' 찾는 중", list = emptyList()) }
        Log2.add("장소 찾기: $place", "장소 찾기")
        val lat = here?.latitude; val lon = here?.longitude
        Thread {
            val r = runCatching {
                look(Places(key), place, fav, if (save) emptyList() else favs, lat, lon)
            }
            main.post {
                if (my != search || !driving) return@post
                val (one, l) = r.getOrElse { e ->
                    saving = null; Log2.add("장소 찾기 오류: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
                    tell(if (e is PlaceError) e.message!! else "인터넷 연결이 안 되어 찾지 못했습니다", speech = if (e is PlaceError) e.message!!.lines().first() else null); return@post
                }
                when {
                    l.isEmpty() && fav != null -> tell("저장한 '${fav.name}'의 주소를 카카오에서 찾지 못했습니다. 설정에서 주소를 확인해 주세요")
                    l.isEmpty() && via -> { stopping = false; tell("'$place', 찾지 못했어요. 가던 길로 계속 안내합니다") } // 다시 물으면 그 대답이 목적지를 바꿔 버림
                    l.isEmpty() -> again("'$place', 찾지 못했어요.")
                    one != null -> chosen(one)
                    else -> offer(l, 0)
                }
            }
        }.start()
    }

    fun choose(i: Int) { val p = screen.list.getOrNull(i) ?: return; val v = saving; answered(); saving = v; chosen(p) }
    /** 지금 찾는 곳이 목적지가 아니라 들를 곳인지 */
    private var stopping = false
    private fun visit(p: Place) {
        val to = target; val h = here
        if (to == null || h == null || !guide.connected) { go(p); return }
        tell("${p.name} 들렀다가 ${to.name}, 안내를 시작합니다")
        guide.go(h.latitude to h.longitude, to, p)
    }
    internal fun road(k: Kind) {
        guide.kind = k
        val to = target; val h = here
        if (to == null || h == null || !guide.connected || screen.goal != null) { tell("이번 운전은 ${k.say.removeSuffix(" 먼저")}로 안내하겠습니다"); return }
        tell("${to.name}, ${k.say.removeSuffix(" 먼저")}로 다시 찾겠습니다")
        guide.go(h.latitude to h.longitude, to, guide.stop)
    }
    private fun chosen(p: Place) { if (saving != null) named(Saving(p.address, p.name)) else if (stopping) { stopping = false; visit(p) } else go(p) }

    private fun go(p: Place) {
        fixUntil = System.currentTimeMillis() + FIX_WAIT; stopping = false
        val h = here
        if (h == null || !guide.connected) {
            later = p
            tell("${p.name}, " + if (h == null) "위치를 잡으면 바로 안내하겠습니다" else "카카오 길안내가 연결되면 바로 안내하겠습니다"); return
        }
        later = null; aim(p); set { copy(goal = null) }
        tell("${p.name}, 안내를 시작합니다")
        guide.go(h.latitude to h.longitude, p)
    }

    // ───── 알리기 ─────

    private val clearMessage = Runnable { set { copy(message = "") } }

    /** 화면에 보이고 소리로도 말함 */
    private fun tell(m: String, voice: Boolean = true, speech: String? = null) {
        Log2.add("알림: ${m.replace("\n", " ")}", "알림")
        set { copy(message = m) }
        main.removeCallbacks(clearMessage); main.postDelayed(clearMessage, if (voice) 8000 else 20_000)
        if (voice && driving) {
            chatting = ""; speak(speech ?: m)
        }
    }
    private fun speak(s: String) { said++; prompt = s; if (tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null, "$said") != TextToSpeech.SUCCESS) spoken() }

    private fun spoken() { spokenAt = System.currentTimeMillis(); main.post { if (tts?.isSpeaking != true) chatting = "" }; ear?.appVoice(false) }

    private fun set(f: Screen.() -> Screen) { screen = screen.f(); changed() }

    companion object {
        /** "뭐가 바뀌었어"의 대답. 새 버전을 낼 때마다 고칠 것 */
        const val NEWS = "부르면서 바로 이어 말해도 더 잘 알아듣습니다. 하이 조아 안내 종료, 하이 조아 얼마나 남았어처럼 한 번에 말해 보세요. 종로처럼 로로 끝나는 이름도 제대로 찾습니다. 바로 앞 버전부터는 앱이 꺼져도 스스로 다시 켜지고, 주유소 들렀다 가자, 무료 도로로 가자라고도 할 수 있습니다"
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

        private const val GUIDE_MAX = 12_000L; private const val LONG = 30; private const val PAGE = 3; private const val TRIES = 2
        private const val SILENCE = 8000L; private const val HOLD = 900L; private const val HALF_WAIT = 6000L; private const val ECHO_TAIL = 2500L; private const val FIX_WAIT = 12_000L
        private val FILLER = setOf("네", "예", "응", "어", "음", "아", "그", "저기", "어디", "그래")
        private val BRIGHT = listOf(0.15f, 0.35f, 0.65f, 1f)
        /** 되살리기: 10분 안에 여러 번 죽으면 처음엔 목적지를, 그다음엔 켜기를 포기함. 10분 넘게 꺼져 있었으면 목적지를 잇지 않음 */
        private const val REVIVE_TIME = 600_000L; private const val REVIVE_TRIP = 3; private const val REVIVE_MOST = 6
        private const val TRIP_KEEP = 600_000L; private const val PAUSE_KEEP = 3 * 3600_000L; private const val BEAT = 30_000L; private const val OPEN_WAIT = 6000L; private const val OPENS = 3
        const val DRIVE = "drive"; const val BOOT = "boot"; const val OFF = "off"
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
