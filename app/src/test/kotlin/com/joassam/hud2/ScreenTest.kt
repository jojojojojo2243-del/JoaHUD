package com.joassam.hud2

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w800dp-h360dp-land-xhdpi")
class ScreenTest {
    private val out = File("build/shots").apply { mkdirs() }
    private fun shot(v: View, n: String) {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(out, "$n.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun hud() = HudView(RuntimeEnvironment.getApplication()).apply { measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)); layout(0, 0, 1600, 720) }
    private fun tap(v: View, x: Float, y: Float) = v.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x, y, 0))
    private val list = listOf(Place("봉명동우체국", "대전 유성구 봉명동 2", 36.3, 127.3, 900), Place("대전유성우체국", "대전 유성구 봉명동 1", 36.3, 127.3, 3200), Place("아주 긴 이름을 가진 장소 유성온천 문화 체육 센터 별관 주차장", "대전 유성구 온천로 100", 36.3, 127.3, 15200))

    @Test fun drawings() {
        val v = hud()
        v.show(Screen(ear = "듣는 중", speed = 0)); shot(v, "1_대기")
        v.show(Screen(Nav(true, "좌회전", 270, 340, "유성대로", "오른쪽 방향", 520, 12_400, 1500, "신호·과속 단속", 60, 280), 72, "듣는 중")); shot(v, "2_안내")
        v.show(Screen(Nav(true, "고속도로 출구", 45, 2300, "북대전IC", "", -1, 84_000, 5400, "구간단속", 100, 4000, 97), 98, "듣는 중")); shot(v, "3_구간단속")
        v.show(Screen(Nav(true, "유턴", 180, 80, "", "", -1, 900, 120), 31, "다른 앱이 마이크를 쓰는 중")); shot(v, "4_유턴")
        v.show(Screen(ear = "듣는 중", listening = true, list = list)); shot(v, "5_고르기")
        v.show(Screen(ear = "마이크 권한 없음", message = "카카오맵 사용 설정이 꺼져 있거나 권한이 없습니다 (오류 403)\n원문: disabled OPEN_MAP_AND_LOCAL service.")); shot(v, "6_오류")
        for (z in HudView.COLORS.indices) {
            v.show(Screen(Nav(true, "우회전", 90, 340, "유성대로", "오른쪽 방향", 520, 12_400, 1500, "신호·과속 단속", 60, 280), 52, "듣는 중", color = z)); shot(v, "11_color_$z")
            v.show(Screen(ear = "듣는 중", listening = true, list = list, color = z)); shot(v, "12_list_$z")
        }
        val long = Nav(true, "오른쪽 고속도로 출구", 45, 2300, "세종특별자치시 한누리대로", "왼쪽 방향", 1250, 133_000, 7900, "신호·과속 단속", 100, 4000)
        for (z in HudView.SIZES.indices) { v.show(Screen(long, 128, "듣는 중", size = z)); shot(v, "9_긴이름_$z") }
        v.show(Screen(long, 128, "듣는 중", "모두 끌까요? 끄면 다음 시동 때까지 말로 켤 수 없습니다. 네, 아니요로 말씀해 주세요", size = 3)); shot(v, "9_알림")
        v.show(Screen(long, -1, "듣는 중", listening = true)); shot(v, "9_위치찾는중")
        v.show(Screen(ear = "듣는 중", speed = 50)); tap(v, 800f, 300f); shot(v, "7_단추")
    }

    @Test fun touches() {
        val v = hud(); val got = ArrayList<String>()
        v.onPick = { got += "p$it" }; v.onFlip = { got += "flip" }; v.onEnd = { got += "end" }; v.onClose = { got += "close" }
        v.show(Screen(list = list)); shot(v, "tmp"); tap(v, 800f, 720 * 0.4f)
        v.show(Screen()); for (x in listOf(200f, 800f, 1400f)) { tap(v, 800f, 300f); shot(v, "tmp"); tap(v, x, 680f); if (x == 200f || x == 1400f) tap(v, 800f, 300f) }
        assertEquals(listOf("p1", "flip", "end", "close"), got)
    }

    @Test @Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h1700dp-port-xhdpi")
    fun settings() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("hud", 0).edit().putString("favs", (1..30).joinToString("\n") { "시험 장소 $it=시험시 시험길 $it" }).commit()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        a.take(listOf(Fav("시험 장소 1", "시험시 바뀐길 1"), Fav("새 가게", "시험시 새길 2")))
        assertEquals(31, Favs.parse(Prefs(app).favorites).size); assertEquals("시험시 바뀐길 1", Favs.parse(Prefs(app).favorites)[0].address)
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf()
        shot(all(root).first { it is android.widget.ScrollView }, "8_설정")
        val texts = all(root).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.none { it.contains("null") || it.contains("undefined") })
        val names = all(root).filterIsInstance<Button>().filter { !it.text.startsWith("음성 자료") }
        val ink = names.first { it.text.startsWith("운전 화면 글씨 색") }
        val seen = HudView.COLORS.map { ink.text.toString().also { ink.performClick() } }
        assertTrue(seen[0].contains("녹색")); assertEquals("네 가지가 돌아가며 나옴", 4, seen.toSet().size); assertEquals(seen[0], ink.text.toString())
        for (b in names) { b.performClick(); ShadowLooper.idleMainLooper(); println("눌러 봄: ${b.text}") }
    }

    /** 시동 끄면 화면·서비스가 모두 사라지고, 다시 걸면 새로 뜨는지 */
    /** 운전 화면이 켜진 채 음성 자료를 다 받으면, 앱을 껐다 켜지 않아도 듣기가 시작돼야 함 */
    @Test fun modelArrivesWhileDriving() {
        val app = RuntimeEnvironment.getApplication(); Prefs(app).ignition = false
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val loop = shadowOf(android.os.Looper.getMainLooper())
        val s = Robolectric.buildService(DriveService::class.java).create().get()
        s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1); loop.idleFor(Duration.ofSeconds(4))
        assertEquals("음성 자료를 먼저 받아 주세요", DriveService.screen.ear)
        val d = EarModel.dir(app).apply { mkdirs() }
        mapOf("tokens.txt" to 315894L, "model.int8.onnx" to 239233841L).forEach { (n, z) -> java.io.RandomAccessFile(java.io.File(d, n), "rw").use { it.setLength(z) } }
        repeat(30) { loop.idleFor(Duration.ofSeconds(1)); Thread.sleep(20) }
        assertNotEquals("음성 자료를 먼저 받아 주세요", DriveService.screen.ear)
        s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2); loop.idle()
        assertFalse(DriveService.driving)
        d.deleteRecursively()
    }

    /** 시동을 20번 껐다 켜고, 켜는 도중에 앱까지 열어도 운전 화면·서비스·귀가 하나씩만 있는지 */
    @Test fun onlyOneOfEachAfterManyIgnitions() {
        val app = RuntimeEnvironment.getApplication(); Prefs(app).ignition = false
        val s = Robolectric.buildService(DriveService::class.java).create().get()
        val loop = shadowOf(android.os.Looper.getMainLooper()); val all = ArrayList<HudActivity>()
        repeat(20) { n ->
            repeat(2) { all += Robolectric.buildActivity(HudActivity::class.java).setup().get(); s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, n) }
            loop.idleFor(Duration.ofSeconds(1))
            assertEquals("$n: 열려 있는 화면 수", 1, all.count { !it.isFinishing }); assertTrue(DriveService.driving)
            s.onStartCommand(Intent().setAction(DriveService.OFF), 0, n); loop.idleFor(Duration.ofSeconds(1))
            assertEquals("$n: 끈 뒤 화면 수", 0, all.count { !it.isFinishing }); assertFalse(DriveService.driving)
            s.heard("하이 조아"); assertEquals("끈 뒤에는 불러도 움직이지 않음", Screen(), DriveService.screen)
        }
        assertEquals(20, Log2.text().lines().count { it.contains("운전 시작") }.coerceAtMost(20))
    }

    /** 도착해서 카카오 안내가 끝나도 시동을 끌 때까지 목적지가 남아 있는지 */
    @Test fun goalStaysUntilIgnitionOff() {
        val app = RuntimeEnvironment.getApplication(); Prefs(app).ignition = false
        val s = Robolectric.buildService(DriveService::class.java).create().get(); val loop = shadowOf(android.os.Looper.getMainLooper())
        s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1)
        s.aim(Place("시험 가게", "시험시 가길 1", 36.3, 127.3, 0)); s.arrived(); loop.idleFor(Duration.ofMinutes(10))
        assertEquals("시험 가게", DriveService.screen.goal?.name)
        val v = hud(); v.show(DriveService.screen.copy(ear = "듣는 중", speed = 12, goal = Goal("시험 가게", "시험시 가길 1", 130, 45))); shot(v, "10_도착")
        v.show(DriveService.screen.copy(ear = "듣는 중", speed = 0, listening = true, message = "못 알아들었어요. 어디로 갈까요?", goal = null)); shot(v, "10_다시묻기")
        s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2); assertNull(DriveService.screen.goal)
    }

    @Test fun ignition() {
        val app = RuntimeEnvironment.getApplication(); Prefs(app).ignition = true
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        fun battery(p: Int) = app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra("plugged", p))
        battery(0)
        val sc = Robolectric.buildService(DriveService::class.java).create(); val s = sc.get()
        s.onStartCommand(Intent(), 0, 1)
        repeat(3) { n ->
            battery(1); app.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED)); ShadowLooper.idleMainLooper()
            val i = shadowOf(app).nextStartedActivity
            assertEquals("${n}번째 시동", HudActivity::class.java.name, i?.component?.className)
            val act = Robolectric.buildActivity(HudActivity::class.java, i).setup().get()
            s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 2); ShadowLooper.idleMainLooper()
            // 시동 걸 때 전기가 1초 끊겨도 꺼지지 않음
            battery(0); app.sendBroadcast(Intent(Intent.ACTION_POWER_DISCONNECTED)); shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            battery(1); app.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED)); shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
            assertFalse(act.isFinishing); while (shadowOf(app).nextStartedActivity != null) {}
            battery(0); app.sendBroadcast(Intent(Intent.ACTION_POWER_DISCONNECTED)); shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
            assertTrue("${n}번째: 화면이 닫혀야 함", act.isFinishing); assertEquals(Screen(), DriveService.screen); assertNull(DriveService.onChange)
        }
    }

    /** 차로, 위험 구간, 휴게소, 도착 시각 */
    @Test fun roadDetails() {
        assertEquals(Lane(listOf(270, 0), 270), Turns.lane(2 + 8, 2)); assertEquals(Lane(listOf(45, 90), null), Turns.lane(16 + 32, 0)); assertEquals(Lane(listOf(180), 180), Turns.lane(1, 1))
        val codes = com.kakaomobility.knsdk.guidance.knguidance.safetyguide.objects.KNSafetyCode.values().map { it.name }
        assertTrue("단속은 위험 구간으로 안 나옴", codes.none { Turns.camera(it).isNotEmpty() && Turns.danger(it).isNotEmpty() })
        assertEquals("카카오 이름과 맞는 위험 구간 수", 21, codes.count { Turns.danger(it).isNotEmpty() })
        val t = java.util.Calendar.getInstance().apply { set(2027, 0, 1, 23, 50, 0) }.timeInMillis
        assertEquals("12:05 도착", HudView.arrive(900, t)); assertEquals("11:50 도착", HudView.arrive(0, t))
        val v = hud(); val l = listOf(Lane(listOf(270), null), Lane(listOf(270, 0), null), Lane(listOf(0), 0), Lane(listOf(0), 0), Lane(listOf(0, 90), null), Lane(listOf(90), null))
        val near = Nav(true, "왼쪽 방향", 315, 340, "유성대로", "우회전", 520, 12_400, 1500, lanes = l, laneMeters = 300, danger = "어린이 보호구역", dangerMeters = 240)
        v.show(Screen(near, 52, "듣는 중")); shot(v, "13_차로"); v.show(Screen(near, 52, "듣는 중", size = 3)); shot(v, "13_차로_큰글씨")
        v.show(Screen(near, 52, "듣는 중", "대전역, 안내를 시작합니다")); shot(v, "13_차로_알림")
        v.show(Screen(near.copy(camera = "신호·과속 단속", limit = 50, cameraMeters = 180), 52, "듣는 중", map = true)); shot(v, "13_차로_지도")
        v.show(Screen(near.copy(lanes = List(9) { l[it % 6] }), 52, "듣는 중")); shot(v, "13_차로_9개")
        v.show(Screen(Nav(true, "고속도로 출구", 45, 32_000, "경부고속도로", "", -1, 133_000, 7900, rest = "옥천휴게소", restMeters = 8200, danger = "안개 잦은 곳", dangerMeters = 500), 98, "듣는 중")); shot(v, "13_고속도로")
        v.show(Screen(Nav(true, "좌회전", 270, 2100, "", "", -1, 9000, 800, danger = "지금 길이 얼음", dangerMeters = 90), 40, "듣는 중", map = true)); shot(v, "13_위험_지도")
    }

    /** 조조 사진(v118): "출발"의 획 사이가 메워져 뭉개짐. 회전 이름 줄에서 켜진 점의 비율을 봄 (v118 0.67, 고친 뒤 0.58) */
    @Test fun hangulStrokesStayApart() {
        val v = hud(); v.show(Screen(Nav(true, "출발출발", null, 240, "", "", -1, 2300, 360), 0, "듣는 중"))
        val b = Bitmap.createBitmap(1600, 720, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        val lit = ArrayList<Pair<Int, Int>>(); for (y in 185 until 292) for (x in 30 until 700) if (android.graphics.Color.green(b.getPixel(x, y)) > 128) lit += x to y
        val w = lit.maxOf { it.first } - lit.minOf { it.first } + 1; val h = lit.maxOf { it.second } - lit.minOf { it.second } + 1
        val full = lit.size.toDouble() / (w * h); println("측정 한글 채움: $full")
        assertTrue("$full", full in 0.25..0.6)
    }

    @Test fun firstTurnInsteadOfStart() {
        assertTrue(Turns.skip("KNRGCode_Start", "KNRGCode_LeftTurn"))
        for ((a, c) in listOf("KNRGCode_Start" to null, null to "KNRGCode_LeftTurn", "KNRGCode_LeftTurn" to "KNRGCode_RightTurn")) org.junit.Assert.assertFalse(Turns.skip(a, c))
    }
}
