package se.robin.pokemonskanner

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import se.robin.pokemonskanner.core.FreeScanner
import se.robin.pokemonskanner.core.MarketPrices
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService

/**
 * Appen som telefonens digitala assistent – samma officiella väg som Gemini och
 * "Ringa in och sök" använder. När man håller in sidoknappen (eller sveper från
 * nedre hörnet) ger Android appen en skärmbild och texten som syns på skärmen.
 */
class AssistService : VoiceInteractionService() {
    private val main = Handler(Looper.getMainLooper())
    private var ball: BallOverlay? = null

    private val watchdog = object : Runnable {
        override fun run() {
            try { ball?.ensureShown() } catch (e: Exception) { CrashLog.save(this@AssistService, e) }
            main.postDelayed(this, 3000)
        }
    }

    override fun onReady() {
        super.onReady()
        instance = this
        ball = BallOverlay(this) { scanScreen() }
        main.post(watchdog)
    }

    override fun onShutdown() {
        main.removeCallbacks(watchdog)
        ball?.hide()
        ball = null
        if (instance === this) instance = null
        super.onShutdown()
    }

    /** Pokébollen: be Android om skärmbild + skärmtext, precis som när sidoknappen hålls in. */
    fun scanScreen() {
        ball?.setHidden(true)
        main.postDelayed({
            try {
                showSession(Bundle().apply { putBoolean("ball", true) },
                    VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
            } catch (e: Exception) {
                CrashLog.save(this, e)
            }
        }, 150)
        main.postDelayed({ ball?.setHidden(false) }, 1500)
    }

    /** Visa/göm bollen direkt (anropas från appen när inställningen ändras). */
    fun refreshBall() = ball?.ensureShown()

    companion object {
        @Volatile var instance: AssistService? = null
    }
}

class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)
}

/** Krävs för att appen ska kunna väljas som assistent. Används inte. */
class StubRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {}
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}

/**
 * Det som händer när man trycker på Pokébollen (eller håller in sidoknappen):
 * Android ger en skärmbild och texten på skärmen, appen läser kortets namn och nummer,
 * letar upp priset på Cardmarket, TCGplayer, PriceCharting och eBay och visar
 * ungefärligt värde i en ruta ovanpå annonsen. Tryck utanför rutan för att stänga.
 */
class AssistSession(context: Context) : VoiceInteractionSession(context) {
    private val main = Handler(Looper.getMainLooper())
    private val ui = Ui(context)
    private val settings = Settings(context)
    private val panel = ValuePanel(ui, onClose = { hide() }, onHistory = {
        try { context.startActivity(Intent(context, HistoryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        hide()
    })
    private var screenText: String? = null
    private var screenshot: Bitmap? = null
    private var gotText = false
    private var gotShot = false
    private var started = false
    @Volatile private var generation = 0
    private var content: FrameLayout? = null

    override fun onCreateContentView(): View {
        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(70, 0, 0, 0))
            setOnClickListener { hide() }
        }
        val card = FrameLayout(context).apply {
            background = ui.pill(Color.WHITE, 20)
            elevation = ui.dp(12).toFloat()
            setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(12))
            isClickable = true
        }
        val maxH = (context.resources.displayMetrics.heightPixels * 0.62).toInt()
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }
        val inner = FrameLayout(context)
        scroll.addView(inner)
        card.addView(scroll)
        val w = minOf((context.resources.displayMetrics.widthPixels * 0.94).toInt(), ui.dp(460))
        root.addView(card, FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = ui.dp(36)
        })
        content = inner
        return root
    }

    private fun setPanel(v: View) {
        val c = content ?: return
        c.removeAllViews()
        c.addView(v)
    }

    private fun progress(msg: String) = ResultPanel(ui, {}, {}).progress(msg)

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        try { window?.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) } catch (_: Exception) {}
        generation++
        started = false
        gotText = (showFlags and SHOW_WITH_ASSIST) == 0
        gotShot = (showFlags and SHOW_WITH_SCREENSHOT) == 0
        screenText = null
        screenshot = null
        setPanel(progress("Läser skärmen…"))
        // Vänta högst 2,5 s på skärmbild och text, kör sedan med det som finns.
        val gen = generation
        main.postDelayed({ if (gen == generation) start() }, 2500)
        maybeStart()
    }

    override fun onHide() {
        super.onHide()
        generation++
        main.removeCallbacksAndMessages(null)
    }

    @Deprecated("Deprecated in Java")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        try {
            val sb = StringBuilder()
            structure?.let { s -> for (i in 0 until s.windowNodeCount) collect(s.getWindowNodeAt(i).rootViewNode, sb) }
            screenText = sb.toString().take(12000)
        } catch (e: Exception) {
            CrashLog.save(context, e)
        }
        gotText = true
        maybeStart()
    }

    private fun collect(node: AssistStructure.ViewNode?, sb: StringBuilder) {
        node ?: return
        if (sb.length > 12000) return
        val t = node.text?.toString()?.trim()
        if (!t.isNullOrEmpty()) sb.append(t).append('\n')
        else node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length < 300 }?.let { sb.append(it).append('\n') }
        for (i in 0 until node.childCount) collect(node.getChildAt(i), sb)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        this.screenshot = screenshot
        gotShot = true
        maybeStart()
    }

    private fun maybeStart() {
        if (gotText && gotShot) main.post { start() }
    }

    private fun start() {
        if (started) return
        started = true
        val gen = generation
        val shot = screenshot
        val text = screenText ?: ""
        if (shot == null && text.isBlank()) {
            setPanel(panel.message("Fick inte se skärmen",
                "Slå på \"Använd skärmbild\" och \"Analysera text på skärmen\" i inställningarna för digital assistent-app " +
                    "(Inställningar → Appar → Välj standardappar → Digital assistent-app → kugghjulet)."))
            return
        }
        setPanel(progress("Letar efter kortets namn och nummer…"))
        Thread {
            try {
                val lines = shot?.let { b ->
                    try { TextOcr.thorough(b.copy(Bitmap.Config.ARGB_8888, false)) } catch (e: Throwable) { CrashLog.save(context, e); emptyList() }
                } ?: emptyList()
                if (gen != generation) return@Thread
                post(gen) { setPanel(progress("Söker upp kortet…")) }
                val rates = settings.rates()
                val r = FreeScanner.scan(text, lines, "", rates)
                if (gen != generation) return@Thread
                val listing = ResultPanel.listingSek(r.listing, rates)
                when {
                    r.cards.isNotEmpty() -> priceAll(gen, r.cards.take(4), listing, rates)
                    r.alternatives.isNotEmpty() -> post(gen) {
                        setPanel(panel.choose(r.alternatives, r.notes) { picked ->
                            setPanel(progress("Hämtar priser…"))
                            Thread { priceAll(gen, listOf(picked), listing, rates) }.start()
                        })
                    }
                    else -> post(gen) {
                        setPanel(panel.message("Hittade inget kort",
                            r.notes.ifBlank { "Kunde inte läsa kortets namn eller nummer." } +
                                "\n\nTips: öppna annonsens bild i helskärm (gärna inzoomad på kortet) och tryck på bollen igen."))
                    }
                }
            } catch (e: Throwable) {
                CrashLog.save(context, e)
                post(gen) { setPanel(panel.message("Något gick fel", (e.message ?: e.javaClass.simpleName) + "\n\nKontrollera att du är uppkopplad och försök igen.")) }
            }
        }.start()
    }

    /** Hämtar priser från alla källor för korten och visar värdet. */
    private fun priceAll(gen: Int, cards: List<se.robin.pokemonskanner.core.PricedCard>, listing: Listing?, rates: se.robin.pokemonskanner.core.PriceLookup.Rates) {
        post(gen) { setPanel(progress("Hämtar priser från Cardmarket, PriceCharting och eBay…")) }
        val values = cards.map { MarketPrices.value(it, rates) }
        try {
            // Historiken sparar det sammanvägda värdet.
            val db = HistoryDb(context)
            val time = System.currentTimeMillis()
            db.saveScan(values.map { v -> v.card.copy(valueSek = v.estimateSek ?: v.card.valueSek) }, time)
            listing?.let { l -> db.saveListing(time, l.source.title, l.source.type, l.priceSek, l.shippingSek, values.sumOf { it.estimateSek ?: 0.0 }) }
        } catch (_: Exception) {}
        post(gen) { setPanel(panel.values(values, listing)) }
    }

    private fun post(gen: Int, block: () -> Unit) = main.post { if (gen == generation) block() }

    companion object {
        /** Är Pokémon-skanner vald som digital assistent? */
        fun isAssistant(ctx: Context): Boolean = try {
            val a = AndroidSettings.Secure.getString(ctx.contentResolver, "assistant") ?: ""
            val v = AndroidSettings.Secure.getString(ctx.contentResolver, "voice_interaction_service") ?: ""
            a.startsWith(ctx.packageName + "/") || v.startsWith(ctx.packageName + "/")
        } catch (_: Exception) { false }

        /** Öppnar inställningen för standardassistent. */
        fun openAssistantSettings(ctx: Context) {
            val tries = listOf(
                Intent(AndroidSettings.ACTION_VOICE_INPUT_SETTINGS),
                Intent("android.settings.MANAGE_DEFAULT_APPS_SETTINGS"),
                Intent(AndroidSettings.ACTION_SETTINGS),
            )
            for (i in tries) try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
    }
}
