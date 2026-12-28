package com.joassam.hud2

import android.provider.Settings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DaylightTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun onlyStrongSunHandsBrightnessToPhone() {
        assertEquals(-1f, Daylight.level(1f, true, true), 0f)
        assertEquals("자동 밝기가 꺼져 있으면 계속 최대", 1f, Daylight.level(1f, true, false), 0f)
        assertEquals("밤과 흐린 날은 최대로 고정", 1f, Daylight.level(1f, false, true), 0f)
        assertEquals("말로 어둡게 했으면 그대로", 0.5f, Daylight.level(0.5f, true, true), 0f)
    }

    @Test fun shadeDoesNotFlicker() {
        var n = 0; val d = Daylight(app) { n++ }
        d.light(30_000f, 1000); assertFalse(d.sunny); d.light(30_000f, 3100); assertTrue(d.sunny)
        d.light(500f, 4000); d.light(30_000f, 5000); d.light(500f, 6000); d.light(500f, 9000); assertTrue("잠깐 그늘", d.sunny)
        d.light(7_000f, 9500); assertTrue(d.sunny)
        d.light(500f, 10_000); d.light(500f, 14_100); assertFalse(d.sunny); assertEquals(2, n)
    }

    @Test fun hudAndSettings() {
        val a = Robolectric.buildActivity(HudActivity::class.java).setup()
        assertEquals(1f, a.get().window.attributes.screenBrightness, 0f)
        a.pause().stop().destroy()
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf()
        for ((m, w) in listOf(0 to "못 씀", 1 to "쓸 수 있음")) {
            Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, m)
            val s = Robolectric.buildActivity(MainActivity::class.java).setup()
            assertTrue(all(s.get().findViewById(android.R.id.content)).filterIsInstance<android.widget.TextView>().any { it.text.contains("더 밝게: $w") })
        }
    }
}
