package com.joassam.hud;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

/**
 * 지도 보기용 화면 녹화를 주행 내내 붙잡아 두는 서비스.
 * 안드로이드 14: 허락 한 번 = 녹화 한 번(createVirtualDisplay 한 번), 다시 쓰려면 다시 허락.
 * 그래서 시동이 켜져 있는 동안은 끄지 않고, 지도를 안 볼 때는 그리기만 멈춤.
 */
public class MapProjectionService extends Service {
    static final String EXTRA_CODE = "code", EXTRA_DATA = "data", ACTION_STOP = "stop";
    private static final String CH = "map_mirror";
    /** 화면 크기 대비 녹화 크기 (작을수록 가볍고 덜 뜨거움) */
    private static final float SCALE = 0.6f;

    static volatile boolean running = false;
    private final Handler h = new Handler(Looper.getMainLooper());
    private long idleSince = 0;

    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            // 시동이 꺼졌고 지도도 안 보고 있으면 1분 뒤 녹화 종료 (다음 주행 때 다시 허락)
            if (!AutoService.ignOn && !MapMirror.showing) {
                if (idleSince == 0) idleSince = System.currentTimeMillis();
                else if (System.currentTimeMillis() - idleSince > 60_000L) {
                    NavListenerService.log("지도 보기: 시동 꺼짐 → 화면 녹화 끝냄");
                    stopSelf();
                    return;
                }
            } else idleSince = 0;
            h.postDelayed(this, 15_000L);
        }
    };

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // 안드로이드 14: 녹화를 받기 전에 먼저 '화면 녹화' 종류로 포그라운드 시작해야 함
        startAsForeground();
        if (MapMirror.ready()) return START_NOT_STICKY; // 이미 녹화 중
        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        MediaProjection mp;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mp = data == null ? null : mpm.getMediaProjection(code, data);
        } catch (Throwable t) {
            NavListenerService.log("지도 보기: 녹화 시작 실패 " + t.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        if (mp == null) {
            NavListenerService.log("지도 보기: 녹화 허락 정보 없음");
            stopSelf();
            return START_NOT_STICKY;
        }
        // 안드로이드 14: 콜백을 먼저 등록하지 않으면 createVirtualDisplay가 막힘
        mp.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                NavListenerService.log("지도 보기: 화면 녹화가 멈춤 (시스템 또는 사용자가 끔)");
                h.post(MapProjectionService.this::stopSelf);
            }
        }, h);
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        MapMirror.screenW = dm.widthPixels;
        MapMirror.screenH = dm.heightPixels;
        int w = Math.max(2, Math.round(dm.widthPixels * SCALE) & ~1);
        int hh = Math.max(2, Math.round(dm.heightPixels * SCALE) & ~1);
        int dpi = Math.max(1, Math.round(dm.densityDpi * SCALE));
        VirtualDisplay vd;
        try {
            vd = mp.createVirtualDisplay("joahud-map", w, hh, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, h);
        } catch (Throwable t) {
            NavListenerService.log("지도 보기: 녹화 화면 만들기 실패 " + t.getMessage());
            try {
                mp.stop();
            } catch (Throwable ignored) {
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        MapMirror.projection = mp;
        MapMirror.display = vd;
        MapMirror.vdW = w;
        MapMirror.vdH = hh;
        running = true;
        NavListenerService.log("지도 보기: 화면 녹화 시작 " + w + "x" + hh + " (주행 내내 유지)");
        h.removeCallbacks(watch);
        h.postDelayed(watch, 15_000L);
        HudActivity.mapReady(this);
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "지도 보기 (화면 녹화)", NotificationManager.IMPORTANCE_LOW));
        PendingIntent pi = PendingIntent.getService(this, 3,
                new Intent(this, MapProjectionService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH)
                .setContentTitle("조아 HUD — 지도 보기용 화면 녹화 중")
                .setContentText("눌러서 끄기")
                .setSmallIcon(android.R.drawable.ic_menu_mapmode)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(9, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
    }

    @Override
    public void onDestroy() {
        running = false;
        h.removeCallbacksAndMessages(null);
        VirtualDisplay vd = MapMirror.display;
        MediaProjection mp = MapMirror.projection;
        MapMirror.display = null;
        MapMirror.projection = null;
        try {
            if (vd != null) vd.release();
        } catch (Throwable ignored) {
        }
        try {
            if (mp != null) mp.stop();
        } catch (Throwable ignored) {
        }
        HudActivity.mapGone();
        super.onDestroy();
    }
}
