package se.robin.pokemonskanner

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Prishistorik: översikt med ett kort per rad, och en detaljtabell per kort
 * med varje skanning. Visar också Cardmarkets 7- och 30-dagarssnitt så att
 * man ser om priset är på väg upp eller ner.
 */
class HistoryActivity : Activity() {

    companion object { const val EXTRA_KEY = "card_key" }

    private val sv = Locale("sv", "SE")
    private val kr = NumberFormat.getInstance(sv).apply { maximumFractionDigits = 0 }
    private val dateFmt = SimpleDateFormat("d MMM yyyy HH:mm", sv)
    private val shortDate = SimpleDateFormat("d MMM", sv)
    private lateinit var db: HistoryDb

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = HistoryDb(this)
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun render() {
        val key = intent.getStringExtra(EXTRA_KEY)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        if (key == null) overview(root) else detail(root, key)
        setContentView(ScrollView(this).apply { addView(root); setBackgroundColor(Color.WHITE) })
    }

    private fun tv(t: String, size: Float = 14f, bold: Boolean = false, color: Int = Color.rgb(30, 30, 30)) =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun cell(t: String, bold: Boolean = false, color: Int = Color.rgb(30, 30, 30), end: Boolean = true) =
        tv(t, 13f, bold, color).apply {
            setPadding(dp(6), dp(8), dp(6), dp(8))
            gravity = if (end) Gravity.END else Gravity.START
        }

    private fun sek(v: Double?) = v?.let { "${kr.format(it)} kr" } ?: "–"

    /** Cardmarket-snitt (NM, EUR) omräknat till kr. */
    private fun cmSek(eur: Double?, r: HistoryRow) = eur?.let { sek(it * r.sekPerEur) } ?: "–"

    private fun change(now: Double?, before: Double?): Pair<String, Int> {
        if (now == null || before == null || before <= 0) return "–" to Color.GRAY
        val pct = (now - before) / before * 100
        val arrow = when { pct > 0.5 -> "▲"; pct < -0.5 -> "▼"; else -> "•" }
        val color = when { pct > 0.5 -> Color.rgb(0, 140, 60); pct < -0.5 -> Color.rgb(200, 30, 40); else -> Color.GRAY }
        return "$arrow ${"%+.0f".format(sv, pct)} %" to color
    }

    /** Cardmarkets kortsiktiga trend: 7-dagarssnitt jämfört med 30-dagarssnitt. */
    private fun marketTrend(r: HistoryRow): Pair<String, Int> {
        val a7 = r.avg7Eur; val a30 = r.avg30Eur
        if (a7 == null || a30 == null || a30 <= 0) return "–" to Color.GRAY
        val pct = (a7 - a30) / a30 * 100
        return when {
            pct > 5 -> "Stiger" to Color.rgb(0, 140, 60)
            pct < -5 -> "Sjunker" to Color.rgb(200, 30, 40)
            else -> "Stabil" to Color.GRAY
        }
    }

    private fun header(vararg cols: String) = TableRow(this).apply {
        setBackgroundColor(Color.rgb(245, 245, 245))
        cols.forEachIndexed { i, c -> addView(cell(c, bold = true, color = Color.DKGRAY, end = i > 0)) }
    }

    private fun overview(root: LinearLayout) {
        val list = db.summaries()
        root.addView(tv("Prishistorik", 24f, true))
        root.addView(tv("${db.scanCount()} skanningar · ${list.size} olika kort", 13f, color = Color.GRAY))

        if (list.isEmpty()) {
            root.addView(tv("\nInga skanningar sparade än. Varje gång du skannar sparas korten och priset här, så att du kan följa hur priset ändras.", 14f, color = Color.DKGRAY))
            return
        }

        val total = list.sumOf { (it.latest.valueSek ?: 0.0) * it.latest.quantity }
        root.addView(tv("Senaste värde för alla kort: ${sek(total)}", 14f, true).apply { setPadding(0, dp(8), 0, dp(8)) })
        root.addView(tv("Ändring = mot förra gången du skannade kortet. Marknad = Cardmarkets 7-dagarssnitt jämfört med 30-dagarssnitt. Tryck på ett kort för alla skanningar.", 12f, color = Color.GRAY))

        val table = TableLayout(this).apply { setColumnShrinkable(0, true); setPadding(0, dp(10), 0, 0) }
        table.addView(header("Kort", "Senast", "Ändring", "CM 7 d", "CM 30 d", "Marknad", "Skannat"))
        list.forEachIndexed { i, s ->
            val r = s.latest
            val (chg, chgColor) = change(r.valueSek, s.previous?.valueSek)
            val (trend, trendColor) = marketTrend(r)
            val row = TableRow(this).apply {
                if (i % 2 == 1) setBackgroundColor(Color.rgb(250, 250, 250))
                addView(LinearLayout(this@HistoryActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    addView(tv(r.name, 14f, true).apply { maxWidth = dp(170) })
                    addView(tv(listOf(r.setName, r.number.ifBlank { null }?.let { "#$it" }, r.condition).filterNotNull().filter { it.isNotBlank() }.joinToString(" · "), 11f, color = Color.GRAY).apply { maxWidth = dp(170) })
                })
                addView(cell(sek(r.valueSek), bold = true))
                addView(cell(chg, color = chgColor))
                addView(cell(cmSek(r.avg7Eur, r)))
                addView(cell(cmSek(r.avg30Eur, r)))
                addView(cell(trend, color = trendColor))
                addView(cell("${s.scans}× · ${shortDate.format(Date(r.time))}", color = Color.GRAY))
                setOnClickListener {
                    startActivity(Intent(this@HistoryActivity, HistoryActivity::class.java).putExtra(EXTRA_KEY, r.cardKey))
                }
            }
            table.addView(row)
        }
        root.addView(HorizontalScrollView(this).apply { addView(table) })

        val listings = db.listings()
        if (listings.isNotEmpty()) {
            root.addView(tv("Skannade annonser", 18f, true).apply { setPadding(0, dp(24), 0, dp(4)) })
            root.addView(tv("Annonsens pris (inkl. frakt) jämfört med kortens värde när du skannade.", 12f, color = Color.GRAY))
            val lt = TableLayout(this).apply { setColumnShrinkable(1, true); setPadding(0, dp(8), 0, 0) }
            lt.addView(header("Datum", "Annons", "Pris", "Värde", "Skillnad"))
            listings.forEachIndexed { i, l ->
                val price = l.priceSek + (l.shippingSek ?: 0.0)
                val diff = l.valueSek - price
                val color = when {
                    l.valueSek <= 0 -> Color.GRAY
                    price <= l.valueSek * 0.85 -> Color.rgb(0, 140, 60)
                    price <= l.valueSek * 1.15 -> Color.rgb(180, 120, 0)
                    else -> Color.rgb(200, 30, 40)
                }
                lt.addView(TableRow(this).apply {
                    if (i % 2 == 1) setBackgroundColor(Color.rgb(250, 250, 250))
                    addView(cell(shortDate.format(Date(l.time)), end = false))
                    addView(cell(l.title.ifBlank { "(utan rubrik)" } + if (l.type.isNotBlank()) " · ${l.type}" else "", end = false).apply { maxWidth = dp(200) })
                    addView(cell(sek(price)))
                    addView(cell(sek(l.valueSek)))
                    addView(cell((if (diff >= 0) "+" else "−") + sek(kotlin.math.abs(diff)), bold = true, color = color))
                })
            }
            root.addView(HorizontalScrollView(this).apply { addView(lt) })
        }

        root.addView(Button(this).apply {
            text = "Rensa historik"
            setOnClickListener {
                AlertDialog.Builder(this@HistoryActivity)
                    .setMessage("Ta bort alla sparade skanningar?")
                    .setPositiveButton("Ta bort") { _, _ -> db.clear(); render() }
                    .setNegativeButton("Avbryt", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
    }

    private fun detail(root: LinearLayout, key: String) {
        val rows = db.rowsFor(key)
        if (rows.isEmpty()) { root.addView(tv("Inga skanningar för kortet.")); return }
        val r0 = rows.first()
        root.addView(tv(r0.name, 24f, true))
        root.addView(tv(listOf(r0.setName, r0.number.ifBlank { null }?.let { "#$it" }, r0.variant, r0.condition).filterNotNull().filter { it.isNotBlank() }.joinToString(" · "), 13f, color = Color.GRAY))

        val values = rows.mapNotNull { it.valueSek }
        if (values.isNotEmpty()) {
            val oldest = rows.last().valueSek
            val (chg, color) = change(r0.valueSek, oldest)
            root.addView(tv("Senast ${sek(r0.valueSek)} · lägst ${sek(values.min())} · högst ${sek(values.max())}", 14f, true).apply { setPadding(0, dp(10), 0, 0) })
            if (rows.size > 1) root.addView(tv("Sedan första skanningen: $chg", 13f, color = color))
        }
        val (trend, trendColor) = marketTrend(r0)
        if (trend != "–") root.addView(tv("Cardmarket just nu: $trend (7 d ${cmSek(r0.avg7Eur, r0)} mot 30 d ${cmSek(r0.avg30Eur, r0)}, NM)", 13f, color = trendColor))

        val table = TableLayout(this).apply { setPadding(0, dp(12), 0, 0) }
        table.addView(header("Datum", "Värde", "Trend €", "7 d €", "30 d €", "Källa"))
        rows.forEachIndexed { i, r ->
            table.addView(TableRow(this).apply {
                if (i % 2 == 1) setBackgroundColor(Color.rgb(250, 250, 250))
                addView(cell(dateFmt.format(Date(r.time)), end = false))
                addView(cell(sek(r.valueSek), bold = true))
                addView(cell(r.trendEur?.let { "%.2f".format(sv, it) } ?: "–"))
                addView(cell(r.avg7Eur?.let { "%.2f".format(sv, it) } ?: "–"))
                addView(cell(r.avg30Eur?.let { "%.2f".format(sv, it) } ?: "–"))
                addView(cell(when (r.source) { "cardmarket" -> "Cardmarket"; "tcgplayer" -> "TCGplayer"; "claude" -> "Uppskattning"; else -> "–" }, color = Color.GRAY))
            })
        }
        root.addView(HorizontalScrollView(this).apply { addView(table) })

        r0.url?.let { url ->
            root.addView(Button(this).apply {
                text = "Öppna på Cardmarket"
                setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            })
        }
        root.addView(tv("Värde = Cardmarket trend × skick, i kronor. Euro-kolumnerna är Cardmarkets priser för NM.", 11f, color = Color.GRAY).apply { setPadding(0, dp(12), 0, 0) })
    }
}
