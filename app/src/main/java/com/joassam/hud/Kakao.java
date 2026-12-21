package com.joassam.hud;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;

/**
 * 카카오 장소 검색(무료, REST API 키 필요) — "대전 삼체", "세종 CGV" 같은 가게·건물 이름을 좌표로 바꿈.
 * 보내는 것: 검색어 + 지금 위치(가까운 곳부터 찾으려고). 받은 결과는 폰에 따로 저장하지 않음(카카오 정책).
 */
final class Kakao {
    private Kakao() {
    }

    /** 마지막으로 찾은 곳 이름·주소 (화면·로그 표시용) */
    static volatile String lastName = "";
    static volatile String lastAddr = "";

    static String key(Context c) {
        return c.getSharedPreferences("hud", Context.MODE_PRIVATE).getString("kakao_key", "").trim();
    }

    /** 장소 이름 → [위도, 경도]. 못 찾거나 키가 없으면 null */
    static double[] find(Context c, String q, double[] here) {
        String k = key(c);
        if (k.isEmpty() || q == null || q.trim().isEmpty()) return null;
        lastName = "";
        lastAddr = "";
        try {
            String loc = here == null ? "" : String.format(Locale.ROOT, "&x=%.6f&y=%.6f", here[1], here[0]);
            JSONObject r = get(k, "https://dapi.kakao.com/v2/local/search/keyword.json?size=5&query="
                    + URLEncoder.encode(q.trim(), "UTF-8") + loc);
            double[] ll = pick(r, true);
            if (ll == null) {
                r = get(k, "https://dapi.kakao.com/v2/local/search/address.json?size=1&query="
                        + URLEncoder.encode(q.trim(), "UTF-8"));
                ll = pick(r, false);
            }
            if (ll != null) NavListenerService.log("카카오 장소 검색 찾음: " + lastName + " (" + lastAddr + ")");
            else NavListenerService.log("카카오 장소 검색 결과 없음: " + q);
            return ll;
        } catch (KakaoError e) {
            NavListenerService.log("카카오 검색 오류: " + e.getMessage());
        } catch (Exception e) {
            NavListenerService.log("카카오 검색 연결 실패(" + e.getClass().getSimpleName() + ")");
        }
        return null;
    }

    static final class KakaoError extends Exception {
        KakaoError(String m) {
            super(m);
        }
    }

    private static JSONObject get(String key, String u) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(u).openConnection();
        try {
            con.setRequestProperty("Authorization", "KakaoAK " + key);
            con.setConnectTimeout(5000);
            con.setReadTimeout(5000);
            int code = con.getResponseCode();
            InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
            String body = in == null ? "" : read(in);
            if (code != 200) throw new KakaoError(explain(code, body));
            return new JSONObject(body);
        } finally {
            con.disconnect();
        }
    }

    /** 카카오 오류를 쉬운 말로 (키 값은 절대 넣지 않음) */
    static String explain(int code, String body) {
        String msg = "";
        try {
            msg = new JSONObject(body).optString("message", "");
        } catch (Exception ignored) {
        }
        String low = msg.toLowerCase(Locale.ROOT);
        if (code == 401) return "키가 틀렸어요 (401) — REST API 키를 다시 확인해 주세요";
        if (code == 403 && (low.contains("disabled") || low.contains("kakaomap") || low.contains("service")))
            return "카카오맵 사용 설정이 꺼져 있어요 (403) — 앱 관리 → 카카오맵 → 사용 설정 ON";
        if (code == 403) return "권한이 없어요 (403) " + msg;
        if (code == 429) return "오늘 무료 검색 한도를 넘었어요 (429)";
        return "응답 " + code + (msg.isEmpty() ? "" : " " + msg);
    }

    /** 결과 첫 번째(키워드 검색은 정확도 순, 같은 이름이 여럿이면 카카오가 가까운 곳 반영) */
    static double[] pick(JSONObject r, boolean keyword) {
        if (r == null) return null;
        JSONArray docs = r.optJSONArray("documents");
        if (docs == null || docs.length() == 0) return null;
        JSONObject o = docs.optJSONObject(0);
        if (o == null) return null;
        try {
            double x = Double.parseDouble(o.getString("x")), y = Double.parseDouble(o.getString("y"));
            if (y < 33 || y > 39 || x < 124 || x > 132) return null; // 한국 밖 좌표는 버림
            if (keyword) {
                lastName = o.optString("place_name", "");
                String road = o.optString("road_address_name", "");
                lastAddr = road.isEmpty() ? o.optString("address_name", "") : road;
            } else {
                lastName = o.optString("address_name", "");
                lastAddr = lastName;
            }
            return new double[]{y, x};
        } catch (Exception e) {
            return null;
        }
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toString("UTF-8");
    }
}
