package se.robin.pokemonskanner.core

/** Ett kort som Claude har hittat på skärmdumpen. */
data class FoundCard(
    val name: String,
    val nameEn: String,
    val setEn: String,
    val setCode: String,
    val number: String,
    val language: String,
    val variant: String,
    val condition: String,
    val graded: String?,
    val quantity: Int,
    val confidence: Double,
    val estimatedValueEur: Double?,
    val notes: String,
)

/** Priset i annonsen som skannades (om det fanns ett). */
data class ListingPrice(
    val amount: Double,
    val currency: String,
    /** t.ex. "utropspris", "nuvarande bud", "köp nu", "fast pris". */
    val type: String,
    val shipping: Double?,
    val title: String,
)

data class ScanResult(
    val cards: List<FoundCard>,
    val lotNotes: String,
    val model: String,
    val listing: ListingPrice? = null,
)

/** Pris för ett kort efter uppslag. */
data class PricedCard(
    val card: FoundCard,
    val matchedName: String?,
    val matchedSet: String?,
    val matchedNumber: String?,
    val trendEur: Double?,
    /** Cardmarkets snittpris senaste 7 resp. 30 dagarna (EUR, NM). */
    val avg7Eur: Double?,
    val avg30Eur: Double?,
    val usd: Double?,
    /** Värde i SEK per exemplar, justerat för skick. */
    val valueSek: Double?,
    /** "cardmarket", "tcgplayer" eller "claude" (Claudes egen uppskattning). */
    val source: String,
    val cardmarketUrl: String?,
    /** SEK per EUR vid skanningen. */
    val sekPerEur: Double,
)
