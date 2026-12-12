package com.joassam.hud;

/**
 * 시험용: 티맵이 요금소(톨게이트) 근처에서 어떤 안내 문구·번호를 보내는지 앱 기록에 남김.
 * 나중에 이 기록을 보고 '요금소 앞에서 지도 자동 표시'를 만들 수 있는지 판단.
 * 기록만 하고 다른 동작은 하지 않음.
 */
final class Toll {
    private Toll() {
    }

    private static final String[] WORDS = {"요금소", "톨게이트", "영업소", "TG", "하이패스", "통행료", "요금"};
    private static String lastText = "";
    private static long lastAt = 0;

    /** src: 어디서 받은 문구인지, turnType/dist/sdiType: 모르면 -1 */
    static synchronized void check(String src, String text, int turnType, int dist, int sdiType) {
        if (text == null || text.isEmpty()) return;
        boolean hit = false;
        for (String w : WORDS) {
            if (text.contains(w)) {
                hit = true;
                break;
            }
        }
        if (!hit) return;
        long now = System.currentTimeMillis();
        // 같은 문구는 1분에 한 번만 (거리 바뀔 때마다 쌓이지 않게)
        if (text.equals(lastText) && now - lastAt < 60_000L) return;
        lastText = text;
        lastAt = now;
        String t = text.length() > 120 ? text.substring(0, 120) + "…" : text;
        NavListenerService.log("요금소 문구 기록 [" + src + "] \"" + t + "\""
                + (turnType >= 0 ? " 회전번호 " + turnType : "")
                + (dist >= 0 ? " 거리 " + dist + "m" : "")
                + (sdiType >= 0 ? " 안전운전번호 " + sdiType : ""));
    }
}
