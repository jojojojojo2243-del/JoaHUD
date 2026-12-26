package com.joassam.hud;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.List;

/**
 * 운전 중 "조아야"(바꿀 수 있음) 하고 부르면 목적지 화면을 띄움.
 * HUD 화면이 떠 있는 동안만 듣고, 폰이 아주 뜨거우면(48℃ 이상) 쉬었다가 44℃ 아래로 내려가면 다시 들음.
 * "조아야 집" 처럼 이어서 말하면 바로 그곳으로 안내.
 */
final class WakeWord {

    private final android.content.Context act; // HUD 화면 또는 VoiceService (HUD 밖에서도 들음)
    private final Handler h = new Handler(Looper.getMainLooper());
    private SpeechRecognizer sr;
    private boolean on = false;
    private boolean hot = false;
    private int errors = 0;
    private int savedSystemVol = -1;
    /** 쉬지 않고 듣는 귀 (자료를 받아 둔 뒤부터). 부르는 말은 이걸로, 대답만 구글 인식기로 */
    private Ear ear;
    private boolean earSaid = false;
    private int earFails = 0;
    private long earRestUntil = 0;
    /** 폰 안 인식기(소리 없음)를 쓰는 중인지. 안 되면 구글 인식기로 바꾸고 기억함 */
    private boolean onDevice = false;
    private static boolean onDeviceFailed = false;

    /** 이 시각까지는 폰 안 인식기를 쉬고 구글 인식기로 (티맵이 앞에 있을 때 오류 5가 계속 나는 경우) */
    private static long onDeviceRestUntil = 0;
    private int clientErrs = 0;
    private long clientErrSince = 0;
    /** HUD의 마이크 표시용: 마지막으로 듣기가 살아 있던 시각 / 마지막 오류 시각 */
    static volatile long micAliveAt = 0, micErrAt = 0;

    /** HUD 마이크 표시: 지금 '조아야'를 듣고 있나 */
    static boolean micListening() {
        long now = System.currentTimeMillis();
        return micAliveAt > micErrAt && now - micAliveAt < 35_000L;
    }
    private boolean onDeviceWorked = false;
    private int onDeviceBadStarts = 0;
    /** 폰 안 인식기가 알아들은 것 없이 연달아 꼬인 횟수 (한 번 됐던 뒤에도 셈) */
    private int odStreak = 0;
    static volatile String status = "";

    WakeWord(android.content.Context a) {
        act = a;
    }

    static String word(SharedPreferences p) {
        String w = p.getString("wake_word", "조아야").trim();
        return w.isEmpty() ? "조아야" : w;
    }

    /** 예전 계속 듣기용 음성 모델(약 90MB)이 남아 있으면 지움 */
    private static boolean cleaned = false;

    private void cleanOldModel() {
        if (cleaned) return;
        cleaned = true;
        final java.io.File d = new java.io.File(act.getFilesDir(), "vosk-model-small-ko-0.22");
        if (!d.exists()) return;
        new Thread(() -> {
            del(d);
            NavListenerService.log("쓰지 않는 음성 모델 지움 (저장공간 약 90MB 확보)");
        }).start();
    }

    private static void del(java.io.File f) {
        java.io.File[] k = f.listFiles();
        if (k != null) for (java.io.File x : k) del(x);
        f.delete();
    }

    /** 지금 듣고 있는 WakeWord (HUD 화면 것이든 백그라운드 서비스 것이든) */
    static volatile WakeWord active = null;

    void start() {
        cleanOldModel();
        initTts();
        SharedPreferences p = act.getSharedPreferences("hud", Activity.MODE_PRIVATE);
        if (!p.getBoolean("wake_on", true)) return;
        if (act.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "마이크 권한 없음";
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(act)) {
            status = "음성 인식 없음";
            return;
        }
        restoreMusic(act);
        on = true;
        active = this;
        alive();
        stallH.removeCallbacks(stallCheck);
        stallH.postDelayed(stallCheck, 30_000L);
        errors = 0;
        EarModel.fetch(act); // 없으면 받기 시작 (받는 동안은 예전 방식으로 들음)
        muteBeep(true);
        h.postDelayed(this::listen, 1500);
        h.postDelayed(monitor, 1500);
    }

    void stop() {
        if (active == this) active = null;
        on = false;
        if (ear != null) ear.stop();
        stallH.removeCallbacks(stallCheck);
        try {
            if (tts != null) tts.shutdown();
        } catch (Exception ignored) {
        }
        tts = null;
        ttsReady = false;
        pendingSay = null;
        ttsH.removeCallbacksAndMessages(null);
        h.removeCallbacksAndMessages(null);
        if (sr != null) {
            try {
                sr.cancel();
                sr.destroy();
            } catch (Exception ignored) {
            }
            sr = null;
        }
        muteBeep(false);
        musicMute(false);
    }

    /** '띵' 소리를 막음: 시스템·알림 소리는 듣는 동안 계속 끄고 */
    private void muteBeep(boolean mute) {
        AudioManager am = (AudioManager) act.getSystemService(Activity.AUDIO_SERVICE);
        try {
            if (mute) {
                if (savedSystemVol < 0) savedSystemVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM);
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0);
            } else if (savedSystemVol >= 0) {
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemVol, 0);
                savedSystemVol = -1;
            }
        } catch (Exception ignored) {
        }
        try {
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION,
                    mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
        } catch (Exception ignored) {
        }
        if (!mute) musicMute(false);
    }

    /** 삼성 폰은 '띵'을 미디어 소리로 냄 → 듣기를 켜고 끄는 1초 남짓만 미디어 소리를 끔.
     *  티맵이 말하는 중이면 끄지 않음 (그때는 다시 듣기를 미룸). */
    private boolean musicMuted = false;
    private final Runnable unmuteMusic = () -> { if (!steady()) musicMute(false); };

    /**
     * '띵' 완전 차단: 구글 인식기를 쓸 때는 듣는 동안 미디어 소리를 계속 꺼 두고,
     * 티맵 안내 음성(0.3초 넘게 이어지는 소리)이나 앱 음성 답이 나올 때만 켬. 짧은 '띵'은 묻힘.
     */
    private boolean steady() {
        return on && !onDevice && !earOn() && act.getSharedPreferences("hud", Activity.MODE_PRIVATE).getBoolean("ding_block", true);
    }

    /** 앱이 음성으로 답하는 동안(ms) 미디어 소리를 켜 둠 */
    static volatile long ttsUntil = 0;
    /**
     * 듣기 기능 자신이 대답하는 동안("네", "다시 말씀해 주세요"…)만 귀를 닫음.
     * HUD의 단속 경고(“300미터 앞 단속카메라…”)는 귀를 닫지 않고, 그 말과 같은 소리만 메아리로 버림.
     * (예전엔 경고가 나올 때마다 5~7초씩 안 듣고, 끝난 뒤 1.2초 안에 들린 말은 내용과 상관없이 버려서
     *  HUD 화면으로 운전할 때 경고가 잦으면 "하이 좋아"가 거의 안 먹혔음)
     */
    static volatile long replyUntil = 0;
    /** 앱이 마지막으로 소리 내어 한 말 (자기 목소리를 명령으로 다시 알아듣지 않게) */
    private static volatile String lastSaid = "";
    private static volatile long lastSaidAt = 0;

    /** 앱이 말하기 직전에 부름: 말하는 동안 + 끝난 뒤 잠깐은 듣지 않고, 같은 말이 들리면 버림 */
    static void spoke(String msg) {
        if (msg == null) return;
        long now = System.currentTimeMillis();
        ttsUntil = now + 1000 + msg.length() * 200L;
        lastSaid = msg;
        lastSaidAt = now;
    }

    private static String normEcho(String s) {
        return s == null ? "" : s.replaceAll("[\\s.,!?~'\"]", "");
    }

    private static java.util.HashSet<String> bigrams(String s) {
        java.util.HashSet<String> b = new java.util.HashSet<>();
        for (int i = 0; i + 1 < s.length(); i++) b.add(s.substring(i, i + 2));
        return b;
    }

    /** 들은 말이 방금 앱이 한 말과 거의 같으면 true */
    static boolean isEcho(String heard) {
        if (System.currentTimeMillis() - lastSaidAt > 20_000L) return false;
        String h = normEcho(heard), m = normEcho(lastSaid);
        if (h.length() < 3 || m.length() < 3) return false;
        if (m.contains(h) && h.length() >= m.length() * 0.6) return true;
        java.util.HashSet<String> bh = bigrams(h), bm = bigrams(m);
        int both = 0;
        for (String x : bh) if (bm.contains(x)) both++;
        // 양쪽 다 많이 겹쳐야 메아리 ("블루투스 켜" ↔ "블루투스를 켤게요"는 메아리 아님)
        return bh.size() > 0 && bm.size() > 0 && both >= bh.size() * 0.6 && both >= bm.size() * 0.6;
    }
    private int activeMs = 0;
    private long holdUntil = 0;
    private final Runnable monitor = new Runnable() {
        @Override
        public void run() {
            if (!on) return;
            if (steady()) {
                long now = System.currentTimeMillis();
                boolean active = false;
                try {
                    active = ((AudioManager) act.getSystemService(Activity.AUDIO_SERVICE)).isMusicActive();
                } catch (Exception ignored) {
                }
                activeMs = active ? activeMs + 150 : 0;
                if (now < ttsUntil || activeMs >= 300) {
                    if (musicMuted) musicMute(false);   // 티맵 안내·앱 답은 들리게
                    holdUntil = now + 1200;
                } else if (!active && now > holdUntil && !musicMuted) {
                    musicMute(true);                     // 조용해지면 다시 끔
                }
            }
            h.postDelayed(this, 150);
        }
    };

    /** 경고음을 내기 직전: 듣기 기능이 '띵' 막으려 미디어를 꺼 둔 상태면 바로 켬 */
    static void unmuteNow(android.content.Context c) {
        WakeWord w = active;
        if (w != null) w.h.post(() -> w.musicMute(false));
    }

    private void musicMute(boolean mute) {
        if (mute == musicMuted) return;
        try {
            AudioManager am = (AudioManager) act.getSystemService(Activity.AUDIO_SERVICE);
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            // 구글 인식기의 '띵'은 폰에 따라 시스템 소리로도 나서 같이 막음 (티맵 안내 음성과는 상관없음)
            try {
                am.adjustStreamVolume(AudioManager.STREAM_SYSTEM,
                        mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            } catch (Exception ignored) {
            }
            musicMuted = mute;
            act.getSharedPreferences("hud", Activity.MODE_PRIVATE).edit().putBoolean("music_muted", mute).apply();
        } catch (Exception ignored) {
        }
        h.removeCallbacks(unmuteMusic);
        if (mute && !steady()) h.postDelayed(unmuteMusic, 2500); // 무슨 일이 있어도 2.5초 뒤엔 다시 켬
    }

    private boolean earOn() {
        return ear != null && ear.running();
    }

    /** 지금 새 귀로 들을 때인가: 자료가 있고, 대답을 기다리는 중이 아님 */
    private boolean earTime() {
        long n = System.currentTimeMillis();
        return !Ear.broken && n > earRestUntil && !waitingAnswer() && n > followUntil && EarModel.ready(act);
    }

    /** 목적지 화면 등이 마이크를 써야 할 때 바로 비켜 줌 */
    static void yieldMic() {
        WakeWord w = active;
        if (w != null && w.ear != null) w.ear.stop();
    }

    private void startEar() {
        if (sr != null) {
            selfCancelAt = System.currentTimeMillis();
            try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
            sr = null;
        }
        h.removeCallbacks(quietRestart);
        h.removeCallbacks(settled);
        if (ear == null) ear = new Ear(act, new Ear.Listener() {
            @Override
            public void heard(String text) {
                if (on) earHeard(text);
            }

            @Override
            public void failed(String why) {
                if (!on) return;
                micErrAt = System.currentTimeMillis();
                earFails++;
                earRestUntil = micErrAt + (earFails >= 3 ? 180_000L : 5_000L);
                NavListenerService.log("새 듣기 엔진 멈춤(" + why + ") → " + (earFails >= 3 ? "3분 동안 예전 방식으로 듣기" : "잠깐 뒤 다시"));
                if (earFails >= 3) earFails = 0;
                again(300);
            }
        });
        ear.start();
        musicMute(false); // 띵 소리가 없으니 미디어 소리를 끌 필요가 없음
        if (!earSaid) {
            earSaid = true;
            NavListenerService.log("부르는 말: 쉬지 않고 듣는 새 엔진으로 듣기 (띵 소리 없음)");
        }
    }

    /** 새 귀가 한 마디를 받아 적음 */
    private void earHeard(String text) {
        long n = System.currentTimeMillis();
        micAliveAt = n;
        earFails = 0;
        if (n < replyUntil + 300 || isEcho(text)) return; // 앱 자기 목소리
        ArrayList<String> one = new ArrayList<>();
        one.add(callPart(text));
        check(one); // 부르는 말이 아니면 귀는 그대로 계속 들음
    }

    /** 다른 말(티맵 안내 등) 뒤에 바로 이어 불렀을 때: "…안내합니다 하이 좋아 집으로" → "하이 좋아 집으로" */
    static String callPart(String text) {
        String t = text.trim();
        // 새 엔진이 소음 속에서 "하이 조아"를 이렇게 받아 적음 (한국어 음성에 소음을 섞어 돌려 보고 모은 것)
        java.util.regex.Matcher a = EAR_START.matcher(t);
        if (a.find()) return "하이 좋아 " + t.substring(a.end()).trim();
        java.util.regex.Matcher m = EAR_MID.matcher(t);
        int at = -1;
        while (m.find()) at = m.end();
        return at > 0 ? "하이 좋아 " + t.substring(at).trim() : t;
    }

    private static final String EAR_JOA = "[\\s.,!?]*(조아|좋아|조와|좋와|죠아|조화|조하|조안|초와|초아|좋으|조$)(?!\\s*[요하서해보졌지라도다는은])[\\s.,!?]*";
    private static final java.util.regex.Pattern EAR_START = java.util.regex.Pattern.compile(
            "^(하이|하의|하희|화이|바이|파이|타이|다희|헤이|하긴|사이|희|이|의)" + EAR_JOA);
    /** 다른 말 뒤에 이어 부른 경우는 또렷한 것만 */
    private static final java.util.regex.Pattern EAR_MID = java.util.regex.Pattern.compile("(하이|화이)" + EAR_JOA);

    /** 부른 뒤 대답을 기다리는 중 ("네" 다음, "어디로 갈까요?" 다음) */
    private boolean waitingAnswer() {
        long n = System.currentTimeMillis();
        return n < askedUntil || n < destAskUntil;
    }

    private long answerLogAt = 0;

    private boolean tmapTalking() {
        try {
            AudioManager am = (AudioManager) act.getSystemService(Activity.AUDIO_SERVICE);
            return !musicMuted && am.isMusicActive();
        } catch (Exception e) {
            return false;
        }
    }

    /** 혹시 앱이 꺼지면서 미디어 소리가 꺼진 채로 남았으면 되살림 */
    static void restoreMusic(android.content.Context c) {
        SharedPreferences p = c.getSharedPreferences("hud", Activity.MODE_PRIVATE);
        if (!p.getBoolean("music_muted", false)) return;
        try {
            AudioManager am = (AudioManager) c.getSystemService(Activity.AUDIO_SERVICE);
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0);
        } catch (Exception ignored) {
        }
        p.edit().putBoolean("music_muted", false).apply();
    }

    /** 말이 없으면 기다리다 끝나며 '띵' 나기 전에 우리가 조용히 끊고 다시 시작 */
    private final Runnable quietRestart = () -> {
        if (!on) return;
        if (tmapTalking()) { h.postDelayed(this.quietRestartRef(), 1000); return; }
        if (usePartial("말이 길어서 끊음")) return; // 들은 글자를 버리지 않음
        musicMute(true);
        selfCancelAt = System.currentTimeMillis();
        try { if (sr != null) sr.cancel(); } catch (Exception ignored) { }
        h.postDelayed(this::listen, 150);
    };

    private Runnable quietRestartRef() { return quietRestart; }
    private final Runnable listenAgain = this::listen;

    /**
     * 받아 적은 글자가 이만큼(ms) 그대로면 말이 끝난 것으로 봄.
     * 주행 소음이 계속되면 인식기가 '말이 끝났다'를 못 찾아서 결과를 안 주고, 10초 뒤 우리가 끊으면서
     * 이미 받아 적은 "하이 좋아"까지 기록 없이 버렸음 (모형 시험: 소음 속에서 100번 불러 0번 대답) → 직접 끝을 판단
     */
    private static final long SETTLE_MS = 1100;
    private final Runnable settled = () -> {
        // "하이" 하고 잠깐 쉰 것일 수 있음 → 두 글자 이하는 아직 자르지 않음
        if (this.lastPartial.replace(" ", "").length() > 2) usePartial("소음 때문에 끝을 못 찾음");
    };

    /** 중간에 받아 적은 글자로 판단. 글자가 있어서 처리했으면(다시 듣기까지 예약) true */
    private boolean usePartial(String why) {
        String part = lastPartial;
        lastPartial = "";
        if (!on || part.isEmpty()) return false;
        selfCancelAt = System.currentTimeMillis();
        if (!onDevice) musicMute(true); // 끊을 때 '띵' 막기
        try { if (sr != null) sr.cancel(); } catch (Exception ignored) { }
        micAliveAt = selfCancelAt;
        alive();
        if (onDevice) onDeviceWorked = true;
        odMiss = 0;
        odStreak = 0;
        errors = 0;
        clientErrs = 0;
        if (selfCancelAt < replyUntil + 1200 || isEcho(part)) {
            again(400);
            return true;
        }
        NavListenerService.log(why + " → 받아 적은 말로 판단: \"" + part + "\"");
        ArrayList<String> one = new ArrayList<>();
        one.add(part);
        if (!check(one)) again(200);
        return true;
    }

    /** 배터리 온도(℃) */
    private float temp() {
        Intent b = act.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return b == null ? 0 : b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
    }

    /** 듣기가 멈춘 채로 남는 것 막기: 마지막으로 듣기를 시작하거나 인식기가 답한 시각 */
    private volatile long lastAlive = 0;
    /** 앱이 일부러 인식기를 멈춘 시각 (그 직후 오류 5는 무시) */
    private volatile long selfCancelAt = 0;
    /** 이번 듣기에서 말소리 시작을 감지했는지 / 폰 안 인식기가 말소리를 못 알아들은 횟수 */
    private volatile boolean speechBegan = false;
    /** 이번 듣기 중간에 들은 글자 (끝에 못 알아들음이 와도 살리려고) */
    private volatile String lastPartial = "";
    /** 이 시각까지는 인터넷이 안 돼서 구글 인식기도 오프라인 모델로 */
    private volatile long netFailUntil = 0;
    private int odMiss = 0;
    private long odMissSince = 0;
    private long musicWaitSince = 0;
    private long lastErrLog = 0;
    private long lastMissLog = 0;
    private long lastStallLog = 0;

    private void alive() {
        lastAlive = System.currentTimeMillis();
    }

    /** 30초마다 검사: 45초 넘게 듣기가 안 돌면 인식기를 새로 만들어 다시 시작 */
    private final Runnable stallCheck = new Runnable() {
        @Override
        public void run() {
            if (!on) return;
            long now = System.currentTimeMillis();
            if (lastAlive > 0 && now - lastAlive > 45_000L && !DestActivity.visible && !AutoService.parked() && !hot) {
                if (now - lastStallLog > 120_000L) {
                    lastStallLog = now;
                    NavListenerService.log("부르는 말 듣기가 멈춰 있어서 다시 시작");
                }
                if (sr != null) {
                    try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
                    sr = null;
                }
                musicWaitSince = 0;
                again(300);
            }
            stallH.postDelayed(this, 30_000L);
        }
    };
    private final Handler stallH = new Handler(android.os.Looper.getMainLooper());

    private void listen() {
        if (!on) return;
        alive();
        if (earOn()) {
            long quiet = System.currentTimeMillis() - ear.aliveAt;
            // 자료를 처음 읽는 데 몇 초 걸릴 수 있어 15초까지 봐 줌
            if (quiet > 15_000L) {
                NavListenerService.log("새 듣기 엔진에 소리가 안 들어옴 → 다시 시작");
                ear.stop();
            } else if (quiet < 2_000L) micAliveAt = System.currentTimeMillis();
        }
        // 앱이 말하는 중("네" 등)엔 끝날 때까지 기다렸다가 들음
        if (System.currentTimeMillis() < replyUntil || (tts != null && ttsReady && tts.isSpeaking())) {
            if (ear != null) ear.stop();
            again(250);
            return;
        }
        // 목적지 화면이 마이크를 쓰는 중이면 비켜 줌
        if (DestActivity.visible) {
            if (ear != null) ear.stop();
            if (sr != null) {
                try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
                sr = null;
            }
            status = "목적지 화면이 듣는 중";
            h.postDelayed(this::listen, 1500);
            return;
        }
        // 시동 꺼짐(주차) 중엔 쉼
        // 시동 꺼진 뒤엔 쉼 — 단, HUD 화면을 직접 띄워 둔 동안은 들음 (집에서 시험할 때 등)
        if (AutoService.parked() && !HudActivity.visible) {
            if (ear != null) ear.stop();
            status = "주차 중이라 쉼";
            h.postDelayed(this::listen, 10_000);
            return;
        }
        float t = temp();
        // 듣기는 가벼운 일이라 웬만큼 뜨거워도 계속 들음 (42℃에서 멈춰서 운전 중 대답을 안 했음).
        // 열은 화면 찍기·밝기를 줄여서 낮추고(Thermal), 정말 위험한 48℃에서만 쉼 — 쉬기 전에 말로 알림
        if (hot && t < 44f) {
            hot = false;
            NavListenerService.log("폰 온도 " + t + "℃ → 부르는 말 다시 듣기");
            speak("폰 온도가 내려가서 다시 들을게요");
        } else if (!hot && t >= 48f) {
            hot = true;
            NavListenerService.log("폰이 너무 뜨거움 " + t + "℃ → 부르는 말 듣기 잠시 멈춤");
            speak("폰이 너무 뜨거워서 잠깐 못 들어요");
        }
        if (hot) {
            if (ear != null) ear.stop();
            status = "폰이 뜨거워 쉬는 중 (" + t + "℃)";
            h.postDelayed(this::listen, 30_000);
            return;
        }
        // ── 계속 듣는 귀 (자료가 있으면): 끊기는 틈 없이 듣고, 티맵이 말하는 중에도 들음 ──
        if (earTime()) {
            if (!earOn()) startEar();
            status = "'하이 조아' 쉬지 않고 듣는 중";
            musicWaitSince = 0;
            h.removeCallbacks(listenAgain);
            h.postDelayed(listenAgain, 1000); // 대답 들을 때·목적지 화면·주차가 되면 비켜 주려고 1초마다 봄
            return;
        }
        if (ear != null) ear.stop();

        // 대답을 기다리는 중엔 소리가 나도 기다리지 않고 바로 들음
        // (예전: "네" 뒤에 미디어 소리가 남아 있으면 최대 15초 기다려서, 그 사이 말한 "○○ 가자"를 놓침)
        if (!waitingAnswer() && tmapTalking()) { // 티맵 안내 음성 중엔 '띵'이 겹치지 않게 끝날 때까지 기다림
            long now = System.currentTimeMillis();
            if (musicWaitSince == 0) musicWaitSince = now;
            // 소리가 15초 넘게 계속 나면(티맵이 앞에 있을 때 등) 안내 음성이 아니라고 보고 그냥 들음
            if (now - musicWaitSince < 15_000L) {
                h.postDelayed(this::listen, 1000);
                return;
            }
        } else musicWaitSince = 0;
        // 구글 인식기로 쉬던 시간이 끝나면 다시 폰 안 인식기(띵 소리 없음)로
        if (sr != null && !onDevice && onDeviceRestUntil > 0 && System.currentTimeMillis() > onDeviceRestUntil) {
            onDeviceRestUntil = 0;
            try { sr.destroy(); } catch (Exception ignored) { }
            sr = null;
        }
        try {
            if (sr == null) {
                onDevice = false;
                if (!onDeviceFailed && System.currentTimeMillis() > onDeviceRestUntil && android.os.Build.VERSION.SDK_INT >= 33
                        && SpeechRecognizer.isOnDeviceRecognitionAvailable(act)) {
                    try {
                        sr = SpeechRecognizer.createOnDeviceSpeechRecognizer(act);
                        onDevice = true;
                        NavListenerService.log("부르는 말: 폰 안 인식기로 듣기 (띵 소리 없음)");
                    } catch (Exception e) {
                        sr = null;
                    }
                }
                if (sr == null) {
                    sr = SpeechRecognizer.createSpeechRecognizer(act);
                    NavListenerService.log("부르는 말: 구글 인식기로 듣기 (띵 소리를 미디어 음소거로 막음)");
                }
                sr.setRecognitionListener(listener);
            }
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    // 구글 인식기에 '오프라인 먼저'를 켜 두면 폰에 받아 둔 작은 모델로 들어서 "하이 좋아" 같은 짧은 말만 되고
                    // 그 뒤 "대전역 가자" 같은 대답은 '못 알아들음(7)'만 계속 남 (12/26 기록) → 구글 인식기는 온라인으로 정확하게
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice || System.currentTimeMillis() < netFailUntil)
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
            if (!onDevice) musicMute(true);
            speechBegan = false;
            lastPartial = "";
            sr.cancel();
            sr.startListening(i);
            h.removeCallbacks(quietRestart);
            // 구글 인식기: 스스로 끝나기(약 5초) 전에 소리를 끈 채 앱이 먼저 끊어야 끝날 때 '띠링'이 안 남
            // (8초로 늘렸더니 구글이 먼저 끝내며 띠링이 계속 남 → 3.5초로 되돌림. 말하기 시작하면 10초까지 안 끊음)
            h.postDelayed(quietRestart, onDevice ? 30_000 : 3500);
            status = "'" + word(act.getSharedPreferences("hud", Activity.MODE_PRIVATE)) + "' 듣는 중";
        } catch (Exception e) {
            again(5000);
        }
    }

    private void again(long ms) {
        if (!on) return;
        h.removeCallbacks(quietRestart);
        h.removeCallbacksAndMessages(null);
        if (musicMuted) h.postDelayed(unmuteMusic, Math.min(ms + 1500, 2500));
        h.postDelayed(this::listen, ms);
        h.postDelayed(monitor, 150);
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) {
            micAliveAt = System.currentTimeMillis();
            if (waitingAnswer() && micAliveAt - answerLogAt > 4000) {
                answerLogAt = micAliveAt;
                NavListenerService.log("대답 듣는 중 (" + (onDevice ? "폰 안 인식기" : "구글 인식기") + ")");
            }
            h.removeCallbacks(unmuteMusic);
            if (musicMuted) h.postDelayed(unmuteMusic, 1200); // 시작 '띵'이 지나간 뒤 미디어 소리 되살림
        }
        @Override public void onBeginningOfSpeech() {
            speechBegan = true;
            h.removeCallbacks(quietRestart); // 말하는 중엔 끊지 않음 (대신 최대 10초)
            h.postDelayed(quietRestart, 10_000);
        }
        @Override public void onRmsChanged(float v) {
            long n = System.currentTimeMillis();
            if (n - micAliveAt > 1000) micAliveAt = n;
        }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() {
            h.removeCallbacks(quietRestart);
            if (!onDevice && !tmapTalking()) musicMute(true); // 끝날 때 나는 '띵'도 막음
        }
        @Override public void onEvent(int t, Bundle b) { }

        @Override
        public void onPartialResults(Bundle b) {
            // 부르는 말이 들리는 순간 바로 반응하지 않고, 끝까지 들은 뒤(onResults) 판단.
            // 다만 중간에 들은 글자는 적어 둠 → 끝에 '못 알아들음(7)'이 와도 중간 글자로 대답을 살림
            try {
                ArrayList<String> pr = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (pr != null && !pr.isEmpty() && pr.get(0) != null && pr.get(0).trim().length() >= 2) {
                    String now = pr.get(0).trim();
                    if (!now.equals(lastPartial)) {
                        lastPartial = now;
                        h.removeCallbacks(settled);
                        h.postDelayed(settled, SETTLE_MS);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        @Override
        public void onResults(Bundle b) {
            alive();
            h.removeCallbacks(settled);
            odMiss = 0;
            lastPartial = "";
            micAliveAt = System.currentTimeMillis();
            clientErrs = 0;
            errors = 0;
            if (onDevice) onDeviceWorked = true;
            odStreak = 0;
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            long nowR = System.currentTimeMillis();
            if (r != null && !r.isEmpty() && (nowR < replyUntil + 1200 || isEcho(r.get(0)))) {
                // 앱이 방금 한 말(예: "블루투스가 안 켜졌어요")을 다시 듣고 명령으로 착각하지 않게 버림
                NavListenerService.log("앱 자기 목소리라 무시: \"" + r.get(0) + "\"");
                again(400);
                return;
            }
            if (r != null && check(r)) return;
            again(200);
        }

        @Override
        public void onError(int e) {
            alive();
            long nowE = System.currentTimeMillis();
            // 앱이 일부러 멈춘(cancel) 직후 오는 오류 5는 고장이 아님 → 인식기를 부수고 새로 만들지 않음
            // (예전엔 이걸 고장으로 보고 매번 새로 만들어서 다시 듣기까지 1~3초씩 귀가 막혔음)
            if (e == SpeechRecognizer.ERROR_CLIENT && nowE - selfCancelAt < 1500) return;
            // 끝에 못 알아들었다고 해도 중간에 들은 글자가 있으면 그걸로 판단 (앱 자기 목소리는 빼고)
            h.removeCallbacks(settled);
            String part = lastPartial;
            lastPartial = "";
            if ((e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && !part.isEmpty()
                    && nowE > replyUntil + 1200 && !isEcho(part)) {
                NavListenerService.log("끝에 못 알아들음(" + e + ") → 중간에 들은 말로 판단: \"" + part + "\"");
                ArrayList<String> one = new ArrayList<>();
                one.add(part);
                micAliveAt = nowE;
                if (check(one)) return;
                again(200);
                return;
            }
            // 인터넷(핫스팟)이 끊겨 구글 온라인이 안 되면 1분 동안은 폰에 받아 둔 모델로라도 들음
            if (!onDevice && (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                    || e == SpeechRecognizer.ERROR_SERVER) && nowE > netFailUntil) {
                netFailUntil = nowE + 60_000L;
                NavListenerService.log("인터넷 연결이 안 돼서(오류 " + e + ") 1분 동안 폰에 받아 둔 모델로 듣기");
            }
            if (waitingAnswer()) // 대답을 기다리는 중엔 모든 실패를 기록 (못 알아들은 원인 찾기용)
                NavListenerService.log("대답 못 들음: " + (e == SpeechRecognizer.ERROR_NO_MATCH ? "말을 못 알아들음(7)"
                        : e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? "말소리가 없었음(6)" : "인식 오류 " + e));
            else if (e != SpeechRecognizer.ERROR_NO_MATCH && e != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && nowE - lastErrLog > 60_000L) {
                lastErrLog = nowE;
                NavListenerService.log("부르는 말 인식 오류 " + e + (e == 3 || e == 8
                        ? " (마이크를 다른 앱이 쓰는 중 — 티맵 '아리아' 호출이 켜져 있으면 끄세요)" : ""));
            }
            // 폰 안 인식기가 한국어를 못 하거나 연결이 안 되면 → 구글 인식기로 바꿈
            // '띵' 소리 없는 폰 안 인식기를 최대한 지킴: 한국어 미지원(12·13·14)이거나, 한 번도 안 되면서 5번 연속 꼬일 때만 구글로
            if (onDevice && !onDeviceWorked && (e == 5 || e == 11)) onDeviceBadStarts++;
            if (onDevice && !onDeviceWorked && (e == 12 || e == 13 || e == 14 || onDeviceBadStarts >= 5)) {
                onDeviceFailed = true;
                NavListenerService.log("폰 안 인식기 사용 불가(오류 " + e + ") → 구글 인식기로 바꿈");
                if ((e == 12 || e == 13) && android.os.Build.VERSION.SDK_INT >= 33) {
                    try {
                        Intent d = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
                        sr.triggerModelDownload(d); // 한국어 자료를 받아 두면 다음부터 소리 없이 들음
                    } catch (Exception ignored) {
                    }
                }
                try { sr.destroy(); } catch (Exception ignored) { }
                sr = null;
                again(500);
                return;
            }
            // 대답을 기다리는데 폰 안 인식기가 소리는 들었지만 못 알아들으면(7) → 남은 대답 시간 동안 구글 인식기로
            // (폰 안 인식기는 "삼체" 같은 가게 이름에 약함. 대답 시간이 끝나면 다시 폰 안 인식기로 돌아옴)
            if (e == SpeechRecognizer.ERROR_NO_MATCH && onDevice && waitingAnswer()) {
                long until = Math.max(askedUntil, destAskUntil) + 15_000L;
                onDeviceRestUntil = until;
                NavListenerService.log("폰 안 인식기가 대답을 못 알아들음 → 대답은 구글 인식기로 다시 듣기");
                try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
                sr = null;
                micAliveAt = System.currentTimeMillis();
                again(300);
                return;
            }
            // 폰 안 인식기가 말소리는 들었는데(말 시작 감지) 계속 아무 글자도 못 내면 → 3분 동안 구글 인식기로
            // (12/26 기록: "하이 좋아"를 여러 번 불렀는데 폰 안 인식기로 4분 넘게 기록이 한 줄도 없었음)
            if (e == SpeechRecognizer.ERROR_NO_MATCH && onDevice && speechBegan) {
                if (nowE - odMissSince > 90_000L) {
                    odMissSince = nowE;
                    odMiss = 0;
                }
                if (++odMiss >= 3) {
                    odMiss = 0;
                    onDeviceRestUntil = nowE + 180_000L;
                    NavListenerService.log("폰 안 인식기가 말소리를 3번 연달아 못 알아들음 → 3분 동안 구글 인식기로 듣기");
                    try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
                    sr = null;
                    micAliveAt = nowE;
                    again(300);
                    return;
                }
                if (nowE - lastMissLog > 20_000L) {
                    lastMissLog = nowE;
                    NavListenerService.log("폰 안 인식기: 말소리는 들렸지만 글자로 못 바꿈(7)");
                }
            }
            if (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                micAliveAt = System.currentTimeMillis();
                clientErrs = 0;
                errors = 0;
                odStreak = 0;
                again(200);
                return;
            }
            errors++;
            micErrAt = System.currentTimeMillis();
            // 오류 5(인식기 꼬임)·7·8(바쁨)·11(연결 끊김): 같은 인식기로 다시 해 봐야 계속 실패 → 새로 만듦
            if (e == 5 || e == 7 || e == 8 || e == 11) {
                long n = System.currentTimeMillis();
                if (n - clientErrSince > 30_000L) {
                    clientErrSince = n;
                    clientErrs = 0;
                }
                clientErrs++;
                try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
                sr = null;
                // 폰 안 인식기가 한 번 됐더라도, 알아들은 것 없이 4번 연달아 꼬이면 3분 동안 구글 인식기로 들음
                // (예전엔 '한 번이라도 됐으면' 계속 폰 안 인식기만 다시 만들어서, 오류 5만 나고 아무것도 못 들었음)
                if (onDevice && ++odStreak >= 4) {
                    odStreak = 0;
                    onDeviceRestUntil = n + 180_000L;
                    NavListenerService.log("폰 안 인식기가 계속 꼬임(오류 " + e + ") → 3분 동안 구글 인식기로 듣기");
                    again(500);
                    return;
                }
                // 구글 인식기(띵 소리)로 넘기지 않고 폰 안 인식기를 새로 만들어 다시 들음 — 자주 꼬이면 조금씩 쉬었다가
                again(e == 8 ? 1500 : Math.min(3000, 600L * clientErrs));
                return;
            }
            if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                status = "마이크 권한 없음";
                stop();
                return;
            }
            // 바쁨·네트워크 오류: 점점 길게 쉬었다 다시
            again(errors > 10 ? 30_000 : errors > 3 ? 5000 : 1000);
        }
    };

    /** 들은 말 안에 부르는 말이 있으면 목적지 화면 (뒤에 이어진 말은 목적지로 넘김) */
    /** 이어서 대화하기: 명령·대답 뒤 이 시각까지는 부르는 말 없이도 알아들음 */
    static volatile long followUntil = 0;
    /** "조아야"만 불렀을 때: 이 시각까지 다음 말은 명령·AI·목적지 무엇이든 받음 (화면은 HUD 그대로) */
    private long askedUntil = 0;

    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady = false;

    /** 말하기 준비가 안 끝났을 때 맡아 둔 말 (준비되면 바로 말함 — 예전엔 그냥 버려서 "네"가 안 들렸음) */
    private volatile String pendingSay = null;
    private volatile boolean ttsInitFailed = false;
    /** 말하기 준비가 늦을 때 다시 만드는 검사용 (again()이 h를 비워도 지워지지 않게 따로 둠) */
    private final Handler ttsH = new Handler(Looper.getMainLooper());

    /** 미리 말할 준비 (처음 "네"가 늦거나 빠지지 않게) */
    private void initTts() {
        if (tts != null) return;
        ttsReady = false;
        ttsInitFailed = false;
        try {
            final android.speech.tts.TextToSpeech[] made = new android.speech.tts.TextToSpeech[1];
            made[0] = new android.speech.tts.TextToSpeech(act.getApplicationContext(), st -> ttsH.post(() -> {
                // post: 만드는 도중 바로 불려도 tts 칸이 채워진 뒤에 처리
                if (made[0] == null || tts != made[0]) return; // 그사이 새로 만든 경우 옛것은 무시
                ttsReady = st == android.speech.tts.TextToSpeech.SUCCESS;
                if (!ttsReady) {
                    ttsInitFailed = true;
                    NavListenerService.log("말하기 준비 실패(" + st + ") → 다음 대답 때 다시 만듦");
                    return;
                }
                tts.setLanguage(java.util.Locale.KOREAN);
                String m = pendingSay;
                pendingSay = null;
                if (m != null) sayNow(m);
            }));
            tts = made[0];
        } catch (Exception e) {
            tts = null;
            ttsInitFailed = true;
            NavListenerService.log("말하기 기능을 못 만듦: " + e.getClass().getSimpleName());
        }
    }

    /** 말하기를 새로 만들고 msg를 맡겨 둠 (준비되면 말함) */
    private void restartTts(String msg) {
        try {
            if (tts != null) tts.shutdown();
        } catch (Exception ignored) {
        }
        tts = null;
        pendingSay = msg;
        initTts();
    }

    /** 실제로 말함. 실패하면 말하기를 새로 만들어 한 번 더 */
    private void sayNow(String msg) {
        spoke(msg);         // 늦게 말하는 경우도 '자기 목소리' 시간을 지금부터 다시 잼
        musicMute(false);
        int r = android.speech.tts.TextToSpeech.ERROR;
        try {
            if (tts != null) r = tts.speak(msg, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "wake");
        } catch (Exception ignored) {
        }
        if (r != android.speech.tts.TextToSpeech.SUCCESS) {
            NavListenerService.log("대답 소리 내기 실패 → 말하기 다시 만들어 한 번 더: \"" + msg + "\"");
            restartTts(msg);
        }
    }

    /** 운전 중엔 화면을 못 보니 소리로 대답: "네", "다시 말씀해 주세요" 등 */
    private void speak(String msg) {
        spoke(msg);
        replyUntil = ttsUntil;
        musicMute(false); // '띵' 막으려 꺼 둔 미디어 소리를 먼저 켜야 대답이 들림
        if (ear != null) ear.stop();
        if (sr != null) { // 대답하는 동안 인식기는 멈춤 (띠리링·자기 목소리 듣기 방지)
            selfCancelAt = System.currentTimeMillis();
            try { sr.cancel(); } catch (Exception ignored) { }
        }
        if (tts != null && ttsReady) {
            sayNow(msg);
            return;
        }
        // 아직 준비 중이거나 준비가 실패함 → 말을 맡겨 두고(준비되면 말함), 실패했으면 새로 만듦
        if (tts == null || ttsInitFailed) restartTts(msg);
        else pendingSay = msg;
        // 3초 안에 준비가 안 되면 새로 만들어서라도 말함
        ttsH.postDelayed(() -> {
            if (on && !ttsReady && msg.equals(pendingSay)) {
                NavListenerService.log("말하기 준비가 3초 넘게 안 됨 → 다시 만듦");
                restartTts(msg);
            }
        }, 3000);
    }

    /** 장소로 가자는 말인가 ("대전역 가자", "집으로", "○○ 안내해 줘") */
    static boolean destLike(String s) {
        String t = s.replace(" ", "");
        return t.matches(".*(가자|가줘|가주|가려|갈래|가고싶|안내|목적지|까지|으로|로가|집|회사|역|병원|마트|공항|휴게소|주유소|터미널|시청|학교|농장).*") || t.matches(".*점(으로)?$");
    }

    /** 부른 뒤 한 말을 못 알아들음 → 소리로 알리고 10초 더 기다림 */
    private void notUnderstood(String said) {
        NavListenerService.log("못 알아들음: \"" + said + "\" → 다시 말씀해 달라고 함");
        long now = System.currentTimeMillis();
        speak("잘 못 알아들었어요. 다시 말씀해 주세요");
        askedUntil = Math.max(now, ttsUntil) + 20_000L;
        followUntil = Math.max(followUntil, askedUntil);
        graceUntil = askedUntil + 15_000L;
        again(500);
    }

    // ───────── 시동 직후 HUD에서 말로 목적지 묻기 ─────────
    static volatile long destAskUntil = 0;
    /** 대답 시간이 막 끝난 뒤 15초: 부르는 말 없이 "오송점", "대전역"처럼 장소로 끝나는 말만 대답으로 받아 줌 */
    private long graceUntil = 0;

    /** 장소 이름으로 끝나는 말 (대화 중 "오송까지 1시간" 같은 말은 안 잡히게 끝 글자로만 판단) */
    static boolean placeEnd(String said) {
        String t = said.replace(" ", "").replaceAll("[.,!?~]", "");
        return t.length() >= 2 && t.length() <= 20
                && t.matches(".*(점|역|터미널|공항|휴게소|병원|시청|마트|농장|가자|가줘|으로가|로가|으로안내|로안내)$");
    }
    private String destResume = null;

    /** 듣는 중인 곳에 "어디로 갈까요?"를 맡김. 듣기 기능이 없거나 너무 뜨거워 쉬는 중이면 false */
    static boolean askDest(String resumeName) {
        WakeWord w = active;
        if (w == null || !w.on || w.hot) return false;
        w.h.post(() -> w.doAskDest(resumeName));
        return true;
    }

    private void doAskDest(String rn) {
        destResume = rn == null || rn.trim().isEmpty() ? null : rn.trim();
        String q = Weather.briefing() // 날씨 자료가 있으면 "지금 기온 3도, 비 와요. " 먼저
                + (destResume != null ? "아까 가던 " + destResume + ", 계속 갈까요?" : "어디로 갈까요?");
        long now = System.currentTimeMillis();
        askedUntil = 0;
        NavListenerService.log("HUD에서 목적지 물음: " + q);
        speak(q);
        // 묻는 말(날씨 브리핑 포함)이 끝난 뒤부터 20초 기다림
        destAskUntil = Math.max(now + 2000L, ttsUntil) + 20_000L;
        followUntil = Math.max(followUntil, destAskUntil);
        graceUntil = destAskUntil + 15_000L;
        again(800);
        h.postDelayed(() -> {
            if (destAskUntil > 0 && System.currentTimeMillis() >= destAskUntil) {
                destAskUntil = 0;
                NavListenerService.log("목적지 대답 없음 → HUD 그대로");
            }
        }, destAskUntil - now + 500L);
    }

    /** 목적지 물음에 대한 대답 처리 */
    private void destAnswer(String said) {
        String t = said.replace(" ", "").replaceAll("[.,!?~]", "");
        boolean none = t.length() <= 8 && t.matches(".*(없어|없다|없음|그냥|괜찮|안가|됐어|필요없|아무데도|HUD|허드).*");
        if (destResume != null) {
            String rn = destResume;
            destResume = null;
            int a = DestActivity.resumeAnswer(said, rn);
            if (a == 1) { // 이어서 감 → 목적지 화면이 아까 경로로 바로 안내
                NavListenerService.log("가던 곳 '" + rn + "' 이어서 → 안내 시작");
                Intent di = new Intent(act, DestActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra("resume", true).putExtra("answer", said);
                stopRec();
                act.startActivity(di);
                again(3000);
                return;
            }
            DestActivity.clearResume(act);
            if (a == 2) { // "아니", "다른 데" → 다시 물음
                doAskDest(null);
                return;
            }
            if (none || t.matches("(아니|아니요|아뇨)?(없어|그냥|괜찮아|됐어)")) {
                NavListenerService.log("가던 곳 안 감, 목적지 없음 → HUD 그대로");
                speak("네, 알겠어요");
                again(1500);
                return;
            }
            String other = DestActivity.resumeStrip(said);
            NavListenerService.log("가던 곳 대신 '" + other + "' 로");
            goDest(other.isEmpty() ? said : other);
            return;
        }
        if (none) {
            NavListenerService.log("목적지 없음 → HUD 그대로");
            speak("네, 알겠어요");
            again(1500);
            return;
        }
        NavListenerService.log("목적지 대답: \"" + said + "\"");
        goDest(said);
    }

    private void stopRec() {
        if (sr != null) {
            try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
            sr = null;
        }
    }

    /** 목적지로 길안내 (이때만 목적지 화면을 띄움) */
    private void goDest(String said) {
        if (sr != null) {
            try { sr.cancel(); sr.destroy(); } catch (Exception ignored) { }
            sr = null;
        }
        Intent di = new Intent(act, DestActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (said != null) di.putExtra("said", said);
        else di.putExtra("where", true);
        act.startActivity(di);
        again(3000);
    }

    /** "조아야"를 폰이 자주 이렇게 알아들음 → 뒤에 말이 이어질 때만 부르는 말로 인정 */
    /**
     * 부르는 말로 인정하는 것: "하이 조아"(하이·아이·화이·헤이 + 조아·좋아) 또는 "조아야/좋아야".
     * "좋아" 한 마디는 일상 대화("그거 좋아 보이네")에 너무 흔해서 부르는 말이 아님 — 옆 사람과의 대화에 끼어들던 원인.
     */
    private static final String[] JOA_ALIAS = {"하이조아", "하이좋아", "아이조아", "아이좋아", "화이조아", "화이좋아",
            "헤이조아", "헤이좋아", "하이조와", "타이조아", "타이좋아", "바이조아", "바이좋아", "하이죠아", "하이초아",
            "좋아야", "조와야"};
    /** 부르는 말은 말의 맨 앞(3글자 안)에 있어야 함 — 문장 중간에 섞인 소리로 반응하지 않게 */
    private static final int WAKE_MAX_POS = 3;
    /**
     * 짧게 부르는 말 "조아"·"좋아" (조조님이 실제로 이렇게 부름). 일상 대화와 헷갈리지 않게
     * ① 들은 말의 맨 앞일 때만 ② 바로 뒤가 "좋아요·좋아서·좋아하·좋아 보이네"처럼 이어지는 말이 아닐 때만 인정.
     */
    private static final String[] SHORT_ALIAS = {"조아", "좋아", "조와", "죠아"};
    private static final String NOT_CALL_NEXT = "요서하보했해지다는은라도졌네고게면";

    /** said(띄어쓰기 뺀 말)가 짧은 부르는 말로 시작하면 그 뒤에 남은 말, 아니면 null */
    static String shortRest(String said) {
        if (said == null) return null;
        for (String a : SHORT_ALIAS) {
            if (!said.startsWith(a)) continue;
            String rest = said.substring(a.length());
            if (!rest.isEmpty() && NOT_CALL_NEXT.indexOf(rest.charAt(0)) >= 0) return null;
            if (rest.startsWith("좋아") || rest.startsWith("조아")) return null; // "좋아 좋아요"는 대화
            return rest.trim();
        }
        return null;
    }

    /**
     * 부르는 말 찾기: ① 설정한 말(기본 "조아야") ② "하이 좋아"·"좋아야" 같은 비슷한 말 ③ (allowShort면) "조아"·"좋아".
     * said는 띄어쓰기 뺀 말. 찾으면 그 뒤에 남은 말, 없으면 null
     */
    static String wakeRest(String said, String w, boolean allowShort) {
        String r = after(said, w);
        if (r != null) return r;
        if (!w.contains("조아") && !w.contains("좋아")) return null; // 부르는 말을 아예 다른 말로 바꾼 경우
        for (String a : JOA_ALIAS) {
            r = after(said, a);
            if (r == null) continue;
            // "아이 좋아해", "아이 좋아하는 거"는 아이(아기) 얘기 → "아이"로 시작할 땐 뒤에 이어지는 말이면 부르는 말 아님
            // (비슷한 발음 비교로 "하이좋아"에 걸려도 똑같이 — 그래서 들은 말이 "아이"로 시작하는지로 봄)
            if (said.startsWith("아이") && !r.isEmpty() && NOT_CALL_NEXT.indexOf(r.charAt(0)) >= 0) continue;
            return r;
        }
        return allowShort ? shortRest(said) : null;
    }


    private boolean check(List<String> heard) {
        SharedPreferences p = act.getSharedPreferences("hud", Activity.MODE_PRIVATE);
        String w = word(p).replace(" ", "");
        // ⓪ 시동 직후 "어디로 갈까요?"에 대한 대답 ("하이 조아" 없이, 붙여서 말해도 됨)
        if (System.currentTimeMillis() < destAskUntil && !heard.isEmpty()) {
            String s0 = heard.get(0).trim();
            String r = wakeRest(s0.replace(" ", ""), w, false);
            if (r == null) { // "좋아 세종 CGV"도 부르는 말 떼기. "좋아" 한 마디는 대답("좋아=그래")이라 그대로 둠
                String sr0 = shortRest(s0.replace(" ", ""));
                if (sr0 != null && !sr0.isEmpty()) r = sr0;
            }
            if (r != null) s0 = r; // "하이 조아 세종 CGV" → "세종CGV"
            if (s0.replaceAll("[\\s.,!?~]", "").length() >= 1) {
                destAskUntil = 0;
                followUntil = 0;
                destAnswer(s0);
                return true;
            }
        }
        // ① 이어서 대화하는 중: 부르는 말 없이 바로 명령·질문
        if (System.currentTimeMillis() < followUntil && !heard.isEmpty()) {
            String s0 = heard.get(0).trim();
            // "하이 좋아"처럼 다시 부른 말은 이어지는 대화가 아님 → 아래 부르는 말 처리로 (예전엔 AI에게 "아이 좋아"를 물어봄)
            if (!s0.isEmpty() && wakeRest(s0.toLowerCase(java.util.Locale.ROOT).replace("high", "하이").replace("hi", "하이")
                    .replaceAll("[\\s.,!?~·]", ""), w, true) == null) {
                boolean asked = System.currentTimeMillis() < askedUntil;
                askedUntil = 0;
                NavListenerService.log("이어서 들음: \"" + s0 + "\"");
                // "네" 다음 "○○ 가자"처럼 장소가 분명한 말 → AI를 거치지 않고 바로 길안내 (AI가 늦거나 막혀도 됨)
                if (asked && destLike(s0)) {
                    if (HudActivity.command(s0)) { // "흰색으로" 같은 HUD 명령이면 명령으로
                        followUntil = 0;
                        again(1500);
                        return true;
                    }
                    NavListenerService.log("목적지로 봄: \"" + s0 + "\"");
                    goDest(s0);
                    return true;
                }
                if (handle(s0, !asked)) return true;
                if (asked) { // "조아야" → "네" → "OO 가자": 장소 말일 때만 목적지 화면
                    if (destLike(s0)) {
                        NavListenerService.log("목적지로 봄: \"" + s0 + "\"");
                        goDest(s0);
                    } else notUnderstood(s0);
                    return true;
                }
            }
        }
        for (int hi = 0; hi < heard.size(); hi++) {
            String s0 = heard.get(hi);
            String s = s0.toLowerCase(java.util.Locale.ROOT).replace("high", "하이").replace("hi", "하이");
            // "하이 조아"만 불러도 인정. 짧은 "조아"·"좋아"는 가장 그럴듯한 첫 후보에서만 (아래 후보는 엉뚱한 말이 많음)
            String rest = wakeRest(s.replaceAll("[\\s.,!?~·]", ""), w, hi == 0); // "하이, 좋아." → "하이좋아"
            if (rest == null) {
                long nowL = System.currentTimeMillis();
                if (hi == 0 && nowL < graceUntil && placeEnd(s0) && !HudActivity.command(s0)) {
                    graceUntil = 0;
                    NavListenerService.log("대답 시간 막 지남 — 장소 말이라 목적지로 봄: \"" + s0 + "\"");
                    if (destResume != null) {
                        destAnswer(s0);
                    } else goDest(s0);
                    return true;
                }
                if (nowL - lastMissLog > 20_000L) { // 무엇을 들었는지 기록 (못 알아들을 때 원인 찾기용, 20초에 한 줄)
                    lastMissLog = nowL;
                    NavListenerService.log("들렸지만 부르는 말 아님: \"" + s0 + "\"");
                }
                continue;
            }
            if (rest.replaceAll("[\\s.,!?~]", "").length() < 2) rest = ""; // "하이 좋아" → 남은 "아" 같은 찌꺼기는 버림
            NavListenerService.log("부르는 말 들음: \"" + s + "\"");
            if (!rest.isEmpty() && handle(rest, false)) return true;
            if (!rest.isEmpty()) { // 명령도 AI도 아닌 말: 장소 말이면 목적지, 아니면 다시 물음
                if (destLike(rest)) goDest(rest);
                else notUnderstood(rest);
                return true;
            }
            // "조아야"만 부름 → 화면은 그대로 두고 소리로만 "네" 하고 다음 말을 기다림
            NavListenerService.log("부르기만 함 → 화면 그대로, 다음 말 기다림");
            long now = System.currentTimeMillis();
            speak("네");
            // "네"가 끝난 뒤부터 20초 기다림 (예전 12초는 구글 인식기가 다시 켜지는 시간까지 빠져서 짧았음 — "오송점"을 13초 뒤에 말해서 놓침)
            askedUntil = Math.max(now, ttsUntil) + 20_000L;
            followUntil = Math.max(followUntil, askedUntil);
            graceUntil = askedUntil + 15_000L;
            again(900);
            return true;
        }
        return false;
    }

    /**
     * 부르는 말 뒤의 말 처리: ① 정해진 HUD 명령 ② AI 두뇌(키가 있으면) ③ 목적지.
     * follow = 이어서 듣는 중 (이때는 명령·AI만, 아무 말이나 목적지로 보지 않음). 처리했으면 true
     */
    private boolean handle(String said, boolean follow) {
        // HUD가 뒤에 살아 있으면 바로, 없으면 HUD를 띄우면서 실행 (티맵·홈 화면에서 불러도 됨)
        if (HudActivity.command(said)) {
            // 명령 뒤엔 이어 듣지 않음 (예전 20초 동안 아무 말이나 받아 옆 사람 대화에 끼어들었음)
            followUntil = 0;
            again(1500);
            return true;
        }
        if (Brain.enabled(act)) {
            // AI 대답 뒤 8초만 이어서 들음 (AI가 되물었을 때 바로 대답할 수 있게). 그 뒤엔 다시 "하이 조아"가 있어야 함
            followUntil = System.currentTimeMillis() + 8_000L + 4_000L; // 대답을 말하는 시간 약 4초 포함
            HudActivity.brain(act, said);
            again(2500);
            return true;
        }
        if (!HudActivity.alive() && HudActivity.looksLikeCommand(said)) {
            HudActivity.openWith(act, "voice", said); // HUD가 꺼져 있으면 띄운 뒤 명령 실행
            followUntil = 0;
            again(2500);
            return true;
        }
        return false; // follow 중이면 무시, 아니면 목적지로
    }

    /** said 안에서 부르는 말(발음이 비슷해도 됨)을 찾으면 그 뒤에 남은 말, 없으면 null */
    static String after(String said, String wake) {
        if (said.isEmpty() || wake.isEmpty()) return null;
        int at = said.indexOf(wake);
        if (at >= 0 && at <= WAKE_MAX_POS) return said.substring(at + wake.length()).trim();
        // 비슷한 발음 ("조아야" ↔ "좋아야", "조아 야") — 3글자 짜리 짧은 말은 엉뚱한 말과도 비슷해서 더 엄격하게
        int n = wake.length();
        if (n < 3) return null;
        for (int len = Math.max(2, n - 1); len <= n + 1; len++) {
            // 비슷한 발음은 말 맨 앞에서만 (정확히 같은 말은 3글자 안쪽까지 인정) — "좋아요좋아요" 가운데가 "아이좋아"와 비슷하다고 반응하던 것 막음
            for (int i = 0; i + len <= said.length() && i < 1; i++) {
                String part = said.substring(i, i + len);
                // "조아야"처럼 '야'로 끝나는 부르는 말은 비슷한 말도 '야'로 끝나야 함 ("좋아요"는 대화)
                if (wake.endsWith("야") && !part.endsWith("야")) continue;
                if (VoicePick.similar(part, wake) >= 0.85) return said.substring(i + len).trim();
            }
        }
        return null;
    }
}
