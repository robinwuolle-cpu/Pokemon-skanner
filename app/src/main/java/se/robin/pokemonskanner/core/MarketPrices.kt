package se.robin.pokemonskanner.core

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Ett pris från en källa, omräknat till kronor. */
data class PriceSource(val label: String, val sek: Double, val detail: String, val url: String?)

/** Kortets värde enligt flera källor och en sammanvägd uppskattning (medianen). */
data class CardValue(val card: PricedCard, val sources: List<PriceSource>, val estimateSek: Double?)

/**
 * Hämtar priser från flera ställen utan nycklar: Cardmarket och TCGplayer (via kortdatabasen),
 * PriceCharting och sålda annonser på eBay. Sidorna läses som vanlig HTML.
 */
object MarketPrices {
    private const val UA = "Mozilla/5.0 (Linux; Android 15; SM-S931B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    private fun get(url: String): Pair<String, String> {
        var current = url
        repeat(4) {
            val c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 12000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9,sv;q=0.8")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw IllegalStateException("Omdirigering utan adress")
                    current = URL(URL(current), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) throw IllegalStateException("$code")
                return current to c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } finally { c.disconnect() }
        }
        throw IllegalStateException("För många omdirigeringar")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun parseMoney(s: String): Double? {
        val m = Regex("""([0-9][0-9,]*(?:\.[0-9]{1,2})?)""").find(s.replace(" ", "")) ?: return null
        return m.groupValues[1].replace(",", "").toDoubleOrNull()?.takeIf { it > 0 }
    }

    // ---------- PriceCharting ----------

    data class PcPrice(val title: String, val ungradedUsd: Double?, val psa10Usd: Double?, val url: String)

    private fun cardNo(number: String) = number.substringBefore('/').trimStart('0').ifEmpty { number }

    /** Söker kortet på PriceCharting och läser "Ungraded" (och PSA 10 om det finns). */
    fun priceCharting(name: String, number: String): PcPrice? {
        val no = cardNo(number)
        val q = listOf(name, no).filter { it.isNotBlank() }.joinToString(" ")
        val (finalUrl, html) = get("https://www.pricecharting.com/search-products?q=${enc(q)}&type=prices")
        if (finalUrl.contains("/game/")) return parsePcProduct(finalUrl, html)
        return parsePcSearch(html, name, no)?.let { hit ->
            // Produktsidan har även PSA 10; misslyckas den räcker sökträffen.
            try { parsePcProduct(hit.url, get(hit.url).second) ?: hit } catch (_: Exception) { hit }
        }
    }

    fun parsePcProduct(url: String, html: String): PcPrice? {
        fun cell(id: String) = Regex("""<td[^>]*id="$id"[^>]*>.*?<span[^>]*class="[^"]*js-price[^"]*"[^>]*>\s*([^<]+?)\s*</span>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)?.let(::parseMoney)
        val title = Regex("""<h1[^>]*id="product_name"[^>]*>\s*([^<]+)""").find(html)?.groupValues?.get(1)?.trim()
            ?: Regex("""<title>([^<|]+)""").find(html)?.groupValues?.get(1)?.trim() ?: ""
        val ungraded = cell("used_price")
        val psa10 = cell("manual_only_price")
        if (ungraded == null && psa10 == null) return null
        return PcPrice(title, ungraded, psa10, url)
    }

    fun parsePcSearch(html: String, name: String, no: String): PcPrice? {
        val row = Regex("""<a[^>]+href="((?:https://www\.pricecharting\.com)?/game/[^"]+)"[^>]*>\s*([^<]+?)\s*</a>.*?<td[^>]*class="price numeric used_price"[^>]*>.*?<span[^>]*class="js-price"[^>]*>([^<]*?)</span>""", RegexOption.DOT_MATCHES_ALL)
        val hits = row.findAll(html).map { m ->
            val href = m.groupValues[1].let { if (it.startsWith("http")) it else "https://www.pricecharting.com$it" }
            PcPrice(m.groupValues[2].trim(), parseMoney(m.groupValues[3]), null, href)
        }.filter { it.ungradedUsd != null }.toList()
        val first = name.lowercase().split(" ").firstOrNull { it.length >= 3 } ?: ""
        return hits.firstOrNull { it.title.lowercase().contains(first) && Regex("""#0*$no\b""").containsMatchIn(it.title) }
            ?: hits.firstOrNull { it.title.lowercase().contains(first) && no.isBlank() }
    }

    // ---------- eBay (sålda) ----------

    data class EbaySold(val medianUsd: Double, val count: Int, val url: String)

    private val excluded = Regex("""\b(psa|bgs|cgc|sgc|graded|slab|lot|bundle|set of|proxy|custom|orica|fake|replica|japanese|korean|chinese|empty)\b""", RegexOption.IGNORE_CASE)

    fun ebaySold(name: String, number: String): EbaySold? {
        val no = number.substringBefore('/').trim()
        val q = listOf("pokemon", name, number).filter { it.isNotBlank() }.joinToString(" ")
        val url = "https://www.ebay.com/sch/i.html?_nkw=${enc(q)}&LH_Sold=1&LH_Complete=1&_ipg=60"
        val html = get(url).second
        val median = parseEbay(html, name, no) ?: return null
        return EbaySold(median.first, median.second, url)
    }

    /** (median, antal) av sålda råa kort vars rubrik innehåller namnet och numret. */
    fun parseEbay(html: String, name: String, no: String): Pair<Double, Int>? {
        val first = name.lowercase().split(" ").firstOrNull { it.length >= 3 } ?: return null
        val noTrim = no.trimStart('0')
        val prices = mutableListOf<Double>()
        for (chunk in html.split(Regex("""<li[\s>]""")).drop(1)) {
            if (!chunk.contains("s-card") && !chunk.contains("s-item")) continue
            val title = (Regex("""class="[^"]*(?:s-card__title|s-item__title)[^"]*"[^>]*>(?:\s*<[^>]+>)*\s*([^<]+)""").find(chunk)?.groupValues?.get(1) ?: continue).trim()
            val priceText = Regex("""class="[^"]*(?:s-card__price|s-item__price)[^"]*"[^>]*>(?:\s*<[^>]+>)*\s*([^<]+)""").find(chunk)?.groupValues?.get(1) ?: continue
            if (priceText.contains(" to ", true) || !priceText.contains("$")) continue
            val t = title.lowercase()
            if (!t.contains(first) || excluded.containsMatchIn(title)) continue
            if (noTrim.isNotEmpty() && !Regex("""(?<!\d)0*$noTrim(?!\d)""").containsMatchIn(t)) continue
            parseMoney(priceText)?.let { prices += it }
            if (prices.size >= 40) break
        }
        if (prices.size < 2) return null
        val sorted = prices.sorted()
        // Skär bort extrema 10 % i varje ände innan medianen.
        val cut = sorted.size / 10
        val mid = sorted.subList(cut, sorted.size - cut)
        return mid[mid.size / 2] to prices.size
    }

    // ---------- Sammanvägning ----------

    /** Hämtar alla källor parallellt för ett identifierat kort. */
    fun value(p: PricedCard, rates: PriceLookup.Rates): CardValue {
        val name = p.matchedName ?: p.card.nameEn.ifBlank { p.card.name }
        val number = p.matchedNumber ?: p.card.number
        val usdToSek = rates.sekPerEur / rates.usdPerEur
        val kr = { v: Double -> v }
        val sources = mutableListOf<PriceSource>()
        p.trendEur?.let { eur ->
            val extra = listOfNotNull(p.avg7Eur?.let { "7 d %.2f €".format(it) }, p.avg30Eur?.let { "30 d %.2f €".format(it) })
            sources += PriceSource("Cardmarket", kr(eur * rates.sekPerEur), (listOf("trend %.2f €".format(eur)) + extra).joinToString(" · "), p.cardmarketUrl)
        }
        p.usd?.let { sources += PriceSource("TCGplayer", it * usdToSek, "market $%.2f".format(it), null) }

        val pool = Executors.newFixedThreadPool(2)
        try {
            val pc = pool.submit(Callable { try { priceCharting(name, number) } catch (_: Exception) { null } })
            val eb = pool.submit(Callable { try { ebaySold(name, number) } catch (_: Exception) { null } })
            try { pc.get(30, TimeUnit.SECONDS) } catch (_: Exception) { null }?.let { r ->
                r.ungradedUsd?.let { u ->
                    val psa = r.psa10Usd?.let { " · PSA 10 $%.0f".format(it) } ?: ""
                    sources += PriceSource("PriceCharting", u * usdToSek, "ungraded $%.2f$psa".format(u), r.url)
                }
            }
            try { eb.get(30, TimeUnit.SECONDS) } catch (_: Exception) { null }?.let { r ->
                sources += PriceSource("eBay sålda", r.medianUsd * usdToSek, "median av ${r.count} sålda, $%.2f".format(r.medianUsd), r.url)
            }
        } finally { pool.shutdownNow() }

        val values = sources.map { it.sek }.sorted()
        val estimate = when {
            values.isEmpty() -> null
            values.size % 2 == 1 -> values[values.size / 2]
            else -> (values[values.size / 2 - 1] + values[values.size / 2]) / 2
        }
        return CardValue(p, sources, estimate)
    }
}
