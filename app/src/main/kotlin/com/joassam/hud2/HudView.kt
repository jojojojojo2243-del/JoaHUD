package com.joassam.hud2

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

class HudView(c: Context) : View(c) {
    var onPick: (Int) -> Unit = {}
    var onEnd: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onFlip: () -> Unit = {}
    private var s = Screen()
    private var bar = false
    private val hits = ArrayList<Pair<RectF, () -> Unit>>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val hideBar = Runnable { bar = false; invalidate() }

    init { setBackgroundColor(Color.BLACK); contentDescription = "운전 화면" }

    fun show(x: Screen) { if (x.list != s.list) hits.clear(); s = x; invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val hit = hits.lastOrNull { it.first.contains(e.x, e.y) }
            if (hit != null) hit.second() else { bar = !bar; removeCallbacks(hideBar); if (bar) postDelayed(hideBar, 8000); invalidate() }
            performClick()
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    /** 폭을 넘으면 글자를 줄이고, 그래도 넘으면 끝을 자름 */
    private fun text(c: Canvas, t: String, x: Float, y: Float, size: Float, color: Int, maxW: Float, align: Paint.Align = Paint.Align.LEFT) {
        if (t.isEmpty()) return
        p.style = Paint.Style.FILL; p.color = color; p.textAlign = align; p.textSize = size
        val w = p.measureText(t)
        if (w > maxW) p.textSize = maxOf(size * maxW / w, size * 0.6f)
        var u = t
        if (p.measureText(u) > maxW) { while (u.length > 1 && p.measureText("$u…") > maxW) u = u.dropLast(1); u += "…" }
        c.drawText(u, x, y, p)
    }

    override fun onDraw(c: Canvas) {
        hits.clear()
        val w = width.toFloat(); val h = height.toFloat(); val m = h * 0.06f
        if (s.list.isNotEmpty()) list(c, w, h, m) else drive(c, w, h, m)
        val earOk = s.ear == "듣는 중"
        text(c, if (s.listening && earOk) "● 말씀하세요" else s.ear, m, h - m * 0.7f, h * 0.05f, if (s.listening) YELLOW else if (earOk) DIM else ORANGE, w * 0.45f)
        if (bar) {
            val b = listOf("좌우 뒤집기" to onFlip, "안내 끝내기" to { bar = false; onEnd() }, "모두 끄기" to onClose)
            val bw = w / 3
            b.forEachIndexed { i, (t, f) ->
                val r = RectF(i * bw + 8, h * 0.8f, (i + 1) * bw - 8, h - 8)
                p.style = Paint.Style.FILL; p.color = Color.rgb(45, 45, 45); c.drawRoundRect(r, 16f, 16f, p)
                text(c, t, r.centerX(), r.centerY() + h * 0.025f, h * 0.07f, Color.WHITE, bw * 0.85f, Paint.Align.CENTER)
                hits.add(r to f)
            }
        }
    }

    private fun drive(c: Canvas, w: Float, h: Float, m: Float) {
        val n = s.nav; val mid = w * 0.52f
        // 왼쪽: 회전
        if (n.guiding && n.turn.isNotEmpty()) {
            val r = h * 0.19f
            if (n.angle != null) arrow(c, m + r, h * 0.27f, r, n.angle)
            val tx = if (n.angle != null) m + r * 2.25f else m
            text(c, meters(n.turnMeters), tx, h * 0.27f, h * 0.17f, GREEN, mid - tx)
            text(c, n.turn, tx, h * 0.39f, h * 0.085f, Color.WHITE, mid - tx)
            text(c, n.road, m, h * 0.57f, h * 0.075f, Color.WHITE, mid - m)
            if (n.nextTurn.isNotEmpty()) text(c, "다음 ${n.nextTurn}" + if (n.nextMeters >= 0) " ${meters(n.nextMeters)}" else "", m, h * 0.67f, h * 0.06f, DIM, mid - m)
            if (n.leftMeters >= 0) text(c, "남은 거리 ${meters(n.leftMeters)}" + if (n.leftSeconds >= 0) "  ${time(n.leftSeconds)}" else "", m, h * 0.78f, h * 0.065f, Color.WHITE, mid - m)
        } else text(c, if (n.guiding) "길안내를 준비하는 중" else "\"하이 조아\" 하고 불러 주세요", m, h * 0.3f, h * 0.075f, DIM, mid - m)
        // 오른쪽: 속도와 단속
        val over = n.limit > 0 && s.speed > n.limit
        val right = w - m
        text(c, if (s.speed < 0) "--" else "${s.speed}", right, h * 0.42f, h * 0.42f, if (over) RED else Color.WHITE, right - mid - m, Paint.Align.RIGHT)
        text(c, if (s.speed < 0) "위치 찾는 중" else "km/h", right, h * 0.51f, h * 0.055f, DIM, w * 0.3f, Paint.Align.RIGHT)
        if (n.camera.isNotEmpty()) {
            val r = h * 0.115f; val cx = mid + m + r; val cy = h * 0.68f; val tx = if (n.limit > 0) cx + r * 1.3f else mid + m
            if (n.limit > 0) {
                p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.18f; p.color = RED; c.drawCircle(cx, cy, r * 0.9f, p)
                text(c, "${n.limit}", cx, cy + r * 0.3f, r * 0.85f, Color.WHITE, r * 1.4f, Paint.Align.CENTER)
            }
            text(c, n.camera, tx, h * 0.665f, h * 0.075f, YELLOW, right - tx)
            text(c, if (n.sectionAverage >= 0) "구간 평균 ${n.sectionAverage}" else meters(n.cameraMeters), tx, h * 0.76f, h * 0.08f,
                if (n.limit in 1 until n.sectionAverage) RED else Color.WHITE, right - tx)
        }
        s.message.lines().filter { it.isNotBlank() }.take(2).let { l ->
            l.forEachIndexed { i, t -> text(c, t, w / 2, h * (if (l.size == 1) 0.88f else 0.85f) + i * h * 0.055f, h * (if (i == 0) 0.065f else 0.045f), YELLOW, w - 2 * m, Paint.Align.CENTER) }
        }
    }

    private fun list(c: Canvas, w: Float, h: Float, m: Float) {
        text(c, "몇 번으로 갈까요?", m, h * 0.12f, h * 0.08f, YELLOW, w - 2 * m)
        val row = h * 0.185f
        s.list.forEachIndexed { i, q ->
            val top = h * 0.16f + i * row
            text(c, "${i + 1}", m, top + row * 0.68f, row * 0.7f, GREEN, m * 2)
            val x = m + h * 0.13f; val d = meters(q.meters)
            text(c, q.name, x, top + row * 0.45f, row * 0.42f, Color.WHITE, w - x - m - h * 0.3f)
            text(c, q.address, x, top + row * 0.82f, row * 0.27f, DIM, w - x - m)
            text(c, d, w - m, top + row * 0.45f, row * 0.36f, Color.WHITE, h * 0.28f, Paint.Align.RIGHT)
            hits.add(RectF(0f, top, w, top + row) to { onPick(i) })
        }
    }

    private fun arrow(c: Canvas, cx: Float, cy: Float, r: Float, deg: Int) {
        p.color = GREEN; p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.3f; p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.BUTT
        val head: Path
        if (deg == 180) {
            c.drawPath(Path().apply { moveTo(cx + r * 0.45f, cy + r * 0.9f); lineTo(cx + r * 0.45f, cy - r * 0.2f)
                arcTo(RectF(cx - r * 0.45f, cy - r * 0.65f, cx + r * 0.45f, cy + r * 0.25f), 0f, -180f); lineTo(cx - r * 0.45f, cy + r * 0.3f) }, p)
            head = Path().apply { moveTo(cx - r * 0.95f, cy + r * 0.25f); lineTo(cx + r * 0.05f, cy + r * 0.25f); lineTo(cx - r * 0.45f, cy + r * 0.85f); close() }
        } else {
            val a = Math.toRadians(deg.toDouble()); val dx = Math.sin(a).toFloat(); val dy = -Math.cos(a).toFloat()
            c.drawPath(Path().apply { if (deg in 1..359) { moveTo(cx, cy + r * 0.9f); lineTo(cx, cy) } else moveTo(cx, cy + r * 0.9f); lineTo(cx + dx * r * 0.5f, cy + dy * r * 0.5f) }, p)
            head = Path().apply { moveTo(cx + dx * r, cy + dy * r); val bx = cx + dx * r * 0.4f; val by = cy + dy * r * 0.4f
                lineTo(bx - dy * r * 0.5f, by + dx * r * 0.5f); lineTo(bx + dy * r * 0.5f, by - dx * r * 0.5f); close() }
        }
        p.style = Paint.Style.FILL; c.drawPath(head, p)
    }

    companion object {
        val GREEN = Color.rgb(25, 224, 106); val YELLOW = Color.rgb(255, 214, 40); val RED = Color.rgb(255, 64, 64)
        val ORANGE = Color.rgb(255, 150, 40); val DIM = Color.rgb(165, 165, 165)
        fun meters(m: Int) = when { m < 0 -> ""; m < 1000 -> "${if (m >= 100) m / 10 * 10 else m}m"; m < 10_000 -> "%.1fkm".format(m / 1000f); else -> "${m / 1000}km" }
        fun time(sec: Int): String { val x = (sec + 59) / 60; return if (x >= 60) "${x / 60}시간 ${x % 60}분" else "${x}분" }
    }
}
