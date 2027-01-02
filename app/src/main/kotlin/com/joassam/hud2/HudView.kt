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
    private val ink get() = COLORS[s.color.coerceIn(0, COLORS.lastIndex)]
    private val hits = ArrayList<Pair<RectF, () -> Unit>>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val hideBar = Runnable { bar = false; invalidate() }

    init { contentDescription = "운전 화면" }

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
        if (w > maxW) p.textSize = maxOf(size * maxW / w * 0.99f, size * 0.6f)
        var u = t
        if (p.measureText(u) > maxW) { while (u.length > 1 && p.measureText("$u…") > maxW) u = u.dropLast(1); u += "…" }
        draw(c, u, x, y)
    }

    /** 유리에 비치면 가는 획부터 안 보이므로 획을 굵게. 한글은 획 사이가 좁아 숫자만큼 굵게 하면 메워져 뭉개지므로(조조 사진, v118) 조금만 굵게 하고 글자 사이를 벌림 */
    private fun draw(c: Canvas, t: String, x: Float, y: Float) {
        val align = p.textAlign; val size = p.textSize
        val runs = RUNS.findAll(t).map { it.value }.toList()
        fun wide(r: String) { p.letterSpacing = if (han(r)) HAN_GAP else 0f }
        val w = runs.map { wide(it); p.measureText(it) }
        // 벌린 만큼 넓어졌으면 그만큼 줄여 정해진 폭을 넘지 않게 함
        p.letterSpacing = 0f; val plain = p.measureText(t); val k = if (w.sum() > plain) plain / w.sum() else 1f
        p.textSize = size * k; p.textAlign = Paint.Align.LEFT; p.strokeJoin = Paint.Join.ROUND; p.style = Paint.Style.FILL_AND_STROKE
        var at = x - when (align) { Paint.Align.RIGHT -> w.sum() * k; Paint.Align.CENTER -> w.sum() * k / 2; else -> 0f }
        runs.forEachIndexed { i, r -> wide(r); p.strokeWidth = p.textSize * if (han(r)) HAN_BOLD else BOLD; c.drawText(r, at, y, p); at += w[i] * k }
        p.letterSpacing = 0f; p.textSize = size; p.textAlign = align; p.style = Paint.Style.FILL
    }
    private fun han(r: String) = r[0] in '가'..'힣'

    override fun onDraw(c: Canvas) {
        hits.clear()
        val w = width.toFloat(); val h = height.toFloat(); val m = h * 0.06f
        // 지도가 켜져 있으면 왼쪽을 비워 뒤의 지도가 보이게 함
        val map = s.map && s.list.isEmpty()
        p.style = Paint.Style.FILL; p.color = Color.BLACK
        c.drawRect(if (map) w * MAP_PART else 0f, 0f, w, h, p)
        if (s.list.isNotEmpty()) list(c, w, h, m) else if (map) side(c, w, h) else drive(c, w, h, m)
        val earOk = s.ear == "듣는 중"
        if (map) { if (s.listening && s.message.isEmpty()) strip(c, listOf(if (earOk) "● 말씀하세요" else s.ear), w, h, m) }
        else if (s.message.isEmpty() || s.list.isNotEmpty())
            text(c, if (s.listening && earOk) "● 말씀하세요" else s.ear, m, h * 0.965f, h * 0.075f, if (s.listening) ink.note else if (earOk) ink.main else ORANGE, w * 0.6f)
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
        val n = s.nav; val mid = w * 0.65f; val k = SIZES[s.size.coerceIn(0, SIZES.lastIndex)]
        val note = s.message.lines().filter { it.isNotBlank() }.take(2)
        // 왼쪽: 회전, 그 아래 도로 이름·다음 회전·남은 거리를 자리에 맞는 만큼 크게
        if (n.guiding && n.turn.isNotEmpty()) {
            val r = h * 0.18f
            if (n.angle != null) arrow(c, m + r, h * 0.23f, r, n.angle)
            val tx = if (n.angle != null) m + r * 2.25f else m
            text(c, meters(n.turnMeters), tx, h * 0.21f, h * 0.2f, ink.turn, mid - tx)
            text(c, n.turn, tx, h * 0.375f, minOf(h * 0.13f * k, h * 0.155f), ink.main, mid - tx)
            val left = if (n.leftMeters >= 0) meters(n.leftMeters) + (if (n.leftSeconds >= 0) "  ${time(n.leftSeconds)}  ${arrive(n.leftSeconds)}" else "") else ""
            val next = if (n.nextTurn.isNotEmpty()) "다음 ${n.nextTurn}" + (if (n.nextMeters >= 0) " ${meters(n.nextMeters)}" else "") else ""
            // 알림이 떠 있으면 아래쪽을 비움. 자리가 모자라면 다음 회전, 도로 이름 순서로 뺌
            val size = h * 0.115f * k; val step = size * 1.2f; val lane = n.lanes.isNotEmpty() && note.isEmpty()
            val top = h * if (lane) 0.67f else 0.41f // 차로가 나오면 그 아래부터 씀
            if (lane) lanes(c, n.lanes, m, h * 0.42f, mid - m, h * 0.22f)
            val room = h * (if (note.isEmpty()) 0.88f else 0.7f) - top
            val fit = (room / step + 0.05f).toInt()
            val road = if (n.rest.isNotEmpty() && n.restMeters in 0..n.turnMeters) "${n.rest} ${meters(n.restMeters)}" else n.road // 회전이 아직 멀면 다음 휴게소를 보여 줌
            val rows = listOf(road, next, left).filter { it.isNotEmpty() }.toMutableList()
            for (x in listOf(next, road)) if (rows.size > fit) rows.remove(x)
            rows.take(maxOf(fit, 1)).forEachIndexed { i, t -> text(c, t, m, top + step * (i + 0.92f), size, ink.main, mid - m) }
        } else if (s.goal != null) {
            val g = s.goal!!; val r = h * 0.18f
            if (g.angle != null) arrow(c, m + r, h * 0.23f, r, g.angle)
            val tx = if (g.angle != null) m + r * 2.25f else m
            text(c, if (g.meters < 0) "목적지" else meters(g.meters), tx, h * 0.21f, h * 0.2f, ink.turn, mid - tx)
            text(c, "목적지 근처", tx, h * 0.375f, h * 0.13f, ink.main, mid - tx)
            text(c, g.name, m, h * 0.55f, minOf(h * 0.13f * k, h * 0.16f), ink.main, mid - m)
            if (note.isEmpty()) text(c, g.address, m, h * 0.71f, h * 0.1f, ink.main, mid - m)
        } else text(c, if (n.guiding) "길안내를 준비하는 중" else if (s.listening) "듣고 있습니다" else "\"하이 조아\" 하고 불러 주세요", m, h * 0.3f, h * 0.12f, ink.main, mid - m)
        // 오른쪽: 속도와 단속
        val over = n.limit > 0 && s.speed > n.limit
        val right = w - m; val x0 = mid + m
        text(c, if (s.speed < 0) "--" else "${s.speed}", right, h * 0.34f, h * 0.38f, if (over) RED else ink.main, right - x0, Paint.Align.RIGHT)
        text(c, if (s.speed < 0) "위치 찾는 중" else "km/h", right, h * 0.45f, h * 0.08f, ink.main, right - x0, Paint.Align.RIGHT)
        if (n.camera.isNotEmpty()) {
            val r = h * 0.12f; val cy = h * 0.6f; val tx = if (n.limit > 0) x0 + r * 2.2f else x0
            if (n.limit > 0) {
                p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.18f; p.color = RED; c.drawCircle(x0 + r, cy, r * 0.9f, p)
                text(c, "${n.limit}", x0 + r, cy + r * 0.33f, r * 0.95f, ink.main, r * 1.4f, Paint.Align.CENTER)
            }
            val avg = n.sectionAverage >= 0
            text(c, if (avg) "평균 ${n.sectionAverage}" else meters(n.cameraMeters), tx, cy + h * 0.04f, h * 0.12f,
                if (n.limit in 1 until n.sectionAverage) RED else ink.main, right - tx)
            if (note.isEmpty()) text(c, n.camera, right, h * 0.83f, h * 0.1f, ink.note, right - x0, Paint.Align.RIGHT)
        } else if (n.danger.isNotEmpty()) {
            text(c, meters(n.dangerMeters), right, h * 0.64f, h * 0.12f, ink.main, right - x0, Paint.Align.RIGHT)
            if (note.isEmpty()) text(c, n.danger, right, h * 0.8f, h * 0.11f, ORANGE, right - x0, Paint.Align.RIGHT)
        }
        note(c, note, w, h, m)
    }

    /** 지도 옆 좁은 자리: 다음 회전, 속도, 단속, 남은 거리 */
    private fun side(c: Canvas, w: Float, h: Float) {
        val n = s.nav; val x = w * MAP_PART + h * 0.04f; val right = w - h * 0.05f; val room = right - x
        val note = s.message.lines().filter { it.isNotBlank() }.take(2)
        val goal = s.goal
        val angle = if (n.guiding) n.angle else goal?.angle
        val far = if (n.guiding) meters(n.turnMeters) else if (goal != null) (if (goal.meters < 0) "목적지" else meters(goal.meters)) else ""
        if (far.isNotEmpty()) {
            val r = h * 0.12f
            if (angle != null) arrow(c, x + r, h * 0.15f, r, angle)
            val tx = if (angle != null) x + r * 2.2f else x
            text(c, far, tx, h * 0.2f, h * 0.17f, ink.turn, right - tx)
            text(c, if (n.guiding) n.turn else goal!!.name, x, h * 0.36f, h * 0.11f, ink.main, room)
        }
        val over = n.limit > 0 && s.speed > n.limit
        val sx = if (n.camera.isNotEmpty() && n.limit > 0) x + h * 0.24f else x
        text(c, if (s.speed < 0) "--" else "${s.speed}", right, h * 0.66f, h * 0.31f, if (over) RED else ink.main, right - sx, Paint.Align.RIGHT)
        if (n.camera.isNotEmpty()) {
            if (n.limit > 0) {
                val r = h * 0.1f; p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.18f; p.color = RED; c.drawCircle(x + r, h * 0.55f, r * 0.9f, p)
                text(c, "${n.limit}", x + r, h * 0.55f + r * 0.33f, r * 0.95f, ink.main, r * 1.4f, Paint.Align.CENTER)
            }
            text(c, n.camera + " " + if (n.sectionAverage >= 0) "평균 ${n.sectionAverage}" else meters(n.cameraMeters), x, h * 0.79f, h * 0.085f, if (n.limit in 1 until n.sectionAverage) RED else ink.note, room)
        }
        else if (n.danger.isNotEmpty()) text(c, "${n.danger} ${meters(n.dangerMeters)}", x, h * 0.79f, h * 0.085f, ORANGE, room)
        if (n.lanes.isNotEmpty() && note.isEmpty()) lanes(c, n.lanes, x, h * 0.84f, room, h * 0.14f)
        else if (n.guiding && n.leftMeters >= 0) text(c, meters(n.leftMeters) + if (n.leftSeconds >= 0) "  ${arrive(n.leftSeconds)}" else "", x, h * 0.93f, h * 0.1f, ink.main, room)
        else if (s.speed < 0) text(c, "위치 찾는 중", x, h * 0.93f, h * 0.09f, ink.main, room)
        if (note.isNotEmpty()) strip(c, note, w, h, h * 0.06f)
    }

    /** 지도 위에 알림을 쓸 때는 아래쪽을 검게 깔고 씀 */
    private fun strip(c: Canvas, t: List<String>, w: Float, h: Float, m: Float) {
        p.style = Paint.Style.FILL; p.color = Color.BLACK; c.drawRect(0f, h * 0.71f, w, h, p)
        note(c, t, w, h, m)
    }

    /** 알림은 아래쪽 전체를 씀. 한 줄에 안 들어가면 두 줄로 나눔 */
    private fun note(c: Canvas, note: List<String>, w: Float, h: Float, m: Float) {
        if (note.isEmpty()) return
        val big = h * 0.105f; p.textSize = big
        val l = if (note.size == 1 && p.measureText(note[0]) > w - 2 * m) {
            val t = note[0]; val cut = t.indices.filter { t[it] == ' ' }.minByOrNull { Math.abs(it - t.length / 2) }
            if (cut == null) note else listOf(t.take(cut), t.drop(cut + 1))
        } else note
        l.forEachIndexed { i, t -> text(c, t, w / 2, h * (if (l.size == 1) 0.88f else 0.825f + i * 0.125f), big, ink.note, w - 2 * m, Paint.Align.CENTER) }
    }

    private fun list(c: Canvas, w: Float, h: Float, m: Float) {
        text(c, if (s.list.size == 1 && !s.ask.startsWith("이어서")) "여기가 맞나요?" else s.ask, m, h * 0.115f, h * 0.1f, ink.note, w - 2 * m)
        val row = h * 0.25f
        s.list.forEachIndexed { i, q ->
            val top = h * 0.135f + i * row
            text(c, "${i + 1}", m, top + row * 0.72f, row * 0.75f, ink.turn, m * 3)
            val x = m + h * 0.16f; val d = meters(q.meters); val name = row * 0.5f
            p.textSize = name; val dw = if (d.isEmpty()) 0f else p.measureText(d) + m
            text(c, q.name, x, top + row * 0.5f, name, ink.main, w - x - m - dw)
            text(c, q.address, x, top + row * 0.88f, row * 0.32f, ink.main, w - x - m)
            text(c, d, w - m, top + row * 0.5f, name, ink.main, h * 0.5f, Paint.Align.RIGHT)
            hits.add(RectF(0f, top, w, top + row) to { onPick(i) })
        }
    }

    /** 차로: 갈 차로는 밝고 크게, 나머지는 흐린 선으로. 유리에서는 밝기 차이보다 모양 차이가 잘 보여 밑줄도 그음 */
    private fun lanes(c: Canvas, l: List<Lane>, x: Float, y: Float, w: Float, h: Float) {
        val cell = minOf(w / l.size, h * 1.05f)
        l.forEachIndexed { i, a ->
            val cx = x + cell * (i + 0.5f); val r = minOf(cell, h) * 0.4f; val cy = y + r * 1.05f
            if (a.go != null) { thin(c, cx, cy, r, a.go, ink.turn, 0.34f); p.style = Paint.Style.FILL; p.color = ink.turn; c.drawRect(cx - cell * 0.38f, cy + r * 1.05f, cx + cell * 0.38f, cy + r * 1.25f, p) }
            else for (t in a.turns.ifEmpty { listOf(0) }) thin(c, cx, cy, r * 0.8f, t, FAINT, 0.16f)
        }
    }
    /** 차로용 화살표. 굵기와 색만 다르고 모양은 큰 화살표와 같음 */
    private fun thin(c: Canvas, cx: Float, cy: Float, r: Float, deg: Int, color: Int, line: Float) = arrow(c, cx, cy, r, deg, color, line)

    private fun arrow(c: Canvas, cx: Float, cy: Float, r: Float, deg: Int, color: Int = ink.turn, line: Float = 0.38f) {
        p.color = color; p.style = Paint.Style.STROKE; p.strokeWidth = r * line; p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.BUTT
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
        // 유리에 비치면 어두워지므로 밝은 색만 씀 (회색과 짙은 빨강은 잘 안 보임)
        val GREEN = Color.rgb(70, 255, 130); val YELLOW = Color.rgb(255, 230, 60); val RED = Color.rgb(255, 105, 90)
        val FAINT = Color.rgb(120, 150, 130)
        /** "3:25 도착". 오전·오후는 지금과 헷갈릴 일이 없어 뺌 */
        fun arrive(sec: Int, now: Long = System.currentTimeMillis()): String = java.util.Calendar.getInstance().apply { timeInMillis = now + sec * 1000L }.let {
            val h = it.get(java.util.Calendar.HOUR); "${if (h == 0) 12 else h}:%02d 도착".format(it.get(java.util.Calendar.MINUTE)) }
        val ORANGE = Color.rgb(255, 180, 70)
        /** 글씨 색. main: 대부분의 글씨, turn: 화살표와 거리, note: 알림과 단속. 흰색은 하얀 도로와 겹치면 안 보여 처음 색으로 쓰지 않음 */
        class Ink(val name: String, val main: Int, val turn: Int, val note: Int)
        /** 지도가 차지하는 너비 */
        const val MAP_PART = 0.6f
        val LIME = Color.rgb(0, 255, 80); private val SKY = Color.rgb(0, 225, 255); private val LEMON = Color.rgb(255, 230, 0)
        val COLORS = listOf(Ink("녹색", LIME, LIME, LEMON), Ink("노란색", LEMON, LEMON, LIME), Ink("하늘색", SKY, SKY, LEMON), Ink("하얀색", Color.WHITE, GREEN, YELLOW))
        /** 글씨 크기 단계: 작게, 보통, 크게, 가장 크게 */
        val SIZES = floatArrayOf(0.8f, 1f, 1.2f, 1.45f)
        /** 글자 크기에 대한 덧그리는 굵기. 한글은 따로 */
        const val BOLD = 0.045f; const val HAN_BOLD = 0.024f; const val HAN_GAP = 0.03f
        private val RUNS = Regex("[가-힣]+|[^가-힣]+")
        fun meters(m: Int) = when { m < 0 -> ""; m < 1000 -> "${if (m >= 100) m / 10 * 10 else m}m"; m < 10_000 -> "%.1fkm".format(m / 1000f); else -> "${m / 1000}km" }
        fun time(sec: Int): String { val x = (sec + 59) / 60; return if (x >= 60) "${x / 60}시간 ${x % 60}분" else "${x}분" }
    }
}
