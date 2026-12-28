package com.joassam.hud2

/** 자주 가는 곳. 저장 모양은 예전 앱과 같음: 한 줄에 하나씩 "이름=주소" */
data class Fav(val name: String, val address: String)

object Favs {
    private val GO = Regex("^(으로|로|에)?(안내해줘|안내해|안내|가줘|가자고|가자|갈래|가|찾아줘|찾아)?(요)?$")

    fun parse(text: String): List<Fav> = text.lines().mapNotNull {
        val i = it.indexOf('=')
        val n = it.take(maxOf(i, 0)).trim(); val a = it.substring(i + 1).trim()
        if (n.isEmpty() || a.isEmpty() || FavImport.broken(n) || FavImport.broken(a)) null else Fav(n, a)
    }

    /** 예전 목록에 새 목록을 더함. 같은 이름은 새 주소를 씀 */
    fun merge(old: String, new: List<Fav>): String = FavImport.merge(old, new.map { arrayOf(it.name, it.address) })

    /** 저장한 이름을 그대로 말했을 때 ("본가", "본가로 가자"). 여럿이면 가장 긴 이름 */
    fun exact(said: String, l: List<Fav>): Fav? {
        val s = Words.flat(said).lowercase()
        return l.filter { val n = Words.flat(it.name).lowercase(); n.isNotEmpty() && s.startsWith(n) && GO.matches(s.substring(n.length)) }
            .maxByOrNull { Words.flat(it.name).length }
    }

    /** 조금 다르게 들렸을 때 비슷한 이름. 엉뚱한 데로 가지 않게 바로 떠나지 않고 물어보는 데만 씀 */
    fun near(said: String, l: List<Fav>): List<Fav> = l.map { it to Words.similar(said, it.name) }
        .filter { it.second >= if (Words.flat(it.first.name).length < 2) 0.65 else 0.7 }
        .sortedByDescending { it.second }.take(2).map { it.first }

    /** 말로 "여기 저장해" 한 곳은 주소 대신 GPS 자리를 적어 둠. 인터넷 없이도 바로 앎 */
    fun at(lat: Double, lon: Double) = "%.6f,%.6f (여기 저장)".format(java.util.Locale.US, lat, lon)
    fun spot(f: Fav): Place? = Regex("^(-?\\d{1,2}\\.\\d{3,}),\\s*(-?\\d{1,3}\\.\\d{3,})(\\s.*)?$").find(f.address)
        ?.let { Place(f.name, "저장한 자리", it.groupValues[1].toDouble(), it.groupValues[2].toDouble(), -1) }

    /** 주소로 자리 찾기. 층·호수·괄호가 붙어 못 찾으면 뒤에서부터 떼어 보되 번지는 남김 */
    fun place(p: Places, f: Fav): Place? {
        spot(f)?.let { return it }
        val w = f.address.replace(Regex("\\([^)]*\\)"), " ").replace(",", " ").split(Regex("\\s+")).filter { it.isNotEmpty() }
        val number = w.indexOfFirst { it.matches(Regex("(산)?\\d+(-\\d+)?(번지)?")) }
        val tries = listOf(f.address) + (if (number > 0) listOf(w.joinToString(" "), w.take(number + 1).joinToString(" ")) else emptyList())
        for (a in tries.distinct()) p.address(a).firstOrNull()?.let { return it.copy(name = f.name) }
        return null
    }
}
