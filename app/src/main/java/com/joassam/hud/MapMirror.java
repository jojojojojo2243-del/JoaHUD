package com.joassam.hud;

import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.view.Surface;

/**
 * 시험용: 티맵 지도를 거의 실시간으로 HUD에 반전해 보여 주기 (화면 녹화 방식).
 * 접근성 캡처는 안드로이드가 1초 3장으로 막아 둬서, 화면 녹화(MediaProjection)로 받은 화면을
 * 그림 처리 없이 바로 TextureView에 그리고 뷰를 뒤집어 보여 줌.
 * 녹화 허락은 한 번 받아 주행 내내 유지하고, 안 볼 때는 그리기만 멈춤(setSurface(null)).
 */
final class MapMirror {
    private MapMirror() {
    }

    /** 녹화 허락 창이 떠 있을 수 있는 시간 — 이 안에서만 접근성이 '시작'을 대신 누름 */
    static volatile long consentUntil = 0;
    /** 지도 보기 중 (HUD 위에 반전 지도 표시) */
    static volatile boolean showing = false;
    /** 허락 받은 뒤 바로 지도를 띄울지 */
    static volatile boolean pendingShow = false;

    static volatile MediaProjection projection;
    static volatile VirtualDisplay display;
    static volatile int vdW = 0, vdH = 0, screenW = 0, screenH = 0;

    static boolean ready() {
        return projection != null && display != null;
    }

    /** null이면 그리기를 멈춤(녹화 세션은 유지) */
    static void setSurface(Surface s) {
        VirtualDisplay d = display;
        if (d == null) return;
        try {
            d.setSurface(s);
        } catch (Throwable t) {
            NavListenerService.log("지도 화면 연결 오류: " + t.getMessage());
        }
    }

    static boolean consentPending() {
        return System.currentTimeMillis() < consentUntil;
    }
}
