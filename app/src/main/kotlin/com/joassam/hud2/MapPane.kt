package com.joassam.hud2

import android.app.Activity
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.opengl.GLSurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import com.kakaomobility.knsdk.KNSDK
import com.kakaomobility.knsdk.common.util.FloatPoint
import com.kakaomobility.knsdk.guidance.knguidance.locationguide.KNGuide_Location
import com.kakaomobility.knsdk.map.knmaprenderer.objects.KNMapCameraUpdate
import com.kakaomobility.knsdk.map.knmapview.KNMapView
import com.kakaomobility.knsdk.map.uicustomsupport.renewal.theme.base.KNMapRouteTheme
import com.kakaomobility.knsdk.map.uicustomsupport.renewal.theme.base.KNMapTheme
import com.kakaomobility.knsdk.trip.kntrip.knroute.KNRoute
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface

/** 길안내가 알려 준 길과 내 자리. 지도가 늦게 켜져도 마지막 것을 바로 그림 */
object MapFeed {
    var routes: List<KNRoute> = emptyList(); private set
    var at: KNGuide_Location? = null; private set
    var onRoutes: (() -> Unit)? = null
    var onMove: (() -> Unit)? = null
    fun routes(r: List<KNRoute>) { routes = r; onRoutes?.invoke() }
    fun move(l: KNGuide_Location?) { at = l; if (l != null) onMove?.invoke() }
}

/**
 * 그림을 [to]에 그리게 함. 카카오 지도(SurfaceView)는 좌우로 뒤집을 수 없어서,
 * 뒤집을 수 있는 TextureView에 대신 그리게 하고 그쪽을 뒤집음.
 */
class DrawInto(private val to: SurfaceTexture) : GLSurfaceView.EGLWindowSurfaceFactory {
    override fun createWindowSurface(e: EGL10, d: EGLDisplay, c: EGLConfig, w: Any?): EGLSurface? =
        runCatching { e.eglCreateWindowSurface(d, c, to, null) }.onFailure { Log2.add("지도 그릴 곳을 못 만듦: ${it.message}") }.getOrNull()
    override fun destroySurface(e: EGL10, d: EGLDisplay, s: EGLSurface) { e.eglDestroySurface(d, s) }
}

/** 운전 화면 왼쪽의 지도. 켤 때 새로 만들고 끌 때 없애서, 꺼져 있으면 폰을 뜨겁게 하지 않음 */
class MapPane(private val a: Activity, private val root: ViewGroup, private val failed: (String) -> Unit) {
    private var tex: TextureView? = null
    private var map: KNMapView? = null
    private var bound = false
    private var moves = 0
    private var anchorY = 0.8f
    private var zoom = 0
    val on get() = tex != null

    fun show(mirror: Boolean, z: Int) {
        zoom = z
        tex?.let { place(it, mirror); map?.let { m -> place(m, mirror) }; if (bound) camera(0); return }
        val t = TextureView(a)
        tex = t
        t.setLayerPaint(CLEAR)
        place(t, mirror)
        t.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { t.post { if (tex === t && map == null) open(s, t) } }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
            // 그리던 쪽이 멈춘 뒤에 놓아 줌
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { if (tex === t) hide(); return true }
        }
        root.addView(t, 0)
    }

    private fun place(v: View, mirror: Boolean) {
        val w = (root.width * HudView.MAP_PART).toInt()
        val p = v.layoutParams
        if (p == null || p.width != w) v.layoutParams = ViewGroup.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT)
        v.translationX = if (mirror) (root.width - w).toFloat() else 0f
        if (v is TextureView) v.scaleX = if (mirror) -1f else 1f
    }

    private fun open(s: SurfaceTexture, t: TextureView, left: Int = 5) {
        try {
            val m = KNMapView(a)
            m.setEGLWindowSurfaceFactory(DrawInto(s))
            map = m; bound = false; moves = 0
            // 카카오는 이 안에서 바로 답함. 준비가 안 됐으면 아무 답도 하지 않으므로 그것도 실패로 봄
            var why: String? = NONE
            KNSDK.bindingMapView(m, KNMapTheme.driveNight()) { e -> why = e?.let { "${it.code} ${it.msg.orEmpty()}".trim() } }
            // 지도 그림 자료를 아직 받는 중일 수 있어 잠깐 기다렸다가 다시 함
            if (why == NONE && left > 0) { map = null; t.postDelayed({ if (tex === t && map == null) open(s, t, left - 1) }, 1000); return }
            why?.let { Log2.add("지도 오류 $it"); stop("지도를 열지 못했습니다 ($it)"); return }
            place(m, t.scaleX < 0)
            root.addView(m, 0) // 맨 밑. 실제 그림은 위의 TextureView에 나옴
            // 카카오가 기본 색을 입히고 화면 크기가 정해진 다음에 길 색과 자리를 정함
            m.post { if (map === m) runCatching { ready(m) }.onFailure { Log2.add("지도 오류 ${it.javaClass.simpleName} ${it.message.orEmpty()}"); stop("지도를 열지 못했습니다") } }
        } catch (e: Throwable) { Log2.add("지도 오류 ${e.javaClass.simpleName} ${e.message.orEmpty()}"); stop("지도를 열지 못했습니다") }
    }

    private fun ready(m: KNMapView) {
        bound = true
        Log2.add("지도 켜짐")
        m.isVisibleTraffic = false
        // 갈 길은 유리에서 잘 보이게 굵은 녹색으로
        m.routeProperties = m.routeProperties?.apply {
            theme = KNMapRouteTheme.driveNight().apply {
                lineWidth *= 1.6f; strokeWidth *= 1.6f
                lineColors = lineColors.apply { normal = HudView.LIME; unknown = HudView.LIME; trafficJamModerate = HudView.LIME }
            }
        }
        MapFeed.onRoutes = { a.runOnUiThread { safe { roads() } } }
        MapFeed.onMove = { a.runOnUiThread { safe { camera(900) } } }
        roads(); camera(0)
    }

    private fun safe(f: () -> Unit) { if (bound) runCatching(f).onFailure { Log2.add("지도 그리기 오류 ${it.javaClass.simpleName} ${it.message.orEmpty()}"); stop("지도에 문제가 생겨 껐습니다") } }

    private fun roads() { val m = map ?: return; if (MapFeed.routes.isEmpty()) m.removeRoutesAll() else m.setRoutes(MapFeed.routes) }

    private fun camera(ms: Long) {
        val m = map ?: return; val l = MapFeed.at ?: return
        val g = l.gpsMatched ?: l.gpsOrigin ?: return
        val p = FloatPoint(g.pos.x.toFloat(), g.pos.y.toFloat())
        m.userLocation?.let { it.isVisible = true }
        val u = KNMapCameraUpdate().targetTo(p).zoomTo(ZOOMS[(START + zoom).coerceIn(0, ZOOMS.lastIndex)]).tiltTo(35f).anchorTo(FloatPoint(0.5f, anchorY))
        if (g.angle in 0..360) u.bearingTo(g.angle.toFloat())
        if (ms == 0L) m.moveCamera(u, true, false) else m.animateCamera(u, ms, true, false)
        l.location?.let { if (MapFeed.routes.isNotEmpty()) m.cullPassedRoute(it, true) }
        // 문서와 카카오 완성 화면의 위아래 기준이 서로 달라서, 내 차가 화면 위쪽에 놓이면 한 번 뒤집음
        if (++moves == 4 && m.height > 0) {
            val y = m.katecToScreen(p).y / m.height
            Log2.add("지도 내 차 자리: 위에서 ${(y * 100).toInt()}%")
            if (y in 0f..0.4f) anchorY = 0.2f
        }
    }

    private fun stop(why: String) { hide(); failed(why) }

    fun hide() {
        if (tex == null) return
        MapFeed.onRoutes = null; MapFeed.onMove = null
        val t = tex; val m = map
        tex = null; map = null; bound = false
        m?.let { runCatching { it.onPause() }; root.removeView(it) } // 그리기를 먼저 멈춤
        t?.let { root.removeView(it) }
        if (m != null) Log2.add("지도 꺼짐")
    }

    companion object {
        private const val NONE = "카카오 지도 답 없음"
        /** 작을수록 가까이. 카카오 완성 화면의 처음 값이 1 */
        val ZOOMS = floatArrayOf(0.5f, 0.75f, 1f, 1.5f, 2.5f, 4f, 7f)
        const val START = 2
        /** 유리에서는 어두운 회색이 뿌옇게 비치므로 어두운 곳은 더 어둡게, 도로와 글자는 더 밝게 */
        private val CLEAR = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(1.7f, 0f, 0f, 0f, -45f, 0f, 1.7f, 0f, 0f, -45f, 0f, 0f, 1.7f, 0f, -45f, 0f, 0f, 0f, 1f, 0f))) }
    }
}
