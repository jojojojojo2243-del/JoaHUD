package com.joassam.hud;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** 쉬지 않고 듣는 귀에 쓰는 한국어 모델(약 133MB)을 한 번만 받아 둠. 받은 파일은 지문(SHA-256)이 맞을 때만 씀 */
final class EarModel {
    private EarModel() {
    }

    static final String ENC = "encoder.onnx", DEC = "decoder.onnx", JOI = "joiner.onnx", TOK = "tokens.txt";
    private static final String BASE = "https://github.com/jojojojojo2243-del/JoaHUD/releases/download/ear-model-1/";
    /** 이름, 크기, 지문 */
    static final String[][] FILES = {
            {ENC, "126968852", "8d0b1aa24fbedd4e3948564ab7facd151b8ce9b0c48fc987c541de2de3af5697"},
            {DEC, "2844692", "68ea197936aabd249f38b53a87c775422bca64428ad4427d0e6e8092593e71fb"},
            {JOI, "2581421", "128b80a66a1f718488af8560f9d15895109b99ff3e573f0a0130e03774ef1ced"},
            {TOK, "60246", "016bdf0965029263b7ad01b742366ee542ef0bef38261510e8176ff6f2e9e668"}
    };
    private static volatile boolean ready = false, busy = false;
    static volatile String status = "";

    static File dir(Context c) {
        return new File(c.getFilesDir(), "ear-ko-1");
    }

    /** 네 파일이 모두 있고 크기가 맞음 (지문은 받을 때 확인) */
    static boolean ready(Context c) {
        if (ready) return true;
        for (String[] f : FILES) if (new File(dir(c), f[0]).length() != Long.parseLong(f[1])) return false;
        ready = true;
        return true;
    }

    /** 없으면 받기 시작. 끊기면 받은 데까지 두었다가 이어서 받음 */
    static void fetch(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (busy || ready(c)) return;
        busy = true;
        new Thread(() -> {
            try {
                File d = dir(c);
                if (!d.exists() && !d.mkdirs()) throw new Exception("폴더를 못 만듦");
                if (d.getUsableSpace() < 400L * 1024 * 1024) throw new Exception("폰 저장공간이 모자람");
                NavListenerService.log("새 듣기 엔진 자료 받는 중 (약 133MB, 처음 한 번만)");
                for (String[] f : FILES) one(d, f);
                NavListenerService.log("새 듣기 엔진 준비 끝 → 이제 쉬지 않고 들음");
                status = "";
            } catch (Exception e) {
                status = "받기 실패: " + e.getMessage();
                NavListenerService.log("새 듣기 엔진 자료 " + status + " → 나중에 이어서 받음");
            } finally {
                busy = false;
            }
        }, "ear-model").start();
    }

    private static void one(File d, String[] f) throws Exception {
        long size = Long.parseLong(f[1]);
        File out = new File(d, f[0]), part = new File(d, f[0] + ".part");
        if (out.length() == size) return;
        long have = part.length();
        if (have > size) {
            part.delete();
            have = 0;
        }
        if (have < size) {
            HttpURLConnection h = (HttpURLConnection) new URL(BASE + f[0]).openConnection();
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            if (have > 0) h.setRequestProperty("Range", "bytes=" + have + "-");
            try {
                int code = h.getResponseCode();
                if (code != 200 && code != 206) throw new Exception("서버 응답 " + code);
                try (InputStream in = h.getInputStream(); OutputStream o = new FileOutputStream(part, code == 206)) {
                    byte[] b = new byte[65536];
                    int n;
                    while ((n = in.read(b)) > 0) o.write(b, 0, n);
                }
            } finally {
                h.disconnect();
            }
        }
        if (part.length() != size) throw new Exception("받다가 끊김");
        if (!sha(part).equals(f[2])) {
            part.delete();
            throw new Exception("받은 파일이 깨짐");
        }
        if (!part.renameTo(out)) throw new Exception("저장 못 함");
    }

    private static String sha(File f) throws Exception {
        MessageDigest m = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) m.update(b, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte x : m.digest()) s.append(String.format("%02x", x));
        return s.toString();
    }
}
