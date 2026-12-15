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
 * 티맵 화면 모드용 화면 녹화(티맵 앱 하나만)를 주행 내내 붙잡아 두는 서비스.
 * 안드로이드 14: 허락 한 번 = 녹화 한 번, 다시 쓰려면 다시 허락 → 시동이 켜져 있는 동안은 끄지 않고,
 * HUD 화면일 때는 그리기만 멈춤.
 */
public class MirrorProjectionService extends Service {
    static final String EXTRA_CODE = "code", EXTRA_DATA = "data", ACTION_STOP = "stop";
    private static final String CH = "tmap_mirror";

    static volatile boolean running = false;
    private final Handler h = new Handler(Looper.getMainLooper());
    private long idleSince = 0;
    private int dpi = 1;

    /** 화면 대비 녹화 크기. 1에 가까울수록 선명, 작을수록 가볍고 덜 뜨거움 (설정 tmap_scale, 기본 0.75) */
    private float scale() {
        float s = getSharedPreferences("hud", MODE_PRIVATE).getFloat("tmap_scale", 0.75f);
        return Math.max(0.4f, Math.min(1f, s));
    }

    private final Runnable watch = new Runnable() {
        @Override
        public void run() {
            // 시동이 꺼졌고 티맵 화면도 안 보고 있으면 1분 뒤 녹화 종료 (다음 주행 때 다시 허락)
            if (!AutoService.ignOn && !TmapMirror.on) {
                if (idleSince == 0) idleSince = System.currentTimeMillis();
                else if (System.currentTimeMillis() - idleSince > 60_000L) {
                    NavListenerService.log("티맵 화면: 시동 꺼짐 → 화면 녹화 끝냄");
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
        if (TmapMirror.ready()) return START_NOT_STICKY; // 이미 녹화 중
        int code = intent.getIntExtra(EXTRA_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        MediaProjection mp;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mp = data == null ? null : mpm.getMediaProjection(code, data);
        } catch (Throwable t) {
            NavListenerService.log("티맵 화면: 녹화 시작 실패 " + t.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        if (mp == null) {
            NavListenerService.log("티맵 화면: 녹화 허락 정보 없음");
            stopSelf();
            return START_NOT_STICKY;
        }
        // 안드로이드 14: 콜백을 먼저 등록하지 않으면 createVirtualDisplay가 막힘
        mp.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                NavListenerService.log("티맵 화면: 화면 녹화가 멈춤 (시스템 또는 사용자가 끔)");
                h.post(MirrorProjectionService.this::stopSelf);
            }

            @Override
            public void onCapturedContentResize(int width, int height) {
                // 앱 하나만 녹화할 때 티맵 창 크기 → 녹화 크기를 같은 비율로 맞춤 (찌그러짐 방지)
                h.post(() -> resizeTo(width, height));
            }

            @Override
            public void onCapturedContentVisibilityChanged(boolean visible) {
                NavListenerService.log("티맵 화면: 녹화 중인 티맵이 " + (visible ? "보임" : "가려짐"));
            }
        }, h);
        DisplayMetrics dm = new DisplayMetrics();
        ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
        float sc = scale();
        int w = even(dm.widthPixels * sc), hh = even(dm.heightPixels * sc);
        dpi = Math.max(1, Math.round(dm.densityDpi * sc));
        VirtualDisplay vd;
        try {
            vd = mp.createVirtualDisplay("joahud-tmap", w, hh, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, h);
        } catch (Throwable t) {
            NavListenerService.log("티맵 화면: 녹화 화면 만들기 실패 " + t.getMessage());
            try {
                mp.stop();
            } catch (Throwable ignored) {
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        TmapMirror.projection = mp;
        TmapMirror.display = vd;
        TmapMirror.vdW = w;
        TmapMirror.vdH = hh;
        if (TmapMirror.contentW > 0) resizeTo(TmapMirror.contentW, TmapMirror.contentH);
        running = true;
        NavListenerService.log("티맵 화면: 화면 녹화 시작 " + TmapMirror.vdW + "x" + TmapMirror.vdH + " (주행 내내 유지)");
        h.removeCallbacks(watch);
        h.postDelayed(watch, 15_000L);
        TmapA11yService.mirrorReady();
        return START_NOT_STICKY;
    }

    private static int even(float v) {
        return Math.max(2, Math.round(v) & ~1);
    }

    private void resizeTo(int width, int height) {
        if (width <= 0 || height <= 0) return;
        TmapMirror.contentW = width;
        TmapMirror.contentH = height;
        VirtualDisplay vd = TmapMirror.display;
        if (vd == null) return;
        float sc = scale();
        int w = even(width * sc), hh = even(height * sc);
        if (w == TmapMirror.vdW && hh == TmapMirror.vdH) return;
        try {
            vd.resize(w, hh, dpi);
            TmapMirror.vdW = w;
            TmapMirror.vdH = hh;
            NavListenerService.log("티맵 화면: 티맵 창 " + width + "x" + height + " → 녹화 " + w + "x" + hh);
            TmapA11yService.mirrorResized();
        } catch (Throwable t) {
            NavListenerService.log("티맵 화면: 녹화 크기 바꾸기 실패 " + t.getMessage());
        }
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "티맵 화면 (화면 녹화)", NotificationManager.IMPORTANCE_LOW));
        PendingIntent pi = PendingIntent.getService(this, 4,
                new Intent(this, MirrorProjectionService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH)
                .setContentTitle("조아 HUD — 티맵 화면용 화면 녹화 중")
                .setContentText("눌러서 끄기")
                .setSmallIcon(android.R.drawable.ic_menu_mapmode)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(10, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
    }

    @Override
    public void onDestroy() {
        running = false;
        h.removeCallbacksAndMessages(null);
        VirtualDisplay vd = TmapMirror.display;
        MediaProjection mp = TmapMirror.projection;
        TmapMirror.display = null;
        TmapMirror.projection = null;
        TmapMirror.contentW = TmapMirror.contentH = 0;
        try {
            if (vd != null) vd.release();
        } catch (Throwable ignored) {
        }
        try {
            if (mp != null) mp.stop();
        } catch (Throwable ignored) {
        }
        TmapA11yService.mirrorGone();
        super.onDestroy();
    }
}
