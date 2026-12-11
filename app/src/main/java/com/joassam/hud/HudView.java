package com.joassam.hud;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.Base64;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** HUD 화면 그리기: 큰 화살표 + 남은 거리 + 안내문구 + 속도 */
public class HudView extends View {

    private NavData nav;
    private long lastRecv = 0;
    private float speed = -1f;
    private int color = Color.rgb(0, 255, 102);
    private float speedScale = 1.8f; // 길안내 중 속도 글자 배율

    public void setSpeedScale(float s) {
        speedScale = s;
        invalidate();
    }

    private Bitmap iconBmp;
    private Bitmap frame;
    private long lastFrame = 0;
    private String iconSrc = "";

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.KOREA);

    public HudView(Context c) {
        super(c);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        setClickable(true);
    }


    public void setColor(int c) {
        color = c;
        invalidate();
    }

    private boolean alertsOn = true;

    /** 음성 "경고 꺼/켜": 단속카메라·어린이보호구역 경고 표시 */
    public void setAlertsOn(boolean on) {
        alertsOn = on;
        invalidate();
    }

    public float speedNow() {
        return speed;
    }

    public void setSpeed(float kmh) {
        setGpsSpeed(kmh, -1f);
    }

    // ───────── 2번: 속도 정확하게 (GPS + 티맵 속도 섞기, 튀는 값 거르기) ─────────
    private float gpsKmh = -1f;
    private float gpsAcc = -1f;   // GPS 속도 오차(m/s), 모르면 -1
    private long gpsAt = 0;
    private long speedAt = 0;

    /** GPS 속도 수신 (accMs: 폰이 알려 주는 속도 오차, 모르면 -1) */
    public void setGpsSpeed(float kmh, float accMs) {
        long now = System.currentTimeMillis();
        advanceOdo(now);
        gpsKmh = kmh;
        gpsAcc = accMs;
        gpsAt = now;
        updateSpeed(now);
        invalidate();
    }

    /** 티맵 공식 연동이 지금 살아 있음 (최근 3초 안에 받음) */
    private boolean edcFresh(long now) {
        return nav != null && nav.active && "edc".equals(nav.pkg) && now - lastRecv < 3000;
    }

    private void updateSpeed(long now) {
        // GPS가 2.5초 안에 왔고 오차가 작으면(시속 ±9km 이내) GPS가 가장 빠르고 정확
        boolean gpsFresh = gpsAt > 0 && now - gpsAt < 2500;
        boolean gpsGood = gpsFresh && (gpsAcc < 0 || gpsAcc <= 2.5f);
        // 터널·지하차도처럼 GPS가 끊기거나 흐려지면 티맵 속도(티맵이 지도에 맞춰 계속 추정)를 씀
        boolean edcOk = edcFresh(now) && nav.navSpeed > 0;
        float target;
        if (gpsGood) target = gpsKmh;
        else if (edcOk) target = nav.navSpeed;
        else if (gpsFresh) target = gpsKmh;
        else return; // 둘 다 없으면 마지막 값 유지
        if (target < 3f) target = 0f; // 서 있을 때 GPS가 1~2km/h로 떨리는 것 없앰
        if (speed < 0 || speedAt == 0) {
            speed = target;
        } else {
            // 차는 1초에 시속 15km보다 빨리 붙거나 40km보다 빨리 줄 수 없음 → 그보다 큰 변화는 GPS 튐
            float dt = Math.min(Math.max((now - speedAt) / 1000f, 0.1f), 2f);
            float step = Math.max(Math.min(target - speed, 15f * dt), -40f * dt);
            float next = speed + step;
            // 살짝 부드럽게 (숫자가 1~2씩 계속 흔들리지 않게)
            speed = Math.abs(target - next) < 0.5f ? next : speed + (next - speed) * 0.7f;
            if (target == 0f && speed < 3f) speed = 0f;
        }
        speedAt = now;
    }

    // ───────── 1번: 회전까지 거리 — 티맵이 1초에 한 번 보내는 사이를 내 속도로 채움 ─────────
    private int baseDist = 0;     // 마지막으로 받은 회전까지 거리(m)
    private int baseSdi = 0;      // 마지막으로 받은 단속카메라까지 거리(m)
    private double odo = 0;       // 내가 달린 거리 누적(m)
    private double baseOdo = 0;   // 거리를 받은 순간의 누적값
    private long odoAt = 0;
    private long baseAt = 0;      // 새 거리를 받은 시각
    private String lastRaw = "";  // 마지막으로 받은 거리 원문 (같은 값을 1초마다 다시 보내는 것 구별용)

    /** 지금까지 달린 거리 누적 (새 거리를 받은 뒤 6초까지만 — 그보다 오래 안 바뀌면 더 줄이지 않음) */
    private void advanceOdo(long now) {
        if (odoAt > 0 && speed > 0 && now - baseAt < 6000) {
            float dt = Math.min((now - odoAt) / 1000f, 1f);
            if (dt > 0) odo += speed / 3.6f * dt;
        }
        odoAt = now;
    }

    /** 받은 거리에서 그 뒤로 달린 만큼 뺀 지금 거리 */
    private int liveMeters(int base) {
        if (base <= 0) return base;
        return (int) Math.max(0, Math.round(base - (odo - baseOdo)));
    }

    /** 티맵과 같은 모양: 1km 이상 "1.2km", 그 아래 10m 단위 */
    static String fmtDist(int m) {
        if (m >= 1000) return String.format(Locale.KOREA, "%.1fkm", m / 1000f);
        return (m / 10 * 10) + "m";
    }

    /** "300m", "1.2km", "1,200 m" → 미터 (못 읽으면 0) */
    static int parseMeters(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher mt = java.util.regex.Pattern
                .compile("(\\d+(?:[.,]\\d+)?)\\s*(km|킬로미터|m|미터)", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(s.trim());
        if (!mt.find()) return 0;
        String num = mt.group(1);
        String unit = mt.group(2).toLowerCase(Locale.ROOT);
        boolean km = unit.startsWith("k") || unit.startsWith("킬");
        try {
            if (km) return Math.round(Float.parseFloat(num.replace(',', '.')) * 1000f);
            return Math.round(Float.parseFloat(num.replace(",", "")));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 그리기 직전: 화면에 쓸 거리를 지금 값으로 */
    private void applyLiveDist(long now) {
        if (nav == null || !nav.active) return;
        advanceOdo(now);
        if (baseDist > 0) nav.dist = fmtDist(liveMeters(baseDist));
        if (baseSdi > 0) nav.sdiDist = Math.max(1, liveMeters(baseSdi)); // 0이 되면 카메라가 사라지므로 다음 값이 올 때까지 1m로
    }

    /** 티맵 화면 조각 수신 */
    public void setFrame(Bitmap b) {
        frame = b;
        lastFrame = System.currentTimeMillis();
        invalidate();
    }

    public void setNav(NavData d) {
        long now = System.currentTimeMillis();
        advanceOdo(now);
        int shown = nav != null && baseDist > 0 ? liveMeters(baseDist) : -1;
        boolean sameTurn = nav != null && nav.active && d.active
                && String.valueOf(nav.dir).equals(d.dir) && String.valueOf(nav.text).equals(d.text);
        int got = d.distM > 0 ? d.distM : parseMeters(d.dist);
        String raw = d.distM + "|" + d.dist + "|" + d.sdiDist;
        if (sameTurn && raw.equals(lastRaw) && baseDist > 0) {
            // 알림 방식은 같은 값을 1초마다 다시 보냄 → 새 값이 아니므로 지금까지 줄여 온 거리를 그대로 이어 감
            nav = d;
            lastRecv = now;
            applyLiveDist(now);
            updateSpeed(now);
            invalidate();
            return;
        }
        lastRaw = raw;
        // 같은 회전인데 새 값이 조금(30m 안) 더 멀면 GPS 오차 → 거리가 뒤로 늘어나 보이지 않게 지금 값 유지
        if (sameTurn && shown >= 0 && got > shown && got - shown < 30) got = shown;
        baseDist = got;
        baseSdi = d.sdiDist;
        baseOdo = odo;
        baseAt = now;
        nav = d;
        lastRecv = now;
        if (got > 0) nav.dist = fmtDist(got);
        updateSpeed(now);
        if (d.icon != null && !d.icon.isEmpty()) {
            if (!d.icon.equals(iconSrc)) {
                try {
                    byte[] b = Base64.decode(d.icon, Base64.DEFAULT);
                    iconBmp = BitmapFactory.decodeByteArray(b, 0, b.length);
                    iconSrc = d.icon;
                } catch (Exception e) {
                    iconBmp = null;
                }
            }
        } else {
            iconBmp = null;
            iconSrc = "";
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        c.drawColor(Color.BLACK);
        drawMic(c, w, h);
        boolean landscape = w > h;
        long now = System.currentTimeMillis();
        applyLiveDist(now);
        boolean stale = lastRecv == 0 || now - lastRecv > 6000;
        boolean guiding = nav != null && nav.active && !stale;

        stroke.setColor(color);
        fill.setColor(color);

        // 인터넷·화면 찍기가 잠깐 끊겨도 마지막 안내판을 15초 동안 그대로 보여 줌 (깜빡임·빈 화면 방지)
        boolean hasFrame = frame != null && now - lastFrame < 15_000;

        // ── 가로 화면: 순정 HUD 스타일 (왼쪽 회전안내 · 가운데 큰 속도 · 위 시계) ──
        // 티맵 미니 창이 화면에 있으면 그 자리를 피해서, 남은 가장 넓은 빈 곳에 HUD 전체를 그림
        RectF area = freeArea(w, h);
        if (area != null) {
            c.save();
            c.translate(area.left, area.top);
            c.clipRect(0, 0, area.width(), area.height());
            int aw = (int) area.width(), ah = (int) area.height();
            boolean land = aw > ah;
            if (land) drawLandscapeHud(c, aw, ah, guiding, stale, hasFrame);
            else drawPortraitHud(c, aw, ah, guiding, stale, hasFrame);
            drawPublicAlert(c, aw, ah, land, guiding);
            c.restore();
            postInvalidateDelayed(500);
            return;
        }
        if (landscape) {
            drawLandscapeHud(c, w, h, guiding, stale, hasFrame);
            drawPublicAlert(c, w, h, true, guiding);
            if (TmapA11yService.miniAt > 0) postInvalidateDelayed(1000);
            return;
        }
        if (!landscape) {
            drawPortraitHud(c, w, h, guiding, stale, hasFrame);
            drawPublicAlert(c, w, h, false, guiding);
            if (TmapA11yService.miniAt > 0) postInvalidateDelayed(1000);
            return;
        }

        // 티맵 화면 전송 모드: 받은 안내판을 그대로 크게
        if (hasFrame) {
            float mx = w * 0.06f, top0 = h * 0.06f;
            float speedH = Math.min(h * 0.09f * speedScale, h * 0.35f);
            float bottom0 = h * 0.86f - speedH * 1.2f;
            float availW = w - 2 * mx, availH = bottom0 - top0;
            float sc = Math.min(availW / frame.getWidth(), availH / frame.getHeight());
            float fw = frame.getWidth() * sc, fh = frame.getHeight() * sc;
            float left = (w - fw) / 2f, top = top0 + (availH - fh) / 2f;
            bmpPaint.setColorFilter(null);
            c.drawBitmap(frame, null, new RectF(left, top, left + fw, top + fh), bmpPaint);
            drawSpeed(c, w / 2f, h * 0.86f, speedH, false);
            return;
        }

        if (!guiding) {
            drawSpeed(c, w / 2f, h * 0.55f, Math.min(w, h) * 0.45f, true);
            text.setColor(Color.GRAY);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(Math.min(w, h) * 0.06f);
            // 앞유리엔 상태 문구를 띄우지 않음 (운전 중 눈길 뺏지 않게) — 시계만
            c.drawText(clock.format(new Date()), w / 2f, h * 0.82f, text);
            return;
        }

        {
            float sp = Math.min(h * 0.08f * speedScale, h * 0.2f);
            float shift = sp - h * 0.08f; // 속도가 커진 만큼 위 요소를 올림
            float size = Math.min(w * 0.7f, h * 0.36f);
            drawTurn(c, w / 2f, h * 0.24f - shift * 0.3f, size);
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(color);
            fitText(c, nav.dist, w / 2f, h * 0.55f - shift * 0.6f, w * 0.92f, h * 0.13f);
            text.setColor(Color.WHITE);
            fitText(c, nav.text, w / 2f, h * 0.64f - shift * 0.7f, w * 0.94f, h * 0.045f);
            text.setColor(Color.LTGRAY);
            fitText(c, nav.sub, w / 2f, h * 0.70f - shift * 0.75f, w * 0.94f, h * 0.035f);
            drawSpeed(c, w / 2f, h * 0.88f, sp, false);
        }
    }

    /**
     * 가로 HUD
     *  ┌──────────────────────────────────────┐
     *  │                               11:13  │
     *  │  ↰ 7.3km          64                 │
     *  │  교차로            📍 목적지           │
     *  └──────────────────────────────────────┘
     */
    private void drawLandscapeHud(Canvas c, int w, int h, boolean guiding, boolean stale, boolean hasFrame) {
        float pad = h * 0.08f;
        // 위: 시계 (오른쪽)
        text.setColor(color);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(h * 0.10f);
        c.drawText(clock.format(new Date()), w - pad, pad + h * 0.08f, text);
        if (guiding && !remainText().isEmpty()) {
            text.setTextAlign(Paint.Align.LEFT);
            text.setColor(Color.LTGRAY);
            text.setTextSize(h * 0.09f);
            c.drawText(remainText(), pad, pad + h * 0.08f, text);
        }

        float splitX = w * 0.60f;          // 왼쪽 안내 영역 끝 (안내판 크게)
        float speedCx = w * 0.80f;         // 속도 가운데
        float speedSize = Math.min(h * 0.36f * speedScale / 1.8f, h * 0.50f);
        // 속도 숫자는 오른쪽 칸 아래쪽에 — 위쪽 줄은 제한속도·단속카메라 표시 자리 (겹치지 않게)
        float speedBase = Math.min(h * 0.43f + speedSize * 0.74f, h * 0.84f) - speedSize * 0.35f;

        if (hasFrame) {
            // 차량 화면에서 잘라온 안내 카드를 왼쪽에
            float top0 = h * 0.08f, bottom0 = h * 0.96f;
            float availW = splitX - pad * 1.2f, availH = bottom0 - top0;
            float sc = Math.min(availW / frame.getWidth(), availH / frame.getHeight());
            float fw = frame.getWidth() * sc, fh = frame.getHeight() * sc;
            float left = pad, top = top0 + (availH - fh) / 2f;
            bmpPaint.setColorFilter(null);
            c.drawBitmap(frame, null, new RectF(left, top, left + fw, top + fh), bmpPaint);
        } else if (guiding) {
            // 순정 HUD처럼 초록 안내 카드: [화살표 + 거리] / [회전 지점]
            RectF card = new RectF(pad, h * 0.22f, splitX - pad * 0.5f, h * 0.86f);
            Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            cardPaint.setColor(Color.rgb(46, 125, 79));
            c.drawRoundRect(card, h * 0.05f, h * 0.05f, cardPaint);
            int saved = color;
            color = Color.WHITE;           // 카드 안은 흰 글씨·흰 화살표
            stroke.setColor(Color.WHITE);
            fill.setColor(Color.WHITE);
            float arrow = card.height() * 0.48f;
            float ax = card.left + pad * 0.4f + arrow * 0.5f, ay = card.top + card.height() * 0.36f;
            boolean hasArrow = (nav.dir != null && !nav.dir.equals("NONE")) || iconBmp != null;
            if (hasArrow) drawTurn(c, ax, ay, arrow);
            float dx = hasArrow ? ax + arrow * 0.6f : card.left + pad * 0.5f;
            text.setTextAlign(Paint.Align.LEFT);
            text.setColor(Color.WHITE);
            fitText(c, nav.dist, dx, card.top + card.height() * 0.50f, card.right - dx - pad * 0.3f, card.height() * 0.36f);
            // 구분선 아래: 회전 지점 이름(교차로 등)
            Paint line = new Paint();
            line.setColor(Color.argb(120, 255, 255, 255));
            float ly = card.top + card.height() * 0.64f;
            c.drawLine(card.left + pad * 0.3f, ly, card.right - pad * 0.3f, ly, line);
            if (nav.nextDir != null && !nav.nextDir.isEmpty() && !nav.nextDir.equals("NONE") && nav.nextDist > 0) {
                // 다음다음 회전: 작은 화살표 + 거리 (순정 HUD 아래칸)
                String keepDir = nav.dir;
                nav.dir = nav.nextDir;
                float na = card.height() * 0.24f;
                drawTurn(c, card.left + pad * 0.5f + na * 0.5f, card.top + card.height() * 0.80f, na);
                nav.dir = keepDir;
                String nd = nav.nextDist >= 1000 ? String.format(Locale.KOREA, "%.1fkm", nav.nextDist / 1000f) : nav.nextDist + "m";
                fitText(c, nd, card.left + pad * 0.5f + na * 1.2f, card.top + card.height() * 0.88f,
                        card.width() - na * 1.4f - pad, card.height() * 0.2f);
            } else {
                fitText(c, nav.text, card.left + pad * 0.5f, card.top + card.height() * 0.88f,
                        card.width() - pad, card.height() * 0.2f);
            }
            color = saved;
            stroke.setColor(color);
            fill.setColor(color);
        }
        // 안내가 없을 때 "신호 끊김" 같은 문구는 앞유리에 띄우지 않음

        // 가운데 큰 속도
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(speedColor());
        text.setTextSize(speedSize);
        String v = speed < 0 ? "--" : String.valueOf(Math.round(speed));
        c.drawText(v, speedCx, speedBase + speedSize * 0.35f, text);

        // 단속·위험 안내 문구가 있으면 오른쪽에 주황 삼각형 경고
        float[] sl = landSlots(w, h);
        if (guiding && nav.limit > 0 && !Alerts.inSection) drawLimit(c, sl[0], sl[1], sl[2]);
        if (guiding && nav.sdiDist > 0 && !Alerts.inSection) drawCamera(c, sl[3], sl[4], sl[5]);
        String all = (nav != null ? nav.text + " " + nav.sub : "");
        if (guiding && nav.sdiDist <= 0 && nav.limit <= 0 && all.matches(".*(단속|카메라|과속|사고|위험|어린이|보호구역).*")) {
            float tx = sl[3], ty = sl[4], ts = sl[5];
            Path tri = new Path();
            tri.moveTo(tx, ty - ts * 0.55f);
            tri.lineTo(tx + ts * 0.55f, ty + ts * 0.45f);
            tri.lineTo(tx - ts * 0.55f, ty + ts * 0.45f);
            tri.close();
            Paint warn = new Paint(Paint.ANTI_ALIAS_FLAG);
            warn.setColor(Color.rgb(255, 140, 0));
            c.drawPath(tri, warn);
            text.setColor(Color.BLACK);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(ts * 0.45f);
            c.drawText("!", tx, ty + ts * 0.32f, text);
        }

        // 속도 아래: 목적지
        if (guiding && !hasFrame && nav.sub != null && !nav.sub.isEmpty()) {
            text.setColor(Color.LTGRAY);
            text.setTextAlign(Paint.Align.CENTER);
            fitText(c, "◉ " + nav.sub, speedCx, h * 0.95f, w - splitX - pad, h * 0.06f);
        }
    }

    /**
     * 가로 HUD 오른쪽 칸의 위쪽 줄: [제한속도 원] [단속카메라 삼각형]
     * 속도 숫자는 그 아래라서 서로 겹치지 않음.
     * 반환: limX, limY, limR, camX, camY, camS
     */
    private float[] landSlots(int w, int h) {
        float splitX = w * 0.60f;
        float rowY = h * 0.28f;
        float limR = h * 0.085f;
        float camS = h * 0.13f;
        float limX = splitX + h * 0.06f + limR;
        float camX = limX + limR + h * 0.05f + camS * 0.55f;
        return new float[]{limX, rowY, limR, camX, rowY - camS * 0.05f, camS};
    }

    /**
     * 세로 HUD (순정 HUD 스타일)
     *        ↰
     *   859m | 교차로
     *      ╱  ▄▄  ╲        ← 차로 그래픽
     *     ╱  ◠◠◠   ╲
     *   ◉   95 km/h   ⚠
     *      목적지
     */
    private void drawPortraitHud(Canvas c, int w, int h, boolean guiding, boolean stale, boolean hasFrame) {
        float cx = w / 2f;
        float pad = w * 0.06f;

        // 맨 위 시계
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(Color.GRAY);
        text.setTextSize(w * 0.06f);
        c.drawText(clock.format(new Date()), w - pad, h * 0.07f, text);
        if (guiding && !remainText().isEmpty()) {
            text.setTextAlign(Paint.Align.LEFT);
            text.setColor(Color.LTGRAY);
            c.drawText(remainText(), pad, h * 0.07f, text);
        }

        // ── 위: 회전 안내 ──
        if (hasFrame) {
            float top0 = h * 0.09f, bottom0 = h * 0.52f;
            float availW = w - 2 * pad, availH = bottom0 - top0;
            float sc = Math.min(availW / frame.getWidth(), availH / frame.getHeight());
            float fw = frame.getWidth() * sc, fh = frame.getHeight() * sc;
            float left = (w - fw) / 2f, top = top0 + (availH - fh) / 2f;
            bmpPaint.setColorFilter(null);
            c.drawBitmap(frame, null, new RectF(left, top, left + fw, top + fh), bmpPaint);
        } else if (guiding) {
            boolean hasArrow = (nav.dir != null && !nav.dir.equals("NONE")) || iconBmp != null;
            if (hasArrow) drawTurn(c, cx, h * 0.17f, w * 0.30f);
            // "859m | 교차로" 한 줄
            String line = nav.dist + (nav.text != null && !nav.text.isEmpty() ? "  |  " + nav.text : "");
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(Color.WHITE);
            fitText(c, line, cx, hasArrow ? h * 0.33f : h * 0.25f, w - 2 * pad, w * 0.10f);
        }
        // 안내가 없을 때 "신호 끊김" 같은 문구는 앞유리에 띄우지 않음

        // ── 아래: 큰 속도 ──
        float sp = Math.min(w * 0.24f * speedScale / 1.8f + w * 0.06f, w * 0.38f);
        float sy = h * 0.70f;              // 아래 구석은 티맵 미니 창 자리로 비움
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(speedColor());
        text.setTextSize(sp);
        String v = speed < 0 ? "--" : String.valueOf(Math.round(speed));
        c.drawText(v, cx, sy, text);
        float vw = text.measureText(v);
        text.setTextSize(sp * 0.22f);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText("km/h", cx + vw / 2f + sp * 0.05f, sy, text);

        // 오른쪽: 단속·위험 경고 삼각형
        if (guiding && nav.limit > 0 && !Alerts.inSection) drawLimit(c, w - pad - w * 0.08f, sy - sp * 0.35f, w * 0.08f);
        if (guiding && nav.sdiDist > 0 && !Alerts.inSection) drawCamera(c, pad + w * 0.10f, sy - sp * 0.35f, w * 0.13f);
        String all = (nav != null ? nav.text + " " + nav.sub : "");
        if (guiding && nav.sdiDist <= 0 && nav.limit <= 0 && all.matches(".*(단속|카메라|과속|사고|위험|어린이|보호구역).*")) {
            float tx = w - pad - w * 0.06f, ty = sy - sp * 0.3f, ts = w * 0.13f;
            Path tri = new Path();
            tri.moveTo(tx, ty - ts * 0.55f);
            tri.lineTo(tx + ts * 0.55f, ty + ts * 0.45f);
            tri.lineTo(tx - ts * 0.55f, ty + ts * 0.45f);
            tri.close();
            Paint warn = new Paint(Paint.ANTI_ALIAS_FLAG);
            warn.setColor(Color.rgb(255, 140, 0));
            c.drawPath(tri, warn);
            text.setColor(Color.BLACK);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(ts * 0.5f);
            c.drawText("!", tx, ty + ts * 0.35f, text);
        }

        // 맨 아래: 목적지
        if (guiding && nav.sub != null && !nav.sub.isEmpty()) {
            text.setColor(Color.LTGRAY);
            text.setTextAlign(Paint.Align.CENTER);
            if (!hasFrame) fitText(c, "◉ " + nav.sub, cx, h * 0.78f, w - 2 * pad, w * 0.05f);
        }
    }

    /** 남은 시간·거리 "00시간18분  13km" */
    private String remainText() {
        if (nav == null || nav.remainDist <= 0) return "";
        int t = nav.remainTime / 60;
        String time = String.format(Locale.KOREA, "%02d시간%02d분", t / 60, t % 60);
        String dist = nav.remainDist >= 1000
                ? String.format(Locale.KOREA, "%.1fkm", nav.remainDist / 1000f) : nav.remainDist + "m";
        return time + "   " + dist;
    }

    /** 미니 창을 뺀 나머지 중 가장 넓은 직사각형 (미니 창이 없거나 가려져 있으면 null) */
    private RectF freeArea(int w, int h) {
        // 미니 창을 검은 덮개로 가린 경우에도 덮개 자리는 피해서 그림 (덮개가 HUD 위에 그려져 속도가 가려짐)
        if (System.currentTimeMillis() - TmapA11yService.miniAt > 4000) return null;
        if (!getContext().getSharedPreferences("hud", 0).getBoolean("avoid_mini", true)) return null;
        // 화면 좌표 → 이 뷰 좌표 (뷰가 화면 전체를 덮고, 반전은 가운데 기준)
        int[] loc = new int[2];
        View parent = (View) getParent();
        if (parent != null) parent.getLocationOnScreen(loc);
        float ox = loc[0] + getLeft(), oy = loc[1] + getTop();
        float l = TmapA11yService.miniL - ox, t = TmapA11yService.miniT - oy;
        float r = TmapA11yService.miniR - ox, b = TmapA11yService.miniB - oy;
        if (getScaleX() < 0) { float nl = w - r; r = w - l; l = nl; }
        if (getScaleY() < 0) { float nt = h - b; b = h - t; t = nt; }
        // 여유 간격 (덮개는 미니 창보다 사방으로 coverPad만큼 크므로 그만큼 더)
        float m = Math.min(w, h) * 0.02f + (TmapA11yService.miniHidden ? TmapA11yService.coverPad : 0);
        l -= m; t -= m; r += m; b += m;
        if (r <= 0 || b <= 0 || l >= w || t >= h) return null; // 화면 밖
        RectF[] cands = {
                new RectF(0, 0, w, Math.max(0, t)),          // 위
                new RectF(0, Math.min(h, b), w, h),          // 아래
                new RectF(0, 0, Math.max(0, l), h),          // 왼쪽
                new RectF(Math.min(w, r), 0, w, h)           // 오른쪽
        };
        RectF best = null;
        float bestArea = 0;
        for (RectF rc : cands) {
            float a = rc.width() * rc.height();
            if (a > bestArea) { bestArea = a; best = rc; }
        }
        if (best == null || bestArea < w * h * 0.35f) return null; // 너무 좁으면 그냥 전체에
        return best;
    }

    /** 지금 적용되는 제한속도 (티맵 공식 연동 → 공공데이터 순) */
    private int effLimit() {
        if (nav != null && nav.active && nav.limit > 0 && System.currentTimeMillis() - lastRecv < 6000) return nav.limit;
        if (edcFresh(System.currentTimeMillis())) return 0; // 티맵이 제한속도를 모르는 길: 옆길 카메라 제한속도로 빨갛게 깜빡이지 않게
        Alerts.Hit a = Alerts.now();
        return a != null ? a.limit : 0;
    }

    /** 제한속도를 넘으면 속도 숫자를 빨갛게 깜빡임 */
    private int speedColor() {
        int lim = effLimit();
        if (lim > 0 && speed > lim + 2) {
            return (System.currentTimeMillis() / 400) % 2 == 0 ? Color.rgb(255, 40, 40) : Color.rgb(255, 150, 150);
        }
        return color; // 글자 색 설정(음성 "흰색으로" 등)을 따름
    }

    /** 공공데이터 경고: 단속카메라(거리) · 제한속도 · 어린이보호구역 */
    private void drawPublicAlert(Canvas c, int w, int h, boolean landscape, boolean guiding) {
        // 티맵 공식 연동 정보가 있으면 그쪽을 그대로 씀
        drawSectionAvg(c, w, h, landscape);
        if (!alertsOn || Alerts.inSection) return; // 구간단속 중엔 큰 구간 표지판만
        if (guiding && (nav.limit > 0 || nav.sdiDist > 0)) return;
        // 3번: 티맵 공식 연동이 살아 있으면 '내 경로 위' 카메라는 티맵이 알려 줌.
        // 공공데이터는 방향·거리로만 고르므로 옆길·고가 아래 카메라가 섞일 수 있어 이때는 안 씀
        if (edcFresh(System.currentTimeMillis())) return;
        Alerts.Hit a = Alerts.now();
        if (a == null) return;
        float limX, limY, limR, camX, camY, camS, labX, labY, labS;
        if (landscape) {
            float[] sl = landSlots(w, h);
            limX = sl[0]; limY = sl[1]; limR = sl[2];
            camX = sl[3]; camY = sl[4]; camS = sl[5];
            labX = w * 0.80f; labY = h * 0.96f; labS = h * 0.065f; // 맨 아래 (속도 숫자 밑)
        } else {
            float sp = Math.min(w * 0.24f * speedScale / 1.8f + w * 0.06f, w * 0.38f);
            float sy = h * 0.70f, pad = w * 0.05f;
            limX = w - pad - w * 0.08f; limY = sy - sp * 0.35f; limR = w * 0.08f;
            camX = pad + w * 0.10f; camY = sy - sp * 0.35f; camS = w * 0.13f;
            labX = w / 2f; labY = h * 0.59f; labS = w * 0.06f;
        }
        int keepLimit = 0, keepDist = 0;
        boolean temp = nav == null;
        if (!temp) {
            keepLimit = nav.limit;
            keepDist = nav.sdiDist;
        } else {
            nav = new NavData();
        }
        nav.limit = a.limit;
        nav.sdiDist = a.dist;
        if (a.limit > 0) drawLimit(c, limX, limY, limR);
        drawCamera(c, camX, camY, camS);
        nav.limit = keepLimit;
        nav.sdiDist = keepDist;
        if (temp) nav = null;
        if ((a.school || a.section) && !Alerts.inSection) {
            String label = a.school ? "어린이보호구역 " + a.dist + "m"
                    : (a.secEnd && !a.secStart ? "구간단속 끝 " : a.secStart ? "구간단속 시작 " : "구간단속 ") + a.dist + "m";
            text.setTextSize(labS);
            text.setTextAlign(Paint.Align.CENTER);
            float tw = text.measureText(label);
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(a.school ? Color.rgb(255, 200, 0) : Color.rgb(255, 140, 0));
            c.drawRoundRect(new RectF(labX - tw / 2f - labS * 0.4f, labY - labS * 1.05f,
                    labX + tw / 2f + labS * 0.4f, labY + labS * 0.35f), labS * 0.3f, labS * 0.3f, bg);
            text.setColor(Color.BLACK);
            c.drawText(label, labX, labY, text);
        }
    }

    /**
     * 구간단속 중: 티맵처럼 크게
     *   (구간 110) [ 403m ]      ← 빨간 원 + 빨간 칸(끝까지 남은 거리)
     *              평균 98       ← 내 구간 평균 (제한 넘으면 빨갛게 깜빡)
     */
    private void drawSectionAvg(Canvas c, int w, int h, boolean landscape) {
        if (!Alerts.inSection) return;
        float left, top, size, maxW;
        if (landscape) {
            size = h * 0.32f;                    // 오른쪽 칸 위쪽 줄 (속도 숫자 위)
            left = w * 0.60f + h * 0.04f;
            top = h * 0.07f;
            maxW = w - left - h * 0.04f;
        } else {
            size = w * 0.26f;                    // 가운데 (차로 그림과 속도 사이)
            maxW = w * 0.88f;
            left = (w - maxW) / 2f;
            top = h * 0.555f - size * 0.75f;
        }
        drawSectionBadge(c, left, top, size, maxW);
    }

    private void drawSectionBadge(Canvas c, float left, float top, float size, float maxW) {
        int avg = Alerts.sectionAvg();
        int lim = Alerts.sectionLimit;
        boolean over = lim > 0 && avg > lim;
        int remain = Alerts.sectionRemain();
        float r = size / 2f, cx = left + r, cy = top + r;

        // ① 빨간 테두리 원: "구간" + 제한속도
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawCircle(cx, cy, r, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.20f);
        p.setColor(Color.rgb(230, 50, 20));
        c.drawCircle(cx, cy, r * 0.90f, p);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(Color.BLACK);
        text.setTextSize(r * 0.36f);
        c.drawText("구간", cx, cy - r * 0.30f, text);
        String ls = lim > 0 ? String.valueOf(lim) : "--";
        text.setTextSize(r * (ls.length() >= 3 ? 0.78f : 0.95f));
        c.drawText(ls, cx, cy + r * 0.52f, text);

        // ② 오른쪽: 빨간 칸(남은 거리) + 내 평균
        float x0 = left + size + size * 0.10f;
        float iw = Math.max(size * 0.6f, left + maxW - x0);
        float ix = x0 + iw / 2f;
        int done = Alerts.sectionDone();
        // 남은 거리를 모르면(구간 길이 자료 없음) "구간단속" 대신 지금까지 달린 거리를 보여 줌
        String rs = remain < 0 ? (done >= 100 ? String.format(Locale.ROOT, "%.1fkm 지남", done / 1000f) : "구간단속")
                : remain >= 1000 ? String.format(Locale.ROOT, "%.1fkm", remain / 1000f) : (remain / 10 * 10) + "m";
        float bh = size * 0.40f;
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(Color.rgb(220, 40, 30));
        c.drawRoundRect(new RectF(x0, top, x0 + iw, top + bh), bh * 0.18f, bh * 0.18f, bg);
        float ts = bh * 0.78f;
        text.setTextSize(ts);
        while (text.measureText(rs) > iw * 0.92f && ts > 8) {
            ts *= 0.92f;
            text.setTextSize(ts);
        }
        text.setColor(Color.WHITE);
        c.drawText(rs, ix, top + bh / 2f + ts * 0.36f, text);

        String avgS = avg < 0 ? "--" : String.valueOf(avg);
        float lab = size * 0.16f;
        float num = size * 0.50f;
        text.setTextSize(num);
        float nw = text.measureText(avgS);
        text.setTextSize(lab);
        float lw = text.measureText("평균 ");
        float scale = Math.min(1f, iw * 0.98f / (nw + lw));
        num *= scale;
        lab *= scale;
        float base = top + size * 0.98f;
        float startX = ix - (nw + lw) * scale / 2f;
        int numColor = over
                ? ((System.currentTimeMillis() / 400) % 2 == 0 ? Color.rgb(255, 40, 40) : Color.rgb(255, 150, 150))
                : color;
        text.setTextAlign(Paint.Align.LEFT);
        text.setTextSize(lab);
        text.setColor(over ? numColor : Color.LTGRAY);
        c.drawText("평균 ", startX, base, text);
        text.setTextSize(num);
        text.setColor(numColor);
        c.drawText(avgS, startX + lw * scale, base, text);
        text.setTextAlign(Paint.Align.CENTER);
    }

    /** 왼쪽 아래 작은 마이크: 켜져 있으면 '조아야'를 듣는 중, 회색에 빗금이면 듣기가 멈춘 것 */
    private void drawMic(Canvas c, int w, int h) {
        boolean on = WakeWord.micListening();
        float s = Math.min(w, h) * 0.055f;
        float cx = s * 1.2f, by = h - s * 0.9f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(on ? color : Color.rgb(90, 90, 90));
        p.setAlpha(on ? 210 : 255);
        c.drawRoundRect(new RectF(cx - s * 0.28f, by - s * 1.35f, cx + s * 0.28f, by - s * 0.55f), s * 0.28f, s * 0.28f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s * 0.11f);
        c.drawArc(new RectF(cx - s * 0.48f, by - s * 1.1f, cx + s * 0.48f, by - s * 0.32f), 0, 180, false, p);
        c.drawLine(cx, by - s * 0.32f, cx, by - s * 0.08f, p);
        c.drawLine(cx - s * 0.25f, by - s * 0.08f, cx + s * 0.25f, by - s * 0.08f, p);
        if (!on) {
            p.setColor(Color.rgb(200, 60, 50));
            c.drawLine(cx - s * 0.6f, by - s * 1.4f, cx + s * 0.6f, by, p);
        }
    }

    /** 제한속도 표지판 (빨간 테두리 원) */
    private void drawLimit(Canvas c, float cx, float cy, float r) {
        if (nav == null || nav.limit <= 0) return;
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setColor(Color.WHITE);
        c.drawCircle(cx, cy, r, ring);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(r * 0.22f);
        ring.setColor(Color.rgb(220, 30, 30));
        c.drawCircle(cx, cy, r * 0.89f, ring);
        // 제한속도 넘으면 숫자도 빨갛게
        text.setColor(speed > nav.limit + 2 ? Color.rgb(220, 30, 30) : Color.BLACK);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(r * (nav.limit >= 100 ? 0.85f : 1.0f));
        c.drawText(String.valueOf(nav.limit), cx, cy + r * 0.35f, text);
    }

    /** 단속 카메라 경고 (주황 삼각형 + 남은 거리) */
    private void drawCamera(Canvas c, float cx, float cy, float s) {
        if (nav == null || nav.sdiDist <= 0) return;
        Path tri = new Path();
        tri.moveTo(cx, cy - s * 0.55f);
        tri.lineTo(cx + s * 0.55f, cy + s * 0.45f);
        tri.lineTo(cx - s * 0.55f, cy + s * 0.45f);
        tri.close();
        Paint warn = new Paint(Paint.ANTI_ALIAS_FLAG);
        warn.setColor(Color.rgb(255, 140, 0));
        c.drawPath(tri, warn);
        text.setColor(Color.BLACK);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(s * 0.45f);
        c.drawText("!", cx, cy + s * 0.32f, text);
        text.setColor(Color.rgb(255, 170, 60));
        text.setTextSize(s * 0.32f);
        c.drawText(nav.sdiDist + "m", cx, cy + s * 0.9f, text);
    }

    private void drawSpeed(Canvas c, float cx, float baseline, float size, boolean big) {
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(big ? color : speedColor());
        text.setTextSize(size);
        String v = speed < 0 ? "--" : String.valueOf(Math.round(speed));
        c.drawText(v, cx, baseline, text);
        float vw = text.measureText(v);
        text.setTextSize(size * 0.25f);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText("km/h", cx + vw / 2f + size * 0.05f, baseline, text);
    }

    /** 글자가 maxW를 넘으면 줄여서, 그래도 넘으면 잘라서 그림 */
    private void fitText(Canvas c, String s, float x, float baseline, float maxW, float size) {
        if (s == null || s.isEmpty()) return;
        float ts = size;
        text.setTextSize(ts);
        while (text.measureText(s) > maxW && ts > size * 0.2f) {
            ts *= 0.92f;
            text.setTextSize(ts);
        }
        String out = s;
        // 짧은 글자(거리 등)는 자르지 않고 줄이기만 함
        if (s.length() <= 10) {
            while (text.measureText(s) > maxW && ts > 8) {
                ts *= 0.9f;
                text.setTextSize(ts);
            }
            c.drawText(s, x, baseline, text);
            return;
        }
        while (out.length() > 1 && text.measureText(out + "…") > maxW) {
            out = out.substring(0, out.length() - 1);
        }
        if (!out.equals(s)) out = out + "…";
        c.drawText(out, x, baseline, text);
    }

    private void drawTurn(Canvas c, float cx, float cy, float size) {
        String d = nav.dir == null ? "NONE" : nav.dir;
        stroke.setStrokeWidth(size * 0.13f);
        c.save();
        c.translate(cx, cy);
        c.scale(size, size);
        stroke.setStrokeWidth(0.13f);
        boolean mirror = d.equals("LEFT") || d.equals("KEEP_LEFT");
        if (mirror) c.scale(-1f, 1f);
        switch (d) {
            case "LEFT":
            case "RIGHT":
                arrow(c, new float[]{-0.15f, 0.5f, -0.15f, -0.05f, 0.45f, -0.05f});
                break;
            case "KEEP_LEFT":
            case "KEEP_RIGHT":
                arrow(c, new float[]{-0.1f, 0.5f, -0.1f, 0.05f, 0.35f, -0.4f});
                break;
            case "STRAIGHT":
                arrow(c, new float[]{0f, 0.5f, 0f, -0.45f});
                break;
            case "UTURN": {
                // 오른쪽에서 올라가 왼쪽으로 내려오는 유턴
                int n = 16;
                float[] pts = new float[(n + 3) * 2];
                int k = 0;
                pts[k++] = 0.25f;
                pts[k++] = 0.5f;
                for (int i = 0; i <= n; i++) {
                    double a = Math.PI * i / n; // 0 → π
                    pts[k++] = (float) (0.25 * Math.cos(a));
                    pts[k++] = (float) (-0.1 - 0.25 * Math.sin(a));
                }
                pts[k++] = -0.25f;
                pts[k] = 0.25f;
                arrow(c, pts);
                break;
            }
            case "ROUND":
                c.drawCircle(0f, -0.02f, 0.2f, stroke);
                stroke.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(0f, 0.5f, 0f, 0.18f, stroke);
                arrow(c, new float[]{0.14f, -0.16f, 0.4f, -0.42f});
                break;
            case "ARRIVE": {
                Path pin = new Path();
                pin.addCircle(0f, -0.15f, 0.25f, Path.Direction.CW);
                pin.moveTo(-0.2f, 0f);
                pin.lineTo(0f, 0.45f);
                pin.lineTo(0.2f, 0f);
                pin.close();
                c.drawPath(pin, fill);
                Paint hole = new Paint(Paint.ANTI_ALIAS_FLAG);
                hole.setColor(Color.BLACK);
                c.drawCircle(0f, -0.15f, 0.1f, hole);
                break;
            }
            default:
                c.restore();
                drawIcon(c, cx, cy, size);
                return;
        }
        c.restore();
    }

    /** 내비 앱이 보낸 화살표 아이콘을 HUD 색으로 칠해서 그림 */
    private void drawIcon(Canvas c, float cx, float cy, float size) {
        if (iconBmp == null) return;
        float r = Color.red(color) / 255f, g = Color.green(color) / 255f, b = Color.blue(color) / 255f;
        // 밝기 → 지정 색, 알파 유지
        ColorMatrix m = new ColorMatrix(new float[]{
                r * 0.33f, r * 0.33f, r * 0.33f, 0, 0,
                g * 0.33f, g * 0.33f, g * 0.33f, 0, 0,
                b * 0.33f, b * 0.33f, b * 0.33f, 0, 0,
                0, 0, 0, 1, 0});
        bmpPaint.setColorFilter(new ColorMatrixColorFilter(m));
        float half = size / 2f;
        c.drawBitmap(iconBmp, null, new RectF(cx - half, cy - half, cx + half, cy + half), bmpPaint);
    }

    /** 단위 좌표(-0.5~0.5) 폴리라인 + 끝에 삼각 화살촉 */
    private void arrow(Canvas c, float[] p) {
        int n = p.length / 2;
        float ex = p[(n - 1) * 2], ey = p[(n - 1) * 2 + 1];
        float px = p[(n - 2) * 2], py = p[(n - 2) * 2 + 1];
        float dx = ex - px, dy = ey - py;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len == 0) len = 1;
        dx /= len;
        dy /= len;
        float headLen = 0.28f, headW = 0.36f;

        Path line = new Path();
        line.moveTo(p[0], p[1]);
        for (int i = 1; i < n - 1; i++) line.lineTo(p[i * 2], p[i * 2 + 1]);
        line.lineTo(ex - dx * headLen * 0.6f, ey - dy * headLen * 0.6f);
        c.drawPath(line, stroke);

        float bx = ex - dx * headLen, by = ey - dy * headLen;
        float nx = -dy, ny = dx;
        Path head = new Path();
        head.moveTo(ex, ey);
        head.lineTo(bx + nx * headW / 2f, by + ny * headW / 2f);
        head.lineTo(bx - nx * headW / 2f, by - ny * headW / 2f);
        head.close();
        c.drawPath(head, fill);
    }
}
