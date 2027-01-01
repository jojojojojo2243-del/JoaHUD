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
    /** 글씨 색. HudView.COLORS의 자리, -1 = 다음 색 */
    data class Color(val n: Int) : Cmd
    data object AllOff : Cmd
    data object Left : Cmd
    data object Help : Cmd
    /** 앱이 스스로 답하는 물음 */
    data class Tell(val q: Ask) : Cmd
    /** 자유 대화. 빈 말 = "대화하자" */
    data class Talk(val said: String) : Cmd
    data object MapOn : Cmd
    data object MapOff : Cmd
    /** "지도"만 들림: 꺼져 있으면 켜고, 켜져 있으면 끔 */
    data object MapFlip : Cmd
    data object MapNear : Cmd
    data object MapFar : Cmd
    /** 자주 가는 곳 등록. where: ""(물어봄), HERE, GOAL, 또는 찾을 곳. name: 부를 이름("" = 물어봄) */
    data class Save(val where: String, val name: String = "") : Cmd
    /** 가는 길에 들를 곳 */
    data class Via(val place: String) : Cmd
    /** 길 종류 바꾸기 */
    data class Road(val kind: Kind) : Cmd
    /** "가자"만 들림: 어디인지 다시 물어야 함 */
    data object Where : Cmd
    /** 목적지를 다시 말하기 */
    data object Again : Cmd
    /** 목록을 다시 읽어 주기 */
    data object Reread : Cmd
    /** 목록의 다음 세 곳 */
    data object More : Cmd
}

/** 길 종류. 시동을 걸 때마다 추천 길로 시작함 */
enum class Kind(val say: String) { BEST("추천 길"), FAST("빠른 길"), SHORT("짧은 길"), FREE("무료 도로"), HIGHWAY("고속도로 먼저") }

object Words {
    private const val JOA = "(좋아|조아|좋와|조와|초아|조화|즈와|즈아|저아|주아|죠아)"
    private val CALL = Regex("^(하이|하의|헤이|화이|아이|카이|차이|파이|하|이)$JOA")
    private val SURE = Regex("^(하이|하의|헤이|화이|카이)")
    /** 실제 차에서 "하이 조아"가 "아 좋아", "は 좋아", "あ 좋아は"로 적혔음. 그 말만 했을 때 부른 것으로 봄 */
    private val ALONE = Regex("^((하이|하의|헤이|화이|아이|카이|차이|파이|하|이|아|애|헤)$JOA[아하]*)+$|^(하이|하의|헤이|화이|카이)(좋|조|초|즈|좋아요|조아야|좋아야|조아요)$")
    private val WEAK = Regex("^[아애]$JOA")
    /** "하이"가 잘려 "좋아"만 적힌 것 (시험에서 부름의 30%). 부름을 놓치지 않는 쪽을 골라 대답하되, 말이 없으면 조용히 그만둠 */
    private val UNSURE = Regex("^[아애]?$JOA[아하]*$")
    /** 이어서 두 번 들릴 때만 부른 것으로 봄 */
    private val HALF = Regex("^(하이|하의|헤이)$|^$JOA[야요]$|^(하이|하의|헤이)(아|야)$")
    private val INSIDE = Regex("(하이|하의|헤이|화이|카이)\\s*$JOA")
    private val KANA = mapOf('は' to "하", 'ハ' to "하", 'い' to "이", 'イ' to "이", 'あ' to "아", 'ア' to "아", 'え' to "에", 'エ' to "에", 'へ' to "헤", 'ヘ' to "헤")
    private val VERB = Regex("^(그럼|이제|빨리|자)?(으로|로)?(가자고|가자|가줘|가|갈래|출발|출발해|안내|안내해|안내해줘|찾아줘|찾아)(요)?$")
    private val WRONG = Regex("^(아니|아냐|아니야|아니요)*(거기|그거|그게|여기|이거|그곳|그쪽|거기가)?(말고|아니고|아니라|아니야|아닌데)(요)?")
    private val NO = Regex("^(아니|아냐|아니야|아니요|아니아니)$")
    private val GO = Regex("(으로|로|에)?(안내해줘|안내해|안내|가줘|가자고|가자|갈래|가|하자|과자|찾아줘|찾아)(요)?$")
    private val STOP = Regex("^(길)?안내(종료|끝|그만|꺼|취소|중지)(해|해줘|줘)?$|^(그만|종료)(해|해줘)?$|^(안내종|안종|안내?종(료|류|로)|안내(종류|종로))(해|해줘)?$") // 뒤쪽은 엔진이 "안내 종료"를 줄여 적은 것 (calls2.tsv)
    private val CANCEL = Regex("^(취소|아니|아니야|됐어|닫아)(해|해줘|요)?$")
    private val NUM = listOf(
        Regex("^(1|일|첫)(번|번째|째)?(으로|로)?(가자|가|선택)?$"),
        Regex("^(2|이|두)(번|번째|째)?(으로|로)?(가자|가|선택)?$"),
        Regex("^(3|삼|세)(번|번째|째)?(으로|로)?(가자|가|선택)?$")
    )
    private val YES = Regex("^(아|어|음)?(네|예|응|어|그래|맞아|맞습니다|좋아|꺼|끄자|가자)(요|줘)?$")

    /** 운전 중 조작. 말 전체가 꼭 맞을 때만 받아들여서 장소 이름과 헷갈리지 않게 함 */
    private val CONTROL: List<Pair<Regex, Cmd>> = run {
        val soft = "(를|을|좀|더|조금|아주|많이)*"; val end = "(해|해줘|줘|봐|해봐|주세요|해주세요|줄래|요)?$"
        val top = "(최대|최고|제일|가장|끝까지)(로|크게|밝게|높게|큰걸로|밝은걸로)?(키워|올려|높여)?"
        val sound = "^(안내|음성|말)?(소리|볼륨|음량|음성|목소리)(크기)?$soft"; val size = "^(화면)?(글씨|글자)(크기)?$soft"
        val map = "(지금|지지?도|지도도|지지?독|집도|지득|지도지도|치도|시도|식도|지드|독|도|또)"
        val ink = "^(화면)?((글씨|글자)(색|색깔|색상)?|(색|색깔|색상))$soft"; val to = "(으로|로)?(바꿔|변경|해)?$end"
        val road = "(으로|로)?(가자|가|가줘|갈래|안내|안내해|안내해줘|바꿔|바꿔줘|찾아줘|변경|변경해|해|해줘)?(요)?$"
        listOf(
            "$sound$top$end" to Cmd.Loudest, "$sound(크게|키워|올려|높여)$end" to Cmd.Louder, "$sound(작게|줄여|내려|낮춰)$end" to Cmd.Quieter,
            "$size$top$end" to Cmd.Biggest, "$size(크게|키워|올려|높여)$end" to Cmd.Bigger, "$size(작게|줄여|내려|낮춰)$end" to Cmd.Smaller,
            "$size(보통|원래대로|처음대로)(으로|로)?$end" to Cmd.NormalSize,
            "^(화면)?(밝기)$soft$top$end" to Cmd.Brightest, "^화면$soft(최대|제일|가장)(밝게|밝기로|밝기)$end" to Cmd.Brightest,
            "^(화면)?(밝기)$soft(밝게|크게|키워|올려|높여)$end" to Cmd.Brighter, "^(화면)?${soft}밝게$end" to Cmd.Brighter,
            "^(화면)?(밝기)$soft(어둡게|작게|줄여|내려|낮춰)$end" to Cmd.Darker, "^(화면)?${soft}어둡게$end" to Cmd.Darker,
            "^(화면)?(글씨|글자)?(색|색깔|색상)$soft(바꿔|변경|다른색으로|다른색)$end" to Cmd.Color(-1),
            "$ink(초록|초록색|녹색)$to" to Cmd.Color(0), "$ink(노랑|노란색|노랑색|노란)$to" to Cmd.Color(1),
            "$ink(하늘|하늘색|파란색|파랑|파랑색)$to" to Cmd.Color(2), "$ink(하양|하얀색|하양색|흰색|하얀)$to" to Cmd.Color(3),
            "^(화면|글씨)?(좌우)?$soft(반전|뒤집어|뒤집기)$end" to Cmd.Flip,
            "^(모두|전부|다|화면|앱|조아)(을|를)?(꺼|끄기|종료|닫아)$end" to Cmd.AllOff,
            "^(얼마|얼마나)(남|남았|남았어|남아|았어|나았어)$" to Cmd.Left, "^(얼마나|몇분|몇분이나|몇키로|몇킬로|언제)(더)?(남았어|남았지|남았니|걸려|가야돼|가야해|도착해)$end" to Cmd.Left,
            "^(남은|도착)(거리|시간)(이|은)?(얼마야|얼마나돼|몇분이야|알려)?$end" to Cmd.Left,
            "^(도움말|명령어|사용법|뭐라고말해|뭐라고해|뭐라고하면돼)(알려)?$end" to Cmd.Help,
            // 엔진이 "지도"를 "지독", "집도", "지지도", "도"로도 적음 (maps.tsv)
            "^${map}?(좀|를|한번)*(보여|띄워|띄|띄웠|뛰어|피워)(줘|죠|져|주|조)(요|오)?$" to Cmd.MapOn, "^${map}(좀|를)*(켜|켜줘|켜죠|켜져|켜봐|교줘|표줘|보자|볼래|봐|화면|화면켜|화면보여줘|보여|띄워)(요)?$" to Cmd.MapOn,
            "^${map}(좀|를)*(꺼|거|커)(워)?(줘|죠|져)?(요)?$" to Cmd.MapOff, "^${map}(좀|를)*(닫아|다아|다다|숨겨|없애|그만|그만봐|그어줘|치워)(줘)?$" to Cmd.MapOff,
            "^${map}(좀|를|더)*(크게|크게게|가까이|확대|키워)$end" to Cmd.MapNear, "^${map}(좀|를|더)*(작게|멀리|축소|줄여|넓게|찾기게)$end" to Cmd.MapFar,
            "^지도$" to Cmd.MapFlip,
            "^(무료|무료도로|무료길|무료도로길|공짜길|국도|(톨비|돌비|털비|통행료|요금|톨게이트)(가)?(없는|엄는|엄|안내는|안나오는)(길|도로|데|곳))$road" to Cmd.Road(Kind.FREE),
            "^(고속도로|고속도로길)$road" to Cmd.Road(Kind.HIGHWAY), "^(제일|가장|더)?(빠른)(길|도로|데)$road" to Cmd.Road(Kind.FAST),
            "^(제일|가장|더)?(짧은|가까운)(길|도로)$road" to Cmd.Road(Kind.SHORT), "^(추천|원래|보통|처음)(길|도로)$road" to Cmd.Road(Kind.BEST),
            "^다시(한번)?(읽어|말해|들려)$end" to Cmd.Reread,
            "^(아니)?(다시|다시할게|다시말할게)$" to Cmd.Again,
            "^(다음|다음거|다른거|다른곳|더보여|다음보여|없어|여기없어)$end" to Cmd.More
        ).map { Regex(it.first) to it.second }
    }

    /** 엔진이 가끔 일본 글자로 적는 것을 소리대로 한글로 바꿈 */
    fun plain(s: String) = buildString { for (c in s) append(KANA[c] ?: c) }

    const val HERE = "여기"; const val GOAL = "목적지"
    private const val KEEP = "(저장|등록|추가)(해|해줘|할게|할래|하자|해주세요|해놔|해둬|해줄래|하기)?(요)?$"
    private const val SPOT = "(여기|이곳|현재위치|지금위치|지금있는곳|이자리|지금여기)"
    private val SAVE_HERE = Regex("^$SPOT(를|을|도)?$KEEP"); private val SAVE_NAMED = Regex("^$SPOT(를|을|은|는)?(이름)?(.+?)(이라고|라고|으로|로)$KEEP")
    private val SAVE_GOAL = Regex("^(지금)?(목적지|가는곳|도착지)(를|을)?$KEEP")
    private val SAVE_ASK = Regex("^((자주가는곳|자주가는데|즐겨찾기|장소|주소)(를|을|에|으로|로)?)?$KEEP")
    private val SAVE_PLACE = Regex("(를|을)?(자주가는곳|자주가는데|즐겨찾기)?(에|으로|로)?((저장|등록|추가)(해|해줘|할게|할래|하자|해주세요|해놔|해둬|해줄래)(요)?|저장)$")
    /** 엔진이 끝의 "해"를 "에", "애"로, "해 줘"를 "해죠"로 자주 적음 (합성 목소리로 잼). 명령 끝에서만 바로잡음 */
    private val TAIL = Regex("(저장|등록|추가)(장|상)?(해|에|애|헤|혜|이|하이)+(줘|죠|주|조)?(요)?$")
    private val TAIL2 = Regex("(안내|종료|취소|출발|변경|반전)(에|애|헤|혜)(줘|죠|주|조)?(요)?$|(해)(죠|주|조)(요)?$")
    private fun tail(t: String): String {
        TAIL.find(t)?.let { return t.substring(0, it.range.first) + it.groupValues[1] + (if (it.groupValues[4].isEmpty()) "해" else "해줘") }
        val m = TAIL2.find(t) ?: return t
        return t.substring(0, m.range.first) + if (m.groupValues[5].isNotEmpty()) "해줘" else m.groupValues[1] + if (m.groupValues[3].isEmpty()) "해" else "해줘"
    }
    private val GOALS = setOf("목적", "적지", "묵지", "묵적지", "복지", "쪽지", "폭적", "목", "묵", "북", "꼭", "목적짓지", "목적짓", "목지", "녹지", "먹지", "먹", "목적지지")
    /** "목적지"가 조금 다르게 적힌 것 */
    fun goal(raw: String): Boolean { val t = flat(raw).removePrefix("지금").removeSuffix("를").removeSuffix("을"); return t in GOALS || t.length in 3..5 && similar(t, GOAL) >= 0.7 }
    private val NEAR_SAVE = listOf("저장해", "저장해줘", "등록해", "등록해줘")
    /** 앞말이 "여기"나 "목적지"로 분명하면 뒷말이 "정해줘", "저자제"처럼 적혀도 저장으로 봄. 이름을 되읽고 확인받으므로 잘못 저장되지는 않음 */
    private fun nearSave(t: String): Cmd? {
        val m = Regex("^(지금)?(목적지|여기|이곳)(를|을)?(.{2,6})$").find(t) ?: return null
        if (NEAR_SAVE.none { similar(m.groupValues[4], it) >= 0.62 }) return null
        return Cmd.Save(if (m.groupValues[2] == "목적지") GOAL else HERE)
    }
    private fun save(raw: String, t: String): Cmd? = when {
        SAVE_HERE.matches(t) -> Cmd.Save(HERE)
        SAVE_GOAL.matches(t) -> Cmd.Save(GOAL)
        SAVE_ASK.matches(t) -> Cmd.Save("")
        SAVE_NAMED.matches(t) -> Cmd.Save(HERE, SAVE_NAMED.find(t)!!.groupValues[4])
        else -> SAVE_PLACE.find(t)?.takeIf { it.range.first >= 2 }?.let { val h = head(raw, it.range.first); Cmd.Save(if (goal(h)) GOAL else h) }
            ?: nearSave(t)
    }
    /** "주유소 들렀다 가자", "휴게소 들러서", "대전역 거쳐서 가" */
    private val VIA = Regex("(에|를|을|좀|도|한번)*(들렀다가|들렀다|들렸다가|들렸다|들려다|들러|들려|들러서|들려서|들르자|들리자|들었다가|둘러서|둘렀다가|거쳐|거쳐서|거쳐쳐서|거초서|경유|경유해|경유해서)(갈래|가자|가줘|가|갈게|안내해줘|안내해|줘)?(요)?$")
    fun here(raw: String) = Regex("^$SPOT(로|요|야|를|을)?$").matches(flat(raw))

    /** 흔히 쓰는 이름이 조금 다르게 적힌 것("저갓집", "처 같집")을 바로잡음. 되읽고 확인받으므로 틀리면 고칠 수 있음 */
    private val NAMES = listOf("처갓집", "우리 집", "사무실", "우리 가게", "작업장", "어머니 집", "부모님 집", "할머니 집")
    fun commonName(n: String): String = NAMES.maxByOrNull { similar(it, n) }!!.takeIf { flat(n).length in 3..5 && similar(it, n) >= 0.75 } ?: n

    /** 부를 이름만 남김: "처갓집으로 해 줘" → "처갓집". "종로"의 "로"는 떼지 않음 */
    fun callName(raw: String): String {
        val t = flat(raw)
        val m = Regex("((이라고|라고)(해|해줘|불러|불러줘|저장해|저장해줘|할게)?|(으로|로)?(해줘|저장해|저장해줘|등록해|등록해줘|할게|하자)|으로|이요|이야)(요)?$").find(tail(t))
        return (if (m != null && m.range.first >= 1) head(raw, m.range.first) else raw).replace("=", " ").replace("\n", " ").trim().trimEnd(',', '.', '?').take(30)
    }

    /** 띄어쓰기를 살려 앞의 n글자 */
    private fun head(raw: String, n: Int): String {
        var seen = 0; var i = 0
        while (i < raw.length && seen < n) { if (flat(raw[i].toString()).isNotEmpty()) seen++; i++ }
        return raw.substring(0, i).trim().trimEnd(',', '.')
    }

    fun flat(s: String) = plain(s).replace(Regex("[^가-힣0-9A-Za-z]"), "")

    /** null = 부른 게 아님, "" = 부르기만 함, 그 밖 = 이어서 한 말 */
    fun afterCall(raw: String): String? {
        val t = flat(raw)
        if (ALONE.matches(t) || UNSURE.matches(t)) return ""
        // 부름이 잘리거나 뭉개지고 "지도 보여줘", "지도 꺼"만 또렷이 남는 때가 많음. 잘못 받아도 지도만 켜지고 꺼지므로 받아들임
        MAP.find(t)?.let { return it.groupValues[1] }
        // "아 좋아 …"는 흔한 말이라, 뒤가 명령이어도 바로 하지 않고 되물음
        WEAK.find(t)?.let { return if (command(t.substring(it.range.last + 1), strict = true) != null) "" else null }
        // "하이좋 목적지 저장해"처럼 부름의 끝이 잘려도 뒤가 틀림없는 명령이면 받아들임
        Regex("^(하이|하의|헤이|화이|카이)(좋와|조한|좋|조|즈)").find(t)?.takeIf { CALL.find(t) == null }?.let {
            val r = t.substring(it.range.last + 1)
            return if (r.length >= 3 && command(r, strict = true) != null) restSpaced(raw, r) else null // "하이조 …"
        }
        // "조아"가 통째로 사라진 "하이 대화하자", "하이 버전 몇이야". 장소("하이마트 가자")는 여기서 받지 않음
        Regex("^(하이|하의|헤이|화이)").find(t)?.takeIf { CALL.find(t) == null }?.let {
            val r = t.substring(it.range.last + 1); val c = command(r, strict = true)
            return if (c is Cmd.Tell || c is Cmd.Talk || c == Cmd.Left) restSpaced(raw, r) else null
        }
        val m = CALL.find(t) ?: return null
        val rest = t.substring(m.range.last + 1)
        if (rest.all { it == '아' }) return "" // "조아아"처럼 끌어 부름. "아주대병원"의 "아"는 떼지 않음
        // 이어진 말이 명령일 때만 받아들임 → "사이 좋아 보여", "이 조화 예쁘다"에 반응하지 않음
        if (command(rest, strict = true) != null) return restSpaced(raw, rest)
        if (SURE.containsMatchIn(t) && rest.length >= 4 && Asks.chatty(rest)) return restSpaced(raw, rest)
        return if (SURE.containsMatchIn(t) && rest.length in 2..12 && !Regex("^(이)?(라고|라는|하고|라니)").containsMatchIn(rest) && !rest.endsWith("요") && !rest.endsWith("다") && !rest.startsWith("보")) "" else null
    }

    private val MAP = Regex("^(?:(?:하이|하아이|아이|다이|가이|좋|조|하|아|총아|쇼아)[가-힣]{0,3}?)?(지지?도(?:보여줘|켜줘|띄워줘|꺼|꺼줘|크게|작게))$")

    fun unsure(raw: String) = UNSURE.matches(flat(raw))
    fun half(raw: String) = HALF.matches(flat(raw))

    /** 카카오 안내 소리와 겹친 말에서 부른 부분만 찾음 */
    fun callInside(raw: String): String? = INSIDE.findAll(plain(raw)).lastOrNull()?.let { plain(raw).substring(it.range.first) } ?: raw.takeIf { afterCall(it) != null }

    /** "아니, 거기 말고 …": 틀렸다는 말이면 그 뒤의 말("" = 틀렸다고만 함), 아니면 null */
    fun wrong(raw: String): String? {
        val t = flat(raw)
        if (NO.matches(t)) return ""
        val m = WRONG.find(t) ?: return Regex("^\\s*(?:아니|아냐|아니야|아니요)[\\s,.]+(.{2,})$|^.{2,}\\s말고[\\s,.]+(.{2,})$")
            .find(raw)?.let { it.groupValues[1] + it.groupValues[2] }
        return restSpaced(raw, t.substring(m.range.last + 1))
    }
    fun no(raw: String) = NO.matches(flat(raw))

    /** 들린 말의 앞에서 앱이 방금 한 말(prompt)을 떼어 냄. 조금 다르게 적혀도 뗌 */
    fun withoutEcho(raw: String, prompt: String): String {
        val t = flat(raw); val p = flat(prompt)
        if (t.isEmpty() || p.isEmpty()) return raw
        var row = IntArray(p.length + 1) // prompt 어디서 시작해도 됨
        var best = 0.0; var cut = 0
        for (i in t.indices) {
            val q = IntArray(p.length + 1); q[0] = i + 1
            for (j in p.indices) q[j + 1] = minOf(row[j + 1] + 1, q[j] + 1, row[j] + if (t[i] == p[j]) 0 else 1)
            row = q
            val score = (i + 1) - 2.5 * row.min()
            if (score > best) { best = score; cut = i + 1 }
        }
        return restSpaced(raw, t.substring(cut))
    }

    /** 앱 말이 끝난 직후: 스피커에 남은 끝소리("요", "까요")만 뗌. "요리집"의 "요"는 떼지 않음 */
    fun withoutTail(raw: String, prompt: String): String {
        val t = flat(raw); val p = flat(prompt)
        if (p.endsWith(t)) return ""
        for (n in minOf(6, p.length) downTo 1) {
            val e = p.takeLast(n)
            if (t.startsWith(e) && (n >= 2 || Regex("^\\s*${Regex.escape(e)}[\\s,.?]").containsMatchIn(raw))) return restSpaced(raw, t.substring(n))
        }
        return raw
    }

    /** 띄어쓰기를 살려서 돌려줌 (장소 검색은 띄어쓰기가 있으면 더 잘 됨) */
    private fun restSpaced(raw: String, rest: String): String {
        if (rest.isEmpty()) return ""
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
        val t = tail(flat(raw))
        if (t.isEmpty()) return null
        if (STOP.matches(t)) return Cmd.StopGuide
        if (CANCEL.matches(t)) return Cmd.Cancel
        CONTROL.firstOrNull { it.first.matches(t) }?.let { return it.second }
        save(raw, t)?.let { return it }
        VIA.find(t)?.takeIf { it.range.first >= 2 }?.let { m -> return Cmd.Via(head(raw, m.range.first).replace(Regex("^(가는\\s*길에|가다가|중간에)\\s*"), "").ifEmpty { return Cmd.Where }) }
        Asks.of(raw)?.let { return Cmd.Tell(it) }
        if (Asks.start(raw)) return Cmd.Talk("")
        if (!strict && Asks.chatty(raw)) return Cmd.Talk(raw.trim())
        if (VERB.matches(t)) return if (strict) null else Cmd.Where
        val m = GO.find(t)
        if (m != null && m.range.first >= 1) {
            // 받침 뒤에는 "으로"가 붙으므로(시청으로, 집으로), 받침 바로 뒤의 "로"는 이름의 일부임 (종로, 세종로, 강남로)
            val name = t.substring(0, m.range.first); val road = m.groupValues[1] == "로" && name.last().let { it in '가'..'힣' && (it - '가') % 28 !in listOf(0, 8) }
            return Cmd.Go(head(raw, m.range.first + if (road) 1 else 0))
        }
        return if (!strict && t.length >= 2) Cmd.Go(raw.trim().trimEnd(',', '.')) else null
    }

    fun pick(raw: String): Int? {
        val t = flat(raw)
        val i = NUM.indexOfFirst { it.matches(t) }
        return if (i >= 0) i + 1 else null
    }

    /** 말이 끝났다는 표시("가자", "안내해 줘")가 있는지. 없으면 뒷말을 잠깐 더 기다림 */
    fun ended(raw: String): Boolean { val t = flat(raw); return VERB.matches(t) || GO.find(t)?.let { it.range.first >= 1 && it.value.length >= 2 } == true || TAIL.containsMatchIn(t) }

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
