package com.joassam.hud2

import android.os.Handler
import android.os.Looper
import com.kakaomobility.knsdk.KNLanguageType
import com.kakaomobility.knsdk.KNRGCode
import com.kakaomobility.knsdk.KNRouteAvoidOption
import com.kakaomobility.knsdk.KNRoutePriority
import com.kakaomobility.knsdk.KNSDK
import com.kakaomobility.knsdk.common.objects.KNError
import com.kakaomobility.knsdk.common.objects.KNPOI
import com.kakaomobility.knsdk.guidance.knguidance.KNGuideRouteChangeReason
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_GuideStateDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_LocationGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_RouteGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_SafetyGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.KNGuidance_VoiceGuideDelegate
import com.kakaomobility.knsdk.guidance.knguidance.common.KNLocation
import com.kakaomobility.knsdk.guidance.knguidance.locationguide.KNGuide_Location
import com.kakaomobility.knsdk.guidance.knguidance.routeguide.KNGuide_Route
import com.kakaomobility.knsdk.guidance.knguidance.routeguide.objects.KNHighwayRG_TG
import com.kakaomobility.knsdk.guidance.knguidance.routeguide.objects.KNMultiRouteInfo
import com.kakaomobility.knsdk.guidance.knguidance.safetyguide.KNGuide_Safety
import com.kakaomobility.knsdk.guidance.knguidance.safetyguide.objects.KNSafety
import com.kakaomobility.knsdk.guidance.knguidance.safetyguide.objects.KNSafety_Camera
import com.kakaomobility.knsdk.guidance.knguidance.safetyguide.objects.KNSafety_Caution
import com.kakaomobility.knsdk.guidance.knguidance.safetyguide.objects.KNSafety_Section
import com.kakaomobility.knsdk.guidance.knguidance.voiceguide.KNGuide_Voice
import com.kakaomobility.knsdk.trip.kntrip.KNTrip
import com.kakaomobility.knsdk.trip.kntrip.knroute.KNRoute

/** 화면에 그릴 길안내 내용 */
data class Nav(
    val guiding: Boolean = false,
    val turn: String = "", val angle: Int? = null, val turnMeters: Int = -1, val road: String = "",
    val nextTurn: String = "", val nextMeters: Int = -1,
    val leftMeters: Int = -1, val leftSeconds: Int = -1,
    val camera: String = "", val limit: Int = 0, val cameraMeters: Int = -1,
    val sectionAverage: Int = -1,
    /** 가까운 갈림길의 차로(왼쪽부터)와 그곳까지의 거리 */
    val lanes: List<Lane> = emptyList(), val laneMeters: Int = -1,
    /** 앞의 위험한 곳(사고 잦은 곳, 안개, 공사 …) */
    val danger: String = "", val dangerMeters: Int = -1,
    /** 고속도로: 다음 휴게소와 요금소 */
    val rest: String = "", val restMeters: Int = -1, val toll: String = "", val tollMeters: Int = -1, val fare: Int = 0
)

/** 차로 하나. turns: 그 차로에서 갈 수 있는 쪽(각도), go: 내가 갈 길이면 그쪽 각도, 아니면 null */
data class Lane(val turns: List<Int>, val go: Int?)

object Turns {
    /** 지금 안내가 "출발"이고 다음 회전을 알면 출발을 건너뜀 */
    fun skip(cur: String?, next: String?) = cur != null && next != null && of(cur).first == "출발" && of(next).first.isNotEmpty()

    /** 카카오 차로 숫자: 1 유턴, 2 좌회전, 4 왼쪽, 8 직진, 16 오른쪽, 32 우회전을 더한 것. 강조는 1~6 차례 (카카오 화면 부품 knsdk_ui의 차로 그림으로 확인) */
    private val LANE = listOf(180, 270, 315, 0, 45, 90)
    fun lane(type: Int, highlight: Int) = Lane(LANE.filterIndexed { i, _ -> type and (1 shl i) != 0 }, LANE.getOrNull(highlight - 1))

    /** 운전자가 미리 알아야 할 위험만. 오르막, 쉼터, 요금소처럼 급하지 않은 것은 뺌 */
    fun danger(code: String): String = when (code.removePrefix("KNSafetyCode_")) {
        "TrafficAccidentPos", "CarAccidentPos", "IntentTrafficAccident" -> "사고 잦은 곳"
        "PedestrianAccidentPos" -> "보행자 사고 잦은 곳"; "ChildrenAccidentPos" -> "어린이 사고 잦은 곳"
        "DrowsyDrivingAccidentPos" -> "졸음 사고 잦은 곳"
        "ChildrenProtectionZone" -> "어린이 보호구역"
        "SharpTurnSection" -> "급커브"; "SteepDownhillSection" -> "급한 내리막"; "RoadNarrows" -> "차로 줄어듦"
        "FallingRocksArea" -> "낙석 주의"; "FallingCaution" -> "추락 주의"; "SlippingRoad" -> "미끄러운 길"
        "FogArea" -> "안개 잦은 곳"; "FogAreaLive" -> "지금 안개"; "FrozenRoad" -> "결빙 주의"; "FrozenRoadLive" -> "지금 길이 얼음"
        "UnderPassFlood" -> "지하차도 침수"; "RailroadCrossing" -> "철길 건널목"; "AnimalsAppearingCaution" -> "야생동물 주의"; "Hump" -> "과속방지턱"
        else -> ""
    }

    /** 회전 코드 이름 → (읽는 말, 화살표 각도: 0=앞, 90=오른쪽, 180=뒤). 각도가 null이면 화살표 없이 글자만 */
    fun of(code: String): Pair<String, Int?> {
        val n = code.removePrefix("KNRGCode_")
        Regex("^(Direction|RotaryDirection|RoundaboutDirection)_(\\d+)$").find(n)?.let {
            val h = it.groupValues[2].toInt()
            return (if (it.groupValues[1] == "Direction") "${h}시 방향" else "회전교차로 ${h}시 방향") to (h % 12 * 30)
        }
        return when {
            n == "Goal" -> "도착" to null
            n == "Via" -> "경유지" to null
            n == "Start" -> "출발" to 0
            n == "UTurn" -> "유턴" to 180
            n == "LeftTurn" -> "좌회전" to 270
            n == "UnprotectedLeftTurn" -> "비보호 좌회전" to 270
            n == "RightTurn" -> "우회전" to 90
            n == "LeftDirection" || n == "LeftStraight" -> "왼쪽 방향" to 315
            n == "RightDirection" || n == "RightStraight" -> "오른쪽 방향" to 45
            n == "ChangeLeftHighway" -> "왼쪽 고속도로" to 315
            n == "ChangeRightHighway" -> "오른쪽 고속도로" to 45
            n.endsWith("Tollgate") -> "요금소" to 0
            n.contains("Ferry") -> "배 타는 곳" to null
            n.startsWith("Indoor") -> "실내 주차장" to null
            else -> {
                val side = if (n.startsWith("Left")) "왼쪽 " else if (n.startsWith("Right")) "오른쪽 " else ""
                val a = if (n.startsWith("Left")) 315 else if (n.startsWith("Right")) 45 else 0
                side + when {
                    n.contains("OutHighway") -> "고속도로 출구"
                    n.contains("InHighway") -> "고속도로 입구"
                    n.contains("OutCityway") -> "도시고속도로 출구"
                    n.contains("InCityway") -> "도시고속도로 입구"
                    n.contains("OverPathSide") -> "고가도로 옆길"
                    n.contains("OverPath") -> "고가도로"
                    n.contains("UnderPathSide") -> "지하차도 옆길"
                    n.contains("UnderPath") -> "지하차도"
                    n.contains("TunnelSide") -> "터널 옆길"
                    n.contains("Tunnel") -> "터널"
                    else -> "직진"
                } to a
            }
        }
    }

    fun camera(code: String): String {
        val n = code.removePrefix("KNSafetyCode_")
        return when {
            n.startsWith("SpeedViolationSection") -> "구간단속"
            n.startsWith("Movable") -> "이동식 단속"
            n.startsWith("SignalAndSpeed") -> "신호·과속 단속"
            n.startsWith("Signal") -> "신호 단속"
            n.contains("Speed") -> "과속 단속"
            n.startsWith("Buslane") -> "버스차로 단속"
            n.contains("Lane") || n.startsWith("LandChange") || n.startsWith("CutIn") -> "차로 단속"
            else -> ""
        }
    }
}

object Urgent {
    private val KINDS = setOf("Turn", "DetailDir", "Hipass", "Safety", "SchoolZone", "Alert", "Alram", "BusLaneGuide")
    /** 지금 못 들으면 길을 놓치거나 단속·위험을 모르는 안내. 멀리서 미리 하는 말은 가까워지면 또 나오므로 아님 */
    fun of(code: String, dist: String) = code.removePrefix("KNVoiceCode_") in KINDS && !dist.endsWith("_Far")
}

/** 카카오 길안내 SDK를 다루는 곳. 밖으로 나가는 것: 위치와 목적지 (카카오모빌리티로) */
class Guide(private val online: () -> Boolean, private val changed: (Nav) -> Unit, private val message: (String) -> Unit, private val ended: () -> Unit, private val speaking: (Boolean) -> Unit = {}, private val quiet: () -> Boolean = { false },
            private val where: () -> Pair<Double, Double>? = { null }) :
    KNGuidance_GuideStateDelegate, KNGuidance_LocationGuideDelegate, KNGuidance_RouteGuideDelegate,
    KNGuidance_SafetyGuideDelegate, KNGuidance_VoiceGuideDelegate {

    private val main = Handler(Looper.getMainLooper())
    private var on = false
    private var trip: KNTrip? = null
    private var here: KNLocation? = null
    private var route: KNGuide_Route? = null
    private var safety: KNGuide_Safety? = null
    private var since = 0L // 지금 안내를 시작한 때
    private var job = 0 // 새 요청이나 종료 뒤에 늦게 온 답을 버리려고 셈

    /** 인증하고 목적지 없는 안전운전 안내부터 시작. 시동 직후엔 인터넷이 늦게 잡히므로 될 때까지 다시 해 봄 */
    fun open(key: () -> String, version: String) {
        if (on) return
        on = true
        connect(key, version, ++job, "")
    }

    /** 키는 할 때마다 새로 읽음. 운전 화면이 켜진 채 키를 넣거나 고쳐도 바로 쓰임 */
    private fun connect(key: () -> String, version: String, my: Int, before: String) {
        if (!on || my != job || ready) return // 늦게라도 연결됐으면 다시 연결하지 않음
        val k = key()
        if (k.isEmpty()) {
            val m = "카카오 네이티브 앱 키를 설정에 넣어 주세요"
            if (m != before) message(m)
            main.postDelayed({ connect(key, version, my, m) }, RETRY); return
        }
        var answered = false
        fun fail(m: String) {
            if (answered) return
            answered = true
            if (!on || my != job) return
            val say = if (online()) m else "인터넷이 없습니다. 연결되면 길안내를 시작합니다"
            if (say != before) message(say) // 같은 말은 되풀이하지 않음
            main.postDelayed({ connect(key, version, my, say) }, RETRY)
        }
        main.postDelayed({ fail("카카오 길안내가 아직 연결되지 않습니다. 인터넷을 확인해 주세요") }, 20_000)
        try {
            KNSDK.initializeWithAppKey(k, version, null, null, KNLanguageType.KNLanguageType_KOREAN) { e ->
                main.post {
                    if (!on || my != job || ready) return@post
                    if (e != null) fail(explain(e))
                    else { answered = true; ready = true; Log2.add("카카오 길안내 연결됨"); drive(null) }
                }
            }
        } catch (t: Throwable) { fail("길안내 시작 오류: ${t.javaClass.simpleName} ${t.message}") }
    }

    private var lastError = ""
    private var ready = false
    private companion object { const val RETRY = 15_000L; const val REROUTE = 12_000L; const val OFFLINE = "C020"; const val LANE_NEAR = 800; const val DANGER_NEAR = 600; const val EVENT_NEAR = 3000 }
    val connected get() = ready

    private fun explain(e: KNError): String {
        val raw = "카카오 오류 ${e.code} ${e.msg.orEmpty()}".trim()
        if (raw != lastError) { lastError = raw; Log2.add(raw) } // 같은 오류가 기록을 다 채우지 않게 함
        return when (e.code) {
            // 뒤에 이유가 붙으면 카카오가 거절한 것이고, 없으면 통신 문제 (카카오모빌리티 답변, devtalk 151695)
            "C103" -> if (e.msg.orEmpty().trim().endsWith("Failed")) "카카오와 통신하지 못했습니다. 다시 연결해 봅니다 (오류 C103)"
                else "카카오가 연결을 거절했습니다. 네이티브 앱 키, 패키지 이름, 키 해시를 확인해 주세요\n원문: C103 ${e.msg.orEmpty()}"
            "C020" -> "인터넷이 끊겨 길을 찾지 못했습니다. 연결되면 다시 찾겠습니다"
            "C302" -> "위치 권한이 필요합니다 (오류 C302)"
            else -> "카카오 길안내 오류 ${e.code}\n원문: ${e.msg.orEmpty()}"
        }
    }

    /** 길 종류와 들를 곳. 바꾼 뒤 go를 다시 부르면 적용됨 */
    var kind = Kind.BEST
    private var via: Place? = null
    private fun priority() = when (kind) { Kind.BEST, Kind.FREE -> KNRoutePriority.KNRoutePriority_Recommand; Kind.FAST -> KNRoutePriority.KNRoutePriority_Time; Kind.SHORT -> KNRoutePriority.KNRoutePriority_Distance; Kind.HIGHWAY -> KNRoutePriority.KNRoutePriority_HighWay }
    private fun avoid() = if (kind == Kind.FREE) KNRouteAvoidOption.KNRouteAvoidOption_Fare.value else KNRouteAvoidOption.KNRouteAvoidOption_None.value
    /** 들를 곳을 이미 지났으면 다시 들르지 않음 */
    val stop: Place? get() = via?.takeIf { runCatching { trip?.passedVias().isNullOrEmpty() }.getOrDefault(true) }

    fun go(from: Pair<Double, Double>, to: Place, by: Place? = null) {
        if (!ready) { message("카카오 길안내가 아직 준비되지 않았습니다"); return }
        val my = ++job; goal = to; via = by
        val a = KNSDK.convertWGS84ToKATEC(from.second, from.first)
        val b = KNSDK.convertWGS84ToKATEC(to.lon, to.lat)
        val s = KNPOI("출발", a.x.toInt(), a.y.toInt(), null)
        val g = KNPOI(to.name, b.x.toInt(), b.y.toInt(), to.address)
        val v = by?.let { KNSDK.convertWGS84ToKATEC(it.lon, it.lat).let { c -> mutableListOf(KNPOI(by.name, c.x.toInt(), c.y.toInt(), by.address)) } }
        KNSDK.makeTripWithStart(s, g, v, null) { e, t ->
            main.post {
                if (my != job || !on) return@post
                if (e != null || t == null) { message(e?.let { explain(it) } ?: "길을 만들지 못했습니다"); if (e?.code == OFFLINE) later(my, from); return@post }
                t.routeWithPriority(priority(), avoid()) { e2, r ->
                    main.post {
                        if (my != job || !on) return@post
                        if (e2 != null || r.isNullOrEmpty()) { message(e2?.let { explain(it) } ?: "그곳까지 가는 길을 찾지 못했습니다"); if (e2?.code == OFFLINE) later(my, from) } else drive(t)
                    }
                }
            }
        }
    }

    /** 인터넷이 끊겨 길을 못 찾았을 때: 목적지가 그대로면 지금 자리에서 다시 찾음 */
    private var lost = false
    private var goal: Place? = null
    private fun later(my: Int, from: Pair<Double, Double>?) {
        lost = true
        main.postDelayed({
            val to = goal
            if (!on || my != job || !lost || to == null) return@postDelayed
            val at = where() ?: from
            if (at == null || !online()) later(my, from) else { Log2.add("길을 다시 찾아 봄"); go(at, to, stop) }
        }, REROUTE)
    }

    private fun drive(t: KNTrip?) {
        val g = KNSDK.sharedGuidance() ?: run { message("길안내를 열지 못했습니다"); return }
        g.guideStateDelegate = this; g.locationGuideDelegate = this; g.routeGuideDelegate = this
        g.safetyGuideDelegate = this; g.voiceGuideDelegate = this
        trip = t; route = null; safety = null; since = System.currentTimeMillis(); lost = false
        MapFeed.routes(emptyList())
        if (t == null) g.startWithoutTrip() else g.startWithTrip(t, priority(), avoid())
        show()
    }

    /** 길안내만 끝내고 안전운전 안내로 돌아감 */
    fun endTrip() { job++; lost = false; goal = null; via = null; if (ready && trip != null) { KNSDK.sharedGuidance()?.stop(); drive(null) } }

    /** 전부 끔 (시동 꺼짐) */
    fun close() {
        job++; on = false; via = null; kind = Kind.BEST; trip = null; route = null; safety = null; here = null
        if (ready) runCatching {
            KNSDK.sharedGuidance()?.let {
                it.stop()
                it.guideStateDelegate = null; it.locationGuideDelegate = null; it.routeGuideDelegate = null
                it.safetyGuideDelegate = null; it.voiceGuideDelegate = null
            }
        }
        ready = false
        MapFeed.routes(emptyList()); MapFeed.move(null)
        changed(Nav())
    }

    /** 처음 들어온 정보와 못 읽은 정보를 한 번씩만 기록에 남김. 실제 길에서 오는지 알려고 */
    private val got = java.util.Collections.synchronizedSet(HashSet<String>()); private val bad = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun show() {
        val h = here; val r = route; val t = trip
        fun dist(l: KNLocation?) = if (h == null || l == null) -1 else h.distToLocation(l)
        // 막 떠날 때 카카오의 첫 안내는 "0m 출발"이라 쓸모가 없음. 바로 다음 회전을 큰 자리에 보여 줌
        val skip = Turns.skip(r?.curDirection?.rgCode?.name, r?.nextDirection?.rgCode?.name)
        val cur = if (skip) r?.nextDirection else r?.curDirection; val next = if (skip) null else r?.nextDirection
        val c = cur?.let { Turns.of(it.rgCode.name) }
        val cam = safety?.safetiesOnGuide.orEmpty().filterIsInstance<KNSafety_Camera>()
            .filter { !it.passed && Turns.camera(it.code.name).isNotEmpty() }
            .minByOrNull { if (it is KNSafety_Section) -1 else dist(it.location).let { d -> if (d < 0) Int.MAX_VALUE else d } }
        // 덧붙는 정보에서 오류가 나도 회전 안내는 그대로 나오게 따로 묶음
        fun <T> safe(what: String, none: T, f: () -> T): T = runCatching(f).getOrElse { if (bad.add(what)) Log2.add("$what 정보를 못 읽음: ${it.javaClass.simpleName}"); none }
        val lane = safe("차로", null) { r?.lane?.takeIf { dist(it.location) in 0..LANE_NEAR } }
        val lanes = safe("차로", emptyList<Lane>()) { lane?.laneInfos.orEmpty().map { Turns.lane(it.turnType.toInt(), it.highlightType.toInt()) } }.takeIf { l -> l.size in 2..12 && l.any { it.go != null } }.orEmpty()
        val danger = safe("위험 구간", null) {
            val a = safety?.safetiesOnGuide.orEmpty().filterIsInstance<KNSafety_Caution>().filter { !it.passed }.map { Turns.danger(it.code.name) to dist(it.location) }.filter { it.second in 0..DANGER_NEAR }
            val b = r?.roadEvents.orEmpty().map { it.title.orEmpty().trim().take(14) to dist(it.location) }.filter { it.second in 0..EVENT_NEAR }
            (a + b).filter { it.first.isNotEmpty() }.minByOrNull { it.second }
        }
        val rest = safe("휴게소", null) { r?.hwInfo?.nearSas.orEmpty().map { it.nodeName.orEmpty() to dist(it.location) }.filter { it.first.isNotEmpty() && it.second >= 0 }.minByOrNull { it.second } }
        val toll = safe("요금소", null) { r?.hwInfo?.nearRgs.orEmpty().filterIsInstance<KNHighwayRG_TG>().map { Triple(it.nodeName.orEmpty(), dist(it.location), it.tollFare) }.filter { it.first.isNotEmpty() && it.second >= 0 }.minByOrNull { it.second } }
        for ((k, v) in listOf("차로" to lanes.isNotEmpty(), "위험 구간" to (danger != null), "휴게소" to (rest != null), "요금소" to (toll != null))) if (v && got.add(k)) Log2.add("$k 정보가 들어옴")
        changed(Nav(
            guiding = t != null,
            turn = c?.first ?: "", angle = c?.second, turnMeters = dist(cur?.location), road = cur?.nodeName ?: "",
            nextTurn = next?.let { Turns.of(it.rgCode.name).first } ?: "",
            nextMeters = if (cur?.location != null && next?.location != null) cur.location.distToLocation(next.location) else -1,
            leftMeters = t?.remainDist() ?: -1, leftSeconds = t?.remainTime() ?: -1,
            camera = cam?.let { Turns.camera(it.code.name) } ?: "", limit = cam?.speedLimit ?: 0, cameraMeters = dist(cam?.location),
            sectionAverage = (cam as? KNSafety_Section)?.sectionAvrSpeed ?: -1,
            lanes = lanes, laneMeters = if (lanes.isEmpty()) -1 else dist(lane?.location), danger = danger?.first ?: "", dangerMeters = danger?.second ?: -1,
            rest = rest?.first ?: "", restMeters = rest?.second ?: -1, toll = toll?.first ?: "", tollMeters = toll?.second ?: -1, fare = toll?.third ?: 0))
    }

    override fun guidanceDidUpdateLocation(g: KNGuidance, l: KNGuide_Location) { here = l.location; main.post { if (on) MapFeed.move(l) }; show() }
    override fun guidanceDidUpdateRouteGuide(g: KNGuidance, r: KNGuide_Route) { route = r; show() }
    override fun guidanceDidUpdateSafetyGuide(g: KNGuidance, s: KNGuide_Safety?) { safety = s; show() }
    override fun guidanceDidUpdateAroundSafeties(g: KNGuidance, s: List<KNSafety>?) {}

    override fun guidanceGuideStarted(g: KNGuidance) { Log2.add("안내 시작") }
    override fun guidanceCheckingRouteChange(g: KNGuidance) {}
    override fun guidanceRouteUnchanged(g: KNGuidance) {}
    override fun guidanceRouteUnchangedWithError(g: KNGuidance, e: KNError) { main.post {
        Log2.add("길 다시 찾기 오류 ${e.code} ${e.msg.orEmpty()}".trim())
        if (on && trip != null && e.code == OFFLINE && !lost) { message(explain(e)); later(job, null) }
    } }
    override fun guidanceOutOfRoute(g: KNGuidance) { Log2.add("길을 벗어남 → 다시 찾음") }
    override fun guidanceRouteChanged(g: KNGuidance, a: KNRoute, b: KNLocation, c: KNRoute, d: KNLocation, why: KNGuideRouteChangeReason) { Log2.add("길이 바뀜"); main.post { lost = false } }
    override fun guidanceGuideEnded(g: KNGuidance) {
        // 목적지를 바꾼 직후 늦게 온 옛 안내의 "끝"으로 새 안내를 끄지 않음
        main.post { if (on && trip != null && System.currentTimeMillis() - since > 5000) { Log2.add("안내 끝"); ended(); drive(null) } }
    }
    override fun guidanceDidUpdateRoutes(g: KNGuidance, r: List<KNRoute>, m: KNMultiRouteInfo?) { main.post { if (on && trip != null) MapFeed.routes(r) } }
    override fun guidanceDidUpdateIndoorRoute(g: KNGuidance, r: KNRoute?) {}

    override fun shouldPlayVoiceGuide(g: KNGuidance, v: KNGuide_Voice, d: MutableList<ByteArray>) = (!quiet() || Urgent.of(v.voiceCode.name, v.voiceDist.name))
        .also { if (!it) Log2.add("카카오 안내를 미룸 (대답 듣는 중): ${v.voiceCode.name.substringAfter('_')} ${v.voiceDist.name.substringAfter('_')}") }
    override fun willPlayVoiceGuide(g: KNGuidance, v: KNGuide_Voice) = speaking(true)
    override fun didFinishPlayVoiceGuide(g: KNGuidance, v: KNGuide_Voice) = speaking(false)
}
