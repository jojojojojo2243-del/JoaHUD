package com.joassam.hud;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.UiModeManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * 차량용 서브폰 상주 서비스
 * - 안드로이드 오토 연결 감지 → HUD 자동 실행 / 해제 시 HUD 종료
 * - 인터넷이 없으면 등록된 가족 폰의 블루투스 테더링 연결 시도
 */
public class AutoService extends Service {

    private static final String CH = "auto";
    private static final int NOTI_ID = 9;
    private static final int NOTI_NET = 10;
    // androidx.car.app CarConnection 과 같은 규약 (안드로이드 오토가 제공)
    private static final Uri CAR_URI = Uri.parse("content://androidx.car.app.connection");
    private static final String CAR_ACTION = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED";

    static volatile boolean running = false;
    static volatile int carState = 0; // 0 없음, 1 차량 내장, 2 안드로이드 오토
    static volatile String netStatus = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean wasConnected = false;
    private long lastNetTry = 0;
    private Object panProxy;
    private boolean panLogged = false;

    private final BroadcastReceiver carReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            check();
        }
    };

    // ───────── 시동 감지 (서브폰 충전 시작/끊김) ─────────
    static volatile boolean ignOn = false;
    /** 시동 꺼진 시각 (0 = 아직 없음) */
    static volatile long offAt = 0;

    /** 시동이 꺼진 상태(꺼진 지 30분 안) → HUD를 자동으로 다시 띄우면 안 됨 */
    /** 이번 시동에서 방해 금지를 켜 봤나 */
    private boolean dndTried = false;

    /** 시동 켜진 시각 (HUD가 뜨기까지 걸린 시간 기록용) */
    static volatile long ignOnAt = 0;

    static boolean parked() {
        return !ignOn && offAt > 0 && System.currentTimeMillis() - offAt < 30 * 60_000L;
    }
    private long lastPowerOn = 0;

    private final BroadcastReceiver powerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_POWER_CONNECTED.equals(i.getAction())) {
                lastPowerOn = System.currentTimeMillis();
                handler.removeCallbacks(confirmOff); // 잠깐 빠졌다 다시 꽂힘
                // 2초 뒤 바로 판단 (예전: 무조건 8초 기다림). 차 와이파이를 등록했는데 아직 안 붙었으면
                // onPowerOn에서 2초마다 다시 보며 최대 약 20초까지 기다림 → 빨리 붙으면 빨리 켜지고, 늦게 붙어도 안 놓침
                ssidTries = 0;
                handler.removeCallbacks(powerOnRun);
                handler.postDelayed(powerOnRun, 2000);
            } else if (Intent.ACTION_POWER_DISCONNECTED.equals(i.getAction())) {
                // 시동 꺼짐은 3초 만에 처리 (케이블만 빠진 경우는 차가 움직이는 중이면 아래에서 걸러냄)
                handler.removeCallbacks(confirmOff);
                handler.removeCallbacks(powerOnRun);
                offTries = 0;
                unplugAt = System.currentTimeMillis();
                NavListenerService.log("충전 끊김 감지");
                handler.postDelayed(confirmOff, 3_000);
            }
        }
    };

    private int ssidTries = 0;
    private final Runnable powerOnRun = this::onPowerOn;

    private int offTries = 0;
    private long unplugAt = 0;

    private final Runnable confirmOff = new Runnable() {
        @Override
        public void run() {
            if (isCharging()) {
                NavListenerService.log("충전이 잠깐 끊겼다 다시 연결됨 → 시동 유지");
                return;
            }
            // 차가 아직 움직이고 있으면 시동이 꺼진 게 아님 (케이블만 빠짐) → 1분까지 더 기다림
            // 차가 지금 확실히 달리는 중(최근 5초 안 시속 15km 넘음)이면 케이블만 빠진 것 → 3초마다 다시 봄, 최대 약 20초
            // (예전: 10초마다 최대 1분 — 멈추기 직전 속도가 남아 있으면 HUD가 한참 안 꺼졌음)
            if (HudActivity.movingNow() && offTries < 7) {
                if (offTries == 0) NavListenerService.log("충전이 끊겼지만 차가 달리는 중 → 조금 더 보고 판단");
                offTries++;
                handler.postDelayed(this, 3_000);
                return;
            }
            onPowerOff();
        }
    };

    private void onPowerOn() {
        if (ignOn) {
            handler.removeCallbacks(confirmOff); // 운행 중 잠깐 끊겼던 것 → 아무것도 안 함
            return;
        }
        ParkActivity.closeIfOpen();
        SharedPreferences p = getSharedPreferences("hud", MODE_PRIVATE);
        if (queryCarState() != 0) return;          // 안드로이드 오토 방식이면 기존 흐름 사용
        if (!isCharging()) return;                 // 8초 사이에 빠졌으면 무시
        String ssid = p.getString("car_ssid", "");
        if (!ssid.isEmpty()) {
            String now = currentSsid();
            if (!ssid.equals(now)) {
                if (ssidTries++ < 9) {               // 핫스팟이 붙는 중일 수 있음 → 2초 뒤 다시 (최대 약 20초)
                    handler.postDelayed(powerOnRun, 2000);
                    return;
                }
                NavListenerService.log("충전 시작 — 차 와이파이(" + ssid + ") 아님(" + now + ") → 시동으로 안 봄");
                return;
            }
            if (ssidTries > 0) NavListenerService.log("차 와이파이 연결 확인 (" + (2 + ssidTries * 2) + "초)");
        }
        setIgn(true);
        offAt = 0;
        NavListenerService.log("🔑 시동 켜짐(충전 시작)");
        updateNoti("🚗 운행 중");
        ignOnAt = System.currentTimeMillis();
        dndTried = false;
        // 방해 금지는 여기서 바로 켜지 않음: 집·사무실에서 충전기에 꽂아도 '시동'으로 보여 켜지던 문제.
        // 차가 실제로 움직이기 시작하면 check()에서 켬
        if (DestActivity.visible) return;
        boolean ask = DestActivity.hasResume(this) || p.getBoolean("ign_dest", true);
        // 시동 → HUD 화면을 먼저 띄우고, HUD에서 말로 "어디로 갈까요?" (예전: 검은 목적지 화면을 먼저 띄움)
        if (ask && HudActivity.visible) {
            NavListenerService.log("시동 → HUD에서 목적지 묻기");
            HudActivity.askDestSoon(this);
            return;
        }
        if (!ask && HudActivity.visible) return;
        Intent i = new Intent(this, HudActivity.class);
        if (ask) i.putExtra("ask_dest", true);
        NavListenerService.log(ask ? "시동 → HUD 띄우고 목적지 묻기" : "시동 → HUD");
        startFromBackground(i);
    }

    private void onPowerOff() {
        // 앱이 운전 중 다시 켜져서(업데이트 등) 시동 켜짐을 잊었어도, HUD나 듣기가 남아 있으면 끄는 처리는 꼭 함
        // (예전엔 여기서 조용히 끝나서 시동을 꺼도 화면이 안 꺼졌음)
        if (!ignOn && !HudActivity.visible && !VoiceService.running && !TmapMirror.on) return;
        if (!ignOn) NavListenerService.log("시동 켜짐을 잊은 상태였지만 HUD가 남아 있어서 끔");
        setIgn(false);
        offAt = System.currentTimeMillis();
        NavListenerService.log("🔑 시동 꺼짐(충전 끊김" + (unplugAt > 0 ? ", " + (System.currentTimeMillis() - unplugAt) / 1000 + "초 만에 처리" : "") + ")");
        updateNoti("대기 중 — 시동을 기다립니다");
        // 도착 전에 시동 끔 (휴게소·마트 등) → 다음 시동 때 "아까 가던 곳으로 계속 갈까요?"
        if (NavListenerService.tmapGuiding()) DestActivity.saveResume(this);
        driveDnd(false);
        showPark();
    }

    /** 시동 상태를 바꾸고 폰에도 적어 둠 (앱이 다시 켜져도 잊지 않게) */
    private void setIgn(boolean on) {
        ignOn = on;
        getSharedPreferences("hud", MODE_PRIVATE).edit().putLong("ign_on_at", on ? System.currentTimeMillis() : 0).apply();
    }

    /** 앱이 다시 켜졌을 때: 켜지기 전에 시동이 걸려 있었고(12시간 안) 아직 충전 중이면 '운행 중'으로 되살림 */
    private void restoreIgn() {
        if (ignOn) return;
        long at = getSharedPreferences("hud", MODE_PRIVATE).getLong("ign_on_at", 0);
        if (at == 0) return;
        if (isCharging() && System.currentTimeMillis() - at < 12 * 3600_000L) {
            ignOn = true;
            offAt = 0;
            updateNoti("🚗 운행 중");
            NavListenerService.log("앱이 다시 켜짐 → 충전 중이라 '운행 중' 이어 감");
        } else setIgn(false);
    }

    private void showPark() {
        showPark(0);
    }

    /**
     * 단순 모드(기본): 화면을 저절로 바꾸는 기능을 끔. HUD 하나만 떠 있고, 화면은 말할 때만 바뀜.
     * - 시동 켜면 HUD만 (목적지 안 물음 — "하이 조아, ○○ 가자"로 말하면 됨)
     * - 내가 말한 목적지로 길안내가 시작될 때만 HUD로 돌아옴 (티맵에서 직접 시작한 안내엔 손 안 댐)
     * - 티맵을 안 만져도·홈으로 나가도 HUD로 안 넘어감, 도착해도 다음 목적지 안 물음, 화면 자동 정리 안 함
     */
    static boolean simple(Context c) {
        return c.getSharedPreferences("hud", MODE_PRIVATE).getBoolean("simple_mode", true);
    }

    /**
     * 운전 중 알림 막기: 시동 켜지면 방해 금지(중요 알림만), 끄면 원래대로.
     * 처음 한 번 '방해 금지 권한'을 허용해야 함 (앱 첫 화면 버튼).
     */
    void driveDnd(boolean on) {
        SharedPreferences p = getSharedPreferences("hud", MODE_PRIVATE);
        if (!p.getBoolean("drive_dnd", true)) return;
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (!nm.isNotificationPolicyAccessGranted() && on && A11yGuard.canAutoEnable(this)) {
                // PC로 '설정 쓰기' 권한을 줬으면 방해 금지 권한도 앱이 스스로 켬
                try {
                    String k = "enabled_notification_policy_access_packages";
                    String v = android.provider.Settings.Secure.getString(getContentResolver(), k);
                    if (v == null || !v.contains(getPackageName())) {
                        android.provider.Settings.Secure.putString(getContentResolver(), k,
                                (v == null || v.isEmpty()) ? getPackageName() : v + ":" + getPackageName());
                        NavListenerService.log("방해 금지 권한 스스로 켬");
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!nm.isNotificationPolicyAccessGranted()) {
                if (on) NavListenerService.log("운전 중 알림 막기: '방해 금지 권한'이 없어서 못 함 (앱 첫 화면에서 허용)");
                return;
            }
            if (on) {
                int cur = nm.getCurrentInterruptionFilter();
                if (cur == android.app.NotificationManager.INTERRUPTION_FILTER_ALL) {
                    p.edit().putBoolean("dnd_by_us", true).apply();
                    nm.setInterruptionFilter(android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                    NavListenerService.log("운전 중 알림 막기 켬 (방해 금지)");
                }
            } else if (p.getBoolean("dnd_by_us", false)) {
                p.edit().putBoolean("dnd_by_us", false).apply();
                nm.setInterruptionFilter(android.app.NotificationManager.INTERRUPTION_FILTER_ALL);
                NavListenerService.log("운전 끝 → 알림 다시 켬");
            }
        } catch (Throwable t) {
            NavListenerService.log("운전 중 알림 막기 실패: " + t.getMessage());
        }
    }

    /**
     * 시동 꺼짐 처리: HUD 닫기 → 티맵 안내 끄기 → (켜 두었으면) 주차 번호 화면.
     * 중간에 막혀도 20초 뒤 확인해서 HUD·티맵이 남아 있으면 한 번 더 함.
     */
    private void showPark(int attempt) {
        SharedPreferences p = getSharedPreferences("hud", MODE_PRIVATE);
        if (ignOn) return; // 그사이 다시 시동 켜짐
        VoiceService.stop(this); // 주차 중엔 마이크 끔
        Brain.forget();
        if (p.getBoolean("auto_close", true) && HudActivity.visible) {
            HudActivity.closeIfOpen();
            NavListenerService.log("시동 꺼짐 → HUD 닫음");
        }
        NavListenerService.stoppingTmapAt = System.currentTimeMillis();
        final boolean park = p.getBoolean("park_show", true) && !p.getString("park_phone", "").isEmpty();
        Runnable showParkScreen = () -> {
            NavListenerService.stoppingTmapAt = System.currentTimeMillis();
            if (ignOn) return;
            HudActivity.closeIfOpen();
            if (park) startFromBackground(new Intent(this, ParkActivity.class));
        };
        // 길안내 알림이 지금 떠 있는지로 판단 (티맵은 알림을 처음에만 보내서 '마지막으로 본 시각'은 믿을 수 없음)
        boolean guiding = NavListenerService.tmapGuiding() || System.currentTimeMillis() - NavListenerService.lastGuideSeen < 10 * 60_000L;
        if (p.getBoolean("stop_tmap", true) && guiding) {
            NavListenerService.log("시동 꺼짐 → 티맵 안내 끄는 중" + (attempt > 0 ? " (다시 시도)" : ""));
            // 알림 버튼이 있으면 그걸로, 없으면 티맵 화면에서 [안내 종료]를 대신 누름 → 그다음 번호 화면
            if (NavListenerService.stopTmap()) handler.postDelayed(showParkScreen, 1500);
            else TmapA11yService.endGuidance(showParkScreen);
        } else {
            handler.postDelayed(showParkScreen, 1500);
        }
        if (attempt == 0) {
            handler.postDelayed(() -> {
                if (ignOn) return;
                boolean hudLeft = HudActivity.visible;
                boolean tmapLeft = p.getBoolean("stop_tmap", true) && NavListenerService.tmapGuiding();
                if (hudLeft || tmapLeft) {
                    NavListenerService.log("시동 꺼짐 처리 확인: " + (hudLeft ? "HUD " : "") + (tmapLeft ? "티맵 " : "") + "남아 있음 → 한 번 더");
                    showPark(1);
                }
            }, 20_000L);
        }
    }

    private boolean isCharging() {
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return b != null && b.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    @SuppressWarnings("deprecation")
    static String currentSsid(Context c) {
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            String s = wm.getConnectionInfo().getSSID();
            if (s == null || s.contains("unknown ssid")) return "";
            return s.replace("\"", "");
        } catch (Exception e) {
            return "";
        }
    }

    private String currentSsid() {
        return currentSsid(this);
    }

    private void startFromBackground(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
                NavListenerService.log("'다른 앱 위에 표시' 권한이 없어 화면을 못 띄움");
                return;
            }
            startActivity(i);
        } catch (Exception e) {
            NavListenerService.log("화면 띄우기 실패: " + e.getMessage());
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            check();
            keepVoiceAlive();
            handler.postDelayed(this, 4000);
        }
    };

    /** 시동 켜진 동안 '부르는 말 듣기' 서비스가 꺼져 있으면 다시 켬 (예전엔 HUD 화면이 다시 앞에 와야만 켜졌음) */
    private long lastVoiceTry = 0;
    private boolean voiceRestartLogged = false;

    private void keepVoiceAlive() {
        if (!ignOn) {
            voiceRestartLogged = false;
            return;
        }
        if (VoiceService.running || !getSharedPreferences("hud", MODE_PRIVATE).getBoolean("wake_on", true)) return;
        long now = System.currentTimeMillis();
        if (now - lastVoiceTry < 60_000L) return; // 1분에 한 번만 시도
        if (ignOnAt > 0 && now - ignOnAt < 60_000L) return; // 시동 직후 HUD가 뜨는 중이면 HUD가 켬
        if (WakeWord.active != null) return;      // HUD 화면이 직접 듣는 중 (둘이 마이크를 다투지 않게)
        lastVoiceTry = now;
        if (!voiceRestartLogged) {
            voiceRestartLogged = true;
            NavListenerService.log("부르는 말 듣기 서비스가 꺼져 있음 → 다시 켬 (안 되면 아래에 이유가 남음)");
        }
        VoiceService.start(this);
    }

    public static void start(Context c) {
        // Android 14+: 블루투스 권한 없이 연결기기 서비스를 시작하면 앱이 강제 종료됨
        if (Build.VERSION.SDK_INT >= 34
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            netStatus = "블루투스 권한 필요";
            return;
        }
        Intent i = new Intent(c, AutoService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 앱이 갑자기 꺼져 미디어 소리(티맵 안내)가 꺼진 채 남았으면 되살림 (HUD가 안 떠 있을 때만)
        if (!HudActivity.visible) WakeWord.restoreMusic(this);
        startAsForeground(ignOn ? "🚗 운행 중" : "대기 중 — 시동을 기다립니다");
        if (!running) {
            running = true;
            IntentFilter f = new IntentFilter(CAR_ACTION);
            f.addAction(UiModeManager.ACTION_ENTER_CAR_MODE);
            f.addAction(UiModeManager.ACTION_EXIT_CAR_MODE);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(carReceiver, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(carReceiver, f);
            IntentFilter pf = new IntentFilter(Intent.ACTION_POWER_CONNECTED);
            pf.addAction(Intent.ACTION_POWER_DISCONNECTED);
            registerReceiver(powerReceiver, pf);
            initPan();
            restoreIgn();
            handler.post(poll);
        }
        return START_STICKY;
    }

    private long lastUpdateCheck = 0;
    private long lastEarTry = 0;

    private void check() {
        A11yGuard.ensure(this);   // 안내판 읽기가 꺼지면 바로 다시 켬
        // 방해 금지: 충전 중이면서 차가 실제로 달릴 때만 켜고(시속 8km 넘게), 시동 꺼짐이면 반드시 끔
        boolean dndByUs = getSharedPreferences("hud", MODE_PRIVATE).getBoolean("dnd_by_us", false);
        if (ignOn && !dndByUs && !dndTried && HudActivity.movingRecently()) {
            dndTried = true; // 시동 한 번에 한 번만 (운전 중 직접 끄면 다시 켜지 않음)
            driveDnd(true);
        }
        else if (!ignOn && dndByUs) driveDnd(false);
        int st = queryCarState();
        // 주차 중(차량 미연결)이고 인터넷이 될 때 15분마다 업데이트 확인·설치
        // (운전 중에는 HUD가 꺼지지 않도록 설치하지 않음)
        long now = System.currentTimeMillis();
        if (st == 0 && !ignOn && now - lastUpdateCheck > 15 * 60_000L && hasInternet()
                && getSharedPreferences("hud", MODE_PRIVATE).getBoolean("auto_update", true)) {
            lastUpdateCheck = now;
            Updater.check(this, true, null);
        }
        // 단속카메라 공공데이터: 주차 중 인터넷 되면 일주일마다 자동 업데이트
        if (st == 0 && !ignOn && hasInternet()) Alerts.maybeUpdate(this);
        // 새 듣기 엔진 자료(처음 한 번): 받다가 끊겼으면 10분마다 이어서 받음
        if (now - lastEarTry > 10 * 60_000L && hasInternet() && !EarModel.ready(this)
                && getSharedPreferences("hud", MODE_PRIVATE).getBoolean("wake_on", true)) {
            lastEarTry = now;
            EarModel.fetch(this);
        }
        carState = st;
        boolean connected = st != 0;
        if (connected && !wasConnected) onCarConnected();
        if (!connected && wasConnected) onCarDisconnected();
        wasConnected = connected;
        ensureInternet(connected);
    }

    private int queryCarState() {
        // 1) 안드로이드 오토 공식 연결 상태
        try (Cursor c = getContentResolver().query(CAR_URI, new String[]{"CarConnectionState"}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int v = c.getInt(c.getColumnIndexOrThrow("CarConnectionState"));
                if (v != 0) return v;
            }
        } catch (Exception ignored) {
        }
        // 2) 보조: 차량 모드
        try {
            UiModeManager um = (UiModeManager) getSystemService(UI_MODE_SERVICE);
            if (um != null && um.getCurrentModeType() == Configuration.UI_MODE_TYPE_CAR) return 2;
        } catch (Exception ignored) {
        }
        return 0;
    }

    private void onCarConnected() {
        updateNoti("🚗 안드로이드 오토 연결됨 — HUD 실행");
        NavListenerService.log("안드로이드 오토 연결됨");
        SharedPreferences p = getSharedPreferences("hud", MODE_PRIVATE);
        try {
            TmapEdc.start(this);
        } catch (Throwable t) {
            NavListenerService.log("EDC 시작 오류: " + t);
        }
        if (p.getBoolean("auto_hud", true)) {
            handler.postDelayed(this::launchHud, 1500);
        }
    }

    private void onCarDisconnected() {
        updateNoti("대기 중 — 안드로이드 오토 연결을 기다립니다");
        NavListenerService.log("안드로이드 오토 해제됨");
        SharedPreferences p = getSharedPreferences("hud", MODE_PRIVATE);
        if (p.getBoolean("auto_close", true)) HudActivity.closeIfOpen();
        setIgn(false);
        showPark();
        // 시동 끄면 1분 뒤 바로 업데이트 확인
        lastUpdateCheck = System.currentTimeMillis() - 14 * 60_000L;
    }

    private void launchHud() {
        Intent i = new Intent(this, HudActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        boolean canOverlay = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
        if (canOverlay) {
            try {
                startActivity(i);
                return;
            } catch (Exception ignored) {
            }
        }
        // 다른 앱 위에 표시 권한이 없으면 알림을 눌러 실행
        int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 3, i, fl);
        Notification n = builder()
                .setContentTitle("HUD 시작하려면 누르세요")
                .setContentText("'다른 앱 위에 표시'를 허용하면 자동으로 켜집니다")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(11, n);
    }

    // ───────── 인터넷 (블루투스 테더링) ─────────

    private boolean hasInternet() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Exception e) {
            return false;
        }
    }

    private void ensureInternet(boolean carConnected) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (hasInternet()) {
            netStatus = "✅ 인터넷 연결됨";
            nm.cancel(NOTI_NET);
            return;
        }
        netStatus = "❌ 인터넷 없음";
        if (!carConnected) return;
        long now = System.currentTimeMillis();
        if (now - lastNetTry < 20000) return;
        lastNetTry = now;

        boolean tried = tryPanConnect();
        if (!tried) {
            Intent bt = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent pi = PendingIntent.getActivity(this, 4, bt, fl);
            Notification n = builder()
                    .setContentTitle("인터넷 없음 — 가족 폰 블루투스 테더링 연결")
                    .setContentText("눌러서 블루투스 설정 → 폰 이름 옆 ⚙ → '인터넷 액세스' 켜기")
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentIntent(pi)
                    .setOngoing(false)
                    .build();
            nm.notify(NOTI_NET, n);
        }
    }

    /** 숨은 API로 블루투스 PAN(테더링) 연결 시도. 기종에 따라 막혀 있을 수 있음 */
    private boolean tryPanConnect() {
        if (panProxy == null) return false;
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        Set<String> family = getSharedPreferences("hud", MODE_PRIVATE).getStringSet("family", new HashSet<>());
        if (family.isEmpty()) return false;
        BluetoothAdapter ad = adapter();
        if (ad == null || !ad.isEnabled()) return false;
        boolean any = false;
        for (BluetoothDevice d : ad.getBondedDevices()) {
            if (!family.contains(d.getAddress())) continue;
            try {
                Method m = panProxy.getClass().getMethod("connect", BluetoothDevice.class);
                Object r = m.invoke(panProxy, d);
                NavListenerService.log("테더링 연결 시도: " + d.getName() + " → " + r);
                if (Boolean.TRUE.equals(r)) any = true;
            } catch (Throwable t) {
                if (!panLogged) {
                    panLogged = true;
                    NavListenerService.log("테더링 자동연결 불가(기종 제한) → 메인폰 핫스팟(와이파이) 사용 권장");
                }
            }
        }
        return any;
    }

    private void initPan() {
        try {
            BluetoothAdapter ad = adapter();
            if (ad == null) return;
            ad.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    panProxy = proxy;
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    panProxy = null;
                }
            }, 5 /* BluetoothProfile.PAN */);
        } catch (Throwable ignored) {
        }
    }

    private BluetoothAdapter adapter() {
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        return bm != null ? bm.getAdapter() : null;
    }

    // ───────── 알림 ─────────

    private Notification.Builder builder() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH, "차량 자동 모드", NotificationManager.IMPORTANCE_LOW));
            return new Notification.Builder(this, CH);
        }
        return new Notification.Builder(this);
    }

    private Notification mainNoti(String text) {
        Intent open = new Intent(this, MainActivity.class);
        int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        return builder().setContentTitle("조아 HUD 자동 모드")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(PendingIntent.getActivity(this, 2, open, fl))
                .setOngoing(true)
                .build();
    }

    private void startAsForeground(String text) {
        Notification n = mainNoti(text);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTI_ID, n);
            }
        } catch (Exception e) {
            // 권한 부족 시 일반 서비스로라도 동작
        }
    }

    private void updateNoti(String text) {
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTI_ID, mainNoti(text));
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(carReceiver);
        } catch (Exception ignored) {
        }
        try {
            unregisterReceiver(powerReceiver);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }
}
