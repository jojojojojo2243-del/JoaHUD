package com.joassam.hud;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

/** 화면 녹화 허락을 받는 투명 화면 (허락 창은 접근성 기능이 '시작'을 대신 누를 수 있음) */
public class MapConsentActivity extends Activity {
    private static final int REQ = 41;

    static void open(Context c) {
        MapMirror.consentUntil = System.currentTimeMillis() + 15_000L;
        c.startActivity(new Intent(c, MapConsentActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) return; // 화면이 다시 만들어진 경우엔 결과만 기다림
        MapMirror.consentUntil = System.currentTimeMillis() + 15_000L;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ);
            NavListenerService.log("지도 보기: 화면 녹화 허락 요청");
        } catch (Throwable t) {
            NavListenerService.log("지도 보기: 녹화 허락 창을 못 띄움 " + t.getMessage());
            MapMirror.consentUntil = 0;
            finish();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        MapMirror.consentUntil = 0;
        if (req == REQ && res == RESULT_OK && data != null) {
            NavListenerService.log("지도 보기: 화면 녹화 허락 받음");
            Intent i = new Intent(this, MapProjectionService.class)
                    .putExtra(MapProjectionService.EXTRA_CODE, res)
                    .putExtra(MapProjectionService.EXTRA_DATA, data);
            try {
                startForegroundService(i);
            } catch (Throwable t) {
                NavListenerService.log("지도 보기: 녹화 서비스 시작 실패 " + t.getMessage());
                MapMirror.pendingShow = false;
            }
        } else {
            NavListenerService.log("지도 보기: 화면 녹화 허락 안 됨 (결과 " + res + ")");
            MapMirror.pendingShow = false;
            HudActivity.announce(this, "화면 녹화 허락이 안 돼서 지도를 못 띄웠어요");
        }
        finish();
    }
}
