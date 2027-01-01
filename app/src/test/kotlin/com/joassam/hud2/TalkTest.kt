package com.joassam.hud2

import android.content.Intent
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

/** 2026-12-27 실제 주행 기록(v105)에 적힌 그대로의 글자로 하는 대화 시험. 저장한 곳은 지어낸 것 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TalkTest {
    private lateinit var s: DriveService
    private val app get() = RuntimeEnvironment.getApplication()
    private val now get() = DriveService.screen
    private fun say(vararg w: String) = w.forEach { s.heard(it) }
    private fun rest(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private val places = listOf("가게", "나게", "다게").map { Place("시험 $it", "시험시", 36.0, 127.0, 100) }
    /** 장소를 찾으러 갔는지. 시험에는 카카오 키가 없어서 이 문구가 나옴 */
    private val searching get() = now.message.contains("REST API 키")

    @Before fun on() {
        Prefs(app).ignition = false; Prefs(app).favorites = "집=시험시 가길 1"
        s = Robolectric.buildService(DriveService::class.java).create().get()
        s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1)
    }
    @After fun off() { s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2) }

    @Test fun realCallsAreAnsweredAtOnce() {
        for (w in listOf("あ 좋아は", "아 좋아", "はい 좋아", "は 좋아", "아이 좋아", "하이 조아", "하이 좋", "하이 조아 하이 조아", "하이 조아야")) {
            say(w); assertTrue(w, now.listening); assertTrue(w, now.message.contains("어디로 갈까요")); say("취소"); assertFalse(now.listening)
        }
    }

    @Test fun ordinaryTalkIsNotACall() {
        for (w in listOf("하이조아 라고 불러도 한 5번 6번 불러야", "사이 좋아 보여요", "정말 좋아", "그래 좋아", "좋아요", "아 좋아 보인다", "가자", "집으로 가자", "아니 거기 말고")) {
            say(w); assertFalse(w, now.listening); assertFalse(w, searching); rest(7000)
        }
    }

    /** "하이"가 잘려 "좋아"만 적혀도 대답함. 그냥 한 말이었으면 더 묻지 않고 조용히 그만둠 */
    @Test fun halfHeardCall() {
        say("좋아"); assertTrue(now.listening); rest(12_000); assertFalse(now.listening); assertFalse(now.message.contains("못"))
        say("좋아", "집으로 가자"); assertTrue(searching); rest(30_000)
        say("하이"); assertFalse(now.listening); rest(1000); say("좋아요"); assertTrue(now.listening)
    }

    /** 실제 기록에서 아무 반응이 없던 대답들 */
    @Test fun unclearAnswersAreAskedAgain() {
        for (w in listOf("제", "뒤", "가자", "가자고", "응")) {
            say("하이 조아", w); rest(1500)
            assertTrue(w, now.listening); assertFalse(w, searching); assertTrue("$w: ${now.message}", now.message.contains("못")); say("취소")
        }
        say("하이 조아", "지"); rest(1500); assertTrue("비슷한 저장 이름이 있으면 찾아서 물어봄", searching)
    }

    @Test fun answersAreNotCut() {
        for (w in listOf("집", "집으로 가자", "집으로 가자고", "대전역 가자", "까요 집으로 가자")) { say("하이 조아"); say(w); assertTrue(w, searching); rest(30_000) }
        say("하이 조아", "성심당"); assertFalse("뒷말을 기다림", searching); rest(500); say("본점 가자"); assertTrue(searching)
        assertTrue(Log2.text().contains("들음: 본점 가자"))
        rest(30_000); say("하이 조아", "하나로마트"); rest(1000); assertTrue("끝맺는 말이 없어도 1초 뒤 찾음", searching)
    }

    @Test fun silenceIsToldThenGivesUp() {
        say("하이 조아"); rest(11_000); assertTrue(now.message, now.message.contains("못 들었어요")); assertTrue(now.listening)
        rest(14_000); assertTrue(now.listening); rest(14_000); assertFalse(now.listening)
        say("대전역 가자"); assertFalse("그만둔 뒤 딴말에 움직이지 않음", searching)
    }

    @Test fun corrections() {
        s.offer(places, 0); say("아니 거기 말고"); assertTrue(now.list.isEmpty()); assertTrue(now.listening); assertTrue(now.message.contains("그럼 어디로"))
        s.offer(places.take(1), 0); say("아니"); assertTrue(now.listening)
        s.offer(places, 0); say("아니 거기 말고 대전역 가자"); assertTrue(searching)
        s.offer(places, 0); say("1번"); assertTrue(now.message.startsWith("시험 가게")); say("아니야 거기 말고"); assertTrue("떠난 직후엔 부르지 않아도 고침", now.listening)
        say("취소"); s.offer(places, 0); say("1번"); rest(13_000); android.os.SystemClock.setCurrentTimeMillis(System.currentTimeMillis())
        s.offer(places, 0); say("음 글쎄 뭐더라"); assertEquals("못 알아들으면 목록을 두고 다시 물음", 3, now.list.size); assertTrue(now.message.contains("몇 번"))
    }

    @Test fun ownVoiceIsNotTakenAsAnswer() {
        s.offer(places, 0)
        s.heard("일번 시험 가게 이번 시험", Sound.APP); s.heard("1번, 시험 가게. 2번 시험 나게", Sound.APP); s.maybeCutIn("1번 시험 가게 2번")
        assertEquals(3, now.list.size)
        s.heard("1번 시험 가게 두 번째", Sound.APP); assertTrue(now.message.startsWith("시험 나게"))
        rest(30_000); say("하이 조아"); s.heard("네", Sound.APP); assertTrue(now.listening); assertFalse(now.message.contains("못"))
        s.heard("네 집으로 가자", Sound.APP); assertTrue(searching)
    }

    @Test fun calledOverGuideVoice() {
        s.heard("잠시 후 우회전입니다서 목적지 부분입니다", Sound.GUIDE); assertFalse(now.listening)
        s.heard("잠시 후 우회전입니다 하이 조아", Sound.GUIDE); assertTrue(now.listening); say("취소")
        s.heard("잠시 후 우회전입니다 하이 조아 집으로 가자", Sound.GUIDE); assertTrue(searching)
    }

    @Test fun echo() {
        assertEquals("집으로 가자", Words.withoutEcho("네 어디 로 갈까요 집으로 가자", "네, 어디로 갈까요?"))
        assertEquals("", Words.withoutEcho("네 어디로 갈까", "네, 어디로 갈까요?"))
        assertEquals("대전역 가자", Words.withoutEcho("대전역 가자", "네, 어디로 갈까요?"))
        assertEquals("요리집 가자", Words.withoutTail("요리집 가자", "어디로 갈까요?"))
        assertEquals("집으로 가자", Words.withoutTail("요 집으로 가자", "어디로 갈까요?"))
    }

    /** 합성 목소리 750개를 실제 엔진이 받아 적은 글자. 부름은 놓치지 않고, 흔한 말에는 덜 반응하는지 */
    @Test fun measured() {
        val l = javaClass.getResourceAsStream("/calls.tsv")!!.bufferedReader().readLines().map { it.split("\t") }
        for (n in listOf("조용", "소음")) {
            val c = l.filter { it[1] == n && it[0] == "부름" }; val o = l.filter { it[1] == n && it[0] == "아님" }
            val one = c.count { Words.afterCall(it[3]) != null }; val two = c.count { Words.afterCall(it[3]) != null || Words.half(it[3]) }
            val bad = o.filter { Words.afterCall(it[3]) != null }
            println("측정 $n: 한 번에 $one/${c.size}, 두 번까지 $two/${c.size}, 엉뚱 ${bad.size}/${o.size} ${bad.groupingBy { it[2] }.eachCount()}")
            assertTrue(one >= c.size * 7 / 10); assertTrue(two >= one)
            assertTrue("긴 말에는 반응하지 않음", bad.count { !it[2].contains("좋아") || it[2].length > 6 } <= 3)
        }
    }

    /** 대답을 기다리는 동안에도 가까운 회전·단속 소리는 나옴. 멀리서 미리 하는 말과 급하지 않은 말만 막음 */
    @Test fun urgentGuideIsNeverMuted() {
        for (c in listOf("Turn", "Safety", "SchoolZone", "Alert", "DetailDir")) for (d in listOf("None", "Middle", "Near", "AtPos")) assertTrue("$c $d", Urgent.of("KNVoiceCode_$c", "KNVoiceDist_$d"))
        for (c in listOf("Turn", "Safety")) assertFalse(Urgent.of("KNVoiceCode_$c", "KNVoiceDist_Far"))
        for (c in listOf("StartGuide", "RouteChanged", "GPSConnected", "MultiRoute", "EndGuide")) assertFalse(c, Urgent.of("KNVoiceCode_$c", "KNVoiceDist_None"))
        val names = com.kakaomobility.knsdk.guidance.knguidance.voiceguide.KNVoiceCode.values().map { it.name.substringAfter('_') }
        assertTrue("카카오의 실제 이름과 같은지: $names", listOf("Turn", "DetailDir", "Hipass", "Safety", "SchoolZone", "Alert", "Alram", "BusLaneGuide").all { it in names })
        assertTrue(com.kakaomobility.knsdk.guidance.knguidance.voiceguide.KNVoiceDist.values().any { it.name == "KNVoiceDist_Far" })
    }

    /** 묻는 중에 안내가 끼어들면: 안내가 끝난 뒤 처음부터 다시 기다리고, 그동안 "못 들었어요"라고 하지 않음 */
    @Test fun guideDuringAQuestionRestartsTheWait() {
        val loop = shadowOf(Looper.getMainLooper()); loop.idle()
        say("하이 조아"); rest(7000); s.guideVoice(true); rest(5000)
        assertTrue(now.listening); assertFalse(now.message, now.message.contains("못"))
        s.guideVoice(false); rest(7000); assertTrue(now.listening); assertFalse(now.message, now.message.contains("못"))
        say("집으로 가자"); assertTrue(searching)
        // 안내가 끝났다는 알림이 안 와도 끝없이 기다리지 않음
        say("하이 조아"); s.guideVoice(true); rest(60_000); assertFalse(now.listening); s.guideVoice(false); assertFalse(now.listening)
    }

    /** 들를 곳을 찾다 말고 새 목적지를 말하면 새 목적지가 됨. 목적지가 없을 때 "들렀다 가자"는 그냥 목적지 */
    @Test fun viaAndRoadTalk() {
        val stop = s.javaClass.getDeclaredField("stopping").apply { isAccessible = true }; val late = s.javaClass.getDeclaredField("later").apply { isAccessible = true }
        say("하이 조아", "주유소 들렀다 가자"); assertTrue(searching); assertFalse(stop.getBoolean(s))
        say("하이 조아", "무료 도로로 가자"); assertTrue(now.message, now.message.contains("무료 도로로 안내"))
        say("하이 조아", "고속도로로 가자"); assertTrue(now.message, now.message.contains("고속도로로 안내"))
        s.aim(places[0]); s.find("시험", via = true); assertTrue(stop.getBoolean(s)); say("하이 조아"); assertFalse(stop.getBoolean(s))
        s.offer(places, 0); say("2번"); assertEquals("시험 나게", (late.get(s) as Place).name)
    }
}
