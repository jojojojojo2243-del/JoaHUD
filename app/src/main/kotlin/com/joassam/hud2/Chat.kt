package com.joassam.hud2

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 자유 대화. 구글 제미나이(무료 키)에 사람이 한 말만 보냄. 위치, 목적지, 자주 가는 곳, 이름은 보내지 않음.
 * 주고받은 말은 메모리에만 두고 시동을 끄면 지움. 여기서 무엇이 잘못돼도 길안내에는 영향이 없음.
 */
class Chat(private val key: () -> String, private val post: (String, String, String) -> Pair<Int, String> = ::send) {
    /** text: 말할 대답. ok가 아니면 대답을 못 한 까닭 */
    class Reply(val text: String, val ok: Boolean)
    private val past = ArrayList<Pair<String, String>>()

    fun clear() = synchronized(past) { past.clear() }

    /** 인터넷을 쓰므로 뒤에서 부를 것 */
    fun ask(said: String): Reply {
        val k = key().trim()
        if (k.isEmpty()) return Reply(NO_KEY, false)
        val body = request(synchronized(past) { past.toList() }, said).toString()
        var last = 0
        // 모델마다 무료 한도가 따로라서, 첫 모델이 안 되면 한 번 더 다른 모델에 물음
        for (m in MODELS) {
            val (code, text) = try { post(m, k, body) } catch (e: Exception) {
                Log2.add("대화 오류: ${e.javaClass.simpleName}"); return Reply("인터넷이 안 되어 대답을 못 받았습니다", false)
            }
            if (code == 200) {
                val a = answer(text)
                if (a.isEmpty()) return Reply("그 말에는 대답을 받지 못했습니다", false)
                synchronized(past) { past.add(said to a); while (past.size > KEEP) past.removeAt(0) }
                return Reply(a, true)
            }
            last = code
            Log2.add("대화 오류: $m $code ${reason(text)}")
            if (code != 404 && code != 429 && code < 500) break
        }
        return Reply(when (last) {
            400, 401, 403 -> "제미나이 키를 쓸 수 없습니다. 차를 세운 뒤 설정에서 키를 확인해 주세요"
            429 -> "제미나이 무료 사용량을 넘었습니다. 잠시 뒤나 내일 다시 해 주세요"
            else -> "제미나이가 지금 대답하지 않습니다"
        }, false)
    }

    companion object {
        /** 무료로 쓸 수 있는 모델 (구글 가격표에서 확인, 2026-12-29) */
        val MODELS = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        const val NO_KEY = "자유 대화를 하려면 차를 세운 뒤 설정에서 제미나이 무료 키를 넣어 주세요"
        private const val KEEP = 6
        private const val LONG = 140
        private const val RULE = "너는 한국의 자동차 안에서 운전자와 말로 이야기하는 말동무 '조아'다. 대답은 소리로 읽힌다. " +
            "쉬운 한국어 존댓말로 두 문장, 80자 안쪽으로 짧게 답해라. 기호, 목록, 그림 글자, 영어 약자는 쓰지 마라. " +
            "들은 말은 음성 인식이라 틀린 글자가 있을 수 있으니 뜻을 짐작하고, 모르겠으면 다시 물어라. " +
            "날씨, 뉴스, 교통, 가격, 영업시간처럼 지금 알아봐야 하는 것은 모른다고 말해라. 지어내지 마라. " +
            "길안내나 앱 설정을 바꿨다고 말하지 마라. 운전자에게 화면을 보거나 만지라고 하지 마라. 졸리다고 하면 쉬어 가라고 권해라."

        internal fun request(past: List<Pair<String, String>>, said: String): JSONObject {
            fun turn(who: String, t: String) = JSONObject().put("role", who).put("parts", JSONArray().put(JSONObject().put("text", t)))
            val c = JSONArray(); past.forEach { (q, a) -> c.put(turn("user", q)); c.put(turn("model", a)) }
            return JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", RULE))))
                .put("contents", c.put(turn("user", said.take(300)))).put("generationConfig", JSONObject().put("maxOutputTokens", 400))
        }

        /** 대답의 글만 모아 읽기 좋게 다듬음. 길면 문장 끝에서 자름 */
        internal fun answer(json: String): String {
            val parts = runCatching { JSONObject(json).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts") }.getOrNull() ?: return ""
            val t = (0 until parts.length()).map { parts.getJSONObject(it) }.filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }
                .replace(Regex("https?://\\S+"), "").replace(Regex("[*_#`>|~\\[\\]{}]"), "").replace(Regex("[\\p{So}\\p{Cs}\\uFE0F\\u200D]"), "").replace(Regex("\\s+"), " ").trim()
            if (t.length <= LONG) return t
            val end = Regex("[.!?](?= |$)").findAll(t.take(LONG)).lastOrNull()?.range?.last
            return if (end != null) t.take(end + 1) else t.take(LONG).substringBeforeLast(' ')
        }

        /** 오류의 종류만 남김. 구글이 보낸 긴 글에는 계정 번호가 섞일 수 있어 기록하지 않음 */
        private fun reason(json: String) = runCatching { JSONObject(json).getJSONObject("error").optString("status") }.getOrDefault("").take(40)

        private fun send(model: String, key: String, body: String): Pair<Int, String> {
            val h = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
            try {
                h.connectTimeout = 5000; h.readTimeout = 12_000; h.requestMethod = "POST"; h.doOutput = true; h.instanceFollowRedirects = false
                h.setRequestProperty("Content-Type", "application/json"); h.setRequestProperty("x-goog-api-key", key)
                h.outputStream.use { it.write(body.toByteArray()) }
                val code = h.responseCode
                return code to ((if (code in 200..299) h.inputStream else h.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
            } finally { h.disconnect() }
        }
    }
}
