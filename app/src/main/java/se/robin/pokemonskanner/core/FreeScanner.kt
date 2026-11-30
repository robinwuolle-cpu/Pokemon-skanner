package se.robin.pokemonskanner.core

import org.json.JSONObject

/**
 * Gratisläget: ingen AI och ingen nyckel. Letar efter samlarnummer (t.ex. "025/198",
 * "TG05/TG30", "SWSH050") i texten från skärmen och textigenkänningen, slår upp dem
 * på pokemontcg.io och väljer det kort vars namn också står i texten.
 */
/** En rad från textigenkänningen med textens höjd i pixlar (stor text = troligen kortnamnet). */
data class OcrLine(val text: String, val height: Int)

object FreeScanner {

    /** alternatives = möjliga kort att välja bland när bara namnet kunde läsas. */
    data class Result(
        val cards: List<PricedCard>,
        val notes: String,
        val listing: ListingPrice?,
        val alternatives: List<PricedCard> = emptyList(),
    )

    private val digitLike = mapOf('O' to '0', 'o' to '0', 'D' to '0', 'Q' to '0', 'I' to '1', 'l' to '1', '|' to '1', 'i' to '1',
        'S' to '5', 's' to '5', 'B' to '8', 'Z' to '2', 'z' to '2', 'G' to '6', 'g' to '9', 'T' to '7')

    // Ett nummer som textigenkänningen kan ha läst fel: "l46 / l2B" → "146/128"
    private val fuzzyNumber = Regex("""(?<![A-Za-z0-9])([0-9OoDQIl|iSsBZzGgT]{1,3})\s{0,2}[/\\]\s{0,2}([0-9OoDQIl|iSsBZzGgT]{2,3})(?![A-Za-z0-9])""")

    /** Lägger till rättade varianter av nummer med vanliga läsfel. */
    fun fixDigits(text: String): String {
        val fixed = fuzzyNumber.findAll(text).mapNotNull { m ->
            val (a, b) = m.destructured
            val digitsBefore = (a + b).count { it.isDigit() }
            if (digitsBefore < 2) return@mapNotNull null
            val fa = a.map { digitLike[it] ?: it }.joinToString("")
            val fb = b.map { digitLike[it] ?: it }.joinToString("")
            if (fa.all { it.isDigit() } && fb.all { it.isDigit() }) "$fa/$fb" else null
        }.toList()
        return if (fixed.isEmpty()) text else text + "\n" + fixed.joinToString("\n")
    }

    /** Troliga kortnamn: den största texten som består av ord (kortnamnet står stort överst på kortet). */
    fun nameCandidates(lines: List<OcrLine>, extra: String = ""): List<String> {
        val bad = setOf("stage", "basic", "trainer", "energy", "weakness", "resistance", "retreat", "pokemon", "pokémon", "illus", "hp", "item", "supporter", "evolves")
        fun clean(s: String) = s.replace(Regex("""\b(HP|Hp|hp)?\s*\d+.*$"""), "")
            .replace(Regex("""[^\p{L}' .\-]"""), " ").replace(Regex("\\s+"), " ").trim()
        val byHeight = lines
            .map { clean(it.text) to it.height }
            .filter { (t, _) -> t.length in 3..24 && t.count { it.isLetter() } >= 3 && t.split(" ").size <= 3 }
            .filter { (t, _) -> t.split(" ").first().lowercase().trim('.', '\'', '-') !in bad }
            .sortedByDescending { it.second }
            .map { it.first }
        val fromTitle = extra.lines().take(3).map { clean(it) }.filter { it.length in 3..24 }
        return (byHeight + fromTitle).distinctBy { it.lowercase() }.take(6)
    }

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

    // ---------- Annonsens rubrik ----------

    /** Kortnamn (och ev. ensamt kortnummer) som troligen står i annonsens rubrik. */
    data class TitleHints(val names: List<String>, val number: String?)

    private val suffixes = setOf("ex", "gx", "v", "vmax", "vstar", "lv.x", "break", "prime", "δ", "star", "◇")
    private val noise = setOf(
        "pokemon", "pokémon", "pokemonkort", "pokémonkort", "kort", "card", "cards", "tcg", "the", "and", "och", "med", "with", "från", "from",
        "nm", "near", "mint", "lp", "mp", "hp", "played", "excellent", "good", "skick", "nyskick", "fint", "oanvänd", "ny", "nytt", "new",
        "holo", "reverse", "rev", "foil", "full", "art", "alt", "alternate", "secret", "rare", "ultra", "hyper", "double", "illustration",
        "special", "sir", "ir", "ar", "fa", "aa", "sr", "ur", "chr", "promo", "black", "star", "psa", "bgs", "cgc", "graded", "graderad",
        "english", "engelsk", "engelska", "eng", "en", "svensk", "japansk", "japanese", "jp", "jap", "german", "säljes", "salu", "till", "köp",
        "nu", "fast", "pris", "bud", "auktion", "st", "styck", "lot", "samling", "set", "booster", "pack", "the", "of", "edition", "1st", "first",
        "shadowless", "unlimited", "sleeve", "toploader", "trainer", "energy", "item", "supporter", "stage", "basic", "kr", "sek", "eur",
    )
    private val pokemonWords = Regex("""(?i)\b(pok[eé]mon\w*|tcg|holo|ex|gx|vmax|vstar|psa|nm|reverse|rare|illustration|kort|card|promo)\b""")

    fun titleHints(screenText: String): TitleHints {
        val names = mutableListOf<String>()
        var number: String? = null
        val lines = screenText.lines().map { it.trim() }.filter { it.length in 5..140 }
        val titleLines = lines.filter { pokemonWords.containsMatchIn(it) || slashNumber.containsMatchIn(it.uppercase()) || Regex("""#\s?\d{1,3}\b""").containsMatchIn(it) }
        for (line in titleLines.take(6)) {
            if (number == null) number = Regex("""#\s?0*(\d{1,3})\b""").find(line)?.groupValues?.get(1)
            val words = line.replace(Regex("""[A-Z]{0,3}\d+[a-z]?\s?/\s?[A-Z]{0,3}\d+"""), " ")
                .split(Regex("""[^\p{L}.'\-]+"""))
                .map { it.trim('.', '-', '\'') }
                .filter { it.isNotEmpty() }
            // Ta bort brus men behåll ändelser som "ex" och "VMAX" efter ett namn.
            val kept = mutableListOf<String>()
            for (w in words) {
                val lw = w.lowercase()
                if (lw in suffixes && kept.isNotEmpty()) { kept += w; continue }
                if (lw in noise || w.length < 3) { kept += "|"; continue }
                kept += w
            }
            val groups = kept.joinToString(" ").split("|").map { it.trim() }.filter { it.isNotEmpty() }
            for (g in groups) {
                val ws = g.split(" ")
                for (i in 0 until minOf(ws.size, 4)) {
                    if (ws[i].lowercase() in suffixes) continue
                    val next = ws.getOrNull(i + 1)
                    if (next != null && next.lowercase() in suffixes) names += "${ws[i]} $next"
                    if (next != null && next.lowercase() !in suffixes) names += "${ws[i]} $next"
                    names += ws[i]
                }
            }
        }
        val clean = names.map { it.trim() }.filter { n -> n.count { it.isLetter() } >= 3 }
            .distinctBy { it.lowercase() }
        // Namn med ändelse (Charizard ex) först, sedan enkla namn, sist ordpar.
        val ordered = clean.sortedBy { n ->
            val parts = n.split(" ")
            when {
                parts.size == 2 && parts[1].lowercase() in suffixes -> 0
                parts.size == 1 -> 1
                else -> 2
            }
        }
        return TitleHints(ordered.take(6), number)
    }

    // ---------- Uppslag ----------

    fun scan(screenText: String, ocr: List<OcrLine>, tcgApiKey: String, rates: PriceLookup.Rates): Result {
        val text = fixDigits(listOf(screenText, ocr.joinToString("\n") { it.text }).filter { it.isNotBlank() }.joinToString("\n"))
        val r = scanText(text, tcgApiKey, rates)
        if (r.cards.isNotEmpty()) return r
        // Inget nummer gav en träff – sök på kortnamnet i stället och låt användaren välja.
        // Annonsens rubrik säger ofta vilket kort det är ("Charizard ex 151 #199") – prova den först.
        val hints = titleHints(screenText)
        val names = (hints.names + nameCandidates(ocr, "")).distinctBy { it.lowercase() }.take(10)
        val wantedTotal = findNumbers(text).firstNotNullOfOrNull { it.second?.toIntOrNull() }
        val wantedNumber = findNumbers(text).firstOrNull()?.first?.trimStart('0') ?: hints.number
        val normText = norm(text)
        val alts = mutableListOf<JSONObject>()
        var failures = 0
        for (name in names) {
            val q = name.replace("\"", "")
            var hits = try { TcgDex.byName(q, wantedNumber, wantedTotal) } catch (_: Exception) { failures++; emptyList() }
            if (hits.isEmpty()) hits = try { PriceLookup.search("name:\"$q\"", tcgApiKey) } catch (_: Exception) { failures++; emptyList() }
            if (hits.isNotEmpty()) {
                alts += hits
                if (alts.size >= 8) break
            }
        }
        if (alts.isEmpty()) {
            val why = when {
                failures > 0 && failures >= names.size -> "Kunde inte nå kortdatabasen. Kontrollera att du är uppkopplad och försök igen."
                names.isEmpty() && findNumbers(text).isEmpty() -> "Kunde inte läsa varken kortets namn eller nummer. Gå närmare så att texten syns skarpt."
                else -> "Kunde inte hitta kortet (läste: ${names.take(3).joinToString(", ").ifBlank { "–" }})."
            }
            return Result(emptyList(), why, r.listing)
        }
        val cond = condition(text)
        val variant = variant(text)
        // Kort med rätt nummer eller samma setstorlek först, annars nyast först (API:t sorterar redan så).
        val sorted = alts.distinctBy { it.optString("id") }.sortedByDescending { c ->
            var s = 0
            if (wantedNumber != null && c.optString("number").trimStart('0') == wantedNumber) s += 2
            if (wantedTotal != null && c.optJSONObject("set")?.optInt("printedTotal") == wantedTotal) s += 1
            // Setets namn står i rubriken (t.ex. "Obsidian Flames", "151").
            val setName = norm(c.optJSONObject("set")?.optString("name") ?: "")
            if (setName.length >= 3 && " $normText ".contains(" $setName ")) s += 1
            s
        }.take(8)
        // Rätt namn och rätt nummer = säker träff, inget behov att välja.
        val sure = sorted.firstOrNull { c ->
            wantedNumber != null && c.optString("number").trimStart('0') == wantedNumber &&
                (wantedTotal == null || c.optJSONObject("set")?.optInt("printedTotal") == wantedTotal)
        }
        val priced = (if (sure != null) listOf(sure) else sorted).map { m ->
            PriceLookup.priceMatched(
                FoundCard(
                    name = m.optString("name"), nameEn = m.optString("name"),
                    setEn = m.optJSONObject("set")?.optString("name") ?: "",
                    setCode = m.optJSONObject("set")?.optString("ptcgoCode") ?: "",
                    number = m.optString("number"), language = "", variant = variant,
                    condition = if (cond == "okänt") "NM" else cond, graded = null, quantity = 1,
                    confidence = if (sure != null) 0.8 else 0.4, estimatedValueEur = null, notes = "",
                ), m, rates
            )
        }
        if (sure != null) return Result(priced, "", r.listing)
        val note = "Hittade ${sorted.first().optString("name")}. Tryck på rätt version nedan (numret längst ner på kortet visar vilken)."
        return Result(emptyList(), note, r.listing, priced)
    }

    fun scanText(text: String, tcgApiKey: String, rates: PriceLookup.Rates): Result {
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
            var candidates = try { TcgDex.byNumber(num, total) } catch (_: Exception) { emptyList() }
            if (candidates.isEmpty()) candidates = try { PriceLookup.search(q, tcgApiKey) } catch (_: Exception) { emptyList() }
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
            if (numbers.isEmpty()) add("Kortnumret syntes inte.")
            else if (unmatched > 0) add("$unmatched nummer kunde inte kopplas till ett kort.")
            if (cards.any { it.card.notes.isNotEmpty() }) add("Skicket stod inte i texten, så Near Mint-pris används.")
        }.joinToString(" ")
        return Result(cards, notes, listing)
    }
}
