package com.joassam.hud2

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SurfaceTexture
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.kakaomobility.knsdk.KNSDK
import com.kakaomobility.knsdk.common.gps.KNGPSData
import com.kakaomobility.knsdk.common.util.FloatPoint
import com.kakaomobility.knsdk.guidance.knguidance.locationguide.KNGuide_Location
import com.kakaomobility.knsdk.map.knmaprenderer.objects.KNMapCameraUpdate
import com.kakaomobility.knsdk.map.knmapview.KNMapView
import com.kakaomobility.knsdk.map.knmapview.idl.KNMapRouteProperties
import com.kakaomobility.knsdk.map.knmapview.idl.KNMapViewApi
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
    /** 지도를 켠 뒤 다음 소식을 기다리지 않도록, 이미 안내 중인 길과 자리를 카카오에서 바로 가져옴 */
    fun fill() {
        val g = runCatching { KNSDK.sharedGuidance() }.getOrNull() ?: return
        if (routes.isEmpty() && DriveService.screen.nav.guiding) g.routesOnGuide?.takeIf { it.isNotEmpty() }?.let { routes = it }
        if (at == null) at = g.locationGuide
    }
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

/**
 * 지도에 실제로 그림이 나왔는지 봄. 카카오는 그림을 못 그려도 오류를 알려 주지 않아서 앱이 직접 확인함.
 * [low] 바탕 밝기, [high] 밝은 곳 밝기, [busy] 바탕과 다른 점의 비율
 */
data class Look(val low: Int, val high: Int, val busy: Float) {
    val empty get() = busy < 0.003f
    val thin get() = busy < 0.02f
    /** 유리에서 잘 보이게: 바탕은 더 어둡게, 도로와 글자는 더 밝게. 실제 나온 그림을 보고 정함 */
    fun filter(): FloatArray {
        val s = (235f / high.coerceAtLeast(1)).coerceIn(1f, 3f); val o = -minOf(low, 40) * s * 0.7f
        return floatArrayOf(s, 0f, 0f, 0f, o, 0f, s, 0f, 0f, o, 0f, 0f, s, 0f, o, 0f, 0f, 0f, 1f, 0f)
    }
    companion object {
        fun of(px: IntArray): Look {
            if (px.isEmpty()) return Look(0, 0, 0f)
            val n = IntArray(256)
            for (c in px) n[maxOf(c shr 16 and 255, c shr 8 and 255, c and 255)]++
            val base = n.indices.maxByOrNull { n[it] } ?: 0
            var left = px.size / 50; var high = 255 // 가장 밝은 2%는 빼고 봄
            while (high > 0 && left - n[high] >= 0) { left -= n[high]; high-- }
            return Look(base, high, n.indices.sumOf { if (it in base - 10..base + 10) 0 else n[it] } / px.size.toFloat())
        }
    }
}

/** 카카오 지도를 그리는 한 가지 방법. 두 방법이 같은 명령을 받음 */
private class Drawn(val api: KNMapViewApi, val paint: () -> Unit, val size: (Int, Int) -> Unit, val close: () -> Unit)

/** 운전 화면 왼쪽의 지도. 켤 때 새로 만들고 끌 때 없애서, 꺼져 있으면 폰을 뜨겁게 하지 않음 */
class MapPane(private val a: Activity, private val root: ViewGroup, private val failed: (String) -> Unit) {
    private val prefs = Prefs(a)
    private var tex: TextureView? = null
    private var map: Drawn? = null
    private var car: Car? = null
    private var moves = 0
    private var drawn = false
    private var anchorY = CAR_Y
    private var zoom = 0
    private var way = 1
    private var tried = 0
    val on get() = tex != null

    fun show(mirror: Boolean, z: Int) {
        zoom = z
        tex?.let { place(it, mirror); car?.let { c -> place(c, mirror) }; if (map != null) safe { camera(0) }; return }
        way = prefs.mapWay; tried = 0
        // 지난번에 지도를 켜다가 앱이 꺼졌으면 같은 방법을 다시 쓰지 않음
        if (prefs.mapTrying) { Log2.add("지난번 지도(방법 $way)를 켜다가 앱이 꺼짐"); way = 3 - way; prefs.mapWay = way; prefs.mapTrying = false; tried = 1 }
        begin(mirror)
    }

    private fun begin(mirror: Boolean) {
        tried++
        val t = TextureView(a)
        tex = t
        place(t, mirror)
        t.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { t.post { if (tex === t && map == null) open(s, t) } }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) { if (tex === t) safe { map?.size?.invoke(w, h) } }
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
            // 그리던 쪽이 다 멈춘 뒤에 놓아 줌
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { if (tex === t) hide(); MAIN.postDelayed({ s.release() }, 3000); return false }
        }
        root.addView(t, 0)
    }

    private fun place(v: View, mirror: Boolean) {
        val w = (root.width * HudView.MAP_PART).toInt()
        val p = v.layoutParams
        if (p == null || p.width != w) v.layoutParams = FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT)
        v.translationX = if (mirror) (root.width - w).toFloat() else 0f
        if (v is TextureView) v.scaleX = if (mirror) -1f else 1f
    }

    private fun open(s: SurfaceTexture, t: TextureView, left: Int = 5) {
        try {
            prefs.mapTrying = true; moves = 0; drawn = false
            var why: String? = null
            val m = if (way == 1) official(s, t) else hidden(s) { why = it }
            why?.let { m?.close?.invoke(); Log2.add("지도 오류(방법 $way) $it"); next(t, "지도를 열지 못했습니다 ($it)"); return }
            // 지도 그림 자료를 아직 받는 중일 수 있어 잠깐 기다렸다가 다시 함
            if (m == null) {
                if (left > 0) t.postDelayed({ if (tex === t && map == null) open(s, t, left - 1) }, 1000)
                else { Log2.add("지도 오류(방법 $way) $NONE"); next(t, "지도를 열지 못했습니다 ($NONE)") }
                return
            }
            map = m
            // 카카오가 기본 색을 입히고 화면 크기가 정해진 다음에 길 색과 자리를 정함
            t.post { if (map === m) { safe { ready(m) }; for (sec in CHECKS) t.postDelayed({ if (map === m) check(t, sec) }, sec * 1000L) } }
        } catch (e: Throwable) { Log2.add("지도 오류(방법 $way) ${e.javaClass.simpleName} ${e.message.orEmpty()}"); next(t, "지도를 열지 못했습니다") }
    }

    /** 방법 1: 카카오가 정식으로 주는, 원하는 곳에 지도를 그려 주는 기능 */
    private fun official(s: SurfaceTexture, t: TextureView): Drawn? {
        s.setDefaultBufferSize(t.width, t.height)
        val before = drawers()
        val to = Surface(s)
        val c = KNSDK.makeRendererWithFrame(a, KNMapTheme.driveNight(), t.width.toFloat(), t.height.toFloat(), to) ?: run { to.release(); return null }
        val mine = drawers() - before
        // 그림 꾸밈 자료를 아직 못 받았으면 그리는 일꾼 없이 껍데기만 줌. 조금 뒤에 다시 함
        if (mine.isEmpty()) { runCatching { c.onDestroy() }; to.release(); return null }
        return Drawn(c, { c.isVisibleTraffic = false; c.routeProperties = road() }, { w, h -> c.onUpdateMapSize(w, h) }, {
            runCatching { c.onDestroy() }.onFailure { Log2.add("지도 닫기 오류 ${it.javaClass.simpleName}") }
            // 카카오가 그리던 일꾼을 남겨 두므로 직접 끝내고 나서 그리던 곳을 놓음
            MAIN.postDelayed({ mine.forEach { it.interrupt() } }, 700); MAIN.postDelayed({ to.release() }, 2000)
        })
    }
    private fun drawers() = Thread.getAllStackTraces().keys.filter { it.name.startsWith("EGLThread ") && it.isAlive }.toSet()

    /** 방법 2: 카카오 지도 화면을 밑에 숨기고 그림만 가져옴 (v112~v114에서 쓰던 방법) */
    private fun hidden(s: SurfaceTexture, bad: (String) -> Unit): Drawn? {
        val m = KNMapView(a)
        m.setEGLWindowSurfaceFactory(DrawInto(s))
        // 카카오는 이 안에서 바로 답함. 준비가 안 됐으면 아무 답도 하지 않음
        var said = false
        KNSDK.bindingMapView(m, KNMapTheme.driveNight()) { e -> said = true; e?.let { bad("${it.code} ${it.msg.orEmpty()}".trim()) } }
        if (!said) return null
        tex?.let { place(m, it.scaleX < 0) }
        root.addView(m, 0) // 맨 밑. 실제 그림은 위의 TextureView에 나옴
        return Drawn(m, { m.isVisibleTraffic = false; m.routeProperties = road() }, { _, _ -> }, { runCatching { m.onPause() }; root.removeView(m) }) // 그리기를 먼저 멈춤
    }

    /** 갈 길은 유리에서 잘 보이게 굵은 녹색으로. 굵기를 정하지 않은 값이 -1이라 곱하면 안 되고, 카카오 처음 값(5)보다 굵은 값을 바로 줌 */
    private fun road() = KNMapRouteProperties().apply {
        theme = KNMapRouteTheme.driveNight().apply {
            lineWidth = 8f; strokeWidth = 0.7f
            lineColors = lineColors.apply { normal = HudView.LIME; unknown = HudView.LIME; trafficJamModerate = HudView.LIME; trafficJamHeavy = HudView.LIME; trafficJamVeryHeavy = HudView.LIME; blocked = HudView.LIME }
        }
    }

    private fun ready(m: Drawn) {
        MapFeed.onRoutes = { a.runOnUiThread { safe { roads() } } }
        MapFeed.onMove = { a.runOnUiThread { safe { camera(900) } } }
        MapFeed.fill()
        m.paint()
        Log2.add("지도 켜짐 (방법 $way, 길 ${MapFeed.routes.size}개, 내 자리 ${if (spot() != null) "있음" else "없음"}, 자료 ${source()})")
        roads(); camera(0)
    }

    /** 그림이 나왔는지 봄. 안 나왔으면 다른 방법으로, 그것도 안 되면 큰 글씨 화면으로 돌아가고 말로 알림 */
    private fun check(t: TextureView, sec: Int) {
        val l = runCatching {
            val b = t.getBitmap(160, 90) ?: return@runCatching null
            IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }.also { b.recycle() }.let(Look::of)
        }.getOrNull() ?: Look(0, 0, 0f)
        Log2.add("지도 그림 확인 ${sec}초(방법 $way): 바탕 ${l.low}, 밝은 곳 ${l.high}, 채워진 곳 ${"%.1f".format(l.busy * 100)}%")
        if (!l.thin) { prefs.mapTrying = false; prefs.mapWay = way; t.setLayerPaint(Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(l.filter())) }); drawn = true; mark(t) }
        else if (sec == LAST) {
            prefs.mapTrying = false
            if (tried < 2) next(t, "") else if (l.empty) stop("지도 그림이 나오지 않아 큰 글씨 화면으로 돌아왔습니다. 시동을 끄기 전에 기록 보기를 찍어 주세요")
        }
    }

    /**
     * 내 차 표시. 카카오의 내 차 그림이 나오지 않아(v115 사진) 앱이 지도 위에 직접 그림.
     * 지도가 늘 내 차를 가운데 아래에 놓고 가는 쪽을 위로 돌리므로 자리와 방향이 바뀌지 않음
     */
    private fun mark(t: TextureView) {
        if (car != null || spot() == null) return
        car = Car(a).also { place(it, t.scaleX < 0); root.addView(it, root.indexOfChild(t) + 1) }
        Log2.add("내 차 표시 켬")
    }

    private fun next(t: TextureView, why: String) {
        if (tex !== t) return
        if (tried >= 2) { stop(why); return }
        val mirror = t.scaleX < 0
        hide(); way = 3 - way
        Log2.add("지도를 방법 ${way}로 다시 켬")
        begin(mirror)
    }

    private fun safe(f: () -> Unit) { if (map != null) runCatching(f).onFailure { Log2.add("지도 그리기 오류 ${it.javaClass.simpleName} ${it.message.orEmpty()}"); stop("지도에 문제가 생겨 껐습니다") } }

    private fun roads() { val m = map?.api ?: return; if (MapFeed.routes.isEmpty()) m.removeRoutesAll() else m.setRoutes(MapFeed.routes) }

    /** 내 자리와 방향. 길안내가 아직 안 알려 줬으면 GPS의 마지막 자리 */
    private fun spot(): KNGPSData? = MapFeed.at?.let { it.gpsMatched ?: it.gpsOrigin } ?: runCatching { KNSDK.sharedGpsManager()?.recentGpsData }.getOrNull()

    private fun camera(ms: Long) {
        val m = map ?: return; val g = spot() ?: return
        val p = FloatPoint(g.pos.x.toFloat(), g.pos.y.toFloat())
        val u = KNMapCameraUpdate().targetTo(p).zoomTo(ZOOMS[(START + zoom).coerceIn(0, ZOOMS.lastIndex)]).tiltTo(35f).anchorTo(FloatPoint(0.5f, anchorY))
        if (g.angle in 0..360) u.bearingTo(g.angle.toFloat())
        if (ms == 0L) m.api.moveCamera(u, true, false) else m.api.animateCamera(u, ms, true, false)
        MapFeed.at?.location?.let { if (MapFeed.routes.isNotEmpty()) m.api.cullPassedRoute(it, true) }
        // 문서와 카카오 완성 화면의 위아래 기준이 서로 달라서, 내 차가 화면 위쪽에 놓이면 한 번 뒤집음
        if (drawn) tex?.let(::mark)
        val h = tex?.height ?: 0
        if (++moves == 4 && h > 0) {
            val y = m.api.katecToScreen(p).y / h
            Log2.add("지도 내 차 자리: 위에서 ${(y * 100).toInt()}%")
            if (y in 0f..0.4f) anchorY = 1 - CAR_Y
        }
    }

    private fun stop(why: String) { hide(); failed(why) }

    fun hide() {
        if (tex == null) return
        MapFeed.onRoutes = null; MapFeed.onMove = null
        val t = tex; val m = map
        tex = null; map = null; prefs.mapTrying = false
        m?.close?.invoke()
        t?.let { root.removeView(it) }
        car?.let { root.removeView(it) }; car = null
        if (m != null) Log2.add("지도 꺼짐")
    }

    companion object {
        private const val NONE = "카카오 지도 답 없음"
        private val MAIN = Handler(Looper.getMainLooper())
        /** 그림을 확인하는 때(초) */
        private val CHECKS = listOf(3, 6, 12, 25)
        private const val LAST = 12
        /** 작을수록 가까이. 카카오 완성 화면의 처음 값이 1 */
        /** 내 차가 놓이는 높이(위에서부터). v115 사진에서 길이 이 높이에서 가운데를 지남 */
        const val CAR_Y = 0.8f
        val ZOOMS = floatArrayOf(0.5f, 0.75f, 1f, 1.5f, 2.5f, 4f, 7f)
        const val START = 2
        /** 지도 그림을 어디서 받는지. 암호화 안 된 주소(http)면 이 앱이 막으므로 원인을 가릴 때 봄 */
        private fun source() = runCatching {
            val c = Class.forName("com.kakaomobility.knsdk.q0.a")
            address(c.getMethod("g").invoke(null) as String, c.getMethod("h").invoke(null) as Int)
        }.getOrDefault("모름")
        internal fun address(url: String, port: Int) = if (url.isBlank()) "주소 없음" else runCatching { java.net.URI(if ("://" in url) url else "none://$url").let { "${it.scheme}://${it.host} $port" } }.getOrDefault("모름")
    }
}

/** 내 차: 녹색 길 위에서도 보이게 검은 테두리를 두른 노란 화살표. 끝이 아니라 몸통 가운데가 내 자리 */
class Car(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND; style = Paint.Style.FILL_AND_STROKE }
    private val a = Path()
    override fun onDraw(c: Canvas) {
        val r = height * 0.085f; val x = width / 2f; val y = height * MapPane.CAR_Y
        a.rewind(); a.moveTo(x, y - r); a.lineTo(x + r * .8f, y + r); a.lineTo(x, y + r * .5f); a.lineTo(x - r * .8f, y + r); a.close()
        p.strokeWidth = r * .4f; p.color = Color.BLACK; c.drawPath(a, p)
        p.strokeWidth = r * .06f; p.color = Color.rgb(255, 230, 0); c.drawPath(a, p)
    }
}
