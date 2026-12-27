package com.joassam.hud2

import org.junit.Assert.*
import org.junit.Test

class WordsTest {
    @Test fun call() {
        for (s in listOf("하이 좋아", "하이조아", "아이 좋아.", "이 좋아", "하이 좋아아")) assertEquals(s, "", Words.afterCall(s))
        for (s in listOf("사이 좋아 보여요", "이 조화 예쁘다", "이 좋아 예쁘다", "아이가 좋아하는 거 사줘", "아이 좋아 보여", "정말 좋아", "하이패스 차로로 가세요", "나는 이 노래가 정말 좋아", "좋아요 그렇게 해요"))
            assertNull(s, Words.afterCall(s))
        assertEquals("대전역 가자", Words.afterCall("하이 좋아 대전역 가자"))
        assertEquals("아주대병원 가자", Words.afterCall("하이 조아 아주대병원 가자"))
        assertEquals("소리 크게", Words.afterCall("카이좋아 소리 크게"))
    }

    @Test fun commands() {
        assertEquals(Cmd.Go("대전역"), Words.command("대전역 가자."))
        assertEquals(Cmd.Go("대전역"), Words.command("대전역하자"))
        assertEquals(Cmd.Go("유성 온천역"), Words.command("유성 온천역으로 안내해 줘"))
        assertEquals(Cmd.Go("충남대학교 병원"), Words.command("충남대학교 병원"))
        assertEquals(Cmd.StopGuide, Words.command("안내 종료"))
        assertEquals(Cmd.StopGuide, Words.command("길 안내 그만해"))
        assertEquals(Cmd.Cancel, Words.command("취소해 줘"))
        assertEquals(Cmd.Louder, Words.command("소리 크게"))
        assertNull(Words.command("오늘 날씨가 참 좋다", strict = true))
        assertEquals(1, Words.pick("1번")); assertEquals(2, Words.pick("이번으로 가자")); assertEquals(3, Words.pick("세 번째")); assertNull(Words.pick("대전역"))
    }

    @Test fun similar() = assertTrue(Words.similar("복명동", "봉명동") > 0.85 && Words.similar("복명동", "대전역") < 0.5)

    /** 합성 목소리를 실제 엔진이 받아 적은 글자로 잰 값을 찍음 */
    @Test fun recorded() {
        val l = javaClass.getResourceAsStream("/heard.tsv")!!.bufferedReader().readLines().map { it.split("\t") }
        for (snr in listOf("99", "5", "0")) {
            val e = l.filter { it[0] == "E" && it[1] == snr }; val s = l.filter { it[0] == "S" && it[1] == snr }
            val used = HashSet<List<String>>(); var call = 0; var cn = 0; var full = 0; var fn = 0
            for (x in e.filter { it[3] != "엉뚱" }) {
                val near = s.filter { it[2] == x[2] && it[3].toDouble() > x[5].toDouble() + 0.4 && it[3].toDouble() < x[6].toDouble() + 3 && Words.afterCall(it[4]) != null }
                used += near
                if (x[3] == "부름") { cn++; if (near.isNotEmpty()) call++ } else { fn++; if (near.any { Words.afterCall(it[4])!!.isNotEmpty() }) full++ }
            }
            val bad = s.filter { it !in used && Words.afterCall(it[4]) != null }.map { it[4] }
            println("측정 소음 $snr: 부름 $call/$cn, 이어말하기 끝까지 $full/$fn, 엉뚱 ${bad.size} $bad")
        }
    }
}
