package se.robin.pokemonskanner

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import se.robin.pokemonskanner.core.CardValue
import se.robin.pokemonskanner.core.PricedCard

/** Resultatrutan: vilket kort det är, ungefärligt värde och priset från varje källa. */
class ValuePanel(private val ui: Ui, private val onClose: () -> Unit, private val onHistory: () -> Unit) {
    private val ctx = ui.ctx
    private fun dp(v: Int) = ui.dp(v)

    private fun open(url: String) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        onClose()
    }

    private fun buttons(vararg extra: Pair<String, () -> Unit>) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(6), 0, 0)
        extra.forEach { (label, action) -> addView(ui.flatButton(label) { action() }) }
        addView(ui.flatButton("Historik") { onHistory() })
        addView(ui.redButton("Stäng") { onClose() }.apply { setPadding(dp(20), 0, dp(20), 0) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)).apply { leftMargin = dp(6) })
    }

    fun message(title: String, msg: String): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(ui.text(title, 18f, true))
        addView(ui.text(msg, 14f, color = Color.DKGRAY).apply { setPadding(0, dp(6), 0, 0) })
        addView(buttons())
    }

    fun values(values: List<CardValue>, listing: Listing?): View {
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val total = values.sumOf { (it.estimateSek ?: 0.0) * it.card.card.quantity }
        if (values.size > 1) c.addView(ui.text("${values.size} kort · ca ${ui.kr.format(total)} kr", 20f, true))
        values.forEachIndexed { i, v ->
            if (i > 0) c.addView(View(ctx).apply { setBackgroundColor(Color.rgb(230, 230, 230)) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(8); bottomMargin = dp(8) })
            c.addView(cardBlock(v, big = values.size == 1))
        }
        if (listing != null && total > 0) {
            val withShip = listing.priceSek + (listing.shippingSek ?: 0.0)
            val (verdict, color) = ResultPanel(ui, {}, {}).dealVerdict(withShip, total)
            val ship = listing.shippingSek?.let { " + frakt ${ui.kr.format(it)} kr" } ?: ""
            c.addView(ui.text("Annonsen: ${ui.kr.format(listing.priceSek)} kr$ship", 14f).apply { setPadding(0, dp(10), 0, 0) })
            c.addView(ui.text(verdict, 15f, true, Color.WHITE).apply {
                setPadding(dp(10), dp(6), dp(10), dp(6)); background = ui.pill(color, 10)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        c.addView(ui.text("Ungefärligt värde = mittenvärdet av källorna, för ett rått kort i fint skick. Tryck på en källa för att se den.", 11f, color = Color.GRAY).apply { setPadding(0, dp(10), 0, 0) })
        c.addView(buttons())
        return c
    }

    private fun cardBlock(v: CardValue, big: Boolean): View {
        val p = v.card
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val name = p.matchedName ?: p.card.nameEn.ifBlank { p.card.name }
        val details = listOfNotNull(p.matchedSet?.ifBlank { null }, (p.matchedNumber ?: p.card.number).ifBlank { null }?.let { "#$it" }).joinToString(" · ")
        box.addView(ui.text(name, if (big) 20f else 17f, true))
        if (details.isNotBlank()) box.addView(ui.text(details, 13f, color = Color.DKGRAY))
        val est = v.estimateSek?.let { "ca ${ui.kr.format(it)} kr" } ?: "Inget pris hittades"
        box.addView(ui.text(est, if (big) 30f else 22f, true, if (v.estimateSek != null) Color.rgb(20, 20, 20) else Color.GRAY).apply { setPadding(0, dp(4), 0, dp(4)) })
        if (p.card.confidence in 0.01..0.59) box.addView(ui.text("Osäker träff – kontrollera att det är rätt kort.", 12f, color = Color.rgb(200, 110, 0)))
        for (s in v.sources) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
                s.url?.let { u -> setOnClickListener { open(u) } }
            }
            val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            left.addView(ui.text(s.label + if (s.url != null) " ›" else "", 14f, true))
            left.addView(ui.text(s.detail, 11f, color = Color.GRAY))
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ui.text("${ui.kr.format(s.sek)} kr", 15f, true).apply { gravity = Gravity.END })
            box.addView(row)
        }
        if (v.sources.size in 1..2) box.addView(ui.text("Övriga källor svarade inte eller saknar kortet.", 11f, color = Color.GRAY))
        return box
    }

    /** Bara namnet kunde läsas: låt användaren välja rätt version. */
    fun choose(alternatives: List<PricedCard>, note: String, onPick: (PricedCard) -> Unit): View {
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        c.addView(ui.text("Vilket kort är det?", 19f, true))
        if (note.isNotBlank()) c.addView(ui.text(note, 13f, color = Color.DKGRAY).apply { setPadding(0, dp(4), 0, dp(4)) })
        for (a in alternatives) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
                setOnClickListener { onPick(a) }
            }
            val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            left.addView(ui.text(a.matchedName ?: a.card.name, 15f, true))
            left.addView(ui.text(listOfNotNull(a.matchedSet, a.matchedNumber?.let { "#$it" }).joinToString(" · "), 12f, color = Color.DKGRAY))
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ui.text(a.valueSek?.let { "${ui.kr.format(it)} kr" } ?: "›", 14f).apply { setTypeface(typeface, Typeface.BOLD) })
            c.addView(row)
        }
        c.addView(buttons())
        return c
    }
}
