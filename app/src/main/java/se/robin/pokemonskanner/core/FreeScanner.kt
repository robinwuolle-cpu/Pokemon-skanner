package se.robin.pokemonskanner.core

import org.json.JSONObject

/**
 * Gratisläget: ingen AI och ingen nyckel. Letar efter samlarnummer (t.ex. "025/198",
 * "TG05/TG30", "SWSH050") i texten från skärmen och textigenkänningen, slår upp dem
 * på pokemontcg.io och väljer det kort vars namn också står i texten.
 */
object FreeScanner {

    data class Result(val cards: List<PricedCard>, val notes: String, val listing: ListingPrice?)

    private data class NumberHit(val number: String, val total: String?)

    // 025/198, 4/102, TG05/TG30, SV049/SV094, GG12/GG70, RC5/RC32, H12/H32
    private val slashNumber = Regex("""(?<![\w/])([A-Z]{0,3}\d{1,3}[a-z]?)\s?/\s?([A-Z]{0,3}\d{1,3})(?![\w/])""")
    // Promokort: SWSH050, SVP 027, SM60, XY124, BW45
    private val promoNumber = Regex("""\b(SWSH|SVP|SM|XY|BW)\s?(\d{1,3})\b""")

    fun findNumbers(text: String): List<Pair<String, String?>> {
        val hits = LinkedHashSet<NumberHit>()
        for (m in slashNumber.findAll(text.uppercase())) {
            val (a, b) = m.destructured
            val total = b.trimStart('0').ifEmpty { "0" }
            // Skippa datum, betyg o.d. ("1/2", "10/10")
            if (a == b) continue
            if (b.all { it.isDigit() } && b.toInt() < 20) continue
            hits += NumberHit(a, total)
        }
        for (m in promoNumber.findAll(text.uppercase())) {
            val (prefix, num) = m.destructured
            val n = if (prefix == "SVP") num.padStart(3, '0') else num.padStart(if (prefix == "SWSH") 3 else 2, '0')
            hits += NumberHit(prefix + n, null)
        }
        return hits.map { it.number to it.total }
    }

    private fun norm(s: String) = s.lowercase()
        .replace("é", "e").replace("’", "'")
        .replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Hur väl kortets namn finns i texten: 0 = inte alls. */
    private fun nameScore(cardName: String, text: String): Int {
        val n = norm(cardName)
        if (n.isEmpty()) return 0
        if (" $text ".contains(" $n ")) return 3 + n.length / 4
        val first = n.split(" ").first()
        return if (first.length >= 4 && " $text ".contains(" $first ")) 1 else 0
    }

    fun condition(text: String): String {
        val t = " " + text.lowercase() + " "
        return when {
            Regex("""\b(near mint|nm|mint|nyskick|oöppnad|sealed)\b""").containsMatchIn(t) -> "NM"
            Regex("""\b(excellent|ex skick)\b""").containsMatchIn(t) -> "EX"
            Regex("""\b(light(ly)? played|lp)\b""").containsMatchIn(t) -> "LP"
            Regex("""\b(moderately played|mp)\b""").containsMatchIn(t) -> "MP"
            Regex("""\b(heavily played|hp skick|played)\b""").containsMatchIn(t) -> "HP"
            Regex("""\b(damaged|dmg|skadad)\b""").containsMatchIn(t) -> "DMG"
            else -> "okänt"
        }
    }

    fun variant(text: String): String {
        val t = text.lowercase()
        return when {
            "reverse" in t -> "reverse holo"
            "1st edition" in t || "first edition" in t -> "1st edition"
            else -> "normal"
        }
    }

    // ---------- Annonspris ----------

    private val amount = Regex("""(\d{1,3}(?:[   .]\d{3})+|\d+)(?:[,.]\d{1,2})?\s?(kr|sek|:-)""", RegexOption.IGNORE_CASE)

    private fun parseAmount(s: String): Double? =
        amount.find(s)?.groupValues?.get(1)?.replace(Regex("[   .]"), "")?.toDoubleOrNull()

    fun listingPrice(text: String, title: String = ""): ListingPrice? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        fun near(vararg keys: String): Double? {
            for ((i, line) in lines.withIndex()) {
                val l = line.lowercase()
                if (keys.any { it in l }) {
                    parseAmount(line)?.let { return it }
                    lines.getOrNull(i + 1)?.let { n -> parseAmount(n)?.let { return it } }
                }
            }
            return null
        }
        val shipping = near("frakt", "leverans", "porto")
        val types = listOf(
            "nuvarande bud" to arrayOf("ledande bud", "nuvarande bud", "högsta bud", "aktuellt bud"),
            "köp nu" to arrayOf("köp nu", "köp direkt"),
            "utropspris" to arrayOf("utropspris", "startpris", "utrop"),
            "pris" to arrayOf("pris"),
        )
        for ((type, keys) in types) {
            near(*keys)?.let { if (it != shipping && it > 0) return ListingPrice(it, "SEK", type, shipping, title) }
        }
        // Inget nyckelord – ta första beloppet som inte är frakt.
        val first = lines.firstNotNullOfOrNull { line -> if ("frakt" in line.lowercase()) null else parseAmount(line) }
        return first?.takeIf { it > 0 }?.let { ListingPrice(it, "SEK", "pris", shipping, title) }
    }

    // ---------- Uppslag ----------

    fun scan(text: String, tcgApiKey: String, rates: PriceLookup.Rates): Result {
        val normText = norm(text)
        val numbers = findNumbers(text)
        val cond = condition(text)
        val variant = variant(text)
        val title = text.lines().firstOrNull { it.trim().length in 8..120 }?.trim() ?: ""
        val listing = listingPrice(text, title)

        val cards = mutableListOf<PricedCard>()
        val seen = HashSet<String>()
        var unmatched = 0
        for ((num, total) in numbers.take(25)) {
            val numberQuery = num.trimStart('0').ifEmpty { num }.let { if (it.first().isDigit()) it else num }
            val q = if (total != null && total.all { it.isDigit() } && num.first().isDigit())
                "number:$numberQuery set.printedTotal:$total" else "number:$numberQuery"
            val candidates = try { PriceLookup.search(q, tcgApiKey) } catch (_: Exception) { emptyList() }
            if (candidates.isEmpty()) { unmatched++; continue }
            val scored = candidates.map { it to nameScore(it.optString("name"), normText) }
            val best = scored.maxByOrNull { it.second }!!
            val match: JSONObject? = when {
                best.second > 0 -> best.first
                candidates.size == 1 -> candidates.first()
                else -> null
            }
            if (match == null) { unmatched++; continue }
            if (!seen.add(match.optString("id"))) continue
            val found = FoundCard(
                name = match.optString("name"),
                nameEn = match.optString("name"),
                setEn = match.optJSONObject("set")?.optString("name") ?: "",
                setCode = match.optJSONObject("set")?.optString("ptcgoCode") ?: "",
                number = if (total != null) "$num/$total" else num,
                language = "",
                variant = variant,
                // Okänt skick räknas som Near Mint (Cardmarkets trendpris).
                condition = if (cond == "okänt") "NM" else cond,
                graded = null,
                quantity = 1,
                confidence = if (best.second > 0) 0.8 else 0.4,
                estimatedValueEur = null,
                notes = if (cond == "okänt") "Skick okänt – NM-pris" else "",
            )
            cards += PriceLookup.priceMatched(found, match, rates)
        }

        val notes = buildList {
            if (numbers.isEmpty()) add("Hittade inga kortnummer (t.ex. 025/198) på skärmen. Gratisläget behöver numret – öppna annonsens text eller zooma in på kortets nedre hörn och skanna igen.")
            else if (unmatched > 0) add("$unmatched nummer kunde inte kopplas till ett kort.")
            if (cards.any { it.card.notes.isNotEmpty() }) add("Skicket stod inte i texten, så Near Mint-pris används.")
        }.joinToString(" ")
        return Result(cards, notes, listing)
    }
}
