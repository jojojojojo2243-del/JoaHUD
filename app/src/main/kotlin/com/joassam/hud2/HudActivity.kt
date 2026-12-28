package com.joassam.hud2

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import java.lang.ref.WeakReference

/** 유리에 비추는 운전 화면. 그리기만 하고 일은 DriveService가 함 */
class HudActivity : Activity() {
    lateinit var view: HudView; private set
    private var query: String? = null
    private val sun = Daylight(this) { look() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        current?.get()?.let { if (it !== this) it.finishAndRemoveTask() }
        current = WeakReference(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = HudView(this)
        setContentView(view)
        val p = Prefs(this)
        look()
        view.onPick = { DriveService.live?.choose(it) }
        view.onEnd = { DriveService.live?.endTrip() }
        view.onClose = { DriveService.send(this, DriveService.OFF) }
        view.onFlip = { p.mirror = !p.mirror; look() }
        query = intent.getStringExtra("place")
    }

    /** 좌우 뒤집기와 밝기. 밝기는 이 화면에서만 바뀌고 폰 설정은 건드리지 않음 */
    private fun look() {
        view.scaleX = if (Prefs(this).mirror) -1f else 1f
        val b = Daylight.level(DriveService.screen.bright, sun.sunny, Daylight.auto(this))
        if (window.attributes.screenBrightness != b) window.attributes = window.attributes.apply { screenBrightness = b }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); query = i.getStringExtra("place") }

    override fun onResume() {
        super.onResume()
        window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsets.Type.systemBars())
        }
        DriveService.onChange = { look(); view.show(DriveService.screen) }
        DriveService.send(this, DriveService.DRIVE) // 화면이 보인 뒤에 마이크를 켬
        view.show(DriveService.screen)
        query?.let { q -> query = null; view.postDelayed({ DriveService.live?.find(q) }, 4000) }
    }

    override fun onStart() { super.onStart(); sun.start() }
    override fun onStop() { sun.stop(); super.onStop() }

    override fun onDestroy() {
        if (current?.get() === this) { current = null; DriveService.onChange = null }
        super.onDestroy()
    }

    companion object {
        private var current: WeakReference<HudActivity>? = null
        fun closeAll() { current?.get()?.finishAndRemoveTask(); current = null; DriveService.onChange = null }
        fun open(c: Context, place: String? = null) =
            c.startActivity(Intent(c, HudActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("place", place))
    }
}
