package com.joassam.hud2

import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** 자주 가는 곳을 말로 등록하는 시험. 장소와 자리는 지어낸 것 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SaveTest {
    private lateinit var s: DriveService
    private val app get() = RuntimeEnvironment.getApplication()
    private val msg get() = DriveService.screen.message
    private val favs get() = Favs.parse(Prefs(app).favorites)
    private fun say(vararg w: String) = w.forEach { s.heard(it) }
    private val old = (1..22).joinToString("\n") { "시험 장소 $it=시험시 시험길 $it" }
    private fun place(acc: Float = 8f, age: Long = 0) = shadowOf(app.getSystemService(LocationManager::class.java)).simulateLocation(
        Location("gps").apply { latitude = 36.1; longitude = 127.2; accuracy = acc; time = System.currentTimeMillis() - age }).also { shadowOf(Looper.getMainLooper()).idle() }

    @Before fun on() {
        Prefs(app).ignition = false; Prefs(app).favorites = old
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(LocationManager::class.java)).setProviderEnabled("gps", true)
        s = Robolectric.buildService(DriveService::class.java).create().get()
        s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1)
    }
    @After fun off() { s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2) }

    @Test fun words() {
        for (w in listOf("여기 저장해", "여기를 등록해 줘", "이곳 저장", "현재 위치 저장해 줘")) assertEquals(w, Cmd.Save(Words.HERE), Words.command(w, strict = true))
        assertEquals(Cmd.Save(Words.HERE, "처갓집"), Words.command("여기를 처갓집으로 저장해", strict = true))
        for (w in listOf("자주 가는 곳 등록해 줘", "저장해", "자주 가는 곳 저장", "즐겨찾기에 추가해 줘")) assertEquals(w, Cmd.Save(""), Words.command(w, strict = true))
        assertEquals(Cmd.Save(Words.GOAL), Words.command("목적지 저장해 줘"))
        assertEquals(Cmd.Save("세종 CGV"), Words.command("세종 CGV 저장해 줘", strict = true))
        assertEquals(Cmd.Save("세종 시청"), Words.command("세종 시청을 자주 가는 곳에 등록해", strict = true))
        for (w in listOf("차량등록사업소", "저장고", "등록문화재")) assertEquals(w, Cmd.Go(w), Words.command("$w 가자"))
        for ((a, b) in listOf("처갓집으로 해 줘" to "처갓집", "처갓집이라고 해" to "처갓집", "처갓집이요" to "처갓집", "종로" to "종로", "우리 가게" to "우리 가게", "창고로 저장해 줘" to "창고")) assertEquals(b, Words.callName(a))
    }

    @Test fun hereIsSavedAfterYes() {
        place(); say("하이 조아", "여기 저장해"); assertTrue(msg, msg.contains("뭐라고 부를까요"))
        say("처갓집으로 해 줘"); assertTrue(msg, msg.contains("'처갓집'")); assertEquals("네 하기 전에는 저장하지 않음", 22, favs.size)
        say("네"); assertEquals(23, favs.size); assertEquals("먼저 있던 22곳은 그대로", old.lines(), Prefs(app).favorites.lines().take(22))
        assertTrue(msg.contains("저장했습니다")); assertFalse(DriveService.screen.listening)
        val p = Favs.place(Places("k") { throw AssertionError("인터넷 없이 찾아야 함") }, favs.last())!!
        assertEquals("처갓집", p.name); assertEquals(36.1, p.lat, 1e-5); assertEquals(127.2, p.lon, 1e-5)
    }

    @Test fun wrongNameIsCorrected() {
        place(); say("하이 조아 여기 저장해", "처가찜", "아니 처갓집"); assertTrue(msg, msg.contains("'처갓집'"))
        say("아니"); assertTrue(msg.contains("뭐라고 부를까요")); say("창고", "네"); assertEquals("창고", favs.last().name); assertEquals(23, favs.size)
    }

    @Test fun sameNameIsAskedAndCancelKeepsAll() {
        place(); say("하이 조아", "여기를 시험 장소 3으로 저장해"); assertTrue(msg, msg.contains("이미 있습니다")); say("취소"); assertEquals(old, Prefs(app).favorites)
        say("하이 조아", "여기 저장해"); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2)); assertEquals("말이 없으면 저장 안 함", old, Prefs(app).favorites); assertFalse(DriveService.screen.listening)
        say("하이 조아", "여기 저장해", "창고", "안내 종료", "하이 조아", "네"); assertEquals(old, Prefs(app).favorites)
    }

    @Test fun unsurePositionIsNotSaved() {
        say("하이 조아", "여기 저장해"); assertTrue(msg, msg.contains("위치를 정확히"))
        place(acc = 200f); say("하이 조아", "여기 저장해"); assertTrue(msg, msg.contains("위치를 정확히"))
        place(age = 300_000); say("하이 조아", "여기 저장해"); assertTrue(msg, msg.contains("위치를 정확히"))
    }

    @Test fun goalIsSaved() {
        say("하이 조아", "목적지 저장해"); assertTrue(msg.contains("목적지가 없습니다"))
        s.aim(Place("시험 극장", "시험시 극장길 5", 36.3, 127.3, 0)); say("하이 조아", "목적지 저장해", "그대로", "네"); assertEquals(Fav("시험 극장", "시험시 극장길 5"), favs.last())
    }

    @Test fun otherPlaceIsPickedThenNamed() {
        s.saveFrom(listOf("가", "나", "다").map { Place("시험 극장 $it", "시험시 $it", 36.0, 127.0, 9) })
        assertTrue(msg, msg.contains("몇 번을 저장")); assertEquals("몇 번을 저장할까요?", DriveService.screen.ask); say("2번"); assertTrue(msg, msg.contains("시험 극장 나")); say("극장", "네")
        assertEquals(Fav("극장", "시험시 나"), favs.last()); assertEquals(23, favs.size)
        s.saveFrom(listOf(Place("시험 극장 가", "시험시 가", 36.0, 127.0, 9))); say("아니"); assertTrue(msg, msg.contains("어디를 저장")); say("취소"); assertEquals(23, favs.size)
    }

    @Test fun settingsShowsNewList() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup(); Prefs(app).favorites = old + "\n창고=시험시 새길"
        a.pause().resume()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf()
        val v = all(a.get().findViewById(android.R.id.content))
        assertTrue(v.filterIsInstance<android.widget.EditText>().any { it.text.contains("창고=") })
        v.filterIsInstance<android.widget.Button>().first { it.text == "자주 가는 곳 저장" }.performClick(); assertEquals(23, favs.size)
    }

    /** 합성 목소리를 실제 음성 엔진에 넣어 적힌 글. saves2.tsv는 규칙을 만들 때 보지 않은 목소리와 빠르기 */
    @Test fun heardBySpeechEngine() {
        val want = mapOf("목적지" to Words.GOAL, "여기" to Words.HERE)
        for (f in listOf("saves.tsv", "saves2.tsv")) {
            val rows = javaClass.getResource("/$f")!!.readText().lines().filter { '\t' in it }.map { it.split('\t') }.filter { Regex("저장|등록").containsMatchIn(it[0]) }
            val by = rows.groupBy { it[0] }.mapValues { (k, v) ->
                val called = k.startsWith("하이 조아"); val p = k.removePrefix("하이 조아 ")
                val place = p.removePrefix("지금 ").replace(Regex("(를)? (저장|등록).*"), "")
                val ok = v.count { (_, h) -> val c = (if (called) Words.afterCall(h) else h)?.let { Words.command(it) }
                    c is Cmd.Save && (if (p.startsWith("자주")) c.where == "" else want[place]?.let { c.where == it } ?: (Words.similar(c.where, place) >= 0.7)) }
                ok to v.size }
            println("측정 저장 $f: ${by.values.sumOf { it.first }}/${by.values.sumOf { it.second }} $by")
            assertTrue(by.values.sumOf { it.first } > by.values.sumOf { it.second } * 0.55)
        }
    }

    @Test fun savingWordsDoNotEatOthers() {
        for (w in listOf("목적지 저장에", "목적지 저장이", "목적지 저장 해", "목적지 정해줘", "적지 저장", "목적지 저장장에", "지금 목적지 저장에")) assertEquals(w, Cmd.Save(Words.GOAL), Words.command(w, strict = true))
        for (w in listOf("여기 저장에", "여기 저장 장 해죠", "여기 장 해줘")) assertEquals(w, Cmd.Save(Words.HERE), Words.command(w, strict = true))
        assertEquals(Cmd.Save("세종 시청"), Words.command("세종 시청 저장에", strict = true))
        for (w in listOf("대전역", "세종시청", "복지관", "여기 어디야", "목적지 근처 주유소", "저장고", "차량등록사업소", "서울 추어탕", "목포", "북문", "도청에")) assertFalse(w, Words.command(w) is Cmd.Save)
        assertEquals("목적지 저장에", Words.afterCall("하이좋 목적지 저장에")); assertNull(Words.afterCall("하이조 뭐 하니"))
    }

    @Test fun commonNames() {
        for (w in listOf("저갓집", "저 같집", "처 같집", "처갓집")) assertEquals(w, "처갓집", Words.commonName(w))
        for (w in listOf("본가", "회사", "창고", "세종시청", "우체국", "우리 병원", "처제네")) assertEquals(w, Words.commonName(w))
    }

    @Test fun goalSavedWithMisheardWordsWhileGuiding() {
        s.aim(Place("시험 극장", "시험시 극장길 5", 36.3, 127.3, 0))
        s.heard("삼백 미터 앞 우회전 하이조아 목적지 저장에", Sound.GUIDE); assertTrue(msg, msg.contains("시험 극장, 뭐라고 부를까요"))
        say("극장", "네"); assertEquals(Fav("극장", "시험시 극장길 5"), favs.last())
        say("하이 조아", "목적지 저장에"); assertTrue(msg, msg.contains("시험 극장, 뭐라고")); say("취소")
        say("하이 조아", "저장에"); assertTrue(msg, msg.contains("어디를 저장")); say("목적지"); assertTrue(msg, msg.contains("시험 극장, 뭐라고")); say("취소")
        assertEquals(23, favs.size)
    }
}
