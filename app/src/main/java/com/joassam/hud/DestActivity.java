package com.joassam.hud;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Address;
import android.location.Geocoder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 시동을 걸면 뜨는 "어디로 갈까요?" 화면.
 * 음성으로 말하거나 주소를 입력하면 → 티맵 길안내 → HUD 자동 전환.
 */
public class DestActivity extends Activity {

    static volatile boolean visible = false;
    private static final int REQ_VOICE = 11;
    private static final long IDLE_MS = 60_000L;

    private SharedPreferences p;
    private EditText input;
    private TextView status;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable idle = () -> {
        // 아무 입력이 없으면 목적지 없이 HUD로
        if (!isFinishing()) openHudOnly();
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences("hud", MODE_PRIVATE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(dp(20), dp(24), dp(20), dp(20));

        TextView title = new TextView(this);
        title.setText("어디로 갈까요?");
        title.setTextColor(Color.WHITE);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        status = new TextView(this);
        status.setText("🎤 말씀하시거나 주소를 입력하세요");
        status.setTextColor(0xFFAAAAAA);
        status.setTextSize(15);
        status.setPadding(0, dp(6), 0, dp(14));
        root.addView(status);

        Button mic = big("🎤  말로 목적지 말하기", 0xFF1E8E3E);
        mic.setOnClickListener(v -> startVoice());
        root.addView(mic);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);
        input = new EditText(this);
        input.setHint("주소나 장소 이름 입력");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xFF777777);
        input.setTextSize(20);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEARCH || id == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                go(input.getText().toString());
                return true;
            }
            return false;
        });
        input.setOnFocusChangeListener((v, f) -> handler.removeCallbacks(idle));
        row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        Button goBtn = new Button(this);
        goBtn.setText("안내");
        goBtn.setTextSize(18);
        goBtn.setOnClickListener(v -> go(input.getText().toString()));
        row.addView(goBtn);
        root.addView(row);

        List<String[]> favs = favorites(p);
        if (!favs.isEmpty()) {
            TextView ft = new TextView(this);
            ft.setText("자주 가는 곳");
            ft.setTextColor(0xFFAAAAAA);
            ft.setTextSize(14);
            ft.setPadding(0, dp(18), 0, dp(4));
            root.addView(ft);
            for (String[] f : favs) {
                Button fb = big("⭐ " + f[0], 0xFF24476B);
                fb.setOnClickListener(v -> go(f[0]));
                root.addView(fb);
            }
        }

        List<String> recent = recent();
        for (String[] f : favs) recent.remove(f[0]);
        if (!recent.isEmpty()) {
            TextView rt = new TextView(this);
            rt.setText("최근 목적지");
            rt.setTextColor(0xFFAAAAAA);
            rt.setTextSize(14);
            rt.setPadding(0, dp(18), 0, dp(4));
            root.addView(rt);
            for (String r : recent) {
                Button rb = big("📍 " + r, 0xFF2A2A2A);
                rb.setTextSize(18);
                rb.setOnClickListener(v -> go(r));
                root.addView(rb);
            }
        }

        Button skip = big("목적지 없이 HUD만 켜기", 0xFF333333);
        skip.setTextSize(16);
        skip.setOnClickListener(v -> openHudOnly());
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = dp(18);
        root.addView(skip, sl);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.BLACK);
        sv.addView(root);
        setContentView(sv);

        handler.postDelayed(idle, IDLE_MS);
        tts = new android.speech.tts.TextToSpeech(this, st -> {
            if (st == android.speech.tts.TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.KOREAN);
                try { // 티맵 안내 음성처럼 '길안내' 소리로 → 차 스피커로 잘 나가고 미디어 꺼짐과 덜 엮임
                    tts.setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build());
                } catch (Exception ignored) { }
                tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                    @Override
                    public void onStart(String id) {
                    }

                    @Override
                    public void onDone(String id) {
                        runOnUiThread(() -> runAfterSpeech(id));
                    }

                    @Override
                    public void onError(String id) {
                        runOnUiThread(() -> runAfterSpeech(id));
                    }
                });
                ttsReady = true;
            }
        });
        // 손 안 대고: 소리로 "어디로 갈까요?" → 듣기
        nextMode = getIntent() != null && getIntent().getBooleanExtra("next", false);
        String said0 = getIntent() != null ? getIntent().getStringExtra("said") : null;
        boolean where0 = getIntent() != null && getIntent().getBooleanExtra("where", false);
        boolean cmd0 = where0 || (getIntent() != null && getIntent().getBooleanExtra("cmd", false));
        resumeMode = getIntent() != null && getIntent().getBooleanExtra("resume", false);
        // 티맵이 이미 길안내 중이면 저절로 뜬 목적지 물음은 하지 않음 (화면이 왔다 갔다 꼬이는 것 막기)
        if ((said0 == null || said0.trim().isEmpty()) && !cmd0 && NavListenerService.tmapGuiding()) {
            NavListenerService.log("티맵이 이미 길안내 중 → 목적지 안 묻고 HUD");
            handler.postDelayed(this::openHudOnly, 300);
            return;
        }
        if (resumeMode) {
            String rn = p.getString("resume_name", "");
            if (rn.isEmpty()) resumeMode = false;
            else {
                String ans = getIntent().getStringExtra("answer");
                if (ans != null && !ans.trim().isEmpty()) { // HUD에서 이미 물어서 대답을 받아 옴 → 다시 묻지 않음
                    List<String> l = new ArrayList<>();
                    l.add(ans);
                    handler.postDelayed(() -> heard(l), 400);
                    return;
                }
                handler.postDelayed(() -> ask("아까 가던 " + ro(rn) + " 계속 갈까요?"), 800);
                return;
            }
        }
        if (said0 != null && !said0.trim().isEmpty()) {
            // "조아야 집" 처럼 부르면서 바로 말한 경우: 묻지 않고 바로 처리
            List<String> l = new ArrayList<>();
            l.add(said0);
            handler.postDelayed(() -> heard(l), 600);
        } else if (where0) { // 말로 "○○ 가자" → 장소 이름은 정확한 인식기로 다시 들음
            handler.postDelayed(() -> ask("어디로 갈까요?"), 500);
        } else if (getIntent() != null && getIntent().getBooleanExtra("cmd", false)) {
            handler.postDelayed(() -> ask("네, 말씀하세요"), 500);
        } else if (getIntent() != null && getIntent().getBooleanExtra("retry", false)) {
            handler.postDelayed(() -> ask("길안내가 시작되지 않았어요. 어디로 갈까요?"), 800);
        } else if (nextMode) handler.postDelayed(() -> ask("도착했어요. 다음 목적지 있으세요?"), 800);
        else if (p.getBoolean("dest_voice", true)) handler.postDelayed(() -> ask("어디로 갈까요?"), 800);
    }

    // ───────── 손 안 대고 말로만 목적지 정하기 ─────────
    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean nextMode = false;
    /** 도착 전에 시동을 껐다 켬 → "아까 가던 곳으로 계속 갈까요?" */
    private boolean resumeMode = false;

    /** 중간에 시동 끔 → 가던 곳 기억 (도착하면 지움) */
    static void saveResume(android.content.Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("hud", MODE_PRIVATE);
        String dest = NavListenerService.lastGuideDest == null ? "" : NavListenerService.lastGuideDest.trim();
        String rn = sp.getString("last_route_name", "");
        String url = sp.getString("last_route_url", "");
        String name = dest.isEmpty() ? rn : dest;
        if (name.isEmpty()) return;
        // 티맵에서 직접 고른 목적지면 예전 경로 주소는 안 맞으니 이름으로 다시 찾음
        boolean same = !rn.isEmpty() && (dest.isEmpty() || dest.replace(" ", "").contains(rn.replace(" ", ""))
                || rn.replace(" ", "").contains(dest.replace(" ", "")));
        sp.edit().putString("resume_name", same ? rn : name).putString("resume_url", same ? url : "")
                .putLong("resume_at", System.currentTimeMillis()).apply();
        NavListenerService.log("도착 전에 시동 꺼짐 → 가던 곳 '" + (same ? rn : name) + "' 기억");
    }

    static void clearResume(android.content.Context c) {
        c.getSharedPreferences("hud", MODE_PRIVATE).edit().remove("resume_at").remove("resume_name").remove("resume_url").apply();
    }

    /** 시동 켤 때 이어 갈 곳이 있나 (4시간 안) */
    static boolean hasResume(android.content.Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("hud", MODE_PRIVATE);
        long at = sp.getLong("resume_at", 0);
        return at > 0 && System.currentTimeMillis() - at < 4 * 3600_000L && !sp.getString("resume_name", "").isEmpty();
    }
    private int misses = 0;
    private List<String> choices = null;
    private String prompt = "어디로 갈까요?";
    private String afterId = null;
    private Runnable after = null;

    /** 소리로 말한 뒤 then 실행 (음성 출력이 안 되면 바로 실행) */
    private void speak(String text, Runnable then) {
        status.setText("🔊 " + text);
        soundOn();
        NavListenerService.log("말함: " + text + (ttsReady ? "" : " (음성 준비 안 됨 — 소리 안 남)"));
        WakeWord.spoke(text);
        String id = "u" + System.nanoTime();
        afterId = id;
        after = then;
        if (ttsReady) {
            Bundle b = new Bundle();
            tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, b, id);
            // 혹시 끝 신호가 안 오면 8초 뒤 그냥 진행
            handler.postDelayed(() -> runAfterSpeech(id), 8000);
        } else {
            handler.postDelayed(() -> runAfterSpeech(id), 400);
        }
    }

    /** 묻기 전에 소리가 꺼져 있으면 켬 (전에 '띵' 막느라 미디어를 꺼 둔 채 남았거나 볼륨 0) */
    private boolean soundChecked = false;
    private void soundOn() {
        if (soundChecked) return;
        soundChecked = true;
        try {
            WakeWord.restoreMusic(this);
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0);
            int v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            if (v < max / 4) {
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, max / 3, 0);
                NavListenerService.log("미디어 소리가 너무 작음(" + v + "/" + max + ") → " + (max / 3) + "로 올림");
            }
        } catch (Exception ignored) { }
    }

    private void runAfterSpeech(String id) {
        if (id == null || !id.equals(afterId)) return;
        afterId = null;
        Runnable r = after;
        after = null;
        if (r != null && !isFinishing()) r.run();
    }

    /** 물어보고 → 듣기 */
    private void ask(String q) {
        prompt = q;
        // 음성 출력 준비가 아직이면 잠깐 기다림 (최대 2초)
        if (!ttsReady && waitTts++ < 5) {
            handler.postDelayed(() -> ask(q), 400);
            return;
        }
        speak(q, this::startVoice);
    }

    private int waitTts = 0;

    private static String ro(String name) {
        char last = name.isEmpty() ? 'a' : name.charAt(name.length() - 1);
        if (last >= 0xAC00 && last <= 0xD7A3) {
            int jong = (last - 0xAC00) % 28;
            return name + (jong == 0 || jong == 8 ? "로" : "으로");
        }
        return name + "로";
    }

    private static String listText(List<String> c) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < c.size(); i++) b.append(i + 1).append("번 ").append(c.get(i)).append(". ");
        return b.toString();
    }

    private List<String> knownNames() {
        List<String> n = new ArrayList<>();
        for (String[] f : favorites(p)) n.add(f[0]);
        for (String r : recent()) if (!n.contains(r)) n.add(r);
        return n;
    }

    private void choose(String name) {
        choices = null;
        speak(ro(name) + " 안내합니다", () -> go(name));
    }

    /** 가던 곳 이어갈지 물은 뒤의 대답: 1=이어서, 2=아니(새로 묻기), 0=다른 장소 이름 */
    static int resumeAnswer(String a, String resumeName) {
        String s = a.replace(" ", "").replaceAll("[.,!?~]", "");
        String rn = resumeName == null ? "" : resumeName.replace(" ", "");
        if (!rn.isEmpty() && s.contains(rn)) return 1; // 가던 곳 이름을 다시 말함
        String core = s.replaceAll("(요|해줘|해주세요|주세요)$", "");
        if (core.matches("(네|예|응|어|그래|좋아|오케이|맞아|ㅇㅇ|그렇게|계속|이어서|거기로?)?(계속)?(가|가자|가줘|안내|해|갈게|갈래)?") && !core.isEmpty()) return 1;
        String rest = resumeStrip(s).replace(" ", "");
        if (rest.isEmpty()) return 2; // "아니", "다른 데", "싫어" 처럼 장소 이름이 없음
        return 0;
    }

    /** "아니 세종 CGV로 가자" → "세종 CGV" */
    static String resumeStrip(String a) {
        String s = a.trim();
        s = s.replaceAll("^(아니요|아니야|아니|아뇨|노|싫어|됐어|말고)[\\s,.]*", "");
        s = s.replaceAll("(거기|그곳|아까\\s*가던\\s*데|아까\\s*거기)\\s*말고\\s*", "");
        s = s.replaceAll("^(다른\\s*데|다른\\s*곳|새로)\\s*", "");
        s = s.replaceAll("\\s*(으로|로)?\\s*(가자|가줘|가 줘|갈래|가요|갈게|안내해 줘|안내해줘|안내|가)\\s*[.!?]*$", "");
        return s.trim();
    }

    /** 들은 말 처리 */
    /** "그냥 가", "HUD", "없어" 같은 말: 목적지 없이 바로 HUD */
    static boolean hudOnlyWord(String a) {
        String s = a.replace(" ", "").toUpperCase(java.util.Locale.ROOT);
        if (s.length() > 10) return false;
        return s.matches(".*(그냥가|그냥|바로가|바로HUD|HUD|허드|에이치유디|헤드업|목적지없|안내없이|없어|없습니다|없음|됐어|아니|괜찮아|안가|그만).*");
    }

    private void heard(List<String> alts) {
        if (resumeMode && choices == null) {
            resumeMode = false;
            String a0 = alts.get(0).replace(" ", "");
            String rn = p.getString("resume_name", "");
            String ru = p.getString("resume_url", "");
            int ans = resumeAnswer(a0, rn);
            if (ans == 2) { // "아니", "다른 데" 만 말함 → 새로 물음
                clearResume(this);
                ask("어디로 갈까요?");
                return;
            }
            if (ans == 1) {
                clearResume(this);
                NavListenerService.log("가던 곳 '" + rn + "' 이어서 안내");
                if (!ru.isEmpty()) {
                    p.edit().putString("last_route_url", ru).putString("last_route_name", rn).apply();
                    speak(ro(rn) + " 이어서 안내할게요", () -> {
                        if (reroute(this)) armWatchdog(getApplicationContext(), rn);
                        finish();
                    });
                } else speak(ro(rn) + " 이어서 안내할게요", () -> go(rn));
                return;
            }
            // 다른 곳 이름을 말함 ("세종 CGV 가자", "아니 집으로") → 가던 곳은 버리고 그 장소로
            String other = resumeStrip(alts.get(0));
            NavListenerService.log("가던 곳 대신 '" + other + "' 로");
            alts = new ArrayList<>(alts);
            alts.set(0, other);
            clearResume(this); // 다른 곳 이름을 바로 말함 → 아래에서 목적지로 처리
        }
        // HUD가 떠 있으면 "뒤집어", "흰색으로", "티맵 꺼" 같은 명령도 여기서 받음
        if (choices == null && HudActivity.command(alts.get(0))) {
            finish();
            return;
        }
        if (!nextMode && choices == null && hudOnlyWord(alts.get(0))) {
            NavListenerService.log("음성 '" + alts.get(0) + "' → 목적지 없이 HUD");
            speak("목적지 없이 HUD를 켤게요", this::openHudOnly);
            return;
        }
        if (nextMode && choices == null) {
            String a0 = alts.get(0).replace(" ", "");
            if (a0.matches(".*(없어|없습니다|아니|됐어|괜찮아|그만|끝|안가|없음).*") && a0.length() <= 8) {
                speak("알겠습니다", this::finish);
                return;
            }
            if (a0.matches("(네|예|응|있어|있습니다|어)")) {
                ask("어디로 갈까요?");
                return;
            }
        }
        if (choices != null) {
            for (String a : alts) {
                int n = VoicePick.number(a);
                if (n >= 1 && n <= choices.size()) {
                    choose(choices.get(n - 1));
                    return;
                }
            }
            List<String> c = VoicePick.candidates(choices, alts);
            if (c.size() == 1) {
                choose(c.get(0));
                return;
            }
            missed("번호로 말씀해 주세요. " + listText(choices));
            return;
        }
        List<String> c = VoicePick.candidates(knownNames(), alts);
        if (c.size() == 1) {
            choose(c.get(0));
        } else if (c.size() >= 2) {
            choices = c;
            ask(listText(c) + "몇 번으로 갈까요?");
        } else {
            String said = VoicePick.clean(alts.get(0));
            if (said.replace(" ", "").length() >= 2) {
                // 저장 안 된 곳: 주소·장소 이름으로 바로 찾기
                speak(ro(said) + " 찾아볼게요", () -> go(said));
            } else {
                missed(null);
            }
        }
    }

    /** 못 알아들음: 1번째 → 다시, 2번째 → 자주 가는 곳 번호로, 3번째 → HUD만 */
    private void missed(String repeat) {
        misses++;
        if (nextMode && misses >= 2) {
            finish(); // 도착 후 물음: 대답이 없으면 조용히 닫기
            return;
        }
        if (misses >= 4) {
            speak("목적지 없이 HUD를 켤게요", this::openHudOnly);
        } else if (repeat != null) {
            ask(repeat);
        } else if (misses == 1) {
            ask("잘 못 들었어요. 다시 말씀해 주세요");
        } else {
            List<String> favNames = new ArrayList<>();
            for (String[] f : favorites(p)) favNames.add(f[0]);
            if (favNames.isEmpty()) {
                ask("다시 한 번 말씀해 주세요");
                return;
            }
            choices = favNames.size() > 5 ? new ArrayList<>(favNames.subList(0, 5)) : favNames;
            ask(listText(choices) + "몇 번으로 갈까요?");
        }
    }

    private static java.lang.ref.WeakReference<DestActivity> cur;

    static void closeIfOpen() {
        DestActivity d = cur != null ? cur.get() : null;
        if (d != null) d.runOnUiThread(d::finish);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        WakeWord.yieldMic(); // 쉬지 않고 듣는 귀가 마이크를 비켜 줌
        cur = new java.lang.ref.WeakReference<>(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        visible = false;
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (sr != null) {
            try {
                sr.destroy();
            } catch (Exception ignored) {
            }
        }
        if (tts != null) {
            try {
                tts.shutdown();
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    private android.speech.SpeechRecognizer sr;
    private int silent = 0;
    private int reasked = 0;

    /** 앱 안에서 직접 듣기 (구글 창 없이). 말이 늦어도 기다리고, 조용하면 알아서 다시 들음 */
    private void startVoice() {
        handler.removeCallbacks(idle);
        boolean canInApp = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
                && android.speech.SpeechRecognizer.isRecognitionAvailable(this);
        if (!canInApp) {
            startVoiceDialog();
            return;
        }
        try {
            if (sr == null) {
                sr = android.speech.SpeechRecognizer.createSpeechRecognizer(this);
                sr.setRecognitionListener(new android.speech.RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle b) { status.setText("🎤 듣고 있어요… 말씀하세요"); }
                    @Override public void onBeginningOfSpeech() { status.setText("🎤 듣는 중…"); }
                    @Override public void onRmsChanged(float v) { }
                    @Override public void onBufferReceived(byte[] b) { }
                    @Override public void onEndOfSpeech() { status.setText("🔎 알아듣는 중…"); }
                    @Override public void onEvent(int t, Bundle b) { }

                    @Override
                    public void onPartialResults(Bundle b) {
                        ArrayList<String> r = b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                        if (r != null && !r.isEmpty()) status.setText("🎤 " + r.get(0));
                    }

                    @Override
                    public void onResults(Bundle b) {
                        ArrayList<String> r = b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                        handler.postDelayed(idle, IDLE_MS);
                        if (r != null && !r.isEmpty() && !r.get(0).trim().isEmpty()) {
                            silent = 0;
                            input.setText(VoicePick.clean(r.get(0)));
                            NavListenerService.log("음성: " + r);
                            heard(r);
                        } else {
                            onError(android.speech.SpeechRecognizer.ERROR_NO_MATCH);
                        }
                    }

                    @Override
                    public void onError(int e) {
                        boolean nothing = e == android.speech.SpeechRecognizer.ERROR_NO_MATCH
                                || e == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
                        if (nothing && silent < 1) {
                            // 아무 말도 못 들음 → 묻지 않고 조용히 다시 듣기 (최대 2번)
                            silent++;
                            handler.postDelayed(DestActivity.this::listen, 300);
                            return;
                        }
                        silent = 0;
                        if (nothing && !nextMode && choices == null && reasked < 1) {
                            // 처음 물음을 못 들었을 수 있음 (시동 직후 차 블루투스 연결 중 등) → 한 번 더 물음
                            reasked++;
                            NavListenerService.log("목적지 말 없음 → 한 번 더 물음");
                            ask("어디로 갈까요? 없으면 없다고 말씀해 주세요");
                            return;
                        }
                        if (nothing && !nextMode && choices == null) {
                            // 목적지를 말하지 않음 → 묻지 않고 바로 HUD
                            NavListenerService.log("목적지 말 없음 → 바로 HUD");
                            speak("목적지 없이 HUD를 켤게요", DestActivity.this::openHudOnly);
                            return;
                        }
                        if (!nothing) NavListenerService.log("음성 인식 오류 " + e + " → 구글 창으로");
                        if (e == android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                                || e == android.speech.SpeechRecognizer.ERROR_CLIENT) {
                            startVoiceDialog();
                            return;
                        }
                        handler.postDelayed(idle, IDLE_MS);
                        missed(null);
                    }
                });
            }
            listen();
        } catch (Exception e) {
            startVoiceDialog();
        }
    }

    private void listen() {
        if (isFinishing() || sr == null) return;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // 말을 조금 늦게 시작하거나 중간에 쉬어도 끊지 않게
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 6000L);
        try {
            sr.cancel();
            sr.startListening(i);
        } catch (Exception e) {
            startVoiceDialog();
        }
    }

    /** 예전 방식: 구글 음성 창 */
    private void startVoiceDialog() {
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt);
            startActivityForResult(i, REQ_VOICE);
        } catch (Exception e) {
            status.setText("음성 인식을 쓸 수 없어요 — 주소를 입력해 주세요");
            input.requestFocus();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_VOICE) return;
        ArrayList<String> r = data != null ? data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) : null;
        handler.postDelayed(idle, IDLE_MS);
        if (res == RESULT_OK && r != null && !r.isEmpty()) {
            input.setText(VoicePick.clean(r.get(0)));
            NavListenerService.log("음성: " + r);
            heard(r);
        } else {
            missed(null);
        }
    }

    private void go(String q) {
        final String dest = q == null ? "" : q.trim();
        if (dest.isEmpty()) {
            Toast.makeText(this, "목적지를 말하거나 입력해 주세요", Toast.LENGTH_SHORT).show();
            return;
        }
        handler.removeCallbacks(idle);
        // "집", "농장"처럼 저장한 이름이면 그 주소로
        String fixed = dest;
        if (favAddress(p, dest).equals(dest)) {
            // 음성을 조금 잘못 알아들었으면 자주 가는 곳·최근 목적지 중 가장 비슷한 것으로
            String near = closest(dest);
            if (near != null && !near.equals(dest)) {
                fixed = near;
                Toast.makeText(this, "'" + near + "'(으)로 알아들었어요", Toast.LENGTH_SHORT).show();
                NavListenerService.log("목적지 보정: '" + dest + "' → '" + near + "'");
            }
        }
        final String dest2 = fixed;
        final String addr = favAddress(p, dest2);
        saveRecent(dest2);
        status.setText("🔎 '" + dest2 + "'" + (addr.equals(dest2) ? "" : " (" + addr + ")") + " 찾는 중…");
        new Thread(() -> {
            double[] ll = findLL(this, addr);
            final String found = Kakao.lastName, foundAddr = Kakao.lastAddr;
            runOnUiThread(() -> {
                if (ll != null && !found.isEmpty()) {
                    // 엉뚱한 곳으로 가지 않게 찾은 이름·주소를 보여 줌
                    status.setText("📍 " + found + (foundAddr.isEmpty() || foundAddr.equals(found) ? "" : "\n" + foundAddr));
                    Toast.makeText(this, found + (foundAddr.isEmpty() ? "" : " · " + foundAddr) + " (으)로 안내해요", Toast.LENGTH_LONG).show();
                }
                openTmap(addr.equals(dest2) ? dest2 : addr, found.isEmpty() ? dest2 : found, ll);
            });
        }).start();
    }

    /**
     * 좌표 찾기: ① 한 번 찾은 곳은 폰에 저장해 둔 좌표(인터넷 없이도 됨)
     *            ② 휴대폰 내장 주소 검색 ③ 오픈스트리트맵 주소 검색(무료, 키 없음)
     */
    static double[] findLL(android.content.Context c, String q) {
        return findLL(c, q, true);
    }

    /** useKakao=false: 자주 가는 곳 미리 저장용(카카오 결과는 저장하면 안 되므로 내장·오픈스트리트맵만) */
    static double[] findLL(android.content.Context c, String q, boolean useKakao) {
        SharedPreferences p = c.getSharedPreferences("hud", MODE_PRIVATE);
        String key = "ll:" + q.replaceAll("\\s+", " ").trim();
        String saved = p.getString(key, "");
        if (!saved.isEmpty()) {
            try {
                String[] a = saved.split(",");
                return new double[]{Double.parseDouble(a[0]), Double.parseDouble(a[1])};
            } catch (Exception ignored) {
            }
        }
        // 카카오 장소 검색(키가 있을 때) — 가게·건물 이름을 가장 잘 찾음. 카카오 정책상 결과는 저장하지 않음
        Kakao.lastName = "";
        if (useKakao && !Kakao.key(c).isEmpty()) {
            double[] k = Kakao.find(c, q, here(c));
            if (k != null) return k;
        }
        double[] ll = geocode(c, q);
        boolean approx = false;
        if (ll == null) {
            ll = osm(q);
            if (ll == null) for (String t : trims(q)) {
                ll = osm(t);
                if (ll != null) break;
            }
            if (ll == null) {
                // 번지까지는 못 찾으면 길 이름까지만 (대략 위치 — 근처까지 안내)
                String road = q.replaceAll("\\(.*?\\)", " ").replaceAll("\\s+\\d+(-\\d+)?(\\s.*)?$", "").trim();
                if (!road.equals(q.trim()) && road.length() >= 4) {
                    ll = osm(road);
                    if (ll != null) {
                        approx = true;
                        NavListenerService.log("번지는 못 찾아 길 이름으로 대략 위치: " + road);
                    }
                }
            } else NavListenerService.log("오픈스트리트맵에서 좌표 찾음: " + q);
        }
        if (ll != null && !approx) p.edit().putString(key, String.format(Locale.ROOT, "%.6f,%.6f", ll[0], ll[1])).apply();
        return ll;
    }

    /** 지금 위치(마지막으로 알던 위치) [위도, 경도] — 없으면 null */
    static double[] here(android.content.Context c) {
        try {
            android.location.LocationManager lm = (android.location.LocationManager) c.getSystemService(LOCATION_SERVICE);
            android.location.Location h = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER);
            if (h == null) h = lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER);
            if (h != null) return new double[]{h.getLatitude(), h.getLongitude()};
        } catch (SecurityException ignored) {
        }
        return null;
    }

    /** 오픈스트리트맵(Nominatim) 주소 검색 — 휴대폰 내장 검색이 안 될 때 */
    private static double[] osm(String q) {
        java.net.HttpURLConnection con = null;
        try {
            String u = "https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=kr&accept-language=ko&q="
                    + java.net.URLEncoder.encode(q, "UTF-8");
            con = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
            con.setRequestProperty("User-Agent", "JoaHUD/1.0 (personal car HUD app)");
            con.setConnectTimeout(6000);
            con.setReadTimeout(6000);
            if (con.getResponseCode() != 200) return null;
            java.io.InputStream in = con.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            org.json.JSONArray arr = new org.json.JSONArray(bo.toString("UTF-8"));
            if (arr.length() == 0) return null;
            org.json.JSONObject o = arr.getJSONObject(0);
            return new double[]{Double.parseDouble(o.getString("lat")), Double.parseDouble(o.getString("lon"))};
        } catch (Exception e) {
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    /** 휴대폰 내장 주소 검색(무료)으로 좌표 찾기 */
    static double[] geocode(android.content.Context c, String q) {
        try {
            if (!Geocoder.isPresent()) {
                NavListenerService.log("휴대폰 내장 주소 검색 없음 → 오픈스트리트맵으로 찾기");
                return null;
            }
            Geocoder g = new Geocoder(c, Locale.KOREA);
            List<Address> a = null;
            // 지금 위치 근처(약 50km)에서 먼저 찾기 → 같은 이름이 여러 곳이면 가까운 곳
            try {
                android.location.LocationManager lm = (android.location.LocationManager) c.getSystemService(LOCATION_SERVICE);
                android.location.Location here = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER);
                if (here == null) here = lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER);
                if (here != null) {
                    double la = here.getLatitude(), lo = here.getLongitude();
                    a = g.getFromLocationName(q, 1, la - 0.45, lo - 0.55, la + 0.45, lo + 0.55);
                }
            } catch (SecurityException ignored) {
            }
            if (a == null || a.isEmpty()) a = g.getFromLocationName(q, 1);
            // 못 찾으면 주소 뒤쪽(건물명·층·호수)을 잘라 가며 다시
            if (a == null || a.isEmpty()) {
                for (String t : trims(q)) {
                    a = g.getFromLocationName(t, 1);
                    if (a != null && !a.isEmpty()) {
                        NavListenerService.log("주소 줄여서 찾음: " + t);
                        break;
                    }
                }
            }
            if (a != null && !a.isEmpty() && a.get(0).hasLatitude()) {
                return new double[]{a.get(0).getLatitude(), a.get(0).getLongitude()};
            }
            NavListenerService.log("휴대폰 내장 주소 검색 결과 없음: " + q);
        } catch (Exception e) {
            NavListenerService.log("휴대폰 내장 주소 검색 오류(" + e.getClass().getSimpleName() + ") → 오픈스트리트맵으로 찾기");
        }
        return null;
    }

    /** 음성 "경로 다시": 마지막 목적지로 티맵 길안내를 다시 시작 */
    static boolean reroute(android.content.Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("hud", MODE_PRIVATE);
        String u = sp.getString("last_route_url", "");
        if (u.isEmpty()) return false;
        try {
            TmapA11yService.autoStartUntil = System.currentTimeMillis() + 60_000L;
            NavListenerService.destFlowAt = System.currentTimeMillis();
            c.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)).setPackage(TmapA11yService.TMAP)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            NavListenerService.log("음성 → '" + sp.getString("last_route_name", "") + "' 경로 다시 안내");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ───────── 길안내가 안 시작되면 다시 묻기 ─────────
    private static final android.os.Handler wd = new android.os.Handler(android.os.Looper.getMainLooper());
    private static long wdToken = 0;

    /**
     * 티맵을 연 뒤 75초 안에 길안내가 시작되지 않으면 (목적지를 못 찾음, 알림 창이 가림, 화면이 멈춤 등
     * 이유가 무엇이든) 티맵을 내리고 "어디로 갈까요?"를 다시 물음. 사람이 티맵을 만지는 중이면 더 기다림.
     */
    static void armWatchdog(android.content.Context app, String label) {
        armWatchdog(app, label, 25_000L);
    }

    /** 티맵이 "검색 결과 없음"을 띄우면 기다리지 않고 바로 다시 물음 */
    static void fireWatchdogNow() {
        Runnable r = wdCheck;
        if (r == null) return;
        wd.removeCallbacks(r);
        wd.post(r);
    }

    private static Runnable wdCheck = null;

    static void armWatchdog(android.content.Context app, String label, long delay) {
        final long token = ++wdToken;
        final long openedAt = System.currentTimeMillis();
        final int[] waits = {0};
        Runnable check = new Runnable() {
            @Override
            public void run() {
                if (token != wdToken) return;             // 그사이 다른 목적지를 다시 고름
                if (AutoService.parked()) return;          // 시동 꺼짐
                if (NavListenerService.lastGuideSeen > openedAt) return; // 길안내 시작됨 → 정상
                if (NavListenerService.tmapGuiding()) return;
                if (DestActivity.visible) return;
                if (TmapA11yService.userTouching(15_000L) && waits[0]++ < 4) {
                    wd.postDelayed(this, 30_000L);         // 사람이 직접 고르는 중 → 30초 더
                    return;
                }
                wdCheck = null;
                // 오래 붙잡지 않음: 티맵을 강제로 끄고 바로 HUD로 돌아가 소리로 알림 (다시 부르면 됨)
                NavListenerService.log("'" + label + "' 길안내가 시작되지 않음 → 티맵 강제 종료하고 HUD로");
                NavListenerService.log("그때 티맵 화면 글자: " + TmapA11yService.tmapScreenText());
                TmapA11yService.forceCloseTmap("목적지 '" + label + "' 길안내 못 함");
                wd.postDelayed(() -> HudActivity.announce(app,
                        "목적지를 못 찾았어요. 하이 조아 하고 다시 말씀해 주세요"), 1800);
            }
        };
        if (wdCheck != null) wd.removeCallbacks(wdCheck);
        wdCheck = check;
        wd.postDelayed(check, delay);
    }

    private void openTmap(String dest, String label, double[] ll) {
        NavListenerService.destFlowAt = System.currentTimeMillis();
        String enc = Uri.encode(dest);
        List<String> urls = new ArrayList<>();
        if (ll != null) {
            // "tmap://?…" 형식: 티맵이 바로 경로 화면(안내 버튼)으로 감. "tmap://route"는 경로 검색 화면에서 멈춤
            // 티맵 버전마다 받는 이름이 달라서 두 가지(goal…, rGo…)를 함께 넣음
            String n = Uri.encode(label);
            urls.add("tmap://route?goalname=" + n + "&goalx=" + ll[1] + "&goaly=" + ll[0]
                    + "&rGoName=" + n + "&rGoX=" + ll[1] + "&rGoY=" + ll[0]);
            TmapA11yService.autoStartUntil = System.currentTimeMillis() + 60_000L; // [안내] 버튼 자동 누르기
            p.edit().putString("last_route_url", urls.get(0)).putString("last_route_name", label).apply();
        }
        urls.add("tmap://search?name=" + enc);
        for (String u : urls) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u))
                        .setPackage(TmapA11yService.TMAP)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                armWatchdog(getApplicationContext(), label, u.contains("goalx") ? 25_000L : 18_000L);
                NavListenerService.log("목적지 '" + dest + "' → 티맵 " + (u.contains("goalx") ? "길안내(좌표 " + String.format(Locale.ROOT, "%.4f,%.4f", ll[0], ll[1]) + ")" : "검색(좌표 못 찾음)") + " 실행");
                finish();
                return;
            } catch (Exception ignored) {
            }
        }
        // 마지막 방법: 티맵만 열기
        Intent launch = getPackageManager().getLaunchIntentForPackage(TmapA11yService.TMAP);
        if (launch != null) {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Toast.makeText(this, "티맵에서 '" + dest + "'를 검색해 주세요", Toast.LENGTH_LONG).show();
            finish();
        } else {
            status.setText("티맵이 설치되어 있지 않아요");
        }
    }

    /** "대전 서구 원도안로26번길 15-5 1층 ○○빌딩" → ["대전 서구 원도안로26번길 15-5", "대전 서구 원도안로26번길", …] */
    static List<String> trims(String q) {
        List<String> out = new ArrayList<>();
        String s = q.replaceAll("\\(.*?\\)", " ").replaceAll("[,·]", " ").replaceAll("\\s+", " ").trim();
        // 도로명 + 건물번호까지만 (예: "원도안로26번길 15-5", "태리로 236")
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(.*?[가-힣0-9]+(로|길)(\\d+번?길)?\\s*\\d+(-\\d+)?)(\\s|$)").matcher(s);
        if (m.find()) out.add(m.group(1).trim());
        // 지번 주소: 동·리 + 번지 (예: "용암동 3087", "월암리 23-5")
        java.util.regex.Matcher j = java.util.regex.Pattern.compile("^(.*?[가-힣]+(동|리|가)\\s*\\d+(-\\d+)?)(\\s|$)").matcher(s);
        if (j.find() && !out.contains(j.group(1).trim())) out.add(j.group(1).trim());
        return out;
    }

    private void openHudOnly() {
        startActivity(new Intent(this, HudActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    /** 자주 가는 곳: 한 줄에 "이름=주소" */
    /**
     * 자주 가는 곳 좌표를 미리 찾아 저장 (엑셀 불러온 뒤·앱 켤 때 한 번).
     * 한 번 저장되면 인터넷이 약한 곳에서도 바로 길안내. 오픈스트리트맵 규칙대로 1초에 한 곳씩.
     */
    static void prefetchFavs(android.content.Context ctx) {
        if (prefetching) return;
        prefetching = true;
        final android.content.Context c = ctx.getApplicationContext();
        new Thread(() -> {
          try {
            SharedPreferences sp = c.getSharedPreferences("hud", MODE_PRIVATE);
            int ok = 0, fail = 0, already = 0;
            List<String[]> fs = favorites(sp);
            for (String[] f : fs) {
                String key = "ll:" + f[1].replaceAll("\\s+", " ").trim();
                if (!sp.getString(key, "").isEmpty()) {
                    already++;
                    continue;
                }
                double[] ll = findLL(c, f[1], false);
                if (ll != null) ok++;
                else fail++;
                try {
                    Thread.sleep(1100);
                } catch (InterruptedException e) {
                    return;
                }
            }
            if (ok + fail > 0)
                NavListenerService.log("자주 가는 곳 좌표 미리 저장: 새로 " + ok + "곳, 이미 " + already + "곳"
                        + (fail > 0 ? ", 못 찾음 " + fail + "곳 (주소 확인 필요)" : ""));
          } finally {
            prefetching = false;
          }
        }, "fav-prefetch").start();
    }

    private static volatile boolean prefetching = false;

    static List<String[]> favorites(SharedPreferences p) {
        List<String[]> out = new ArrayList<>();
        for (String line : p.getString("favs", "").split("\n")) {
            int i = line.indexOf('=');
            if (i <= 0) continue;
            String n = line.substring(0, i).trim(), a = line.substring(i + 1).trim();
            // 깨진 글자(잘못 읽은 파일 찌꺼기)는 버림
            if (n.isEmpty() || a.isEmpty() || FavImport.broken(n) || FavImport.broken(a)) continue;
            out.add(new String[]{n, a});
        }
        return out;
    }

    /** 말한 내용에 저장된 이름이 들어 있으면 그 주소 (가장 긴 이름 우선) */
    static String favAddress(SharedPreferences p, String said) {
        String s = said.replace(" ", "");
        String best = null;
        int bestLen = 0;
        for (String[] f : favorites(p)) {
            String n = f[0].replace(" ", "");
            if ((s.equals(n) || s.contains(n)) && n.length() > bestLen) {
                best = f[1];
                bestLen = n.length();
            }
        }
        return best != null ? best : said;
    }

    /** 자주 가는 곳·최근 목적지 중 소리(자모)가 가장 비슷한 것 (70% 이상 비슷할 때만) */
    private String closest(String said) {
        String a = jamo(said);
        if (a.length() < 2) return null;
        String best = null;
        double bestScore = 0;
        List<String> cands = new ArrayList<>();
        for (String[] f : favorites(p)) cands.add(f[0]);
        cands.addAll(recent());
        for (String c : cands) {
            String b = jamo(c);
            if (b.isEmpty()) continue;
            int d = lev(a, b);
            double score = 1.0 - (double) d / Math.max(a.length(), b.length());
            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return bestScore >= 0.70 ? best : null;
    }

    /** 한글을 자음·모음으로 풀기 (하레→ㅎㅏㄹㅔ), 띄어쓰기 무시 */
    static String jamo(String s) {
        StringBuilder b = new StringBuilder();
        for (char ch : s.replace(" ", "").toCharArray()) {
            if (ch >= 0xAC00 && ch <= 0xD7A3) {
                int i = ch - 0xAC00;
                b.append((char) (0x1100 + i / 588)).append((char) (0x1161 + (i % 588) / 28));
                if (i % 28 != 0) b.append((char) (0x11A7 + i % 28));
            } else {
                b.append(Character.toLowerCase(ch));
            }
        }
        return b.toString();
    }

    static int lev(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int c = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    private List<String> recent() {
        List<String> out = new ArrayList<>();
        for (String s : p.getString("recent_dest", "").split("\n")) if (!s.trim().isEmpty()) out.add(s.trim());
        return out;
    }

    private void saveRecent(String d) {
        List<String> r = recent();
        r.remove(d);
        r.add(0, d);
        while (r.size() > 5) r.remove(r.size() - 1);
        p.edit().putString("recent_dest", String.join("\n", r)).apply();
    }

    private Button big(String s, int color) {
        Button btn = new Button(this);
        btn.setText(s);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(20);
        btn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        btn.setPadding(dp(18), dp(14), dp(18), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(12));
        btn.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        btn.setLayoutParams(lp);
        return btn;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
