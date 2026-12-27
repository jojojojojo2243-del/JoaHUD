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

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        current?.get()?.let { if (it !== this) it.finishAndRemoveTask() }
        current = WeakReference(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        view = HudView(this)
        setContentView(view)
        val p = Prefs(this)
        view.scaleX = if (p.mirror) -1f else 1f
        view.onPick = { DriveService.live?.choose(it) }
        view.onEnd = { DriveService.live?.endTrip() }
        view.onClose = { DriveService.send(this, DriveService.OFF) }
        view.onFlip = { p.mirror = !p.mirror; view.scaleX = if (p.mirror) -1f else 1f }
        query = intent.getStringExtra("place")
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); query = i.getStringExtra("place") }

    override fun onResume() {
        super.onResume()
        window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsets.Type.systemBars())
        }
        DriveService.onChange = { view.show(DriveService.screen) }
        DriveService.send(this, DriveService.DRIVE) // 화면이 보인 뒤에 마이크를 켬
        view.show(DriveService.screen)
        query?.let { q -> query = null; view.postDelayed({ DriveService.live?.find(q) }, 4000) }
    }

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
