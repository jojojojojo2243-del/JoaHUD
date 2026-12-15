package com.joassam.hud;

import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.view.Surface;

/**
 * 티맵 화면 모드: 티맵을 앞에 전체 화면으로 두고, 티맵 '앱 하나만' 화면 녹화로 받은 영상을
 * 접근성 덮개 창에 뒤집어 그려 앞유리에 바로 읽히게 함 (오픈소스 Middor와 같은 방식).
 * - 앱 하나만 녹화하므로 우리 덮개 창은 녹화에 안 들어감 → 영상이 영상을 다시 찍는 일이 없음
 * - 그림을 하나하나 처리하지 않고 녹화 화면을 TextureView에 바로 그리고 뷰째 뒤집음 → 끊김 최소
 * - 녹화 허락은 주행 한 번에 한 번만 받고, HUD 화면일 때는 그리기만 멈춤
 */
final class TmapMirror {
    private TmapMirror() {
    }

    /** 티맵 화면 모드 켜짐 (덮개 창에 뒤집힌 티맵을 그리는 중) */
    static volatile boolean on = false;
    /** 허락 받은 뒤 바로 티맵 화면을 띄울지 */
    static volatile boolean pendingShow = false;
    /** 녹화 허락 창이 떠 있을 수 있는 시간 — 이 안에서만 접근성이 허락 창을 대신 누름 */
    static volatile long consentUntil = 0;
    /** 허락 창에서 '앱 하나'를 고르고 티맵을 눌렀는지 (전체 화면 녹화면 덮개가 다시 찍혀서 안 띄움) */
    static volatile boolean singleAppPicked = false;

    static volatile MediaProjection projection;
    static volatile VirtualDisplay display;
    /** 녹화 화면 크기 (티맵 창 크기에 맞춰 바뀜) */
    static volatile int vdW = 0, vdH = 0;
    /** 티맵 창 실제 크기 (onCapturedContentResize) */
    static volatile int contentW = 0, contentH = 0;

    static boolean ready() {
        return projection != null && display != null;
    }

    static boolean consentPending() {
        return System.currentTimeMillis() < consentUntil;
    }

    /** null이면 그리기를 멈춤(녹화 세션은 유지) */
    static void setSurface(Surface s) {
        VirtualDisplay d = display;
        if (d == null) return;
        try {
            d.setSurface(s);
        } catch (Throwable t) {
            NavListenerService.log("티맵 화면 연결 오류: " + t.getMessage());
        }
    }

    /** 말로 바꾸는 쪽에서 부름: 티맵 화면 모드 켜기. 돌려주는 말은 운전자에게 들려줄 말 */
    static String show(android.content.Context c) {
        if (android.os.Build.VERSION.SDK_INT < 34) return "티맵 화면은 안드로이드 14 이상에서만 돼요";
        if (TmapA11yService.instance == null) return "접근성 기능이 꺼져 있어서 티맵 화면을 못 띄워요";
        if (!ready()) {
            pendingShow = true;
            MirrorConsentActivity.open(c);
            return "화면 녹화 허락 창이 뜨면, 앱 하나에서 티맵을 골라 주세요";
        }
        TmapA11yService.showTmapMirror();
        return "티맵 화면으로 바꿀게요";
    }

    /** 티맵 화면 모드 끄고 HUD로 */
    static void hide(String why) {
        TmapA11yService.hideTmapMirror(why);
    }
}
