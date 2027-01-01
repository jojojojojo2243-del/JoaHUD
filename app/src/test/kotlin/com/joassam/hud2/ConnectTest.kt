package com.joassam.hud2

import android.os.Looper
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectTest {
    /** 카카오 첫 답이 늦어 다시 연결하기로 해 둔 사이에 연결되면, 다시 연결하지 않음 */
    @Test fun noSecondConnectOnceReady() {
        var asked = 0
        val g = Guide({ true }, {}, {}, {})
        g.open({ asked++; "" }, "1")
        shadowOf(Looper.getMainLooper()).idleFor(40, TimeUnit.SECONDS)
        assertTrue("될 때까지 다시 해 봄", asked >= 2)
        Guide::class.java.getDeclaredField("ready").apply { isAccessible = true }.setBoolean(g, true)
        val before = asked
        shadowOf(Looper.getMainLooper()).idleFor(120, TimeUnit.SECONDS)
        assertEquals(before, asked)
    }
}
