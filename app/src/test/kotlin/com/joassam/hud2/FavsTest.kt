package com.joassam.hud2

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 아래 이름과 주소는 시험용으로 지어낸 것 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FavsTest {
    private val c get() = RuntimeEnvironment.getApplication()
    private val l = Favs.parse("집=시험시 가길 1\n본가=시험시 나길 2\n하레하레 본점=시험시 다길 3 2층 (라동)\n종로 창고=시험시 마길 4")
    private fun p(asked: MutableList<String> = ArrayList(), address: (String) -> Boolean = { true }) = Places("k") { u ->
        val q = URLDecoder.decode(u.substringAfter("query=").substringBefore("&"), "UTF-8"); asked += q
        val addr = u.contains("/address.json")
        if (addr && !address(q)) 200 to """{"documents":[]}"""
        else 200 to """{"documents":[{"place_name":"${if (addr) "" else "카카오 $q"}","address_name":"$q","x":"127.3","y":"36.3"}]}"""
    }

    @Test fun oldListIsTakenOnceAndKept() {
        val old = c.getSharedPreferences("hud", Context.MODE_PRIVATE); val new = c.getSharedPreferences("hud2", Context.MODE_PRIVATE)
        val text = "집=시험시 옛길 1\n창고=시험시 옛길 2"
        old.edit().putString("favs", text).commit(); new.edit().putString("favorites", "집=시험시 새길 9").commit()
        assertEquals("집=시험시 새길 9\n창고=시험시 옛길 2", Prefs(c).favorites)
        assertEquals("예전 저장분은 그대로", text, old.getString("favs", ""))
        Prefs(c).favorites = ""
        assertEquals("지운 뒤 되살아나지 않음", "", Prefs(c).favorites)
    }

    @Test fun savedNameWins() {
        for ((said, name) in listOf("집" to "집", "집으로 가자" to "집", "본가" to "본가", "본가로 안내해 줘." to "본가", "하레하레 본점 가자" to "하레하레 본점", "종로창고" to "종로 창고"))
            assertEquals(said, name, Favs.exact(said, l)?.name)
        for (said in listOf("집현전", "맛집", "본가 설렁탕", "종로")) assertNull(said, Favs.exact(said, l))
    }

    @Test fun exactGoesStraightNearIsAsked() {
        val asked = ArrayList<String>()
        val (one, _) = DriveService.look(p(asked), "집", l[0], l, null, null)
        assertEquals("집", one!!.name); assertEquals("시험시 가길 1", one.address); assertEquals(listOf("시험시 가길 1"), asked)
        val (go, list) = DriveService.look(p(), "하레하래 본점", null, l, null, null)
        assertNull("비슷하기만 하면 바로 떠나지 않음", go); assertEquals("하레하레 본점", list[0].name); assertEquals(2, list.size)
    }

    @Test fun addressWithFloorIsFound() {
        assertEquals("하레하레 본점", Favs.place(p { it == "시험시 다길 3" }, l[2])!!.name)
        assertNull(Favs.place(p { false }, l[2]))
        // 주소로 못 찾으면 멋대로 떠나지 않고 고르게 함
        val (go, list) = DriveService.look(p { false }, "집", l[0], l, null, null)
        assertNull(go); assertTrue(list.isNotEmpty())
    }

    @Test fun excelIsRead() {
        val o = ByteArrayOutputStream()
        ZipOutputStream(o).use { z ->
            z.putNextEntry(ZipEntry("xl/sharedStrings.xml")); z.write("<sst><si><t>이름</t></si><si><t>주소</t></si><si><t>가게</t></si><si><t>시험시 바길 5</t></si></sst>".toByteArray())
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml")); z.write("""<sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row><row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2" t="s"><v>3</v></c></row></sheetData>""".toByteArray())
        }
        for (b in listOf(o.toByteArray(), "이름,주소\n가게,시험시 바길 5".toByteArray(charset("MS949")))) {
            val r = FavImport.parse(b, "")
            assertEquals(listOf("가게", "시험시 바길 5"), r.single().toList())
        }
    }

    /** 실제로 들은 말이 목적지로 바뀌는 길 전체: 부름 → 대답 */
    @Test fun spokenNameReachesSearch() {
        Prefs(c).apply { ignition = false; favorites = "집=시험시 가길 1\n본가=시험시 나길 2"; restKey = "" }
        val s = org.robolectric.Robolectric.buildService(DriveService::class.java).create().get()
        s.onStartCommand(android.content.Intent().setAction(DriveService.DRIVE), 0, 1)
        for (w in listOf("집", "본가")) { s.heard("하이 조아"); s.heard(w); assertTrue(w, DriveService.screen.message.contains("REST API 키")) ; s.heard("하이 조아") }
        for ((w, n) in listOf("본가" to "본가", "본가로 가자" to "본가", "집" to "집", "유성우체국 가자" to "유성우체국")) assertEquals(Cmd.Go(n), s.order(w))
        assertEquals(Cmd.Cancel, s.order("취소")); assertNull(s.order("집", strict = true))
        s.onStartCommand(android.content.Intent().setAction(DriveService.OFF), 0, 2)
    }
}
