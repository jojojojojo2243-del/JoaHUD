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

    /** 들를 곳과 길 종류. 합성 목소리 10개를 앱과 같은 음성 엔진에 넣어 적힌 글 (roads.tsv) */
    @Test fun viaAndRoads() {
        val n = HashMap<String, IntArray>()
        for (l in javaClass.getResource("/roads.tsv")!!.readText().lines().filter { it.isNotBlank() }) {
            val (k, said, got) = l.split("\t"); if (k == "RESUME") continue
            val c = Words.command(got, strict = true); val ok = if (k == "VIA") c is Cmd.Via else c == Cmd.Road(Kind.valueOf(k))
            val a = n.getOrPut(said) { IntArray(2) }; a[1]++; if (ok) a[0]++
            org.junit.Assert.assertFalse("$got → 다른 길 종류로 들음", c is Cmd.Road && !ok)
        }
        n.forEach { (k, v) -> println("$k: ${v[0]}/${v[1]}") }
        org.junit.Assert.assertTrue("전체 ${n.values.sumOf { it[0] }}/${n.values.sumOf { it[1] }}", n.values.sumOf { it[0] } >= 210)
        org.junit.Assert.assertEquals(Cmd.Via("대전역"), Words.command("가는 길에 대전역 들렀다 가자", true)); org.junit.Assert.assertEquals(Cmd.Via("시험 주유소"), Words.command("시험 주유소 들러", true))
        // 예전에 알아듣던 말이 들를 곳이나 길 종류로 바뀌지 않음
        for (f in listOf("asks", "asks2", "calls", "maps", "names", "saves", "saves2", "talks", "heard")) for (l in javaClass.getResource("/$f.tsv")!!.readText().lines().filter { it.isNotBlank() }) for (w in l.split("\t"))
            Words.command(w).let { org.junit.Assert.assertFalse("$f: $w → $it", it is Cmd.Via || it is Cmd.Road) }
        org.junit.Assert.assertEquals(Cmd.Go("고속도로휴게소"), Words.command("고속도로휴게소 가자")); org.junit.Assert.assertEquals(Cmd.Go("국도식당"), Words.command("국도식당 가자"))
    }

    @Test fun namesEndingInRo() {
        for ((a, b) in listOf("종로 가자" to "종로", "종로로 가자" to "종로", "세종로 가자" to "세종로", "테헤란로 안내해 줘" to "테헤란로", "시청으로 가자" to "시청", "본가로 가자" to "본가", "집으로 가자" to "집", "서울로 가자" to "서울", "대전역 가자" to "대전역", "하레하레 본점으로 가줘" to "하레하레 본점"))
            org.junit.Assert.assertEquals(a, Cmd.Go(b), Words.command(a, strict = true))
    }

    /** 부름에 바로 이어 한 말 (calls2.tsv, 목소리 10개 × 조용·소음). 바로 함 / 되물음 / 반응 없음 */
    @Test fun calledInOneBreath() {
        val n = java.util.TreeMap<String, IntArray>()
        for (l in javaClass.getResource("/calls2.tsv")!!.readText().lines().filter { it.isNotBlank() }) {
            val (k, said, got) = l.split("\t"); val c = Words.afterCall(got)
            if (k == "N") { org.junit.Assert.assertTrue("부르지 않았는데 명령으로 들음: $got → $c", c.isNullOrEmpty()); continue }
            if (k == "X") continue
            n.getOrPut(k) { IntArray(3) }[if (c == null) 2 else if (c == "") 1 else if (Words.command(c) == Words.command(said.substringAfter(", "))) 0 else 1]++
            if (c == null) println("반응 없음: $got")
        }
        n.forEach { (k, v) -> println("한번에 $k: 바로 ${v[0]}, 되물음·다르게 ${v[1]}, 반응 없음 ${v[2]}") }
    }
}
