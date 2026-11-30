package se.robin.pokemonskanner

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import se.robin.pokemonskanner.core.ListingPrice
import se.robin.pokemonskanner.core.PriceLookup
import se.robin.pokemonskanner.core.PricedCard
import java.text.NumberFormat
import java.util.Locale

/** Annonsens pris omräknat till kronor. */
class Listing(val source: ListingPrice, val priceSek: Double, val shippingSek: Double?)

/** Små hjälpare för vyer som byggs i kod. */
class Ui(val ctx: Context) {
    val sv = Locale("sv", "SE")
    val kr: NumberFormat = NumberFormat.getInstance(sv).apply { maximumFractionDigits = 0 }
    val red = Color.rgb(228, 32, 40)

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun text(t: String, size: Float = 14f, bold: Boolean = false, color: Int = Color.rgb(30, 30, 30)) =
        TextView(ctx).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    fun pill(color: Int, radius: Int = 22) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(color) }

    fun redButton(label: String, onClick: () -> Unit) = Button(ctx).apply {
        text = label; setTextColor(Color.WHITE); isAllCaps = false; textSize = 15f
        background = pill(red)
        setOnClickListener { onClick() }
    }

    fun flatButton(label: String, onClick: () -> Unit) = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
        text = label; setTextColor(red); isAllCaps = false; textSize = 15f
        setOnClickListener { onClick() }
    }
}

/**
 * Innehållet i resultatarket längst ner på skärmen: kortet/korten med pris i kronor,
 * Cardmarkets snittpriser, och en jämförelse med annonsens pris.
 */
class ResultPanel(
    private val ui: Ui,
    private val onRescan: () -> Unit,
    private val onHistory: () -> Unit,
) {
    private val ctx = ui.ctx
    private fun dp(v: Int) = ui.dp(v)

    fun progress(msg: String): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(ProgressBar(ctx).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(28), dp(28)))
        row.addView(ui.text("  $msg", 15f))
        return row
    }

    fun message(title: String, msg: String): View {
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        c.addView(ui.text(title, 18f, true))
        c.addView(ui.text(msg, 14f, color = Color.DKGRAY).apply { setPadding(0, dp(6), 0, 0) })
        c.addView(buttons())
        return c
    }

    private fun buttons() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(8), 0, 0)
        addView(ui.flatButton("Prishistorik") { onHistory() })
        addView(ui.redButton("Skanna nästa") { onRescan() }.apply { setPadding(dp(18), 0, dp(18), 0) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply { leftMargin = dp(8) })
    }

    /** Jämför annonsens pris med kortens värde: (rubrik, färg). */
    fun dealVerdict(priceSek: Double, value: Double): Pair<String, Int> {
        val diff = value - priceSek
        val pct = if (value > 0) diff / value * 100 else 0.0
        val amount = "${ui.kr.format(kotlin.math.abs(diff))} kr"
        return when {
            value <= 0 -> "Kunde inte värdera korten" to Color.GRAY
            priceSek <= value * 0.85 -> "Fynd! $amount under värdet (${"%.0f".format(ui.sv, pct)} %)" to Color.rgb(0, 140, 60)
            priceSek <= value * 1.15 -> "Rimligt pris (${if (diff >= 0) "$amount under" else "$amount över"} värdet)" to Color.rgb(180, 120, 0)
            else -> "För dyrt: $amount över värdet (+${"%.0f".format(ui.sv, -pct)} %)" to Color.rgb(200, 30, 40)
        }
    }

    /**
     * cards = säkra träffar, alternatives = kort att välja bland när bara namnet gick att läsa.
     * onSaveListing anropas när användaren har skrivit in ett annonspris.
     */
    fun results(
        cards: List<PricedCard>,
        notes: String,
        listing: Listing?,
        alternatives: List<PricedCard>,
        onPick: (PricedCard) -> Unit,
        onSaveListing: (priceSek: Double, valueSek: Double) -> Unit,
    ): View {
        val c = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val total = cards.sumOf { (it.valueSek ?: 0.0) * it.card.quantity }
        val count = cards.sumOf { it.card.quantity }
        val unknown = cards.count { it.valueSek == null }

        val heading = when {
            cards.isEmpty() && alternatives.isNotEmpty() -> "Vilket kort är det?"
            cards.isEmpty() -> "Hittade inget kort"
            count == 1 -> "ca ${ui.kr.format(total)} kr"
            else -> "$count kort · ca ${ui.kr.format(total)} kr"
        }
        c.addView(ui.text(heading, 22f, true))
        if (unknown > 0) c.addView(ui.text("$unknown kort saknar pris och ingår inte i summan.", 12f, color = Color.GRAY))

        if (cards.isEmpty() && alternatives.isNotEmpty() && notes.isNotBlank())
            c.addView(ui.text(notes, 13f, color = Color.DKGRAY).apply { setPadding(0, dp(4), 0, dp(4)) })
        cards.forEach { c.addView(cardRow(it, null)) }
        alternatives.forEach { alt -> c.addView(cardRow(alt) { onPick(alt) }) }

        if (cards.isNotEmpty() && total > 0) c.addView(dealBox(total, listing, onSaveListing))
        if (alternatives.isEmpty() && notes.isNotBlank())
            c.addView(ui.text(notes, 12f, color = Color.DKGRAY).apply { setPadding(0, dp(8), 0, 0) })
        c.addView(ui.text("Pris = Cardmarket trend omräknat till SEK. Tryck på kortet för att öppna Cardmarket. Kontrollera alltid själv innan du köper.", 11f, color = Color.GRAY).apply { setPadding(0, dp(8), 0, 0) })
        c.addView(buttons())
        return c
    }

    /** Skriv in annonsens pris (eller använd det som lästes från bilden) och få fynd / rimligt / för dyrt. */
    private fun dealBox(total: Double, listing: Listing?, onSave: (Double, Double) -> Unit): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = ui.pill(Color.rgb(244, 244, 246), 12)
        }
        box.addView(ui.text("Jämför med annonsen", 14f, true))
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val input = EditText(ctx).apply {
            hint = "Annonspris inkl. frakt"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 16f
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setSingleLine()
            setOnEditorActionListener { v, _, _ ->
                v.clearFocus()
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                    ?.hideSoftInputFromWindow(v.windowToken, 0)
                true
            }
            listing?.let { setText(ui.kr.format(it.priceSek + (it.shippingSek ?: 0.0)).replace(" ", "").replace(" ", "")) }
        }
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(ui.text(" kr", 16f))
        box.addView(row)
        val verdict = TextView(ctx).apply {
            textSize = 15f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        box.addView(verdict, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        listing?.let { if (it.source.type.contains("bud", true)) box.addView(ui.text("Budet kan stiga innan auktionen slutar.", 11f, color = Color.GRAY)) }

        var savedPrice: Double? = null
        fun update() {
            val price = input.text.toString().replace(" ", "").replace(" ", "").replace(',', '.').toDoubleOrNull()
            if (price == null || price <= 0) { verdict.visibility = View.GONE; return }
            val (msg, color) = dealVerdict(price, total)
            verdict.text = msg
            verdict.background = ui.pill(color, 10)
            verdict.visibility = View.VISIBLE
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = update()
        })
        // Spara annonspriset i historiken när man lämnar fältet.
        input.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val price = input.text.toString().replace(" ", "").replace(',', '.').toDoubleOrNull()
                if (price != null && price > 0 && price != savedPrice) { savedPrice = price; onSave(price, total) }
            }
        }
        update()
        return box.also {
            it.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
    }

    private fun cardRow(p: PricedCard, onPick: (() -> Unit)?): View {
        val k = p.card
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
        }
        val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = (if (k.quantity > 1) "${k.quantity}× " else "") + k.nameEn.ifBlank { k.name }
        left.addView(ui.text(title, 16f, true))
        val details = listOfNotNull(
            (p.matchedSet ?: k.setEn).ifBlank { null },
            (p.matchedNumber?.let { "#$it" } ?: k.number.ifBlank { null }),
            k.variant.ifBlank { null }?.takeIf { it != "normal" },
        ).joinToString(" · ")
        if (details.isNotBlank()) left.addView(ui.text(details, 12f, color = Color.DKGRAY))
        val e = { v: Double? -> v?.let { "%.2f €".format(ui.sv, it) } }
        val sourceLabel = when (p.source) {
            "cardmarket" -> listOfNotNull(
                e(p.trendEur)?.let { "Trend $it" },
                e(p.avg7Eur)?.let { "7 d $it" },
                e(p.avg30Eur)?.let { "30 d $it" },
            ).joinToString(" · ").ifBlank { "Cardmarket" }
            "tcgplayer" -> "TCGplayer (USD)"
            else -> "Inget pris hittat"
        }
        val warn = if (k.confidence in 0.01..0.59 && onPick == null) " · osäker träff" else ""
        left.addView(ui.text(sourceLabel + warn, 11f, color = if (warn.isEmpty()) Color.GRAY else Color.rgb(200, 110, 0)))
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val price = p.valueSek?.let { "${ui.kr.format(it)} kr" } ?: "–"
        row.addView(ui.text(price, 17f, true).apply { gravity = Gravity.END; setPadding(dp(8), 0, 0, 0) })

        if (onPick != null) {
            row.setOnClickListener { onPick() }
            return row
        }
        p.cardmarketUrl?.let { url ->
            row.setOnClickListener {
                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
            }
        }
        return row
    }

    companion object {
        fun listingSek(l: ListingPrice?, rates: PriceLookup.Rates): Listing? =
            l?.let { PriceLookup.listingSek(it, rates)?.let { (price, ship) -> Listing(it, price, ship) } }
    }
}
