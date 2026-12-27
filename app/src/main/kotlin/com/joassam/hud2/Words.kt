package com.joassam.hud2

/** 알아들은 글자를 명령으로 바꿈. 안드로이드 기능을 쓰지 않아 컴퓨터에서 그대로 시험할 수 있음 */
sealed interface Cmd {
    data class Go(val place: String) : Cmd
    data class Pick(val n: Int) : Cmd
    data object StopGuide : Cmd
    data object Cancel : Cmd
    data object Louder : Cmd
    data object Quieter : Cmd
}

object Words {
    private val CALL = Regex("^(하이|하의|헤이|아이|카이|차이|파이|하|이)(좋아|조아|좋와|조와|초아|조화|즈와)")
    private val SURE = Regex("^(하이|하의|헤이|카이)")
    private val GO = Regex("(으로|로|에)?(안내해줘|안내해|안내|가줘|가자|갈래|가|하자|과자|찾아줘|찾아)(요)?$")
    private val STOP = Regex("^(길)?안내(종료|끝|그만|꺼|취소|중지)(해|해줘|줘)?$|^(그만|종료)(해|해줘)?$")
    private val CANCEL = Regex("^(취소|아니|아니야|됐어|닫아)(해|해줘|요)?$")
    private val NUM = listOf(
        Regex("^(1|일|첫)(번|번째|째)?(으로|로)?(가자|가|선택)?$"),
        Regex("^(2|이|두)(번|번째|째)?(으로|로)?(가자|가|선택)?$"),
        Regex("^(3|삼|세)(번|번째|째)?(으로|로)?(가자|가|선택)?$"),
        Regex("^(4|사|네)(번|번째|째)?(으로|로)?(가자|가|선택)?$")
    )

    fun flat(s: String) = s.replace(Regex("[^가-힣0-9A-Za-z]"), "")

    /** null = 부른 게 아님, "" = 부르기만 함, 그 밖 = 이어서 한 말 */
    fun afterCall(raw: String): String? {
        val t = flat(raw)
        val m = CALL.find(t) ?: return null
        val rest = t.substring(m.range.last + 1).trimStart('아')
        if (rest.isEmpty()) return ""
        // 이어진 말이 명령일 때만 받아들임 → "사이 좋아 보여", "이 조화 예쁘다"에 반응하지 않음
        if (command(rest, strict = true) != null) return restSpaced(raw, rest)
        return if (SURE.containsMatchIn(t) && rest.length >= 2 && !rest.endsWith("요") && !rest.endsWith("다") && !rest.startsWith("보")) "" else null
    }

    /** 띄어쓰기를 살려서 돌려줌 (장소 검색은 띄어쓰기가 있으면 더 잘 됨) */
    private fun restSpaced(raw: String, rest: String): String {
        var left = rest.length
        var i = raw.length
        while (i > 0 && left > 0) {
            i--
            if (flat(raw[i].toString()).isNotEmpty()) left--
        }
        return raw.substring(i).trim()
    }

    /** strict: 명령이 확실할 때만. 아니면 부른 뒤의 대답이므로 남은 말을 장소 이름으로 봄 */
    fun command(raw: String, strict: Boolean = false): Cmd? {
        val t = flat(raw)
        if (t.isEmpty()) return null
        if (STOP.matches(t)) return Cmd.StopGuide
        if (CANCEL.matches(t)) return Cmd.Cancel
        if (Regex("^(소리|볼륨)(좀)?(크게|키워|올려)(해|해줘|줘)?$").matches(t)) return Cmd.Louder
        if (Regex("^(소리|볼륨)(좀)?(작게|줄여|내려)(해|해줘|줘)?$").matches(t)) return Cmd.Quieter
        val m = GO.find(t)
        if (m != null && m.range.first >= 1) {
            val n = m.range.first
            var seen = 0
            var i = 0
            while (i < raw.length && seen < n) { if (flat(raw[i].toString()).isNotEmpty()) seen++; i++ }
            return Cmd.Go(raw.substring(0, i).trim().trimEnd(',', '.'))
        }
        return if (!strict && t.length >= 2) Cmd.Go(raw.trim().trimEnd(',', '.')) else null
    }

    fun pick(raw: String): Int? {
        val t = flat(raw)
        val i = NUM.indexOfFirst { it.matches(t) }
        return if (i >= 0) i + 1 else null
    }

    private fun jamo(s: String): String {
        val b = StringBuilder()
        for (c in flat(s).lowercase()) {
            if (c in '가'..'힣') {
                val x = c - '가'
                b.append('ㄱ' + 100 + x / 588).append('ㄱ' + 200 + x % 588 / 28)
                if (x % 28 > 0) b.append('ㄱ' + 300 + x % 28)
            } else b.append(c)
        }
        return b.toString()
    }

    /** 0(전혀 다름) ~ 1(같음). 자음·모음 단위로 견줘서 "복명동"과 "봉명동"을 가깝게 봄 */
    fun similar(a: String, b: String): Double {
        val x = jamo(a); val y = jamo(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        var p = IntArray(y.length + 1) { it }
        for (i in x.indices) {
            val q = IntArray(y.length + 1); q[0] = i + 1
            for (j in y.indices) q[j + 1] = minOf(p[j + 1] + 1, q[j] + 1, p[j] + if (x[i] == y[j]) 0 else 1)
            p = q
        }
        return 1.0 - p[y.length].toDouble() / maxOf(x.length, y.length)
    }
}
