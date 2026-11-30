package se.robin.pokemonskanner

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import se.robin.pokemonskanner.core.FreeScanner
import se.robin.pokemonskanner.core.ListingPrice
import se.robin.pokemonskanner.core.PriceLookup
import se.robin.pokemonskanner.core.PricedCard
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Det som läses från skärmen: skärmbild (JPEG, base64) och/eller text som syns på skärmen. */
class Capture(val jpegBase64: String?, val screenText: String)

/** Var skärmen hämtas ifrån: tillgänglighetstjänsten eller skärminspelningen. */
interface ScreenSource {
    /** Anropas på huvudtråden medan bollen är dold. callback får anropas på valfri tråd. */
    fun capture(callback: (Capture?) -> Unit)
    fun unavailableMessage(): String
    fun stop()
}

fun screenSize(wm: WindowManager): Pair<Int, Int> {
    return if (android.os.Build.VERSION.SDK_INT >= 30) {
        val b = wm.maximumWindowMetrics.bounds
        b.width() to b.height()
    } else {
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
        m.widthPixels to m.heightPixels
    }
}

/**
 * Pokébollen och panelerna ovanpå andra appar. Används både av
 * tillgänglighetstjänsten (smidigt läge) och av skärminspelningen (reserv).
 */
class OverlayController(
    private val ctx: Context,
    private val windowType: Int,
    private val source: ScreenSource,
) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = ctx.getSystemService(WindowManager::class.java)!!
    private val settings = Settings(ctx)

    private var bubble: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var busy = false
    private var lastResults: View? = null

    private val sek: NumberFormat = NumberFormat.getInstance(Locale("sv", "SE")).apply { maximumFractionDigits = 0 }

    val isShowing get() = bubble != null

    fun show() { if (bubble == null) addBubble() }

    fun hide() {
        wantVisible = false
        removePanel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
    }

    /** Vid rotation: håll bollen inom skärmen. */
    fun onConfigurationChanged() {
        val p = bubbleParams ?: return
        val b = bubble ?: return
        if (dockSide == 1 || savedDock == 1) p.x = screenSize(wm).first - p.width
        clampBubble(p)
        try { if (b.isAttachedToWindow) wm.updateViewLayout(b, p) } catch (_: Exception) {}
    }

    // ---------- Bubblan ----------

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun overlayType() = windowType

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val size = dp(60)
        val view = PokeballView(ctx)
        val params = WindowManager.LayoutParams(
            size, size, overlayType(),
            // Fönstret hålls alltid helt inom skärmen; "gömd mot kanten" görs genom att
            // bara rita bollen förskjuten (fungerar likadant på Samsung och Xiaomi).
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = settings.bubbleX
            y = settings.bubbleY
        }
        clampBubble(params)
        dockSide = sideFor(params)
        applyDock(view)

        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var dragging = false; var downTime = 0L
        val longPress = Runnable { if (!dragging) onBubbleTap() }

        view.setOnTouchListener { _, e ->
            try {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y
                        dragging = false; downTime = System.currentTimeMillis()
                        main.postDelayed(longPress, 600)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                            dragging = true
                            main.removeCallbacks(longPress)
                            savedDock = 0
                            dockSide = 0
                            applyDock(view)
                        }
                        if (dragging) {
                            params.x = startX + dx.toInt(); params.y = startY + dy.toInt()
                            clampBubble(params)
                            updateBubble()
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        main.removeCallbacks(longPress)
                        if (dragging) {
                            dockSide = sideFor(params)
                            if (dockSide != 0) params.x = if (dockSide < 0) 0 else screenSize(wm).first - params.width
                            applyDock(view)
                            updateBubble()
                            settings.bubbleX = params.x; settings.bubbleY = params.y
                        } else if (System.currentTimeMillis() - downTime < 600) {
                            onBubbleTap()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        main.removeCallbacks(longPress)
                        if (dragging) { clampBubble(params); updateBubble() }
                    }
                }
            } catch (ex: Exception) {
                CrashLog.save(ctx, ex)
            }
            true
        }
        // Om systemet tar bort bollens fönster (t.ex. MIUI) läggs den tillbaka.
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                if (bubble === v && wantVisible) main.postDelayed({
                    if (bubble === v && wantVisible && !v.isAttachedToWindow) {
                        try { wm.addView(v, params) } catch (ex: Exception) { CrashLog.save(ctx, ex) }
                    }
                }, 300)
            }
        })
        wantVisible = true
        wm.addView(view, params)
        bubble = view
        bubbleParams = params
    }

    /** false när bollen stängs med flit (så att den inte läggs tillbaka). */
    private var wantVisible = false

    private fun updateBubble() {
        val b = bubble ?: return
        val p = bubbleParams ?: return
        try { if (b.isAttachedToWindow) wm.updateViewLayout(b, p) } catch (ex: Exception) { CrashLog.save(ctx, ex) }
    }

    /** Hur stor del av bollen som göms bakom kanten när den läggs mot en sida. */
    private val hiddenPart = 0.6f

    /** -1 = gömd mot vänster kant, 1 = mot höger kant, 0 = fri. */
    private var dockSide = 0

    /** Fönstret hålls alltid helt inom skärmen. */
    fun clampBubble(p: WindowManager.LayoutParams) {
        val (w, h) = screenSize(wm)
        p.x = p.x.coerceIn(0, max(0, w - p.width))
        p.y = p.y.coerceIn(0, max(0, h - p.height))
    }

    /** Släpps bollen nära vänster eller höger kant göms ungefär 60 % av den bakom kanten. */
    private fun sideFor(p: WindowManager.LayoutParams): Int {
        val (w, _) = screenSize(wm)
        val zone = p.width / 2
        return when {
            p.x < zone -> -1
            p.x + p.width > w - zone -> 1
            else -> 0
        }
    }

    private fun applyDock(v: View? = bubble) {
        v ?: return
        val size = bubbleParams?.width ?: dp(60)
        v.animate().translationX(dockSide * size * hiddenPart).setDuration(150).start()
    }

    /** Var bollen låg gömd innan den gled ut för menyn (0 = inte gömd). */
    private var savedDock = 0

    /** Tryck på bollen: den glider ut från kanten och skannermenyn visas. */
    private fun onBubbleTap() {
        if (busy) return
        if (panel != null) { removePanel(); return }
        // Trycket på bollen stängde nyss panelen (räknades som tryck utanför) – öppna inte igen.
        if (System.currentTimeMillis() - outsideDismissAt < 700) return
        if (dockSide != 0) {
            savedDock = dockSide
            dockSide = 0
            applyDock()
        }
        showMenu()
    }

    /** När menyn/resultatet stängs går bollen tillbaka in mot kanten. */
    private fun redock() {
        if (savedDock == 0) return
        dockSide = savedDock
        savedDock = 0
        applyDock()
    }

    // ---------- Skanning ----------

    fun scan() {
        if (busy) return
        busy = true
        removePanel()
        // Göm bollen så den inte kommer med på bilden, vänta på en ny bildruta.
        bubble?.visibility = View.INVISIBLE
        main.postDelayed({
            try {
                source.capture { cap -> main.post { onCaptured(cap) } }
            } catch (e: Exception) {
                onCaptured(null)
            }
        }, 400)
    }

    private fun onCaptured(cap: Capture?) {
        bubble?.visibility = View.VISIBLE
        if (cap == null || (cap.jpegBase64 == null && cap.screenText.isBlank())) {
            busy = false
            showMessage(source.unavailableMessage())
            return
        }
        showStatus("Läser texten på skärmen (tar några sekunder)…")
        Thread { runScan(cap) }.start()
    }

    private fun runScan(cap: Capture) {
        try {
            runFreeScan(cap)
        } catch (e: Exception) {
            main.post { busy = false; showMessage(e.message ?: "Något gick fel.") }
        }
    }

    /** Gratisläget: textigenkänning i telefonen + kortnummer → pokemontcg.io. */
    private fun runFreeScan(cap: Capture) {
        val ocr = cap.jpegBase64?.let { try { TextOcr.recognize(it) } catch (ex: Exception) { CrashLog.save(ctx, ex); emptyList() } } ?: emptyList()
        main.post { showStatus("Slår upp korten…") }
        val rates = settings.rates()
        val r = FreeScanner.scan(cap.screenText, ocr, settings.tcgApiKey, rates)
        finish(r.cards, r.notes, r.listing, rates, r.alternatives)
    }

    private fun finish(priced: List<PricedCard>, notes: String, listingRaw: ListingPrice?, rates: PriceLookup.Rates, alternatives: List<PricedCard> = emptyList()) {
        val listing = listingRaw?.let { l -> PriceLookup.listingSek(l, rates)?.let { (price, ship) -> Listing(l, price, ship) } }
        if (priced.isEmpty() && alternatives.isNotEmpty()) {
            main.post { busy = false; showResults(emptyList(), notes, listing, alternatives) }
            return
        }
        // Spara i prishistoriken.
        if (priced.isNotEmpty()) try {
            val db = HistoryDb(ctx)
            val time = System.currentTimeMillis()
            db.saveScan(priced, time)
            listing?.let { db.saveListing(time, it.source.title, it.source.type, it.priceSek, it.shippingSek, priced.sumOf { p -> (p.valueSek ?: 0.0) * p.card.quantity }) }
        } catch (_: Exception) {}
        main.post { busy = false; showResults(priced, notes, listing) }
    }

    /** Användaren valde rätt kort bland namnträffarna. */
    private fun chooseAlternative(p: PricedCard, listing: Listing?) {
        Thread {
            try {
                val db = HistoryDb(ctx)
                val time = System.currentTimeMillis()
                db.saveScan(listOf(p), time)
                listing?.let { db.saveListing(time, it.source.title, it.source.type, it.priceSek, it.shippingSek, (p.valueSek ?: 0.0)) }
            } catch (_: Exception) {}
        }.start()
        showResults(listOf(p), "", listing)
    }

    // ---------- Paneler ----------

    private fun panelParams(): WindowManager.LayoutParams {
        val (w, h) = screenSize(wm)
        val width = min((w * 0.94).toInt(), dp(440))
        return WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (h * 0.08).toInt()
        }
    }

    private fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(12))
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.WHITE) }
        elevation = dp(10).toFloat()
    }

    private fun text(t: String, size: Float = 14f, bold: Boolean = false, color: Int = Color.rgb(30, 30, 30)) =
        TextView(ctx).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun buttonRow(vararg buttons: Pair<String, () -> Unit>) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(8), 0, 0)
        buttons.forEach { (label, action) ->
            addView(Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
                text = label; setTextColor(Color.rgb(200, 25, 35)); setOnClickListener { action() }
            })
        }
    }

    private var outsideDismissAt = 0L

    private fun setPanel(view: View) {
        // Byt panel utan att bollen åker tillbaka in mot kanten.
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null
        // Hela panelen stängs genom att trycka utanför.
        view.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) { outsideDismissAt = System.currentTimeMillis(); removePanel(); true } else false
        }
        wm.addView(view, panelParams())
        panel = view
    }

    private fun removePanel() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null
        if (!busy) redock()
    }

    private fun showStatus(msg: String) {
        val c = card()
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ProgressBar(ctx).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(28), dp(28)))
        row.addView(text("  $msg", 15f))
        c.addView(row)
        setPanel(c)
        // Statuspanelen ska inte stängas av ett tryck utanför.
        c.setOnTouchListener(null)
    }

    private fun showMessage(msg: String) {
        val c = card()
        c.addView(text("Pokémon-skanner · v${appVersion(ctx)}", 16f, true))
        c.addView(text(msg).apply { setPadding(0, dp(6), 0, 0) })
        c.addView(buttonRow("Stäng" to { removePanel() }, "Skanna igen" to { scan() }))
        setPanel(c)
    }

    private fun openHistory() {
        removePanel()
        ctx.startActivity(Intent(ctx, HistoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun showMenu() {
        val c = card()
        c.addView(text("Pokémon-skanner · v${appVersion(ctx)}", 16f, true))
        c.addView(text("Öppna en annons eller bild med kort och tryck Skanna.", 13f, color = Color.GRAY))
        c.addView(Button(ctx).apply {
            text = "Skanna skärmen"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(Color.rgb(228, 32, 40)) }
            setOnClickListener { scan() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(10) })
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        lastResults?.let { saved -> actions += "Senaste resultat" to { setPanel(saved) } }
        actions += "Historik" to { openHistory() }
        actions += "Stäng av" to { source.stop() }
        actions += "Avbryt" to { removePanel() }
        c.addView(buttonRow(*actions.toTypedArray()))
        setPanel(c)
    }

    /** Annonsens pris omräknat till kronor. */
    class Listing(val source: ListingPrice, val priceSek: Double, val shippingSek: Double?)

    /** Jämför annonsens pris med kortens värde: (rubrik, färg). */
    private fun dealVerdict(priceSek: Double, value: Double): Pair<String, Int> {
        val diff = value - priceSek
        val pct = if (value > 0) diff / value * 100 else 0.0
        val amount = "${sek.format(kotlin.math.abs(diff))} kr"
        return when {
            value <= 0 -> "Kunde inte värdera korten" to Color.GRAY
            priceSek <= value * 0.85 -> "Fynd! $amount under värdet (${"%.0f".format(Locale("sv", "SE"), pct)} %)" to Color.rgb(0, 140, 60)
            priceSek <= value * 1.15 -> "Rimligt pris (${if (diff >= 0) "$amount under" else "$amount över"} värdet)" to Color.rgb(180, 120, 0)
            else -> "För dyrt: $amount över värdet (+${"%.0f".format(Locale("sv", "SE"), -pct)} %)" to Color.rgb(200, 30, 40)
        }
    }

    private fun showResults(cards: List<PricedCard>, lotNotes: String, listing: Listing?, alternatives: List<PricedCard> = emptyList()) {
        val c = card()
        val total = cards.sumOf { (it.valueSek ?: 0.0) * it.card.quantity }
        val count = cards.sumOf { it.card.quantity }
        val unknown = cards.count { it.valueSek == null }

        c.addView(text(if (cards.isEmpty() && alternatives.isNotEmpty()) "Välj rätt kort" else if (cards.isEmpty()) "Inga kort hittades" else "$count kort · ca ${sek.format(total)} kr", 19f, true))
        if (unknown > 0) c.addView(text("$unknown kort saknar pris och ingår inte i summan.", 12f, color = Color.GRAY))
        if (listing != null && cards.isNotEmpty()) {
            val withShip = listing.priceSek + (listing.shippingSek ?: 0.0)
            val type = listing.source.type.ifBlank { "pris" }
            val ship = listing.shippingSek?.let { " + frakt ${sek.format(it)} kr" } ?: ""
            c.addView(text("Annons: ${sek.format(listing.priceSek)} kr ($type)$ship", 14f).apply { setPadding(0, dp(6), 0, 0) })
            val (verdict, color) = dealVerdict(withShip, total)
            c.addView(TextView(ctx).apply {
                text = verdict; textSize = 15f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(color) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            if (type.contains("bud", true)) c.addView(text("Budet kan stiga innan auktionen slutar.", 11f, color = Color.GRAY))
        }

        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        if (alternatives.isNotEmpty() && lotNotes.isNotBlank()) list.addView(text(lotNotes, 13f, color = Color.DKGRAY).apply { setPadding(0, dp(4), 0, dp(4)) })
        cards.forEach { list.addView(cardRow(it)) }
        alternatives.forEach { alt -> list.addView(cardRow(alt) { chooseAlternative(alt, listing) }) }
        if (alternatives.isEmpty() && lotNotes.isNotBlank()) list.addView(text(lotNotes, 13f, color = Color.DKGRAY).apply { setPadding(0, dp(10), 0, 0) })
        list.addView(text("Pris = Cardmarket trend × skick, omräknat till SEK. Kontrollera alltid själv innan du köper.", 11f, color = Color.GRAY).apply { setPadding(0, dp(10), 0, 0) })

        val (_, h) = screenSize(wm)
        val scroll = ScrollView(ctx).apply { addView(list) }
        // Begränsa höjden så panelen inte täcker hela skärmen.
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        val holder = object : FrameLayout(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = (h * 0.62).toInt()
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }
        holder.addView(scroll)
        c.addView(holder)
        c.addView(buttonRow("Historik" to { openHistory() }, "Stäng" to { removePanel() }, "Skanna igen" to { scan() }))
        lastResults = c
        setPanel(c)
    }

    private fun cardRow(p: PricedCard, onPick: (() -> Unit)? = null): View {
        val k = p.card
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(9), 0, dp(9))
        }
        val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = (if (k.quantity > 1) "${k.quantity}× " else "") + k.nameEn.ifBlank { k.name }
        left.addView(text(title, 15f, true))
        val details = listOfNotNull(
            (p.matchedSet ?: k.setEn).ifBlank { null },
            (p.matchedNumber?.let { "#$it" } ?: k.number.ifBlank { null }),
            k.variant.ifBlank { null }?.takeIf { it != "normal" },
            k.graded ?: k.condition.ifBlank { null }?.takeIf { it != "okänt" },
            k.language.ifBlank { null }?.takeIf { !it.startsWith("eng") },
        ).joinToString(" · ")
        if (details.isNotBlank()) left.addView(text(details, 12f, color = Color.DKGRAY))
        val sourceLabel = when (p.source) {
            "cardmarket" -> "Cardmarket trend" + (p.trendEur?.let { " %.2f €".format(Locale("sv", "SE"), it) } ?: "")
            "tcgplayer" -> "TCGplayer (USD)"
            "claude" -> "Uppskattning"
            else -> "Inget pris hittat"
        }
        val warn = if (k.confidence in 0.01..0.59) " · osäker träff" else ""
        left.addView(text(sourceLabel + warn, 11f, color = if (warn.isEmpty()) Color.GRAY else Color.rgb(200, 110, 0)))
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val price = p.valueSek?.let { "${sek.format(it)} kr" } ?: "–"
        row.addView(text(price, 16f, true).apply { gravity = Gravity.END; setPadding(dp(8), 0, 0, 0) })

        if (onPick != null) {
            row.setOnClickListener { onPick() }
            return row
        }
        p.cardmarketUrl?.let { url ->
            row.setOnClickListener {
                removePanel()
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        return row
    }
}
