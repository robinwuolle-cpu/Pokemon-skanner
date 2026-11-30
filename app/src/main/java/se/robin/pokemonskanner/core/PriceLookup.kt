package se.robin.pokemonskanner.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Prisuppslag via Pokémon TCG API (pokemontcg.io), som innehåller
 * Cardmarket-priser (EUR) och TCGplayer-priser (USD).
 * Samma logik som i Chrome-tillägget.
 */
object PriceLookup {
    private const val TCG_API = "https://api.pokemontcg.io/v2/cards"

    /** Ungefärliga avdrag för skick jämfört med Near Mint. */
    val CONDITION_FACTOR = mapOf("NM" to 1.0, "EX" to 0.85, "LP" to 0.75, "MP" to 0.55, "HP" to 0.35, "DMG" to 0.2)

    data class Rates(val sekPerEur: Double, val usdPerEur: Double)

    private fun q(s: String) = s.replace("\"", "").replace("\\", "").trim()
    private fun simplify(s: String?) = (s ?: "").lowercase().replace(Regex("[^a-z0-9]"), "")

    fun normalizeNumber(num: String): String {
        if (num.isBlank()) return ""
        val left = num.split("/")[0].trim()
        return if (left.matches(Regex("\\d+"))) left.toInt().toString() else left.uppercase()
    }

    private fun httpGet(url: String, headers: Map<String, String> = emptyMap()): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Pokémon TCG API svarade $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun search(query: String, apiKey: String): List<JSONObject> {
        val url = "$TCG_API?q=${URLEncoder.encode(query, "UTF-8")}&pageSize=10&orderBy=-set.releaseDate"
        val headers = if (apiKey.isNotBlank()) mapOf("X-Api-Key" to apiKey) else emptyMap()
        val data = JSONObject(httpGet(url, headers)).optJSONArray("data") ?: JSONArray()
        return (0 until data.length()).mapNotNull { data.optJSONObject(it) }
    }

    private fun score(card: JSONObject, wanted: FoundCard): Int {
        var s = 0
        val set = card.optJSONObject("set")
        val num = normalizeNumber(wanted.number)
        if (num.isNotEmpty() && simplify(card.optString("number")) == simplify(num)) s += 5
        val total = wanted.number.split("/").getOrNull(1)?.trim()?.toIntOrNull()
        if (total != null && set?.optInt("printedTotal") == total) s += 2
        val wantSet = simplify(wanted.setEn)
        val haveSet = simplify(set?.optString("name"))
        if (wantSet.isNotEmpty() && haveSet.isNotEmpty() && (wantSet.contains(haveSet) || haveSet.contains(wantSet))) s += 3
        if (wanted.setCode.isNotBlank() && simplify(set?.optString("ptcgoCode")) == simplify(wanted.setCode)) s += 3
        if (simplify(card.optString("name")) == simplify(wanted.nameEn.ifBlank { wanted.name })) s += 2
        return s
    }

    fun findCard(wanted: FoundCard, apiKey: String): JSONObject? {
        val name = q(wanted.nameEn.ifBlank { wanted.name })
        if (name.isEmpty()) return null
        val num = normalizeNumber(wanted.number)
        val queries = buildList {
            if (num.isNotEmpty()) add("name:\"$name\" number:${q(num)}")
            if (wanted.setEn.isNotBlank()) add("name:\"$name\" set.name:\"${q(wanted.setEn)}\"")
            add("name:\"$name\"")
        }
        val seen = LinkedHashMap<String, JSONObject>()
        for (query in queries) {
            val results = try { search(query, apiKey) } catch (e: Exception) { if (seen.isEmpty()) throw e else emptyList() }
            results.forEach { seen[it.optString("id")] = it }
            val best = seen.values.maxByOrNull { score(it, wanted) }
            if (best != null && score(best, wanted) >= 8) return best
        }
        return seen.values.maxByOrNull { score(it, wanted) }
    }

    private fun JSONObject.num(key: String): Double? =
        if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() && it > 0 } else null

    data class Prices(val eur: Double?, val avg7: Double?, val avg30: Double?, val usd: Double?, val url: String?)

    /** Plockar ut priserna utifrån variant. */
    fun priceFor(card: JSONObject, wanted: FoundCard): Prices {
        val variant = wanted.variant.lowercase()
        val isReverse = variant.contains("reverse")
        val isFirst = variant.contains("1st") || variant.contains("first")

        val cmObj = card.optJSONObject("cardmarket")
        val cm = cmObj?.optJSONObject("prices") ?: JSONObject()
        var eur = if (isReverse) cm.num("reverseHoloTrend") ?: cm.num("reverseHoloAvg30")
        else cm.num("trendPrice") ?: cm.num("avg30") ?: cm.num("averageSellPrice")
        if (eur == null) eur = cm.num("trendPrice") ?: cm.num("averageSellPrice") ?: cm.num("avg30")
        val avg7 = if (isReverse) cm.num("reverseHoloAvg7") ?: cm.num("avg7") else cm.num("avg7")
        val avg30 = if (isReverse) cm.num("reverseHoloAvg30") ?: cm.num("avg30") else cm.num("avg30")

        val tp = card.optJSONObject("tcgplayer")?.optJSONObject("prices") ?: JSONObject()
        val keys = tp.keys().asSequence().toList()
        var key: String? = null
        if (isFirst) key = keys.firstOrNull { it.lowercase().contains("1stedition") }
        if (key == null && isReverse && tp.has("reverseHolofoil")) key = "reverseHolofoil"
        if (key == null && variant.contains("holo") && tp.has("holofoil")) key = "holofoil"
        if (key == null) key = (listOf("normal", "holofoil", "reverseHolofoil") + keys).firstOrNull { tp.has(it) }
        val usd = key?.let { tp.optJSONObject(it) }?.let { it.num("market") ?: it.num("mid") }

        return Prices(eur, avg7, avg30, usd, cmObj?.optString("url")?.ifBlank { null })
    }

    /** Växelkurser från Frankfurter (ECB). Reservvärden om det inte går. */
    fun fetchRates(): Rates? = try {
        val r = JSONObject(httpGet("https://api.frankfurter.app/latest?from=EUR&to=SEK,USD")).getJSONObject("rates")
        Rates(r.getDouble("SEK"), r.getDouble("USD"))
    } catch (_: Exception) { null }

    val FALLBACK_RATES = Rates(11.0, 1.08)

    /** Annonsens pris (+ frakt) i SEK. null om valutan är okänd. */
    fun listingSek(l: ListingPrice, rates: Rates): Pair<Double, Double?>? {
        val factor = when (l.currency) {
            "SEK", "KR", ":-" -> 1.0
            "EUR", "€" -> rates.sekPerEur
            "USD", "$" -> rates.sekPerEur / rates.usdPerEur
            else -> return null
        }
        return l.amount * factor to l.shipping?.let { it * factor }
    }

    fun price(wanted: FoundCard, tcgApiKey: String, rates: Rates): PricedCard {
        val match = try { findCard(wanted, tcgApiKey) } catch (_: Exception) { null }
        return priceMatched(wanted, match, rates)
    }

    /** Prissätter ett kort som redan har matchats mot pokemontcg.io (eller null). */
    fun priceMatched(wanted: FoundCard, match: JSONObject?, rates: Rates): PricedCard {
        val factor = when {
            wanted.graded != null -> 1.0
            else -> CONDITION_FACTOR[wanted.condition.uppercase()] ?: 0.85
        }
        val pr = if (match != null) priceFor(match, wanted) else Prices(null, null, null, null, null)
        val eur = pr.eur
        val usd = pr.usd
        val (baseEur, source) = when {
            // Graderade kort är ofta värda mycket mer än råa – lita då hellre på en uppskattning.
            wanted.graded != null && wanted.estimatedValueEur != null -> wanted.estimatedValueEur to "claude"
            eur != null -> eur * factor to "cardmarket"
            usd != null -> usd / rates.usdPerEur * factor to "tcgplayer"
            wanted.estimatedValueEur != null -> wanted.estimatedValueEur to "claude"
            else -> null to "okänt"
        }
        return PricedCard(
            card = wanted,
            matchedName = match?.optString("name"),
            matchedSet = match?.optJSONObject("set")?.optString("name"),
            matchedNumber = match?.optString("number"),
            trendEur = eur,
            avg7Eur = pr.avg7,
            avg30Eur = pr.avg30,
            usd = usd,
            valueSek = baseEur?.let { it * rates.sekPerEur },
            source = source,
            cardmarketUrl = pr.url,
            sekPerEur = rates.sekPerEur,
        )
    }
}
