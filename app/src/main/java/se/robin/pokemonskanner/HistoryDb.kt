package se.robin.pokemonskanner

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import se.robin.pokemonskanner.core.PricedCard

/** En sparad rad: ett kort vid ett skanningstillfälle. */
data class HistoryRow(
    val time: Long,
    val cardKey: String,
    val name: String,
    val setName: String,
    val number: String,
    val variant: String,
    val condition: String,
    val quantity: Int,
    val valueSek: Double?,
    val trendEur: Double?,
    val avg7Eur: Double?,
    val avg30Eur: Double?,
    val sekPerEur: Double,
    val source: String,
    val url: String?,
)

/** En skannad annons med pris och kortens sammanlagda värde. */
data class ListingRow(
    val time: Long, val title: String, val type: String,
    val priceSek: Double, val shippingSek: Double?, val valueSek: Double,
)

/** Sammanställning per kort för översiktstabellen. */
data class CardSummary(
    val latest: HistoryRow,
    val previous: HistoryRow?,
    val first: HistoryRow,
    val scans: Int,
)

/** Lokal databas (SQLite) med alla skanningar. Ligger bara i telefonen. */
class HistoryDb(context: Context) : SQLiteOpenHelper(context, "historik.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE scans (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                time INTEGER NOT NULL,
                card_key TEXT NOT NULL,
                name TEXT, set_name TEXT, number TEXT, variant TEXT, condition TEXT,
                quantity INTEGER, value_sek REAL, trend_eur REAL, avg7_eur REAL, avg30_eur REAL,
                sek_per_eur REAL, source TEXT, url TEXT)"""
        )
        db.execSQL("CREATE INDEX idx_scans_key ON scans(card_key, time)")
        createListings(db)
    }

    private fun createListings(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS listings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                time INTEGER NOT NULL, title TEXT, price_type TEXT,
                price_sek REAL, shipping_sek REAL, value_sek REAL)"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createListings(db)
    }

    fun saveListing(time: Long, title: String, type: String, priceSek: Double, shippingSek: Double?, valueSek: Double) {
        writableDatabase.insert("listings", null, ContentValues().apply {
            put("time", time); put("title", title); put("price_type", type)
            put("price_sek", priceSek); shippingSek?.let { put("shipping_sek", it) }; put("value_sek", valueSek)
        })
    }

    fun listings(): List<ListingRow> =
        readableDatabase.rawQuery("SELECT * FROM listings ORDER BY time DESC LIMIT 200", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    fun d(col: String) = c.getColumnIndexOrThrow(col).let { if (c.isNull(it)) null else c.getDouble(it) }
                    add(ListingRow(
                        time = c.getLong(c.getColumnIndexOrThrow("time")),
                        title = c.getString(c.getColumnIndexOrThrow("title")) ?: "",
                        type = c.getString(c.getColumnIndexOrThrow("price_type")) ?: "",
                        priceSek = d("price_sek") ?: 0.0, shippingSek = d("shipping_sek"), valueSek = d("value_sek") ?: 0.0,
                    ))
                }
            }
        }

    fun saveScan(cards: List<PricedCard>, time: Long = System.currentTimeMillis()) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in cards) {
                val k = p.card
                val name = (p.matchedName ?: k.nameEn.ifBlank { k.name }).trim()
                if (name.isEmpty()) continue
                val set = (p.matchedSet ?: k.setEn).trim()
                val number = (p.matchedNumber ?: k.number).trim()
                val cond = (k.graded ?: k.condition).trim()
                val key = listOf(name, set, number, k.variant, cond).joinToString("|") { it.lowercase().trim() }
                db.insert("scans", null, ContentValues().apply {
                    put("time", time); put("card_key", key)
                    put("name", name); put("set_name", set); put("number", number)
                    put("variant", k.variant); put("condition", cond); put("quantity", k.quantity)
                    p.valueSek?.let { put("value_sek", it) }
                    p.trendEur?.let { put("trend_eur", it) }
                    p.avg7Eur?.let { put("avg7_eur", it) }
                    p.avg30Eur?.let { put("avg30_eur", it) }
                    put("sek_per_eur", p.sekPerEur); put("source", p.source); put("url", p.cardmarketUrl)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun Cursor.row(): HistoryRow {
        fun d(c: String) = getColumnIndexOrThrow(c).let { if (isNull(it)) null else getDouble(it) }
        fun s(c: String) = getString(getColumnIndexOrThrow(c)) ?: ""
        return HistoryRow(
            time = getLong(getColumnIndexOrThrow("time")),
            cardKey = s("card_key"), name = s("name"), setName = s("set_name"), number = s("number"),
            variant = s("variant"), condition = s("condition"),
            quantity = getInt(getColumnIndexOrThrow("quantity")),
            valueSek = d("value_sek"), trendEur = d("trend_eur"), avg7Eur = d("avg7_eur"), avg30Eur = d("avg30_eur"),
            sekPerEur = d("sek_per_eur") ?: 11.0, source = s("source"),
            url = s("url").ifBlank { null },
        )
    }

    /** Alla rader för ett kort, nyast först. */
    fun rowsFor(key: String): List<HistoryRow> =
        readableDatabase.rawQuery("SELECT * FROM scans WHERE card_key = ? ORDER BY time DESC", arrayOf(key)).use { c ->
            buildList { while (c.moveToNext()) add(c.row()) }
        }

    /** En rad per kort, senast skannade först. */
    fun summaries(): List<CardSummary> {
        val all = readableDatabase.rawQuery("SELECT * FROM scans ORDER BY time DESC", null).use { c ->
            buildList { while (c.moveToNext()) add(c.row()) }
        }
        return all.groupBy { it.cardKey }.values.map { rows ->
            // Samma skanningstillfälle kan innehålla kortet flera gånger – räkna tillfällen.
            val byTime = rows.distinctBy { it.time }
            CardSummary(latest = byTime.first(), previous = byTime.getOrNull(1), first = byTime.last(), scans = byTime.size)
        }.sortedByDescending { it.latest.time }
    }

    fun scanCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(DISTINCT time) FROM scans", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun clear() {
        writableDatabase.delete("scans", null, null)
        writableDatabase.delete("listings", null, null)
    }
}
