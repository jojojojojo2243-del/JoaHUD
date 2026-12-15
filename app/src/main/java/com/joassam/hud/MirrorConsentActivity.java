package com.joassam.hud;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

/** 티맵 화면 모드용 화면 녹화 허락을 받는 투명 화면 (허락 창은 접근성 기능이 '앱 하나 → 티맵'을 대신 고름) */
public class MirrorConsentActivity extends Activity {
    private static final int REQ = 42;

    static void open(Context c) {
        TmapMirror.consentUntil = System.currentTimeMillis() + 20_000L;
        TmapMirror.singleAppPicked = false;
        c.startActivity(new Intent(c, MirrorConsentActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) return; // 화면이 다시 만들어진 경우엔 결과만 기다림
        TmapMirror.consentUntil = System.currentTimeMillis() + 20_000L;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ);
            NavListenerService.log("티맵 화면: 화면 녹화 허락 요청");
        } catch (Throwable t) {
            NavListenerService.log("티맵 화면: 녹화 허락 창을 못 띄움 " + t.getMessage());
            TmapMirror.consentUntil = 0;
            TmapMirror.pendingShow = false;
            finish();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        TmapMirror.consentUntil = 0;
        if (req == REQ && res == RESULT_OK && data != null) {
            NavListenerService.log("티맵 화면: 화면 녹화 허락 받음 (앱 하나 고름: " + TmapMirror.singleAppPicked + ")");
            Intent i = new Intent(this, MirrorProjectionService.class)
                    .putExtra(MirrorProjectionService.EXTRA_CODE, res)
                    .putExtra(MirrorProjectionService.EXTRA_DATA, data);
            try {
                startForegroundService(i);
            } catch (Throwable t) {
                NavListenerService.log("티맵 화면: 녹화 서비스 시작 실패 " + t.getMessage());
                TmapMirror.pendingShow = false;
            }
        } else {
            NavListenerService.log("티맵 화면: 화면 녹화 허락 안 됨 (결과 " + res + ")");
            TmapMirror.pendingShow = false;
            HudActivity.announce(this, "화면 녹화 허락이 안 돼서 티맵 화면을 못 띄웠어요");
        }
        finish();
    }
}
