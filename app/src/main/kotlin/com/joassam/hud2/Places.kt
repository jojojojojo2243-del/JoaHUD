package com.joassam.hud2

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Place(val name: String, val address: String, val lat: Double, val lon: Double, val meters: Int)

class PlaceError(message: String) : Exception(message)

/** 카카오 장소 검색. 밖으로 나가는 것: 찾는 말과 지금 위치 (카카오로만). 결과는 저장하지 않음 */
class Places(private val key: String, private val get: (String) -> Pair<Int, String> = { u -> http(u, key) }) {

    /** 말을 조금 잘못 알아들었어도 찾도록, 소리가 비슷한 가게 이름과 낱말을 뺀 말로도 찾아 비슷한 순서로 돌려줌 */
    fun find(q: String, lat: Double?, lon: Double?): List<Place> {
        val tries = Names.tries(q)
        val out = LinkedHashMap<String, Place>()
        fun add(l: List<Place>) = l.forEach { out.putIfAbsent(it.name + it.address, it) }
        for ((i, t) in tries.withIndex()) {
            if (i > 0 && out.values.any { score(tries[0].first, it) >= 0.9 }) break // 들은 그대로 잘 찾았으면 그만
            add(keyword(t.first, lat, lon))
        }
        if (out.isEmpty()) add(address(q))
        if (out.isEmpty()) {
            val w = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
            // "나 성점"처럼 엉뚱한 데를 띄어 적은 것
            if (w.size > 1) add(keyword(w.joinToString(""), lat, lon))
            if (out.isEmpty() && w.size > 1) for (i in w.indices) add(keyword(w.filterIndexed { j, _ -> j != i }.joinToString(" "), lat, lon))
        }
        return rank(q, out.values.toList())
    }

    private fun keyword(q: String, lat: Double?, lon: Double?): List<Place> {
        // 가까운 곳부터 보고, 없으면 전국
        if (lat != null && lon != null) {
            val near = parse(call("keyword", "query=${enc(q)}&size=10&x=$lon&y=$lat&radius=20000"))
            if (near.isNotEmpty()) return near + parse(call("keyword", "query=${enc(q)}&size=5"))
        }
        return parse(call("keyword", "query=${enc(q)}&size=10"))
    }

    fun address(q: String): List<Place> = parse(call("address", "query=${enc(q)}&size=5"))

    private fun call(kind: String, params: String): String {
        val (code, body) = get("https://dapi.kakao.com/v2/local/search/$kind.json?$params")
        if (code == 200) return body
        val msg = runCatching { JSONObject(body).optString("message") }.getOrDefault("")
        throw PlaceError(when (code) {
            400 -> "카카오가 그 말로는 찾지 못했습니다 (오류 400)"
            401 -> "카카오 REST API 키가 맞지 않습니다 (오류 401)"
            403 -> "카카오맵 사용 설정이 꺼져 있거나 권한이 없습니다 (오류 403)"
            429 -> "오늘 쓸 수 있는 검색 횟수를 다 썼습니다 (오류 429)"
            else -> "카카오 검색 오류 $code"
        } + if (msg.isNotEmpty()) "\n원문: $msg" else "")
    }

    private fun parse(body: String): List<Place> {
        val a = JSONObject(body).getJSONArray("documents")
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val adr = o.optString("road_address_name").ifEmpty { o.optString("address_name") }
            Place(o.optString("place_name").ifEmpty { adr }, adr, o.getString("y").toDouble(), o.getString("x").toDouble(),
                o.optString("distance").toIntOrNull() ?: -1)
        }
    }

    companion object {
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        fun score(q: String, p: Place): Double {
            val place = Words.similar(q, p.name)
            // "유성구 봉명동 우체국"처럼 동네를 붙여 말한 경우: 주소에 있는 낱말은 맞은 것으로 봄
            val w = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val parts = p.address.split(" ") + p.name.split(" ") + p.name
            val words = if (w.isEmpty()) 0.0 else w.sumOf { x -> parts.maxOf { Words.similar(x, it) } } / w.size
            return maxOf(place, words * 0.95)
        }

        fun rank(q: String, l: List<Place>): List<Place> =
            Names.tries(q).let { t -> l.sortedWith(compareByDescending<Place> { p -> Math.round(t.maxOf { score(it.first, p) * (0.5 + it.second / 2) } * 20) }.thenBy { if (it.meters < 0) Int.MAX_VALUE else it.meters }).take(9) }

        /** 바로 떠나도 될 만큼 확실한가: 이름이 똑같은 곳이 하나뿐 */
        fun sure(q: String, l: List<Place>): Place? =
            l.filter { Words.flat(it.name) == Words.flat(Names.tries(q)[0].first) }.singleOrNull()

        private fun http(u: String, key: String): Pair<Int, String> {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 6000
            c.setRequestProperty("Authorization", "KakaoAK $key")
            try {
                val code = c.responseCode
                val s = if (code == 200) c.inputStream else c.errorStream
                return code to (s?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "")
            } finally { c.disconnect() }
        }
    }
}
