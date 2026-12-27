package com.joassam.hud2

import org.junit.Assert.*
import org.junit.Test
import java.net.URLDecoder

class PlacesTest {
    private fun doc(n: String, a: String, d: Int) = """{"place_name":"$n","address_name":"$a","road_address_name":"$a","x":"127.3","y":"36.3","distance":"$d"}"""
    private fun body(vararg d: String) = 200 to """{"documents":[${d.joinToString(",")}]}"""

    @Test fun misheardIsFound() {
        val asked = ArrayList<String>()
        val p = Places("k") { u ->
            val q = URLDecoder.decode(u.substringAfter("query=").substringBefore("&"), "UTF-8"); asked += q
            when (q) {
                "유성구 우체국" -> body(doc("대전유성우체국", "대전 유성구 봉명동 1", 3000), doc("봉명동우체국", "대전 유성구 봉명동 2", 900))
                else -> body()
            }
        }
        val l = p.find("유성구 복명동 우체국", 36.3, 127.3)
        assertEquals("봉명동우체국", l.first().name); assertTrue(asked.contains("유성구 우체국"))
    }

    @Test fun exactGoesStraightButTwoAreAsked() {
        val a = Place("대전역", "a", 1.0, 1.0, 10); val b = Place("대전역 주차장", "b", 1.0, 1.0, 5)
        assertEquals(a, Places.sure("대전역", listOf(b, a))); assertEquals(a, Places.rank("대전역", listOf(b, a)).first())
        assertNull(Places.sure("스타벅스", listOf(a.copy(name = "스타벅스"), b.copy(name = "스타벅스"))))
    }

    @Test fun errorsAreExplained() {
        for ((c, w) in listOf(401 to "키가 맞지", 403 to "사용 설정", 429 to "횟수")) {
            val e = assertThrows(PlaceError::class.java) { Places("SECRET") { c to """{"message":"m"}""" }.find("x", null, null) }
            assertTrue(e.message!!.contains(w)); assertFalse(e.message!!.contains("SECRET"))
        }
    }
}
