package com.joassam.hud2

import android.content.Intent
import android.os.Looper
import org.json.JSONObject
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

/** 말로 묻고 답하기. 제미나이 대답과 키는 시험용으로 지어낸 것 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AskTest {
    private lateinit var s: DriveService
    private val app get() = RuntimeEnvironment.getApplication()
    private val now get() = DriveService.screen
    private val sent = java.util.Collections.synchronizedList(ArrayList<String>())
    private fun say(vararg w: String) = w.forEach { s.heard(it) }
    private fun run(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun ok(t: String) = 200 to JSONObject("""{"candidates":[{"content":{"parts":[{"text":""}]}}]}""").apply { getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).put("text", t) }.toString()
    private fun ai(answer: (String) -> Pair<Int, String>) { Prefs(app).geminiKey = "시험키"; s.chat = Chat({ Prefs(app).geminiKey }) { m, _, b -> sent.add(b); answer(m) } }
    private fun settle() { for (i in 0 until 40) { Thread.sleep(10); run(20) } }

    @Before fun on() {
        Prefs(app).apply { ignition = false; geminiKey = ""; favorites = "시험집=시험시 비밀길 7" }
        s = Robolectric.buildService(DriveService::class.java).create().get(); s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1)
    }
    @After fun off() { s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2) }

    @Test fun heardBySpeechEngine() {
        val want = mapOf("버전 몇이야" to Ask.VERSION, "지금 버전이 어떻게 돼" to Ask.VERSION, "버전 알려줘" to Ask.VERSION, "업데이트 됐어" to Ask.UPDATE, "업데이트 할 거 있어" to Ask.UPDATE, "새 버전 나왔어" to Ask.UPDATE,
            "뭐가 바뀌었어" to Ask.NEWS, "뭐가 달라졌어" to Ask.NEWS, "지금 어디로 가고 있어" to Ask.GOAL, "목적지 어디야" to Ask.GOAL, "몇 시에 도착해" to Ask.ARRIVE, "지금 몇 시야" to Ask.CLOCK, "배터리 얼마나 남았어" to Ask.BATTERY,
            "다음에 어디서 돌아" to Ask.NEXT, "제한 속도 얼마야" to Ask.LIMIT, "앞에 단속 있어" to Ask.CAMERA, "지금 잘 되고 있어" to Ask.STATE, "뭐 할 수 있어" to Ask.WHAT)
        val rows = javaClass.getResource("/asks.tsv")!!.readText().lines().filter { '\t' in it }.map { it.split('\t') }
        var good = 0; var bad = 0
        rows.groupBy { it[0] }.forEach { (k, v) ->
            // "지금 어떻게 돼"는 상태 대답에 버전이 들어 있어 맞은 것으로 셈
            val r = v.map { Asks.of(it[1]) }; val g = r.count { it == want[k] || it == Ask.STATE && want[k] == Ask.VERSION }; val b = r.count { it != null } - g
            good += g; bad += b; println("측정 물음 $k: $g/${v.size} 다르게 $b")
        }
        println("측정 물음 합: $good/${rows.size} 다르게 $bad")
        assertTrue(good > rows.size * 0.6); assertTrue(bad <= rows.size * 0.02)
    }

    /** 2026-12-29 서브폰 v112의 실제 기록: "너 버전이 몇 버전이냐"를 장소로 찾음 */
    @Test fun realPhoneVersionQuestion() {
        say("아이 좋아", "너 버전이 몇 버전이냐"); assertTrue(now.message, now.message.contains("${BuildConfig.VERSION_CODE} 버전"))
        val rows = javaClass.getResource("/asks2.tsv")!!.readText().lines().filter { '\t' in it }.map { it.split('\t') }
        var good = 0; var bad = 0
        rows.groupBy { it[1] }.forEach { (k, v) ->
            val g = v.count { Asks.of(it[2])?.name == it[0] || it[0] == "VERSION" && Asks.of(it[2]) == Ask.STATE }; val b = v.filter { Asks.of(it[2]) != null }.size - g
            good += g; bad += b; println("측정 말투 $k: $g/${v.size} 다르게 $b, 장소로 ${v.count { Words.command(it[2]) is Cmd.Go }}")
        }
        println("측정 말투 합: $good/${rows.size} 다르게 $bad")
        assertTrue(good > rows.size * 0.6); assertTrue(bad <= rows.size * 0.02)
    }

    /** 실제 기록: 길게 한 말이 모두 목적지로 합쳐져 카카오 오류 400 */
    @Test fun longTalkIsNotSearched() {
        Prefs(app).restKey = "시험용"
        val long = "그러니까 내가 어제 말한 그 사람이 오늘 온다고 했는데 아직 연락이 없어서 기다리는 중이라고"
        say("하이 조아", long); run(1500)
        assertTrue(now.message, now.message.contains("짧게")); assertTrue(now.listening)
        assertFalse(Log2.text().contains("장소 찾기: 그러니까"))
        say("대전광역시 유성구 봉명동 대학로 99번길 12"); run(1500); assertTrue(now.message, now.message.contains("찾는 중") || now.message.contains("찾지 못"))
    }

    @Test fun talkHeardBySpeechEngine() {
        val rows = javaClass.getResource("/talks.tsv")!!.readText().lines().filter { '\t' in it }.map { it.split('\t') }
        val by = rows.groupBy { it[0] }.mapValues { (k, v) -> v.count { r ->
            if ("그만" in k) Asks.end(r[1]) else { val c = (if (k.startsWith("하이")) Words.afterCall(r[1]) else r[1])?.let { Words.command(it) }
                if ("버전 몇" in k) c == Cmd.Tell(Ask.VERSION) else if ("하자" in k) c == Cmd.Talk("") else c == Cmd.Tell(Ask.UPDATE) } } to v.size }
        println("측정 물음 이어서: $by"); assertTrue(by.values.sumOf { it.first } > rows.size * 0.5)
    }

    @Test fun liveThingsAreNotMadeUp() { ai { ok("맑습니다") }; for (w in listOf("오늘 날씨 어때", "기름 얼마나 남았는지 알려줘", "오늘 뉴스 알려줘")) { say("하이 조아", w); run(1500); settle(); assertTrue(now.message, "알 수 없습니다" in now.message) }; assertTrue(sent.isEmpty()) }

    @Test fun placesAndCommandsStay() {
        for (w in listOf("대전역", "스타벅스", "버전스 카페", "알아서 식당", "세종 CGV", "맛있어 식당", "업데이트 PC방", "대화역", "대화동 주민센터", "시청", "안녕동", "목적지", "하이마트", "하이마트 가자", "케냐 식당", "너구리 식당", "버드내", "몇 미리", "이니스프리")) assertTrue(w, Words.command(w) is Cmd.Go)
        for (w in listOf("대화역 가자", "맛집 찾아줘", "배고파 식당 안내해줘")) assertTrue(w, Words.command(w) is Cmd.Go)
        assertEquals(Cmd.Left, Words.command("얼마나 남았어")); assertEquals(Cmd.StopGuide, Words.command("안내 종료"))
        for (w in listOf("버전 몇이야", "뭐가 바뀌었어", "심심해", "왜 그래", "하이마트 가자", "하이닉스 가자")) assertNull(w, Words.afterCall(w))
    }

    @Test fun versionIsSpokenAndFollowUpNeedsNoCall() {
        say("하이 조아", "버전 몇이야"); assertTrue(now.message, now.message.contains("${BuildConfig.VERSION_CODE} 버전"))
        assertTrue("이어서 물을 수 있음", now.listening)
        say("뭐가 바뀌었어"); assertEquals(DriveService.NEWS, now.message)
        say("어제 그 사람 만났는데"); assertEquals("옆 사람 말에는 답하지 않음", DriveService.NEWS, now.message)
        run(60_000); assertFalse("말이 없으면 조용히 끝남", now.listening); assertFalse(now.message.contains("못 들었어요"))
        say("뭐가 바뀌었어"); assertEquals("", now.message)
    }

    @Test fun everyAskIsAnswered() {
        for (w in listOf("새 버전 나왔어", "지금 어디로 가고 있어", "몇 시에 도착해", "지금 몇 시야", "배터리 얼마나 남았어", "다음에 어디서 돌아", "제한 속도 얼마야", "앞에 단속 있어", "지금 잘 되고 있어", "뭐 할 수 있어")) {
            say("하이 조아", w); run(5200); println("대답 $w → ${now.message}")
            assertTrue(w, now.message.length > 5 && "null" !in now.message && "어디로 갈까요" !in now.message)
        }
    }

    @Test fun commandsWorkDuringFollowUp() { say("하이 조아", "버전 몇이야", "글씨 노란색"); assertEquals(1, now.color); say("하이 조아", "버전 몇이야", "그만"); assertFalse(now.listening) }

    @Test fun noKeyIsExplainedAndNothingIsSent() { s.chat = Chat({ "" }) { _, _, b -> sent.add(b); ok("x") }; say("하이 조아", "대화하자"); assertEquals(Chat.NO_KEY, now.message); assertTrue(sent.isEmpty()) }

    @Test fun talking() {
        ai { ok("**안녕하세요!** 😀 반갑습니다.") }
        say("하이 조아", "대화하자"); assertTrue(now.message.contains("말씀하세요"))
        say("나 오늘 좀 힘들었다"); settle(); assertEquals("안녕하세요! 반갑습니다.", now.message)
        say("그게 말이야 회사에서"); settle(); assertEquals(2, sent.size)
        assertEquals("앞말도 이어 보냄", 3, JSONObject(sent[1]).getJSONArray("contents").length())
        for (b in sent) { assertFalse("저장한 곳은 보내지 않음", b.contains("비밀길")); assertFalse("키는 본문에 없음", b.contains("시험키")) }
        assertFalse(Log2.text().contains("시험키"))
        say("소리 크게"); settle(); assertEquals("명령은 구글에 보내지 않음", 2, sent.size)
        say("하이 조아", "대화하자", "그만"); assertFalse(now.listening); say("혼잣말이다"); settle(); assertEquals(2, sent.size)
    }

    @Test fun lateAnswerDoesNotCoverNewCommand() {
        val gate = java.util.concurrent.CountDownLatch(1)
        ai { gate.await(); ok("늦은 대답입니다") }
        say("하이 조아", "하늘은 왜 파란지 설명해줘"); run(1500)
        say("하이 조아", "글씨 하늘색"); gate.countDown(); settle()
        assertFalse(now.message.contains("늦은")); assertEquals(2, now.color)
    }

    @Test fun guideVoiceComesFirst() {
        ai { ok("바다 이야기를 해 드리겠습니다") }
        s.guideVoice(true); say("하이 조아", "대화하자", "재미있는 말 좀"); settle(); assertFalse("안내 소리 중에는 기다림", now.message.contains("바다"))
        s.guideVoice(false); run(400); assertTrue(now.message, now.message.contains("바다"))
    }

    @Test fun errorsAreExplained() {
        for ((code, word) in listOf(429 to "무료 사용량", 400 to "키를", 403 to "키를", 503 to "대답하지", 404 to "대답하지")) {
            var n = 0; val r = Chat({ "k" }) { _, _, _ -> n++; code to """{"error":{"status":"X","message":"project 12345"}}""" }.ask("안녕"); assertFalse(r.ok); assertTrue(r.text, word in r.text); assertEquals(if (code in listOf(400, 403)) 1 else 2, n)
        }
        assertTrue(Chat({ "k" }) { _, _, _ -> throw java.io.IOException("x") }.ask("안녕").text.contains("인터넷")); assertFalse(Log2.text().contains("12345"))
        assertFalse(Chat({ "k" }) { _, _, _ -> 200 to "{}" }.ask("안녕").ok)
        assertTrue(Chat.answer(ok("가나다라 마바사. ".repeat(40)).second).let { it.length <= 140 && it.endsWith(".") })
    }

    @Test fun ignitionOffForgetsTalk() { ai { ok("네") }; say("하이 조아", "대화하자", "내 이야기 들어 봐"); settle(); s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 3); s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 4); say("하이 조아", "대화하자", "처음 하는 말"); settle(); assertEquals(1, JSONObject(sent.last()).getJSONArray("contents").length()) }
}
