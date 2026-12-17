package com.joassam.hud;

/**
 * 티맵 화면 모드 나눠 보기 계산 (안드로이드 없이 시험할 수 있게 순수 자바).
 * 왼쪽 6분의 5: 가로 티맵 영상을 자르지 않고 비율 그대로 줄여 넣음 (위아래 빈칸).
 * 오른쪽 6분의 1: 속도를 크게.  조조님 12/15 "헤드업을 4분의 1로" → 12/17 "5대1 비율로".
 */
final class MirrorSplit {
    /** 티맵 칸이 화면 폭에서 차지하는 몫 */
    static final float MAP_SHARE = 5f / 6f; // 티맵 : 속도 = 5 : 1

    /** 화면 폭 → {티맵 칸 폭, 속도 칸 폭} */
    static int[] split(int screenW) {
        int map = Math.round(screenW * MAP_SHARE);
        return new int[]{map, Math.max(0, screenW - map)};
    }

    /** 칸(vw x vh)에 녹화 영상(cw x ch)을 자르지 않고 비율 그대로 넣기 → {그린 폭, 그린 높이, 왼쪽 여백, 위 여백}. 못 하면 null */
    static float[] fit(int vw, int vh, int cw, int ch) {
        if (vw <= 0 || vh <= 0 || cw <= 0 || ch <= 0) return null;
        float k = Math.min(vw / (float) cw, vh / (float) ch);
        float dw = cw * k, dh = ch * k;
        return new float[]{dw, dh, (vw - dw) / 2f, (vh - dh) / 2f};
    }

    /** 속도 숫자 글자 크기: 칸 높이의 42%, 단 "188"(세 자리)이 칸 폭의 86% 안에 들어가게. widthPerSize = 글자크기 1당 "188" 폭 */
    static float numberSize(float w, float h, float widthPerSize) {
        if (w <= 0 || h <= 0) return 0f;
        float s = h * 0.42f;
        if (widthPerSize > 0) s = Math.min(s, w * 0.86f / widthPerSize);
        return s;
    }

    /** 속도 표시 글자: 음수(속도 모름)면 "--" */
    static String speedText(float kmh) {
        return kmh < 0 ? "--" : String.valueOf(Math.round(kmh));
    }
}
