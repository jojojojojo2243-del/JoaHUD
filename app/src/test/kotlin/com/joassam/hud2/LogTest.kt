package com.joassam.hud2

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Intent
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
import java.io.File

/** 기록이 앱이 죽어도 남는지, 그 파일에 남기면 안 되는 것이 없는지. 이름과 키는 모두 지어낸 것 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val f get() = File(app.filesDir, "시험기록.txt")
    private val key = "abcd1234efgh5678ijkl9012mnop3456"
    @Before fun on() { f.delete(); Log2.open(f) { listOf(key, "짧은키1") } }
    @After fun off() { f.delete(); Log2.open(File(app.filesDir, "log.txt")) { emptyList() } }

    @Test fun staysAfterTheAppDies() {
        Log2.add("운전 시작"); Log2.add("두 줄\n오류")
        assertEquals(listOf("운전 시작", "두 줄 오류"), f.readLines().map { it.substringAfter("  ") })
        val g = File(app.filesDir, "옛기록.txt").apply { writeText("12-31 10:00:00  지난 운전\n") }
        Log2.open(g) { emptyList() } // 앱이 다시 켜진 것과 같음
        assertTrue(Log2.text().contains("지난 운전")); g.delete()
    }

    @Test fun fileStaysSmall() {
        f.writeText((1..30_000).joinToString("") { "12-31 10:00:00  줄 $it\n" })
        Log2.open(f) { emptyList() }
        val l = f.readLines(); assertTrue("${l.size}", l.size in 1000..1700); assertTrue(l.any { it.endsWith("줄 30000") })
    }

    @Test fun noKeysOrPlacesInTheFile() {
        Log2.add("오류 $key https://dapi.example.com/v2/search?query=시험가게&x=127.38412&y=36.35111")
        Log2.add("자리 36.35111, 127.38412 짧은키1")
        val t = f.readText()
        for (w in listOf(key, "시험가게", "36.351", "127.384", "짧은키1")) assertFalse(w, t.contains(w))
        assertTrue(t.contains("https://dapi.example.com/…"))
        assertEquals("v116 (빛 12000), 0.35초", Log2.clean("v116 (빛 12000), 0.35초"))
    }

    /** 운전하며 나눈 말, 저장한 곳의 이름과 주소가 파일에 안 들어가는지 */
    @Test fun talkAndPlacesAreNotWritten() {
        Prefs(app).ignition = false; Prefs(app).favorites = "시험본가=시험시 비밀길 77"
        val s = Robolectric.buildService(DriveService::class.java).create().get()
        s.onStartCommand(Intent().setAction(DriveService.DRIVE), 0, 1)
        listOf("하이 조아", "시험본가 가자", "하이 조아 비밀 이야기 가자", "그냥 혼잣말").forEach { s.heard(it) }
        s.aim(Place("시험본가", "시험시 비밀길 77", 36.35111, 127.38412, 0)); s.arrived()
        s.offer(listOf(Place("시험 둘째집", "시험시 옆길 3", 36.1, 127.1, 1), Place("시험 셋째집", "시험시 옆길 4", 36.1, 127.1, 1)), 0)
        s.maybeCutIn("하이 조아 시험본가 가자"); Thread.sleep(300); shadowOf(android.os.Looper.getMainLooper()).idle()
        s.onStartCommand(Intent().setAction(DriveService.OFF), 0, 2)
        val t = f.readText(); 
        assertTrue(t.contains("운전 시작")); assertTrue(t.contains("→ 부름"))
        for (w in listOf("본가", "비밀", "둘째", "혼잣말", "시험시", "36.35")) assertFalse(w, t.contains(w))
        assertTrue("화면에서 보는 기록에는 그대로", Log2.text().contains("비밀 이야기"))
    }

    @Test fun tellsWhyItDied() {
        val t = Ended.story(IllegalStateException("비밀 주소", RuntimeException("더 비밀")))
        assertTrue(t, t.startsWith("IllegalStateException (LogTest.kt:")); assertTrue(t.contains("← RuntimeException")); assertFalse(t.contains("비밀"))
        assertEquals("앱 안쪽 부품(음성·지도) 오류", Ended.why(ApplicationExitInfo.REASON_CRASH_NATIVE))
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(app.packageName, 1, ApplicationExitInfo.REASON_LOW_MEMORY, 0)
        val was = Thread.getDefaultUncaughtExceptionHandler(); var passed = false
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> passed = true }; Ended.watch(app)
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException("x"))
        } finally { Thread.setDefaultUncaughtExceptionHandler(was) }
        assertTrue("안드로이드에도 그대로 알림", passed); assertTrue(f.readText().contains("앱이 죽음: IllegalStateException"))
    }

    /** 앱이 켜질 때 정한 그대로, 설정에 넣은 키 세 가지가 지워지는지 */
    @Test fun realKeysAreScrubbed() {
        File(app.filesDir, "log.txt").delete(); Log2.open(File(app.filesDir, "log.txt")) { emptyList() }
        app.onCreate()
        val p = Prefs(app); p.nativeKey = "native.key-1"; p.restKey = "rest.key-2"; p.geminiKey = "gemini.key-3"
        Log2.add("오류 native.key-1 rest.key-2 gemini.key-3 끝")
        val t = File(app.filesDir, "log.txt").readText(); assertTrue(t, t.contains("오류 (지움) (지움) (지움) 끝"))
    }
}
