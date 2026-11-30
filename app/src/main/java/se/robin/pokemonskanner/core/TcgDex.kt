package se.robin.pokemonskanner.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * TCGdex (api.tcgdex.net) – gratis kortdatabas utan nyckel som får nya set snabbt
 * och har Cardmarket-priser (trend, 7 och 30 dagar). Korten görs om till samma form
 * som pokemontcg.io så att resten av appen kan prissätta dem på samma sätt.
 */
object TcgDex {
    private const val API = "https://api.tcgdex.net/v2/en"

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "PokemonSkanner/0.6")
        try {
            val code = c.responseCode
            if (code == 404) return null
            if (code !in 200..299) throw IllegalStateException("TCGdex svarade $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    private class SetInfo(val id: String, val name: String, val official: Int, val total: Int, val index: Int)

    @Volatile private var sets: Map<String, SetInfo>? = null

    private fun sets(): Map<String, SetInfo> {
        sets?.let { return it }
        val arr = JSONArray(get("$API/sets") ?: "[]")
        val m = LinkedHashMap<String, SetInfo>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val cc = s.optJSONObject("cardCount")
            m[s.optString("id")] = SetInfo(s.optString("id"), s.optString("name"), cc?.optInt("official") ?: 0, cc?.optInt("total") ?: 0, i)
        }
        if (m.isNotEmpty()) sets = m
        return m
    }

    private fun setIdOf(cardId: String) = cardId.substringBeforeLast('-')

    /** Hela kortet (med priser) i pokemontcg.io-form, eller null om det inte finns. */
    fun card(id: String): JSONObject? = get("$API/cards/" + URLEncoder.encode(id, "UTF-8").replace("+", "%20"))?.let { convert(JSONObject(it)) }

    /** Kort med samlarnummer num/total, t.ex. 146/128. */
    fun byNumber(num: String, total: String?): List<JSONObject> {
        if (!num.all { it.isDigit() }) return emptyList()
        val t = total?.toIntOrNull() ?: return emptyList()
        val n = num.trimStart('0').ifEmpty { "0" }
        val candidates = sets().values.filter { it.official == t || (it.official == 0 && it.total == t) }
            .sortedByDescending { it.index }.take(4)
        val out = mutableListOf<JSONObject>()
        for (s in candidates) {
            for (local in linkedSetOf(n, n.padStart(3, '0'), n.padStart(2, '0'))) {
                val c = card("${s.id}-$local")
                if (c != null) { out += c; break }
            }
        }
        return out
    }

    /**
     * Kort med ett visst namn, bäst först: rätt nummer, rätt setstorlek, sedan nyast.
     * Bara de bästa hämtas i sin helhet (med priser).
     */
    fun byName(name: String, wantedNumber: String?, wantedTotal: Int?, limit: Int = 8): List<JSONObject> {
        val q = name.trim()
        if (q.length < 3) return emptyList()
        var arr = JSONArray(get("$API/cards?name=" + URLEncoder.encode("eq:$q", "UTF-8")) ?: "[]")
        if (arr.length() == 0) arr = JSONArray(get("$API/cards?name=" + URLEncoder.encode(q, "UTF-8")) ?: "[]")
        if (arr.length() == 0) return emptyList()
        val setMap = try { sets() } catch (_: Exception) { emptyMap() }
        val briefs = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        val wn = wantedNumber?.trimStart('0')
        val ranked = briefs.sortedByDescending { b ->
            val set = setMap[setIdOf(b.optString("id"))]
            var s = (set?.index ?: 0).toDouble() / 10000.0
            if (wn != null && b.optString("localId").trimStart('0') == wn) s += 2
            if (wantedTotal != null && set != null && set.official == wantedTotal) s += 1
            if (b.optString("name").equals(q, true)) s += 0.5
            s
        }.take(limit)
        // Hämta korten parallellt så det går fort.
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = ranked.map { b -> pool.submit(Callable { try { card(b.optString("id")) } catch (_: Exception) { null } }) }
            return futures.mapNotNull { try { it.get(25, TimeUnit.SECONDS) } catch (_: Exception) { null } }
        } finally { pool.shutdownNow() }
    }

    private fun JSONObject.d(key: String): Double? =
        if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() && it > 0 } else null

    /** TCGdex-kort → pokemontcg.io-form (name, number, set, cardmarket.prices, tcgplayer.prices). */
    fun convert(c: JSONObject): JSONObject {
        val set = c.optJSONObject("set") ?: JSONObject()
        val cc = set.optJSONObject("cardCount")
        val name = c.optString("name")
        val number = c.optString("localId")
        val out = JSONObject()
            .put("id", "tcgdex:" + c.optString("id"))
            .put("name", name)
            .put("number", number)
            .put("set", JSONObject()
                .put("name", set.optString("name"))
                .put("printedTotal", cc?.optInt("official") ?: 0)
                .put("ptcgoCode", ""))
        c.optString("image").takeIf { it.startsWith("http") }?.let { out.put("image", "$it/low.png") }
        val pricing = c.optJSONObject("pricing")
        val cm = pricing?.optJSONObject("cardmarket")
        val search = "https://www.cardmarket.com/sv/Pokemon/Products/Search?searchString=" + URLEncoder.encode(name, "UTF-8")
        val prices = JSONObject()
        if (cm != null) {
            cm.d("trend")?.let { prices.put("trendPrice", it) }
            cm.d("avg")?.let { prices.put("averageSellPrice", it) }
            cm.d("avg7")?.let { prices.put("avg7", it) }
            cm.d("avg30")?.let { prices.put("avg30", it) }
            cm.d("trend-holo")?.let { prices.put("reverseHoloTrend", it) }
            cm.d("avg7-holo")?.let { prices.put("reverseHoloAvg7", it) }
            cm.d("avg30-holo")?.let { prices.put("reverseHoloAvg30", it) }
            // Bara holo-pris (t.ex. holo-kort): använd det som vanligt pris.
            if (!prices.has("trendPrice")) cm.d("trend-holo")?.let { prices.put("trendPrice", it) }
            if (!prices.has("avg30")) cm.d("avg30-holo")?.let { prices.put("avg30", it) }
            if (!prices.has("avg7")) cm.d("avg7-holo")?.let { prices.put("avg7", it) }
        }
        out.put("cardmarket", JSONObject().put("url", search).put("prices", prices))
        val tp = pricing?.optJSONObject("tcgplayer")
        if (tp != null) {
            val tpOut = JSONObject()
            for ((from, to) in listOf("normal" to "normal", "holo" to "holofoil", "holofoil" to "holofoil", "reverse" to "reverseHolofoil", "reverse-holofoil" to "reverseHolofoil")) {
                tp.optJSONObject(from)?.let { v ->
                    val o = JSONObject()
                    v.d("marketPrice")?.let { o.put("market", it) }
                    v.d("midPrice")?.let { o.put("mid", it) }
                    if (o.length() > 0) tpOut.put(to, o)
                }
            }
            out.put("tcgplayer", JSONObject().put("prices", tpOut))
        }
        return out
    }
}
