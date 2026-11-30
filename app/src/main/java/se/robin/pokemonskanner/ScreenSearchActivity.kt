package se.robin.pokemonskanner

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import se.robin.pokemonskanner.core.FreeScanner
import se.robin.pokemonskanner.core.ListingFetcher
import se.robin.pokemonskanner.core.ListingPrice
import se.robin.pokemonskanner.core.OcrLine
import se.robin.pokemonskanner.core.PricedCard
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * "Ringa in och sök": visar skärmen som den såg ut när man höll in sidoknappen
 * (eller bilden från en delad annonslänk). Appen söker direkt på allt som syns,
 * och man kan ringa in ett kort med fingret för att söka bara på det.
 */
class ScreenSearchActivity : Activity() {

    companion object {
        const val EXTRA_SHOT = "shot"
        const val EXTRA_TEXT = "screen_text"
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var ui: Ui
    private lateinit var panel: ResultPanel
    private lateinit var settings: Settings
    private lateinit var image: ImageView
    private lateinit var select: SelectView
    private lateinit var hint: TextView
    private lateinit var sheet: LinearLayout
    private lateinit var sheetContent: FrameLayout

    private var bitmap: Bitmap? = null
    private var screenText = ""
    private var pageListing: ListingPrice? = null
    /** Ökar vid varje ny sökning så att gamla svar ignoreras. */
    @Volatile private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        settings = Settings(this)
        panel = ResultPanel(ui, onRescan = { resetSelection() }, onHistory = { startActivity(Intent(this, HistoryActivity::class.java)) })
        window.statusBarColor = Color.BLACK
        setContentView(buildLayout())
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun dp(v: Int) = ui.dp(v)

    private fun handle(intent: Intent?) {
        intent ?: return
        if (intent.action == Intent.ACTION_SEND) {
            val text = (intent.getStringExtra(Intent.EXTRA_TEXT) ?: "") + "\n" + (intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "")
            intent.action = Intent.ACTION_MAIN
            val url = ListingFetcher.firstUrl(text)
            if (url == null) { showMessage("Ingen länk", "Det som delades innehöll ingen länk till en annons."); return }
            fetchListing(url, text)
            return
        }
        screenText = intent.getStringExtra(EXTRA_TEXT) ?: ""
        val path = intent.getStringExtra(EXTRA_SHOT)
        val bmp = path?.let { try { BitmapFactory.decodeFile(it) } catch (_: Throwable) { null } }
        if (bmp == null) {
            if (screenText.isNotBlank()) { searchWhole(null); return }
            showMessage("Fick ingen skärmbild",
                "Slå på \"Använd skärmbild\" och \"Analysera text på skärmen\" i inställningarna för digital assistent " +
                    "(Inställningar → Appar → Välj standardappar → Digital assistent-app).")
            return
        }
        setImage(bmp)
        searchWhole(bmp)
    }

    // ---------- Layout ----------

    private fun buildLayout(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val match = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        root.addView(image, match)
        select = SelectView(this, onStart = { sheet.visibility = View.GONE }) { rect -> onCircled(rect) }
        root.addView(select, match)

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(28), dp(12), dp(8))
        }
        hint = ui.text("Ringa in kortet med fingret", 14f, false, Color.WHITE).apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = ui.pill(Color.argb(170, 0, 0, 0), 18)
        }
        top.addView(hint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply {
            text = "✕"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = ui.pill(Color.argb(170, 0, 0, 0), 22)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) })
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                val r = dp(22).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            elevation = dp(12).toFloat()
            setPadding(dp(18), dp(8), dp(18), dp(18))
            visibility = View.GONE
            isClickable = true
        }
        sheet.addView(View(this).apply { background = ui.pill(Color.rgb(210, 210, 210), 3) },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10) })
        sheetContent = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = (resources.displayMetrics.heightPixels * 0.5).toInt()
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }
        sheet.addView(sheetContent)
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        return root
    }

    private fun setImage(b: Bitmap) {
        bitmap = b
        image.setImageBitmap(b)
        select.visibility = View.VISIBLE
    }

    private fun showSheet(content: View) {
        sheetContent.removeAllViews()
        sheetContent.addView(ScrollView(this).apply { addView(content) })
        if (sheet.visibility != View.VISIBLE) {
            sheet.visibility = View.VISIBLE
            sheet.translationY = dp(300).toFloat()
            sheet.animate().translationY(0f).setDuration(220).start()
        }
    }

    private fun showMessage(title: String, msg: String) = showSheet(panel.message(title, msg))

    private fun resetSelection() {
        select.clear()
        sheet.visibility = View.GONE
        hint.text = "Ringa in kortet med fingret"
        if (bitmap == null) finish()
    }

    // ---------- Sökning ----------

    /** Söker på hela skärmen: skärmtexten + textigenkänning på skärmbilden. */
    private fun searchWhole(b: Bitmap?) {
        val gen = ++generation
        showSheet(panel.progress("Söker på skärmen…"))
        Thread {
            try {
                val lines = b?.let { TextOcr.thorough(it) } ?: emptyList()
                if (gen != generation) return@Thread
                main.post { if (gen == generation) showSheet(panel.progress("Slår upp kortet…")) }
                deliver(gen, screenText, lines, whole = true)
            } catch (e: Throwable) { fail(gen, e) }
        }.start()
    }

    /** Söker bara på det inringade området (förstorat, så små nummer går att läsa). */
    private fun onCircled(viewRect: RectF) {
        val b = bitmap ?: return
        val inv = Matrix()
        if (!image.imageMatrix.invert(inv)) return
        val r = RectF(viewRect)
        inv.mapRect(r)
        val padX = r.width() * 0.06f
        val padY = r.height() * 0.06f
        val x = max(0, (r.left - padX).roundToInt())
        val y = max(0, (r.top - padY).roundToInt())
        val w = min(b.width - x, (r.width() + 2 * padX).roundToInt())
        val h = min(b.height - y, (r.height() + 2 * padY).roundToInt())
        if (w < 20 || h < 20) return
        val gen = ++generation
        hint.text = "Söker på det du ringade in…"
        showSheet(panel.progress("Läser det inringade…"))
        Thread {
            try {
                val crop = Bitmap.createBitmap(b, x, y, w, h)
                val scale = min(4f, 2000f / max(w, h))
                val big = if (scale > 1.1f) Bitmap.createScaledBitmap(crop, (w * scale).roundToInt(), (h * scale).roundToInt(), true) else crop
                val lines = TextOcr.thorough(big)
                if (big !== crop) big.recycle()
                if (crop !== b) crop.recycle()
                if (gen != generation) return@Thread
                main.post { if (gen == generation) showSheet(panel.progress("Slår upp kortet…")) }
                deliver(gen, "", lines, whole = false)
            } catch (e: Throwable) { fail(gen, e) }
        }.start()
    }

    private fun deliver(gen: Int, text: String, lines: List<OcrLine>, whole: Boolean) {
        val rates = settings.rates()
        val r = FreeScanner.scan(text, lines, "", rates)
        if (gen != generation) return
        val listingRaw = r.listing ?: pageListing ?: if (!whole && screenText.isNotBlank()) FreeScanner.listingPrice(screenText) else null
        val listing = ResultPanel.listingSek(listingRaw, rates)
        if (r.cards.isEmpty() && r.alternatives.isEmpty()) {
            val msg = r.notes.ifBlank { "Kunde inte känna igen något kort." } +
                if (bitmap != null) "\n\nRinga in kortet med fingret, gärna så att både namnet och numret längst ner kommer med." else ""
            main.post { if (gen == generation) showMessage("Hittade inget kort", msg) }
            return
        }
        if (r.cards.isNotEmpty()) try { HistoryDb(this).saveScan(r.cards) } catch (_: Exception) {}
        main.post { if (gen == generation) showResults(r.cards, r.notes, listing, r.alternatives) }
    }

    private fun fail(gen: Int, e: Throwable) {
        CrashLog.save(this, e)
        main.post { if (gen == generation) showMessage("Något gick fel", (e.message ?: e.javaClass.simpleName) + "\n\nKontrollera att du är uppkopplad och försök igen.") }
    }

    private fun showResults(cards: List<PricedCard>, notes: String, listing: Listing?, alternatives: List<PricedCard>) {
        hint.text = "Ringa in ett annat kort för att söka på det"
        showSheet(panel.results(cards, notes, listing, alternatives,
            onPick = { picked ->
                Thread { try { HistoryDb(this).saveScan(listOf(picked)) } catch (_: Exception) {} }.start()
                showResults(listOf(picked), "", listing, emptyList())
            },
            onSaveListing = { price, value ->
                Thread {
                    try { HistoryDb(this).saveListing(System.currentTimeMillis(), listing?.source?.title ?: "", listing?.source?.type ?: "", price, null, value) } catch (_: Exception) {}
                }.start()
            }))
    }

    // ---------- Delad annonslänk ----------

    private fun fetchListing(url: String, sharedText: String) {
        val gen = ++generation
        showSheet(panel.progress("Hämtar annonsen…"))
        Thread {
            try {
                val page = ListingFetcher.fetch(url)
                screenText = listOf(page.title, page.description, sharedText).joinToString("\n")
                pageListing = page.price?.let { ListingPrice(it, page.currency ?: "SEK", "pris", null, page.title) }
                val bitmaps = page.images.take(4).mapNotNull { u ->
                    try {
                        val bytes = ListingFetcher.fetchBytes(u)
                        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                        var sample = 1
                        while (max(o.outWidth, o.outHeight) / (sample * 2) >= 2000) sample *= 2
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    } catch (_: Throwable) { null }
                }
                if (gen != generation) return@Thread
                bitmaps.firstOrNull()?.let { first -> main.post { setImage(first) } }
                main.post { if (gen == generation) showSheet(panel.progress("Läser annonsens bilder…")) }
                val lines = bitmaps.flatMap { try { TextOcr.thorough(it) } catch (_: Throwable) { emptyList() } }
                deliver(gen, screenText, lines, whole = true)
            } catch (e: Throwable) {
                CrashLog.save(this, e)
                main.post {
                    if (gen == generation) showMessage("Kunde inte hämta annonsen",
                        "Sidan släppte inte in appen (${e.message ?: "fel"}).\n\nGör så här i stället: håll in sidoknappen medan annonsen visas, " +
                            "eller håll fingret på bilden → Dela → Pokémon-skanner.")
                }
            }
        }.start()
    }
}

/** Låter användaren ringa in (eller dra en ruta runt) något med fingret. */
class SelectView(context: android.content.Context, private val onStart: () -> Unit, private val onSelected: (RectF) -> Unit) : View(context) {
    private val path = Path()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        maskFilter = BlurMaskFilter(12f, BlurMaskFilter.Blur.NORMAL)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val bounds = RectF()
    private var minX = 0f; private var minY = 0f; private var maxX = 0f; private var maxY = 0f

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        val d = resources.displayMetrics.density
        glow.strokeWidth = 14f * d
        line.strokeWidth = 4f * d
    }

    fun clear() { path.reset(); invalidate() }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(path, glow)
        canvas.drawPath(path, line)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onStart()
                path.reset(); path.moveTo(e.x, e.y)
                minX = e.x; maxX = e.x; minY = e.y; maxY = e.y
            }
            MotionEvent.ACTION_MOVE -> {
                path.lineTo(e.x, e.y)
                minX = min(minX, e.x); maxX = max(maxX, e.x); minY = min(minY, e.y); maxY = max(maxY, e.y)
            }
            MotionEvent.ACTION_UP -> {
                val d = resources.displayMetrics.density
                bounds.set(minX, minY, maxX, maxY)
                if (bounds.width() > 40 * d && bounds.height() > 40 * d) onSelected(RectF(bounds))
                else path.reset()
            }
        }
        invalidate()
        return true
    }
}
