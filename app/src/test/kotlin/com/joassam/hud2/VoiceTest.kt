package com.joassam.hud2

import android.content.Intent
import android.location.Location
import android.media.AudioManager
import android.os.Looper
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** 운전 중 조작을 만지지 않고 말로만 하는 시험. 장소는 지어낸 것 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w800dp-h360dp-land-xhdpi")
class VoiceTest {
    private lateinit var s: DriveService
    private val app get() = RuntimeEnvironment.getApplication()
    private val now get() = DriveService.screen
    private fun say(vararg w: String) = w.forEach { s.heard(it) }
    private fun order(w: String) = say("하이 조아", w)
    private val places = (1..5).map { Place("시험 ${"가나다라마"[it - 1]}게", "시험시 $it", 36.0, 127.0, it * 100) }

    @Before fun on() {
        Prefs(app).ignition = false
        s = Robolectric.buildService(DriveService::class.java).create().get()
        s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1)
    }
    @After fun off() { s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2) }

    @Test fun words() {
        val t = mapOf(
            Cmd.Louder to "소리 크게|소리 좀 키워 줘|음성 크기 올려 줘|목소리 크게 해줘|안내 소리 키워|볼륨 올려", Cmd.Quieter to "소리 작게|음량 줄여 줘|음성 크기 낮춰", Cmd.Loudest to "소리 최대로|소리 제일 크게|볼륨 최대",
            Cmd.Bigger to "글씨 크게|글자 키워 줘|글씨 좀 더 크게 해줘|화면 글씨 크게", Cmd.Smaller to "글씨 작게|글자 크기 줄여 줘", Cmd.Biggest to "글씨 최대로|글씨 제일 크게", Cmd.NormalSize to "글씨 보통으로|글씨 원래대로",
            Cmd.Brighter to "화면 밝게|더 밝게|밝기 올려 줘|화면 밝기 높여", Cmd.Darker to "화면 어둡게|밝기 낮춰 줘|어둡게 해줘", Cmd.Brightest to "밝기 최대|화면 최대 밝기로|화면 제일 밝게|화면 밝기 최대로",
            Cmd.Flip to "좌우 뒤집기|화면 뒤집어 줘|좌우 반전", Cmd.AllOff to "모두 꺼|다 꺼 줘|화면 꺼|앱 종료", Cmd.Left to "얼마나 남았어|몇 분 남았어|남은 거리|도착 시간 알려 줘",
            Cmd.Color(0) to "글씨 초록색|글씨 색 초록으로 바꿔 줘|글자 색깔을 초록색으로", Cmd.Color(1) to "글씨 노란색으로 해줘|글씨 노랑", Cmd.Color(2) to "글씨 하늘색|글씨 색 파란색으로", Cmd.Color(3) to "글씨 하얀색으로|글씨 흰색", Cmd.Color(-1) to "글씨 색 바꿔 줘|색깔 바꿔",
            Cmd.Help to "도움말|명령어 알려 줘", Cmd.Reread to "다시 읽어 줘", Cmd.Again to "다시", Cmd.More to "다음|더 보여 줘|여기 없어", Cmd.Cancel to "취소|아니요", Cmd.StopGuide to "안내 종료|안내 꺼 줘")
        for ((c, l) in t) for (w in l.split("|")) { assertEquals(w, c, Words.command(w, strict = true)); assertEquals("하이 조아 $w", w, Words.afterCall("하이 조아 $w")) }
        for (w in listOf("화면세탁소", "다음 카페", "소리공방", "밝은안과", "다이소", "글씨 학원", "모두의 주차장", "도착역", "전부 식당", "초록마을", "노란우산", "하얀치과", "하늘공원")) assertEquals(w, Cmd.Go(w), Words.command("$w 가자"))
    }

    @Test fun looks() {
        val act = Robolectric.buildActivity(HudActivity::class.java).setup().get()
        fun light() = act.window.attributes.screenBrightness
        assertEquals("처음부터 최대 밝기", 1f, light())
        order("화면 어둡게"); assertTrue(light() < 1f); repeat(5) { order("화면 어둡게") }; assertTrue("완전히 꺼지지는 않음", light() > 0f)
        order("밝기 최대"); assertEquals(1f, light())
        order("화면 어둡게"); s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2); s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 3)
        assertEquals("다음 시동에는 다시 최대", 1f, now.bright)
        order("글씨 크게"); assertEquals(2, now.size); assertEquals("다음에도 남음", 2, Prefs(app).size)
        assertEquals("처음엔 초록", 0, now.color); order("글씨 노란색"); assertEquals(1, now.color)
        s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 4); s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 5)
        assertEquals("다음 시동에도 고른 색", 1, now.color); repeat(3) { order("글씨 색 바꿔 줘") }; assertEquals("돌아가며 바뀜", 0, now.color)
        val was = Prefs(app).mirror
        val again = Robolectric.buildActivity(HudActivity::class.java).setup().get()
        order("좌우 뒤집기"); assertEquals(!was, Prefs(app).mirror); assertEquals(if (was) 1f else -1f, again.view.scaleX)
    }

    @Test fun sound() {
        val a = app.getSystemService(AudioManager::class.java); val m = AudioManager.STREAM_MUSIC
        a.setStreamVolume(m, 5, 0); order("소리 크게"); assertTrue(a.getStreamVolume(m) > 5)
        order("소리 최대로"); assertEquals(a.getStreamMaxVolume(m), a.getStreamVolume(m))
        repeat(20) { order("소리 작게") }; assertTrue("안내가 아주 안 들리게 되지는 않음", a.getStreamVolume(m) > 0)
    }

    @Test fun choosing() {
        s.offer(places, 0); assertEquals(places.take(3), now.list)
        say("다음"); assertEquals(places.drop(3), now.list)
        say("삼번"); assertEquals("없는 번호는 다시 물음", 2, now.list.size)
        say("2번"); assertTrue(now.message.startsWith(places[4].name)); assertTrue(now.list.isEmpty())
        s.offer(places, 0); say("시험 다게로 가자"); assertTrue(now.message.startsWith(places[2].name))
        s.offer(places.take(1), 0); say("네"); assertTrue(now.message.startsWith(places[0].name))
        s.offer(places.take(1), 0); say("다시"); assertTrue(now.message.contains("어디로")); assertTrue(now.listening)
        s.offer(places, 0); say("오늘 날씨가 좋다"); assertEquals("딴말에는 그대로", 3, now.list.size)
        say("취소"); assertTrue(now.list.isEmpty())
    }

    @Test fun allOffIsAskedFirst() {
        order("모두 꺼"); assertTrue(DriveService.driving); say("아니요"); assertTrue(DriveService.driving)
        order("모두 꺼"); say("네"); assertFalse(DriveService.driving)
    }

    @Test fun nothingLeftListeningAfterTimeout() {
        order("모두 꺼"); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60)); say("네"); assertTrue(DriveService.driving)
    }

    /** 운전 중 "지금 업데이트": 옛 문구만 남지 않고 새로 확인하며, 언제 설치하는지 알려 줌 */
    @Test fun updateWhileDrivingIsExplained() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf()
        val t = all(a.findViewById(android.R.id.content)).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        assertTrue(t.any { it.contains("지금 버전") && it.contains("시동을 끄거나") })
    }
}
