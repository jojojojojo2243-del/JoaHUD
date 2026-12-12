package com.joassam.hud;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 기상청 초단기실황(지금 날씨) — 공공데이터포털 "기상청_단기예보 조회서비스".
 * 키는 단속카메라 자료와 같은 공공데이터 키(pub_key)를 씀. 활용신청이 안 돼 있으면 기록에 그렇게 남김.
 * 밖으로 나가는 정보: 폰 위치를 기상청 격자 번호(약 5km 칸)로 바꾼 값과 키뿐 (정확한 좌표는 안 보냄).
 */
final class Weather {
    private Weather() {
    }

    private static final String API = "https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0/getUltraSrtNcst";

    static volatile boolean ok = false;
    static volatile float temp = Float.NaN;   // 기온 ℃ (T1H)
    static volatile int pty = 0;              // 강수형태: 0 없음 1 비 2 비/눈 3 눈 5 빗방울 6 빗방울눈날림 7 눈날림
    static volatile float rain1h = 0;         // 1시간 강수량 mm (RN1)
    static volatile long at = 0;              // 받은 시각
    private static volatile long lastTry = 0;
    private static volatile String lastFail = "";

    /** 위치가 들어올 때마다 불러도 됨: 10분에 한 번만 실제로 받음 */
    static void maybeFetch(Context c, double lat, double lon) {
        long now = System.currentTimeMillis();
        if (now - lastTry < 10 * 60_000L) return;
        String k = Alerts.key(c);
        if (k.isEmpty()) {
            if (lastTry == 0) NavListenerService.log("날씨: 공공데이터 키가 없어서 못 받음");
            lastTry = now;
            return;
        }
        lastTry = now;
        final Context app = c.getApplicationContext();
        new Thread(() -> fetch(app, k, lat, lon), "weather").start();
    }

    private static void fetch(Context c, String k, double lat, double lon) {
        try {
            int[] g = grid(lat, lon);
            // 초단기실황은 매시 정각 자료가 약 40분 뒤에 나옴 → 45분 전이면 한 시간 전 자료
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Seoul"));
            if (cal.get(Calendar.MINUTE) < 45) cal.add(Calendar.HOUR_OF_DAY, -1);
            String date = String.format(Locale.ROOT, "%04d%02d%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
            String time = String.format(Locale.ROOT, "%02d00", cal.get(Calendar.HOUR_OF_DAY));
            String enc = k.contains("%") ? k : URLEncoder.encode(k, "UTF-8");
            String url = API + "?serviceKey=" + enc + "&pageNo=1&numOfRows=20&dataType=JSON"
                    + "&base_date=" + date + "&base_time=" + time + "&nx=" + g[0] + "&ny=" + g[1];
            String body = get(url);
            String why = authError(body);
            if (why != null) {
                fail(why);
                return;
            }
            JSONObject res = new JSONObject(body).getJSONObject("response");
            JSONObject head = res.getJSONObject("header");
            String code = head.optString("resultCode");
            if (!"00".equals(code)) {
                fail("기상청 응답 " + code + " " + head.optString("resultMsg"));
                return;
            }
            JSONArray items = res.getJSONObject("body").getJSONObject("items").getJSONArray("item");
            float t = Float.NaN, r = 0;
            int p = 0;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                String cat = it.optString("category");
                String v = it.optString("obsrValue");
                try {
                    if ("T1H".equals(cat)) t = Float.parseFloat(v);
                    else if ("PTY".equals(cat)) p = (int) Float.parseFloat(v);
                    else if ("RN1".equals(cat)) r = parseRain(v);
                } catch (Exception ignored) {
                }
            }
            boolean first = !ok;
            temp = t;
            pty = p;
            rain1h = r;
            at = System.currentTimeMillis();
            ok = true;
            lastFail = "";
            if (first) NavListenerService.log("날씨 자료 받음: " + summary() + " (격자 " + g[0] + "," + g[1] + ")");
        } catch (Exception e) {
            fail("날씨 받기 실패: " + e.getMessage());
        }
    }

    private static void fail(String why) {
        if (!why.equals(lastFail)) NavListenerService.log("날씨: " + why); // 같은 실패는 한 번만 기록
        lastFail = why;
    }

    /** 키 문제는 JSON이 아니라 XML로 옴 → 알아보기 쉬운 말로 */
    static String authError(String body) {
        if (body == null) return "응답 없음";
        if (body.contains("SERVICE_KEY_IS_NOT_REGISTERED")) return "활용신청이 안 돼 있거나 아직 승인 전이에요 (기상청_단기예보 조회서비스)";
        if (body.contains("SERVICE_ACCESS_DENIED")) return "이 키로 쓸 수 없는 서비스예요 (활용신청 확인)";
        if (body.contains("LIMITED_NUMBER_OF_SERVICE_REQUESTS")) return "오늘 쓸 수 있는 횟수를 넘었어요";
        if (body.contains("SERVICE_KEY") && body.contains("ERROR")) return "공공데이터 키 오류";
        if (body.trim().startsWith("<")) return "알 수 없는 응답: " + body.substring(0, Math.min(80, body.length()));
        return null;
    }

    static float parseRain(String v) {
        if (v == null || v.contains("없음") || v.trim().isEmpty()) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[0-9]+(\\.[0-9]+)?").matcher(v); // "30.0~50.0mm" → 30
        if (!m.find()) return 0;
        float f = Float.parseFloat(m.group());
        return v.contains("미만") ? Math.min(f, 0.5f) : f;
    }

    /** 1시간 반 넘게 지난 자료는 안 씀 (기상청이 한 시간마다 냄) */
    static boolean fresh() {
        return ok && System.currentTimeMillis() - at < 90 * 60_000L;
    }

    static String ptyName(int p) {
        switch (p) {
            case 1: return "비";
            case 2: return "비와 눈";
            case 3: return "눈";
            case 5: return "빗방울";
            case 6: return "빗방울과 눈날림";
            case 7: return "눈날림";
            default: return "";
        }
    }

    private static String ptySentence(int p) {
        switch (p) {
            case 1: return "비가 와요";
            case 2: return "비와 눈이 와요";
            case 3: return "눈이 와요";
            case 5: return "빗방울이 떨어져요";
            case 6: return "빗방울과 눈이 날려요";
            case 7: return "눈이 날려요";
            default: return "비나 눈은 안 와요";
        }
    }

    /** "기온 영하 2도, 눈이 와요" */
    static String summary() {
        if (!ok) return "날씨 자료 없음";
        StringBuilder b = new StringBuilder();
        if (!Float.isNaN(temp)) {
            int t = Math.round(temp);
            b.append("기온 ").append(t < 0 ? "영하 " + (-t) : String.valueOf(t)).append("도, ");
        }
        b.append(ptySentence(pty));
        if (pty != 0 && rain1h >= 1) b.append(", 1시간에 ").append(Math.round(rain1h)).append("밀리");
        return b.toString();
    }

    /** "날씨 어때"에 대한 대답 */
    static String answer() {
        if (fresh()) return "지금 " + summary();
        if (!lastFail.isEmpty()) return "날씨를 아직 못 받았어요. " + lastFail;
        return "날씨를 아직 못 받았어요. 조금 뒤에 다시 물어봐 주세요";
    }

    // ───────── 노면 상태 짐작 (날씨로 추측 — 실제 노면을 보는 건 아님) ─────────
    // 도로교통법 시행규칙 제19조: 비에 젖음·눈 20mm 미만 → 최고속도의 20% 감속,
    // 노면 결빙·폭우·폭설 등 가시거리 100m 이내·눈 20mm 이상 → 50% 감속
    static final int ROAD_OK = 0, ROAD_WET = 1, ROAD_SNOW = 2, ROAD_ICE = 3, ROAD_HEAVY = 4;

    static int road() {
        if (!fresh()) return ROAD_OK;
        boolean wet = pty == 1 || pty == 2 || pty == 5 || pty == 6 || rain1h > 0;
        boolean snow = pty == 2 || pty == 3 || pty == 6 || pty == 7;
        if (!Float.isNaN(temp) && temp <= 0f && (wet || snow)) return ROAD_ICE; // 영하에 비·눈 → 얼 수 있음
        if (rain1h >= 30f) return ROAD_HEAVY;                                  // 시간당 30mm 넘는 폭우
        if (snow) return ROAD_SNOW;
        if (wet) return ROAD_WET;
        return ROAD_OK;
    }

    /** 법정 감속 비율로 줄인 속도를 쓸 때 곱하는 값 */
    static float factor() {
        int r = road();
        return r == ROAD_ICE || r == ROAD_HEAVY ? 0.5f : r == ROAD_OK ? 1f : 0.8f;
    }

    /** "빗길이라" 같은 짧은 이유 */
    static String roadWord() {
        switch (road()) {
            case ROAD_WET: return "빗길이라";
            case ROAD_SNOW: return "눈길이라";
            case ROAD_ICE: return "길이 얼 수 있어서";
            case ROAD_HEAVY: return "폭우라";
            default: return "";
        }
    }

    /** 제한속도를 날씨에 맞게 줄인 값 (10 단위 내림, 맑으면 그대로) */
    static int safeLimit(int limit) {
        if (limit <= 0) return limit;
        float f = factor();
        if (f >= 1f) return limit;
        return Math.max(10, (int) (limit * f)); // 80 → 빗길 64, 결빙 40
    }

    private static int lastRoadSaid = ROAD_OK;
    private static long lastRoadSaidAt = 0;

    /** 운전 중 노면 상태가 바뀌면 한 번 말로 알림 (10분 안에 같은 말 반복 안 함) */
    static void checkChange(Context c, float kmh) {
        if (!fresh() || kmh < 10) return;
        int r = road();
        long now = System.currentTimeMillis();
        if (r == lastRoadSaid) return;
        if (now - lastRoadSaidAt < 10 * 60_000L && r != ROAD_ICE && r != ROAD_HEAVY) return;
        int before = lastRoadSaid;
        lastRoadSaid = r;
        lastRoadSaidAt = now;
        String msg;
        switch (r) {
            case ROAD_WET: msg = "비가 와서 길이 젖었어요. 평소보다 20퍼센트 줄여 주세요"; break;
            case ROAD_SNOW: msg = "눈이 와요. 평소보다 20퍼센트 줄이고, 눈이 쌓이면 절반으로 줄여 주세요"; break;
            case ROAD_ICE: msg = "영하에 비나 눈이 와서 길이 얼 수 있어요. 다리 위와 터널 출구 조심하고, 평소의 절반으로 줄여 주세요"; break;
            case ROAD_HEAVY: msg = "비가 아주 많이 와요. 앞이 잘 안 보이면 평소의 절반으로 줄여 주세요"; break;
            default:
                if (before == ROAD_OK) return;
                msg = "비나 눈이 그쳤어요. 길이 젖어 있을 수 있으니 조심하세요";
        }
        NavListenerService.log("날씨 경고: " + msg);
        HudActivity.announce(c, msg);
    }

    /** 시동 걸 때 한 줄 브리핑 ("지금 기온 3도, 비 와요. ") — 자료가 없으면 빈 말 */
    static String briefing() {
        if (!fresh()) return "";
        String b = summary();
        int r = road();
        lastRoadSaid = r; // 브리핑에서 말했으니 출발 직후 같은 경고를 또 하지 않음
        lastRoadSaidAt = System.currentTimeMillis();
        if (r == ROAD_ICE) b += ". 길이 얼 수 있으니 조심하세요";
        else if (r != ROAD_OK) b += ". 길이 미끄러울 수 있어요";
        else if (!Float.isNaN(temp) && temp <= 2f) b += ". 그늘진 곳은 살얼음 조심하세요";
        return "지금 " + b + ". ";
    }

    /** 위도·경도 → 기상청 격자(nx, ny). 기상청 공개 변환식(람베르트 정각원추) */
    static int[] grid(double lat, double lon) {
        double RE = 6371.00877, GRID = 5.0, SLAT1 = 30.0, SLAT2 = 60.0, OLON = 126.0, OLAT = 38.0, XO = 43, YO = 136;
        double DEGRAD = Math.PI / 180.0;
        double re = RE / GRID;
        double slat1 = SLAT1 * DEGRAD, slat2 = SLAT2 * DEGRAD, olon = OLON * DEGRAD, olat = OLAT * DEGRAD;
        double sn = Math.tan(Math.PI * 0.25 + slat2 * 0.5) / Math.tan(Math.PI * 0.25 + slat1 * 0.5);
        sn = Math.log(Math.cos(slat1) / Math.cos(slat2)) / Math.log(sn);
        double sf = Math.tan(Math.PI * 0.25 + slat1 * 0.5);
        sf = Math.pow(sf, sn) * Math.cos(slat1) / sn;
        double ro = Math.tan(Math.PI * 0.25 + olat * 0.5);
        ro = re * sf / Math.pow(ro, sn);
        double ra = Math.tan(Math.PI * 0.25 + lat * DEGRAD * 0.5);
        ra = re * sf / Math.pow(ra, sn);
        double theta = lon * DEGRAD - olon;
        if (theta > Math.PI) theta -= 2.0 * Math.PI;
        if (theta < -Math.PI) theta += 2.0 * Math.PI;
        theta *= sn;
        int x = (int) Math.floor(ra * Math.sin(theta) + XO + 0.5);
        int y = (int) Math.floor(ro - ra * Math.cos(theta) + YO + 0.5);
        return new int[]{x, y};
    }

    private static String get(String u) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(15000);
        try (InputStream in = h.getResponseCode() >= 400 ? h.getErrorStream() : h.getInputStream()) {
            if (in == null) throw new Exception("응답 없음 (" + h.getResponseCode() + ")");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            return sb.toString();
        } finally {
            h.disconnect();
        }
    }
}
