package com.joassam.hud;

/**
 * 티맵 화면 모드 속도 배지 자리 고르기 (안드로이드 없이 시험할 수 있게 순수 자바).
 * 좌표는 모두 '티맵 영상(뒤집기 전) 안에서의 비율'. 판(영상+배지)을 통째로 뒤집으므로 뒤집힘과 상관없음.
 *
 * 기본 자리: 왼쪽, 초록 방향 안내 상자 바로 밑 (조조님 12/15).
 * 기본 자리가 몇 초 동안 경로선·화살표·흰 글자와 겹치면, 지도를 격자로 훑어 빈 칸을 찾아 천천히 옮김.
 * 티맵이 늘 쓰는 곳(위 상태줄, 왼쪽 위 안내 상자, 가운데 위 큰 회전 화살표·거리 글자, 오른쪽 버튼 열, 아래 바)은 후보에서 뺌.
 */
final class BadgeSpot {
    static final float HOME_L = 0.03f, HOME_T = 0.48f;
    /** 배지가 겹쳤다고 보는 비율 (중요한 점이 배지 자리의 이만큼 넘으면) */
    static final float BUSY = 0.04f;
    /** 옮겨 갈 자리·돌아올 자리는 이보다 비어 있어야 함 (확실히 나을 때만 옮김) */
    static final float CLEAR = 0.01f;
    static final int BUSY_TICKS = 3;      // 3초 넘게 겹치면 옮김
    static final int HOME_TICKS = 5;      // 기본 자리가 5초 넘게 비면 돌아옴
    static final long MIN_GAP_MS = 8000;  // 한 번 옮긴 뒤 8초는 안 옮김
    static final float STEP = 0.03f;      // 격자 간격

    /** 티맵이 늘 쓰는 곳 {왼, 위, 오른, 아래} — 배지가 여기에 조금이라도 걸치면 후보에서 뺌 */
    static final float[][] KEEP_OUT = {
            {0f, 0f, 1f, 0.06f},          // 위 상태줄
            {0f, 0f, 0.32f, 0.47f},       // 왼쪽 위 방향 안내 상자 (아래 작은 상자 포함)
            {0.32f, 0f, 0.72f, 0.50f},    // 가운데 위: 큰 회전 화살표·거리 글자
            {0.865f, 0f, 1f, 1f},         // 오른쪽 버튼 열·막대
            {0f, 0.88f, 1f, 1f},          // 아래 바
    };

    static boolean allowed(float l, float t, float bw, float bh) {
        if (l < 0.01f || t < 0f || l + bw > 0.99f || t + bh > 0.99f) return false;
        for (float[] k : KEEP_OUT)
            if (l < k[2] && l + bw > k[0] && t < k[3] && t + bh > k[1]) return false;
        return true;
    }

    /** 점 하나가 '지도에서 중요한 것'인지: 파란 경로선(내 차 표시 포함), 흰 화살표·흰 글자 */
    static boolean busyPixel(int c) {
        int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
        if (r > 225 && g > 225 && b > 225) return true;
        return b > 170 && b - r > 90 && b - g > 40;
    }

    // ── 한 장 검사: 중요한 점 표 + 누적합 (칸마다 O(1)) ──
    private int w, h;
    private int[] sum; // (w+1)*(h+1)

    /** px: 영상 전체를 w x h로 줄인 그림 */
    void load(int[] px, int w, int h) {
        this.w = w;
        this.h = h;
        if (sum == null || sum.length != (w + 1) * (h + 1)) sum = new int[(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) {
            int row = 0;
            for (int x = 0; x < w; x++) {
                if (busyPixel(px[y * w + x])) row++;
                sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + row;
            }
        }
    }

    float busy(float l, float t, float bw, float bh) {
        int x0 = clamp(Math.round(l * w), 0, w), x1 = clamp(Math.round((l + bw) * w), 0, w);
        int y0 = clamp(Math.round(t * h), 0, h), y1 = clamp(Math.round((t + bh) * h), 0, h);
        int n = (x1 - x0) * (y1 - y0);
        if (n <= 0) return 0f;
        int W = w + 1;
        int hit = sum[y1 * W + x1] - sum[y0 * W + x1] - sum[y1 * W + x0] + sum[y0 * W + x0];
        return hit / (float) n;
    }

    /** 빈 칸 중 기본 자리에서 가장 가까운 곳 {왼, 위, 겹침}. 테두리 반 칸까지 비어 있어야 함. 없으면 null */
    float[] findEmpty(float bw, float bh) {
        float[] best = null;
        float bestD = Float.MAX_VALUE;
        for (float t = 0.06f; t + bh <= 0.88f; t += STEP)
            for (float l = 0.01f; l + bw <= 0.865f; l += STEP) {
                if (!allowed(l, t, bw, bh)) continue;
                // 배지 둘레까지 조금 넓혀 보고 비어야 함 (가장자리에 글자가 붙지 않게)
                float m = STEP / 2f;
                float s = busy(l - m, t - m, bw + 2 * m, bh + 2 * m);
                if (s > CLEAR) continue;
                float dx = l - HOME_L, dy = t - HOME_T, d = dx * dx + dy * dy;
                if (d < bestD) {
                    bestD = d;
                    best = new float[]{l, t, s};
                }
            }
        return best;
    }

    private static int clamp(int v, int a, int b) {
        return Math.max(a, Math.min(b, v));
    }

    // ── 언제 옮길지 ──
    float curL = HOME_L, curT = HOME_T;
    private int busyRun = 0, homeRun = 0;
    private long lastMove = 0;

    boolean atHome() {
        return curL == HOME_L && curT == HOME_T;
    }

    /** 1초마다 load() 뒤에 부름 → 옮길 자리 {왼, 위}, 그대로면 null */
    float[] tick(long now, float bw, float bh) {
        float cur = busy(curL, curT, bw, bh);
        busyRun = cur > BUSY ? busyRun + 1 : 0;
        if (!atHome()) homeRun = busy(HOME_L, HOME_T, bw, bh) <= CLEAR ? homeRun + 1 : 0;
        else homeRun = 0;
        if (now - lastMove < MIN_GAP_MS) return null;
        if (!atHome() && homeRun >= HOME_TICKS) return move(HOME_L, HOME_T, now);
        if (busyRun >= BUSY_TICKS) {
            float[] e = findEmpty(bw, bh);
            if (e != null && e[2] <= cur * 0.5f) return move(e[0], e[1], now);
        }
        return null;
    }

    private float[] move(float l, float t, long now) {
        curL = l;
        curT = t;
        lastMove = now;
        busyRun = 0;
        homeRun = 0;
        return new float[]{l, t};
    }
}
