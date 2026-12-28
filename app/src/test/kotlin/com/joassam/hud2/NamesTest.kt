package com.joassam.hud2

import org.junit.Assert.*
import org.junit.Test

class NamesTest {
    private fun tries(s: String) = Names.tries(s).map { it.first }

    @Test fun cgv() {
        for (s in listOf("세종 씨집브이", "세종 시집의", "세종 씨집의", "세종 시집", "세종 시즈브이", "세종 씨지브이")) assertTrue("$s: ${tries(s)}", "세종 CGV" in tries(s))
        assertEquals("소리가 똑같으면 바로 바꿈", listOf("세종 CGV"), tries("세종 씨지브이"))
        assertEquals("들은 말도 늘 함께 찾음", "세종 시집의", tries("세종 시집의")[0])
        // "에"는 "가자" 앞 조사로 떨어져 나가도 찾음
        val c = Words.command("세종 시집에 가자") as Cmd.Go; assertTrue("세종 CGV" in tries(c.place))
    }

    @Test fun otherNamesAreLeftAlone() {
        for (s in listOf("대전역", "성심당 본점", "유성온천역", "봉명동 우체국", "한밭수목원", "본가", "둔산동 갈마치", "세종호수공원", "조치원역", "반석동 치과", "시청", "교보문고", "은행동", "대전 시민 천문대"))
            assertEquals(s, listOf(s), tries(s))
    }

    /** 지도에 "시집의"로는 없고 "CGV"로는 있을 때, 목록 맨 위에 나오는지 */
    @Test fun foundOnMap() {
        val p = Places("k") { u ->
            val q = java.net.URLDecoder.decode(u.substringAfter("query=").substringBefore("&"), "UTF-8")
            200 to if ("CGV" in q && "keyword" in u) """{"documents":[{"place_name":"CGV 세종","address_name":"시험시 1","x":"127.2","y":"36.4"}]}"""
                else if ("시집" in q && "keyword" in u) """{"documents":[{"place_name":"시집가는날","address_name":"시험시 2","x":"127.2","y":"36.4"}]}""" else """{"documents":[]}"""
        }
        for (s in listOf("세종 시집의", "세종 씨집브이", "세종 씨지브이")) assertEquals(s, "CGV 세종", p.find(s, null, null)[0].name)
    }

    @Test fun measured() {
        val l = javaClass.getResourceAsStream("/names.tsv")!!.bufferedReader().readLines().map { it.split("\t") }
        fun ok(want: String, q: String) = Words.flat(q).contains(Words.flat(want), true)
        var before = 0; var after = 0; val byName = LinkedHashMap<String, IntArray>()
        for (x in l) {
            val said = (Words.command(x[2]) as? Cmd.Go)?.place ?: x[2]; val want = x[1].removeSuffix(" 가자")
            val b = ok(want, said); val a = b || Names.tries(said).any { ok(want, it.first) }
            if (b) before++; if (a) after++
            byName.getOrPut(x[1]) { IntArray(3) }.let { it[0]++; if (b) it[1]++; if (a) it[2]++ }
        }
        println("측정 이름: 고치기 전 $before/${l.size}, 고친 뒤 $after/${l.size} ${byName.map { "${it.key} ${it.value[1]}→${it.value[2]}/${it.value[0]}" }}")
        assertTrue(after > before)
    }
}
