package com.joassam.hud2

/** 알아들은 글자를 명령으로 바꿈. 안드로이드 기능을 쓰지 않아 컴퓨터에서 그대로 시험할 수 있음 */
sealed interface Cmd {
    data class Go(val place: String) : Cmd
    data object StopGuide : Cmd
    data object Cancel : Cmd
    data object Louder : Cmd
    data object Quieter : Cmd
    data object Loudest : Cmd
    data object Bigger : Cmd
    data object Smaller : Cmd
    data object Biggest : Cmd
    data object NormalSize : Cmd
    data object Brighter : Cmd
    data object Darker : Cmd
    data object Brightest : Cmd
    data object Flip : Cmd
    data object AllOff : Cmd
    data object Left : Cmd
    data object Help : Cmd
    /** 목적지를 다시 말하기 */
    data object Again : Cmd
    /** 목록을 다시 읽어 주기 */
    data object Reread : Cmd
    /** 목록의 다음 세 곳 */
    data object More : Cmd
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
        Regex("^(3|삼|세)(번|번째|째)?(으로|로)?(가자|가|선택)?$")
    )
    private val YES = Regex("^(네|예|응|어|그래|맞아|맞습니다|좋아|꺼|끄자|가자)(요|줘)?$")

    /** 운전 중 조작. 말 전체가 꼭 맞을 때만 받아들여서 장소 이름과 헷갈리지 않게 함 */
    private val CONTROL: List<Pair<Regex, Cmd>> = run {
        val soft = "(를|을|좀|더|조금|아주|많이)*"; val end = "(해|해줘|줘|봐|해봐|주세요|해주세요|줄래|요)?$"
        val top = "(최대|최고|제일|가장|끝까지)(로|크게|밝게|높게|큰걸로|밝은걸로)?(키워|올려|높여)?"
        val sound = "^(안내|음성|말)?(소리|볼륨|음량|음성|목소리)(크기)?$soft"; val size = "^(화면)?(글씨|글자)(크기)?$soft"
        listOf(
            "$sound$top$end" to Cmd.Loudest, "$sound(크게|키워|올려|높여)$end" to Cmd.Louder, "$sound(작게|줄여|내려|낮춰)$end" to Cmd.Quieter,
            "$size$top$end" to Cmd.Biggest, "$size(크게|키워|올려|높여)$end" to Cmd.Bigger, "$size(작게|줄여|내려|낮춰)$end" to Cmd.Smaller,
            "$size(보통|원래대로|처음대로)(으로|로)?$end" to Cmd.NormalSize,
            "^(화면)?(밝기)$soft$top$end" to Cmd.Brightest, "^화면$soft(최대|제일|가장)(밝게|밝기로|밝기)$end" to Cmd.Brightest,
            "^(화면)?(밝기)$soft(밝게|크게|키워|올려|높여)$end" to Cmd.Brighter, "^(화면)?${soft}밝게$end" to Cmd.Brighter,
            "^(화면)?(밝기)$soft(어둡게|작게|줄여|내려|낮춰)$end" to Cmd.Darker, "^(화면)?${soft}어둡게$end" to Cmd.Darker,
            "^(화면|글씨)?(좌우)?$soft(반전|뒤집어|뒤집기)$end" to Cmd.Flip,
            "^(모두|전부|다|화면|앱|조아)(을|를)?(꺼|끄기|종료|닫아)$end" to Cmd.AllOff,
            "^(얼마나|몇분|몇분이나|몇키로|몇킬로|언제)(더)?(남았어|남았지|남았니|걸려|가야돼|가야해|도착해)$end" to Cmd.Left,
            "^(남은|도착)(거리|시간)(이|은)?(얼마야|얼마나돼|몇분이야|알려)?$end" to Cmd.Left,
            "^(도움말|명령어|사용법|뭐라고말해|뭐라고해|뭐라고하면돼)(알려)?$end" to Cmd.Help,
            "^다시(한번)?(읽어|말해|들려)$end" to Cmd.Reread,
            "^(아니)?(다시|다시할게|다시말할게)$" to Cmd.Again,
            "^(다음|다음거|다른거|다른곳|더보여|다음보여|없어|여기없어)$end" to Cmd.More
        ).map { Regex(it.first) to it.second }
    }

    fun flat(s: String) = s.replace(Regex("[^가-힣0-9A-Za-z]"), "")

    /** null = 부른 게 아님, "" = 부르기만 함, 그 밖 = 이어서 한 말 */
    fun afterCall(raw: String): String? {
        val t = flat(raw)
        val m = CALL.find(t) ?: return null
        val rest = t.substring(m.range.last + 1)
        if (rest.all { it == '아' }) return "" // "조아아"처럼 끌어 부름. "아주대병원"의 "아"는 떼지 않음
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
        CONTROL.firstOrNull { it.first.matches(t) }?.let { return it.second }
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

    fun yes(raw: String) = YES.matches(flat(raw))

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
