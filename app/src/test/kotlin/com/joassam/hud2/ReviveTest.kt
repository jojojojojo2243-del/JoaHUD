package com.joassam.hud2

import android.content.Intent
import android.os.BatteryManager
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
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

/** 운전 중에 앱이 죽거나 폰이 다시 켜졌을 때. 장소는 모두 지어낸 것 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReviveTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val p get() = Prefs(app)
    private val shop = Place("시험 가게", "시험시 가길 1", 36.3, 127.3, 5)
    private val loop get() = shadowOf(Looper.getMainLooper())
    private val made = ArrayList<ServiceController<DriveService>>()
    private fun plug(on: Boolean) = app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, if (on) 1 else 0))
    private fun opened(): Boolean { var any = false; while (true) { val i = shadowOf(app).nextStartedActivity ?: return any; if (i.component?.className == HudActivity::class.java.name) any = true } }
    private fun service() = Robolectric.buildService(DriveService::class.java).create().also { made += it }.get()
    private fun DriveService.cmd(a: String?) = onStartCommand(Intent().setAction(a), 0, 1)
    /** 프로그램이 죽은 것처럼: 끝내는 일은 하나도 못 하고 사라짐 */
    private fun die() {
        DriveService::class.java.getDeclaredField("driving").apply { isAccessible = true }.set(null, false)
        DriveService.screen = Screen(); loop.idleFor(Duration.ofMillis(1))
    }
    /** 죽은 뒤 안드로이드가 되살릴 때의 호출 */
    private fun again() = service().also { it.onStartCommand(null, 0, 1); loop.idleFor(Duration.ofMillis(500)) }
    private fun field(s: Any, n: String) = s.javaClass.getDeclaredField(n).apply { isAccessible = true }

    @Before fun on() { ShadowSettings.setCanDrawOverlays(true); p.ignition = true; plug(true); opened() }
    @After fun off() { made.forEach { runCatching { it.destroy() } } }

    @Test fun screenAndTripComeBack() {
        val a = service(); a.cmd(DriveService.DRIVE); a.aim(shop); opened(); die()
        val b = again(); assertTrue("화면을 다시 띄움", opened())
        b.cmd(DriveService.DRIVE)
        assertEquals(shop.name, (field(b, "later").get(b) as Place).name); assertEquals(shop.lat, (field(b, "later").get(b) as Place).lat, 0.0)
        assertTrue(DriveService.screen.message, DriveService.screen.message.contains("시험 가게, 안내를 이어 가겠습니다")); assertFalse("지도는 꺼진 채", DriveService.screen.map)
        loop.idleFor(Duration.ofSeconds(30)); assertFalse("떠 있으면 또 띄우지 않음", opened())
        // 위치를 기다리는 사이 또 죽어도 이어짐
        die(); val c = again(); c.cmd(DriveService.DRIVE); assertNotNull(field(c, "later").get(c))
        c.heard("하이 조아"); c.heard("취소"); assertNull(p.trip); assertNull(field(c, "later").get(c))
    }

    @Test fun arrivedPlaceComesBackAsArrived() {
        val a = service(); a.cmd(DriveService.DRIVE); a.aim(shop); a.arrived(); die()
        val b = again(); b.cmd(DriveService.DRIVE)
        assertEquals("시험 가게", DriveService.screen.goal?.name); assertNull("다시 안내하지 않음", field(b, "later").get(b))
        assertTrue(p.trip!!.done)
    }

    @Test fun endedTripsDoNotComeBack() {
        for (end in listOf<(DriveService) -> Unit>({ it.endTrip() }, { it.cmd(DriveService.OFF) })) {
            val a = service(); a.cmd(DriveService.DRIVE); a.aim(shop); a.arrived(); end(a); assertNull(p.trip); die()
            val b = service(); b.cmd(DriveService.DRIVE); assertNull(field(b, "later").get(b)); assertNull(DriveService.screen.goal); b.cmd(DriveService.OFF)
        }
    }

    /** 조조 요구: 시동을 끄면 모두 꺼질 것. 죽어 있는 사이 시동이 꺼졌으면 켜지지 않고 목적지도 지움 */
    @Test fun staysOffWithoutIgnition() {
        val a = service(); a.cmd(DriveService.DRIVE); a.aim(shop); opened(); die(); plug(false)
        again(); loop.idleFor(Duration.ofMinutes(2)); assertFalse(opened()); assertNull(p.trip); assertFalse(DriveService.driving)
    }
    @Test fun unpluggedWhileRetryingStops() {
        again(); assertTrue(opened()); plug(false); loop.idleFor(Duration.ofMinutes(1)); assertFalse(opened())
    }

    @Test fun closedByHandStaysClosedUntilNextIgnition() {
        val a = service(); a.cmd(DriveService.DRIVE); opened(); a.cmd(DriveService.OFF); die()
        val b = again(); loop.idleFor(Duration.ofMinutes(1)); assertFalse("사람이 끈 것은 켜지 않음", opened())
        plug(false); app.sendBroadcast(Intent(Intent.ACTION_POWER_DISCONNECTED)); loop.idleFor(Duration.ofSeconds(10))
        plug(true); app.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED)); loop.idle(); assertTrue("다음 시동에는 켜짐", opened())
        b.cmd(DriveService.DRIVE); assertFalse(p.closed)
    }

    @Test fun oldTripIsNotResumed() {
        p.trip = Prefs.Trip(shop, false); p.alive = System.currentTimeMillis() - 11 * 60_000
        val a = service(); a.cmd(DriveService.DRIVE); assertNull(field(a, "later").get(a)); assertNull(p.trip)
    }

    /** 켜자마자 죽기를 되풀이하면: 4번째부터 목적지 없이, 7번째부터는 쉼 */
    @Test fun givesUpWhenItKeepsDying() {
        val seen = ArrayList<String>()
        repeat(8) {
            p.trip = Prefs.Trip(shop, false); p.alive = System.currentTimeMillis()
            again(); seen += (if (opened()) "켬" else "쉼") + if (p.trip != null) "+" else ""; die()
        }
        assertEquals(listOf("켬+", "켬+", "켬+", "켬", "켬", "켬", "쉼+", "쉼+"), seen)
    }

    @Test fun screenIsOpenedAFewTimesOnly() {
        again(); assertTrue(opened()); var n = 1
        repeat(20) { loop.idleFor(Duration.ofSeconds(6)); if (opened()) n++ }
        assertEquals(3, n)
    }

    @Test fun notWithoutIgnitionMode() { p.ignition = false; again(); assertFalse(opened()) }

    /** 이어 가다가 위치와 카카오가 준비되기 전에 "안내 종료" */
    @Test fun resumedTripCanBeEnded() {
        p.trip = Prefs.Trip(shop, false); p.alive = System.currentTimeMillis()
        val a = service(); a.cmd(DriveService.DRIVE); a.endTrip()
        assertNull(p.trip); assertNull(field(a, "later").get(a)); assertTrue(DriveService.screen.message.contains("마칩니다"))
    }

    /** 차 안에서 꺼져 있던 폰이 시동(충전)과 함께 켜질 때. 켜지는 동안의 충전 신호는 앱이 받지 못함 */
    @Test fun bootWhileCharging() {
        p.closed = true // 지난번에 사람이 껐어도 폰이 새로 켜졌으면 켬
        fun boot() { UpdateReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED)); service().onStartCommand(shadowOf(app).nextStartedService, 0, 1); loop.idleFor(Duration.ofSeconds(1)) }
        boot(); assertTrue(opened()); loop.idleFor(Duration.ofMinutes(1)); opened()
        plug(false); boot(); loop.idleFor(Duration.ofMinutes(1)); assertFalse("충전 중이 아니면 켜지 않음", opened())
        p.ignition = false; plug(true); UpdateReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED)); assertNull(shadowOf(app).nextStartedService)
    }

    private fun ignitionOff() { plug(false); app.sendBroadcast(Intent(Intent.ACTION_POWER_DISCONNECTED)); loop.idleFor(Duration.ofSeconds(10)); assertFalse(DriveService.driving) }

    /** 휴게소에서 시동을 껐다 켰을 때: 가던 곳만 기억하고, 도착했거나 끝낸 것은 잊음 */
    @Test fun ignitionOffRemembersUnfinishedTrip() {
        val a = service(); a.cmd(DriveService.DRIVE); a.aim(shop); ignitionOff()
        assertEquals(shop.name, p.paused?.to?.name); assertNull(p.trip)
        plug(true); a.cmd(DriveService.DRIVE); assertNull("묻기 전에는 안내하지 않음", field(a, "later").get(a))
        a.aim(shop); a.arrived(); ignitionOff(); assertNull("도착한 곳은 묻지 않음", p.paused)
        plug(true); a.cmd(DriveService.DRIVE); a.aim(shop); a.cmd(DriveService.OFF); assertNull("사람이 끈 것은 묻지 않음", p.paused)
    }
    @Test fun resumeQuestion() {
        val a = service(); a.cmd(DriveService.DRIVE)
        a.offerResume(shop); assertEquals("이어서 갈까요?", DriveService.screen.ask); a.heard("네"); assertEquals(shop.name, (field(a, "later").get(a) as Place).name)
        a.heard("하이 조아"); a.heard("취소")
        a.offerResume(shop); a.heard("아니요"); assertNull(field(a, "later").get(a)); assertTrue(DriveService.screen.list.isEmpty()); assertFalse(DriveService.screen.listening)
        a.offerResume(shop); loop.idleFor(Duration.ofSeconds(40)); assertTrue("대답이 없으면 조용히 그만둠", DriveService.screen.list.isEmpty()); assertFalse(DriveService.screen.message.contains("못"))
        a.offerResume(shop); a.heard("하이 조아"); assertTrue(DriveService.screen.list.isEmpty()); assertTrue(DriveService.screen.listening)
    }
    @Test fun oldPauseIsForgotten() {
        p.paused = Prefs.Trip(shop, false); p.pausedAt = System.currentTimeMillis() - 4 * 3600_000L
        val a = service(); a.cmd(DriveService.DRIVE); loop.idleFor(Duration.ofSeconds(10)); assertNull(p.paused); assertTrue(DriveService.screen.list.isEmpty())
    }
}
