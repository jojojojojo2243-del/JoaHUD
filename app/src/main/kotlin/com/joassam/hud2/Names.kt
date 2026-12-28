package com.joassam.hud2

/**
 * 자주 가는 가게 이름 바로잡기. 음성 엔진은 "CGV"를 "시집브이", "시집에"처럼 소리 나는 대로 적어서
 * 지도에서 찾을 수 없음. 소리가 비슷하면 진짜 이름으로도 함께 찾음 (고르는 것은 사람이 함)
 */
object Names {
    private val LIST: List<Pair<String, List<String>>> = """
        CGV=씨지브이,시지부이|GS25=지에스이십오,지에스25,지에스2십오,지에스2십5|GS칼텍스=지에스칼텍스|GS더프레시=지에스더프레시|CU=씨유|KTX=케이티엑스|SRT=에스알티
        NC백화점=엔씨백화점|LG베스트샵=엘지베스트샵|SK주유소=에스케이주유소|S-OIL=에스오일|KFC=케이에프씨|KT=케이티|KB국민은행=케이비국민은행|NH농협은행=엔에이치농협은행|IBK기업은행=아이비케이기업은행
        AK플라자=에이케이플라자|DDP=디디피|JTBC=제이티비씨|KBS=케이비에스|MBC=엠비씨|SBS=에스비에스|IC=아이씨|JC=제이씨|TG=티지|LH=엘에이치
        이마트|이마트24=이마트이십사,이마트24|이마트 트레이더스=이마트트레이더스|코스트코|홈플러스|롯데마트|롯데백화점|롯데아울렛|롯데시네마|메가박스|신세계백화점|현대백화점|현대아울렛|하이마트|다이소|올리브영
        스타벅스|투썸플레이스|이디야커피|메가커피|컴포즈커피|빽다방|파리바게뜨=파리바게트|뚜레쥬르=뚜레주르|던킨도너츠|배스킨라빈스=베스킨라빈스
        맥도날드|롯데리아|버거킹|맘스터치|써브웨이=서브웨이|아웃백|빕스|애슐리|이케아|세븐일레븐|미니스톱|충남대병원|세종시청|정부세종청사|국립세종수목원
    """.trim().split(Regex("[|\n]")).map { it.trim() }.filter { it.isNotEmpty() }.map { x ->
        x.substringBefore('=') to x.substringAfter('=').split(',').map { it.trim() }
    }
    private val SOUNDS = LIST.map { (n, l) -> n to l.map { it.length to sound(it) } }

    /** 소리만 남김: 된소리·거센소리·받침 자리·소리 없는 ㅇ을 구별하지 않고, 비슷한 모음을 합침 */
    internal fun sound(s: String): String = buildString {
        for (c in Words.flat(s).lowercase()) {
            if (c !in '가'..'힣') { append(c); continue }
            val x = c - '가'
            append("ㄱㄱㄴㄷㄷㄹㅁㅂㅂㅅㅅ-ㅈㅈㅊㅋㅌㅍㅎ"[x / 588])
            append("ㅏㅔㅑㅖㅓㅔㅕㅖㅗㅘㅙㅙㅛㅜㅝㅙㅟㅠㅡㅣㅣ"[x % 588 / 28])
            if (x % 28 > 0) append("ㄱㄱㄱㄴㄴㄴㄷㄹㄹㄹㄹㄹㄹㄹㄹㅁㅂㅂㅅㅅㅇㅈㅊㅋㅌㅍㅎ"[x % 28 - 1])
        }
    }.replace("-", "")

    private fun near(a: String, b: String): Double {
        var p = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val q = IntArray(b.length + 1); q[0] = i + 1
            for (j in b.indices) q[j + 1] = minOf(p[j + 1] + 1, q[j] + 1, p[j] + if (a[i] == b[j]) 0 else 1)
            p = q
        }
        return 1.0 - p[b.length].toDouble() / maxOf(a.length, b.length, 1)
    }

    /** 찾아볼 말과 확실한 정도(1 = 소리가 똑같음). 첫째가 가장 믿을 만한 말 */
    fun tries(said: String): List<Pair<String, Double>> {
        val t = Words.flat(said)
        val hit = ArrayList<Pair<String, Double>>()
        for ((name, forms) in SOUNDS) {
            if (t.contains(Words.flat(name), ignoreCase = true)) return listOf(said to 1.0) // 이미 바르게 적힘
            var best = 0.0; var from = 0; var to = 0
            for ((len, snd) in forms) for (n in maxOf(1, len - 2)..len + 1) for (i in 0..t.length - n) {
                val v = near(sound(t.substring(i, i + n)), snd)
                if (v > best + 1e-9 || v == best && v > 0 && n > to - from) { best = v; from = i; to = i + n }
            }
            // 짧은 이름("CU")은 소리가 꼭 같을 때만, 그것도 낱말 하나일 때만
            val short = forms.minOf { it.second.length } < 5
            val word = said.split(Regex("\\s+")).any { Words.flat(it) == t.substring(from, to) }
            if (best >= (if (short) 0.999 else 0.7) && (!short || word))
                hit += listOf(t.substring(0, from), name, t.substring(to)).filter { it.isNotEmpty() }.joinToString(" ") to best
        }
        hit.sortByDescending { it.second }
        if (hit.isNotEmpty() && hit[0].second >= 0.999) return listOf(hit[0])
        return listOf(said to 1.0) + hit.take(2)
    }
}
