package com.joassam.hud;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;

import com.k2fsa.sherpa.onnx.EndpointConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.File;

/**
 * 쉬지 않고 듣는 귀 (sherpa-onnx, 무료, 폰 안에서만 처리 — 소리는 밖으로 나가지 않음).
 * 안드로이드 인식기는 몇 초마다 껐다 켜야 해서 그 틈에 부르면 놓치고 '띵' 소리가 남 → 부르는 말은 이걸로 계속 듣고,
 * 부른 뒤 대답(장소 이름)만 구글 인식기로 들음.
 */
final class Ear {
    static final int RATE = 16000;

    interface Listener {
        /** 한 마디가 끝남 (메인 스레드) */
        void heard(String text);

        /** 마이크를 못 쓰게 됨 (메인 스레드) */
        void failed(String why);
    }

    /** 글자가 이만큼 그대로면 한 마디 끝 (ms, 들어온 소리 길이로 셈) */
    static final int SETTLE = 900;
    /** 부르는 말만 있을 때는 더 짧게 보면 뒤에 이어 말할 때 잘리므로 같은 값을 씀 */
    private static final int MAX_MS = 12_000;

    private static OnlineRecognizer rec; // 만드는 데 몇 초 걸려서 한 번만 만들고 계속 씀
    static volatile boolean broken = false;

    private final Context c;
    private final Listener l;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean run = false;
    private Thread th;
    /** 마지막으로 소리가 들어온 시각 */
    volatile long aliveAt = 0;

    Ear(Context c, Listener l) {
        this.c = c.getApplicationContext();
        this.l = l;
    }

    boolean running() {
        return run;
    }

    void start() {
        if (run) return;
        run = true;
        aliveAt = System.currentTimeMillis();
        final Thread prev = th;
        th = new Thread(() -> loop(prev), "joa-ear");
        th.start();
    }

    void stop() {
        run = false;
    }

    private boolean mine() {
        return run && th == Thread.currentThread();
    }

    private void fail(String why) {
        if (!mine()) return;
        run = false;
        main.post(() -> l.failed(why));
    }

    private static synchronized OnlineRecognizer engine(File d) {
        if (rec != null) return rec;
        OnlineTransducerModelConfig t = new OnlineTransducerModelConfig();
        t.setEncoder(new File(d, EarModel.ENC).getPath());
        t.setDecoder(new File(d, EarModel.DEC).getPath());
        t.setJoiner(new File(d, EarModel.JOI).getPath());
        OnlineModelConfig m = new OnlineModelConfig();
        m.setTransducer(t);
        m.setTokens(new File(d, EarModel.TOK).getPath());
        m.setNumThreads(1);
        m.setModelType("zipformer");
        OnlineRecognizerConfig g = new OnlineRecognizerConfig();
        g.setModelConfig(m);
        g.setEndpointConfig(new EndpointConfig());
        g.setEnableEndpoint(false); // 한 마디 끝은 아래에서 직접 판단
        rec = new OnlineRecognizer(null, g);
        return rec;
    }

    private void loop(Thread prev) {
        AudioRecord ar = null;
        OnlineStream st = null;
        OnlineRecognizer r = null;
        try {
            if (prev != null) prev.join(3000); // 앞의 듣기가 마이크를 놓을 때까지
            if (!mine()) return;
            r = engine(EarModel.dir(c));
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE * 2 * 2)); // 2초 여유: 폰이 바빠도 소리를 안 놓침
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                fail("마이크를 못 엶");
                return;
            }
            ar.startRecording();
            st = r.createStream("");
            final OnlineRecognizer er = r;
            final OnlineStream es = st;
            Seg seg = new Seg(new Engine() {
                @Override
                public String feed(float[] x) {
                    es.acceptWaveform(x, RATE);
                    while (er.isReady(es)) er.decode(es);
                    return er.getResult(es).getText();
                }

                @Override
                public void reset() {
                    er.reset(es);
                }
            });
            short[] b = new short[RATE / 10];
            while (mine()) {
                int n = ar.read(b, 0, b.length);
                if (!mine()) break;
                if (n <= 0) {
                    fail("마이크 읽기 오류 " + n);
                    return;
                }
                aliveAt = System.currentTimeMillis();
                float[] x = new float[n];
                for (int i = 0; i < n; i++) x[i] = b[i] / 32768f;
                final String done = seg.add(x);
                if (done != null) main.post(() -> {
                    if (run) l.heard(done);
                });
            }
        } catch (Throwable t) {
            broken = true;
            fail(t.getClass().getSimpleName() + " " + t.getMessage());
        } finally {
            if (ar != null) {
                try { ar.stop(); } catch (Throwable ignored) { }
                try { ar.release(); } catch (Throwable ignored) { }
            }
            if (st != null) {
                try { st.release(); } catch (Throwable ignored) { }
            }
        }
    }

    interface Engine {
        String feed(float[] x);

        void reset();
    }

    /** 이어지는 소리를 한 마디씩 자름 (폰 없이도 시험할 수 있게 따로 둠) */
    static final class Seg {
        private final Engine e;
        private String last = "";
        private int still = 0, total = 0;

        Seg(Engine e) {
            this.e = e;
        }

        /** 소리 조각을 넣음 → 한 마디가 끝났으면 그 글자, 아니면 null */
        String add(float[] x) {
            int ms = x.length * 1000 / RATE;
            String t = e.feed(x);
            t = t == null ? "" : t.trim();
            total += ms;
            if (!t.equals(last)) {
                last = t;
                still = 0;
            } else still += ms;
            if (t.isEmpty()) {
                if (total > 20_000) clear(); // 말이 없으면 가끔 비워서 가볍게
                return null;
            }
            if (still < SETTLE && total < MAX_MS + (still > 0 ? 0 : 2000)) return null;
            clear();
            return t;
        }

        private void clear() {
            e.reset();
            last = "";
            still = 0;
            total = 0;
        }
    }
}
