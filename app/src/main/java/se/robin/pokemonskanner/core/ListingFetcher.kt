package se.robin.pokemonskanner.core

import java.net.HttpURLConnection
import java.net.URL

/**
 * Hämtar en annonssida (delad länk från Vinted, Tradera, Blocket …) och plockar ut
 * rubrik, beskrivning, pris och bildadresser ur sidans metataggar.
 */
object ListingFetcher {
    data class Page(
        val url: String,
        val title: String,
        val description: String,
        val price: Double?,
        val currency: String?,
        val images: List<String>,
    )

    private const val UA = "Mozilla/5.0 (Linux; Android 15; SM-S931B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    fun firstUrl(text: String): String? = Regex("""https?://[^\s"'<>]+""").find(text)?.value?.trimEnd('.', ',', ')')

    fun fetchHtml(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
        c.setRequestProperty("Accept-Language", "sv-SE,sv;q=0.9,en;q=0.8")
        try {
            if (c.responseCode !in 200..299) throw Exception("Sidan svarade ${c.responseCode}")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.take(3_000_000)
        } finally { c.disconnect() }
    }

    fun fetchBytes(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.setRequestProperty("User-Agent", UA)
        try {
            if (c.responseCode !in 200..299) throw Exception("Bilden svarade ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("\\u002F", "/").replace("\\/", "/")

    /** Alla värden för en metatagg (property= eller name=, i valfri ordning). */
    private fun meta(html: String, key: String): List<String> {
        val k = Regex.escape(key)
        val a = Regex("""<meta[^>]+(?:property|name|itemprop)\s*=\s*["']$k["'][^>]*content\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        val b = Regex("""<meta[^>]+content\s*=\s*["']([^"']*)["'][^>]*(?:property|name|itemprop)\s*=\s*["']$k["']""", RegexOption.IGNORE_CASE)
        return (a.findAll(html) + b.findAll(html)).map { unescape(it.groupValues[1]).trim() }.filter { it.isNotEmpty() }.toList()
    }

    fun parse(url: String, html: String): Page {
        val title = meta(html, "og:title").firstOrNull()
            ?: Regex("""<title[^>]*>([^<]*)</title>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)?.let(::unescape)?.trim()
            ?: ""
        val desc = (meta(html, "og:description") + meta(html, "description")).firstOrNull() ?: ""
        val priceStr = (meta(html, "product:price:amount") + meta(html, "og:price:amount") + meta(html, "price")).firstOrNull()
            ?: Regex(""""price"\s*:\s*"?([0-9]+(?:[.,][0-9]+)?)""").find(html)?.groupValues?.get(1)
        val price = priceStr?.replace(",", ".")?.toDoubleOrNull()
        val currency = (meta(html, "product:price:currency") + meta(html, "og:price:currency") + meta(html, "priceCurrency")).firstOrNull()
            ?: Regex(""""priceCurrency"\s*:\s*"([A-Z]{3})"""").find(html)?.groupValues?.get(1)
        val images = LinkedHashSet<String>()
        images += meta(html, "og:image") + meta(html, "og:image:url") + meta(html, "og:image:secure_url") + meta(html, "twitter:image")
        // JSON-LD: "image": "…" eller "image": ["…", "…"]
        Regex(""""image"\s*:\s*(\[[^\]]*\]|"[^"]+")""").findAll(html).forEach { m ->
            Regex(""""(https?:[^"]+)"""").findAll(m.groupValues[1]).forEach { images += unescape(it.groupValues[1]) }
        }
        return Page(url, title, desc, price, currency, images.filter { it.startsWith("http") }.take(6))
    }

    fun fetch(url: String): Page = parse(url, fetchHtml(url))
}
