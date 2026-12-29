package com.joassam.hud2

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.PowerManager
import android.view.View
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapTest {
    private lateinit var s: DriveService
    private val app get() = RuntimeEnvironment.getApplication()
    private val now get() = DriveService.screen
    private fun say(vararg w: String) = w.forEach { s.heard(it) }
    private fun connect(on: Boolean) { val g = DriveService::class.java.getDeclaredField("guide").apply { isAccessible = true }.get(s); Guide::class.java.getDeclaredField("ready").apply { isAccessible = true }.setBoolean(g, on) }

    @Before fun on() {
        Prefs(app).ignition = false
        s = Robolectric.buildService(DriveService::class.java).create().get(); s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1)
    }
    @After fun off() { connect(false); s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2) }

    @Test fun heardBySpeechEngine() {
        val want = mapOf("보여" to Cmd.MapOn, "켜" to Cmd.MapOn, "띄워" to Cmd.MapOn, "꺼" to Cmd.MapOff, "닫아" to Cmd.MapOff, "크게" to Cmd.MapNear, "작게" to Cmd.MapFar)
        val rows = javaClass.getResource("/maps.tsv")!!.readText().lines().filter { '\t' in it }.map { it.split('\t') }
        val by = rows.groupBy { it[0] }.mapValues { (k, v) -> val w = want.entries.first { it.key in k }.value
            val got = v.map { (_, h) -> (if (k.startsWith("하이")) Words.afterCall(h) else h)?.let { Words.command(it) } }
            // "지도"만 들리면 켜고 끄기를 뒤집으므로 맞은 것으로 셈
            Triple(got.count { it == w || it == Cmd.MapFlip && w in setOf(Cmd.MapOn, Cmd.MapOff) }, got.count { it in setOf(Cmd.MapOn, Cmd.MapOff, Cmd.MapNear, Cmd.MapFar) && it != w }, v.size) }
        println("측정 지도: ${by.values.sumOf { it.first }}/${rows.size}, 반대로 ${by.values.sumOf { it.second }} $by")
        assertTrue(by.values.sumOf { it.first } > rows.size * 0.5); assertTrue(by.values.sumOf { it.second } <= 3)
    }

    @Test fun placesStayPlaces() { for (w in listOf("독도", "도청", "지도리", "진도", "식도락", "도보여행", "지도박물관", "또순이네", "거제도")) assertTrue(w, Words.command("$w 가자") is Cmd.Go) }

    @Test fun talkAboutMapsIsNotACall() { for (w in listOf("지도 보여 주는 앱이 있대", "네이버 지도 꺼", "지도 봤어?", "카카오 지도 보여줘", "그 지도 어디서 났어", "진도 보여줘", "보여줘", "꺼")) assertNull(w, Words.afterCall(w)) }

    @Test fun onAndOffByVoice() {
        say("하이 조아", "지도 보여줘"); assertFalse(now.map); assertTrue(now.message.contains("연결되지 않아"))
        connect(true)
        say("하이 조아", "지도 보여줘"); assertTrue(now.map); assertFalse(now.listening)
        say("하이 조아", "지도 크게"); assertEquals(-1, now.zoom)
        repeat(9) { say("하이 조아", "지도 작게") }; assertEquals(MapPane.ZOOMS.lastIndex - MapPane.START, now.zoom)
        say("하이조아 지도꺼"); assertFalse(now.map)
        say("하이 조아", "지도"); assertTrue(now.map); say("하이 조아", "지도"); assertFalse(now.map)
    }

    @Test fun hotPhoneTurnsMapOff() {
        connect(true); say("하이 조아 지도 보여줘"); assertTrue(now.map)
        s.heat.onThermalStatusChanged(PowerManager.THERMAL_STATUS_MODERATE); assertTrue(now.map)
        s.heat.onThermalStatusChanged(PowerManager.THERMAL_STATUS_SEVERE); assertFalse(now.map); assertTrue(now.message.contains("뜨거워서"))
    }

    @Test fun ignitionOffClosesMap() {
        connect(true); say("하이 조아 지도 보여줘"); s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 3); assertFalse(now.map)
        s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 4); assertFalse("다음 시동에는 꺼진 채로", now.map)
    }

    @Test fun brokenMapGoesBackToText() {
        connect(true); val a = Robolectric.buildActivity(HudActivity::class.java).setup()
        say("하이 조아 지도 보여줘"); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        s.mapFailed("지도를 열지 못했습니다"); assertFalse(now.map); assertTrue(now.message.contains("열지 못했습니다"))
        a.pause().stop().destroy()
    }

    private fun px(share: Float, bright: Int, base: Int = 0) = IntArray(14400) { val v = if (it < 14400 * share) bright else base; android.graphics.Color.rgb(v / 2, v, v / 3) }

    @Test fun blackPictureIsNoticed() {
        assertTrue(Look.of(px(0f, 0)).empty); assertTrue("한 가지 색으로만 칠해져도", Look.of(px(0f, 0, 60)).empty); assertTrue(Look.of(IntArray(0)).empty)
        val icon = Look.of(px(0.008f, 200)); assertTrue("내 차 그림만", icon.thin); assertFalse(icon.empty)
        assertFalse("도로가 나온 밤 지도", Look.of(px(0.1f, 90, 25)).thin)
    }

    @Test fun contrastFollowsThePicture() {
        fun out(l: Look, v: Int) = l.filter().let { v * it[0] + it[4] }
        val dark = Look.of(px(0.1f, 60, 25)); assertEquals(60, dark.high); assertEquals(25, dark.low)
        assertTrue("어두운 도로도 보이게", out(dark, 60) > 110); assertTrue("바탕은 검게", out(dark, 25) < 30)
        val light = Look.of(px(0.1f, 240, 25)); assertTrue(out(light, 240) in 200f..256f); assertTrue(out(light, 25) < 25)
        assertTrue("녹색 길", out(light, 255) > 220)
    }

    @Test fun carMarkSitsAtTheMapsCarSpot() {
        val w = 960; val h = 720; val v = Car(app).apply { measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)); layout(0, 0, w, h) }
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(HudView.LIME); v.draw(Canvas(b))
        assertEquals(android.graphics.Color.rgb(255, 230, 0), b.getPixel(w / 2, (h * MapPane.CAR_Y).toInt()))
        assertTrue("검은 테두리", (0 until w).any { b.getPixel(it, (h * MapPane.CAR_Y).toInt()) == android.graphics.Color.BLACK }); assertEquals("지도는 가리지 않음", HudView.LIME, b.getPixel(w / 2, h / 2))
        File("build/shots").mkdirs(); File("build/shots/car.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 가상 폰에서 나온 오류: 화면에 이미 올린 그림의 자리를 바꾸면 앱이 꺼졌음 */
    @Test fun placingShownViewsDoesNotCrash() {
        val act = Robolectric.buildActivity(android.app.Activity::class.java).setup().get(); val root = android.widget.FrameLayout(act); act.setContentView(root)
        fun lay(w: Int) { root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)); root.layout(0, 0, w, 720) }
        lay(1600); val pane = MapPane(act, root) {}; val car = Car(act)
        val place = MapPane::class.java.getDeclaredMethod("place", View::class.java, Boolean::class.java).apply { isAccessible = true }
        place.invoke(pane, car, true); root.addView(car); lay(1600); assertEquals(960, car.width); assertEquals(640f, car.translationX)
        lay(1500); place.invoke(pane, car, false); lay(1500); assertEquals(900, car.width); assertEquals(0f, car.translationX)
    }

    @Test fun routeIsThickGreen() {
        val pane = MapPane(Robolectric.buildActivity(android.app.Activity::class.java).get(), android.widget.FrameLayout(app)) {}
        val r = MapPane::class.java.getDeclaredMethod("road").apply { isAccessible = true }.invoke(pane) as com.kakaomobility.knsdk.map.knmapview.idl.KNMapRouteProperties
        val t = r.theme; assertEquals(HudView.LIME, t.lineColors.normal); assertEquals(HudView.LIME, t.lineColors.trafficJamHeavy); assertTrue(r.isVisible)
        // 카카오에서 -1은 "정하지 않음". v112~v115는 여기에 곱해 -1.6이 되었음
        assertTrue(t.lineWidth > 5f); assertTrue(t.strokeWidth > 0f)
        assertTrue(t.javaClass.methods.first { it.name.startsWith("isVisibleRoute") && it.parameterCount == 0 && it.returnType == Boolean::class.java }.invoke(t) as Boolean)
    }

    @Test fun mapSourceHidesTheRest() {
        assertEquals("http://a.example.com 80", MapPane.address("http://a.example.com/x?k=1", 80))
        assertEquals("none://a.example.com 443", MapPane.address("a.example.com", 443)); assertEquals("주소 없음", MapPane.address("", 0))
    }

    @Test fun crashWhileOpeningIsRemembered() { val p = Prefs(app); assertEquals(1, p.mapWay); p.mapTrying = true; assertTrue(Prefs(app).mapTrying); p.mapTrying = false; p.mapWay = 2; assertEquals(2, Prefs(app).mapWay) }

    @Test fun drawings() {
        val v = HudView(app).apply { measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)); layout(0, 0, 1600, 720) }
        val nav = Nav(true, "우회전", 90, 340, "유성대로", "오른쪽 방향", 520, 12_400, 1500, "신호·과속 단속", 60, 280)
        val long = Nav(true, "오른쪽 고속도로 출구", 45, 2300, "세종특별자치시 한누리대로", "왼쪽 방향", 1250, 133_000, 7900, "구간단속", 100, 4000, 97)
        val all = listOf(Screen(nav, 52, "듣는 중", map = true), Screen(long, 128, "듣는 중", map = true), Screen(speed = -1, ear = "듣는 중", map = true), Screen(nav, 52, "듣는 중", "지도를 켰습니다", map = true),
            Screen(nav, 52, "듣는 중", listening = true, map = true), Screen(speed = 0, ear = "듣는 중", map = true, goal = Goal("시험 극장", "시험시 1", 120, 90)))
        all.forEachIndexed { i, x ->
            v.show(x); val b = Bitmap.createBitmap(1600, 720, Bitmap.Config.ARGB_8888); b.eraseColor(android.graphics.Color.rgb(30, 50, 90)); v.draw(Canvas(b))
            assertEquals("지도 자리는 비어 있음", android.graphics.Color.rgb(30, 50, 90), b.getPixel(300, 200))
            File("build/shots").mkdirs(); File("build/shots/map_$i.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
