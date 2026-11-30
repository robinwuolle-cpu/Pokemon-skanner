package se.robin.pokemonskanner

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import se.robin.pokemonskanner.core.ClaudeClient
import se.robin.pokemonskanner.core.PriceLookup
import se.robin.pokemonskanner.core.PricedCard
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Förgrundstjänst som håller skärminspelningen igång och visar den
 * flytande bubblan + resultatpanelen ovanpå andra appar.
 */
class ScanService : Service() {

    companion object {
        const val ACTION_START = "se.robin.pokemonskanner.START"
        const val ACTION_STOP = "se.robin.pokemonskanner.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "scanner"
        private const val NOTIF_ID = 1
        /** Längsta sida på skärmdumpen som skickas till Claude. */
        private const val MAX_EDGE = 2000
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private lateinit var settings: Settings
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var capW = 0
    private var capH = 0
    private val imageLock = Any()
    private var latestImage: Image? = null

    private var bubble: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var busy = false
    private var lastResults: View? = null

    private val sek: NumberFormat = NumberFormat.getInstance(Locale("sv", "SE")).apply { maximumFractionDigits = 0 }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)!!
        settings = Settings(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) return START_NOT_STICKY

        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        // Måste ske innan getMediaProjection() på Android 14+.
        startForegroundNow()

        // En gammal session (t.ex. om man trycker Starta igen) stängs först.
        releaseCapture()
        try {
            startCapture(code, data)
        } catch (e: Exception) {
            showMessage("Kunde inte starta skärminspelningen: ${e.message}")
            return START_NOT_STICKY
        }
        if (bubble == null) addBubble()
        running = true
        return START_NOT_STICKY
    }

    // ---------- Notis ----------

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Skanningsbubbla", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ScanService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Pokémon-skanner är igång")
            .setContentText("Tryck på bubblan för att värdera korten på skärmen.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stäng", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    // ---------- Skärminspelning ----------

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels to m.heightPixels
        }
    }

    /** Storlek på inspelningen: skärmens proportioner, längsta sida högst MAX_EDGE. */
    private fun captureSize(): Pair<Int, Int> {
        val (w, h) = screenSize()
        val scale = min(1.0, MAX_EDGE.toDouble() / max(w, h))
        // Jämna tal undviker problem med vissa grafikdrivrutiner.
        return ((w * scale).roundToInt() and 1.inv()) to ((h * scale).roundToInt() and 1.inv())
    }

    private fun startCapture(code: Int, data: Intent) {
        val thread = HandlerThread("capture").also { it.start() }
        captureThread = thread
        captureHandler = Handler(thread.looper)

        val mpm = getSystemService(MediaProjectionManager::class.java)!!
        val proj = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("ingen MediaProjection")
        projection = proj
        val cb = object : MediaProjection.Callback() {
            // Användaren stoppade delningen (t.ex. via statusfältet).
            override fun onStop() {
                main.post { stopEverything() }
            }
        }
        projectionCallback = cb
        proj.registerCallback(cb, main)

        val (w, h) = captureSize()
        val r = newReader(w, h)
        virtualDisplay = proj.createVirtualDisplay(
            "pokemon-skanner", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, captureHandler
        )
    }

    private fun newReader(w: Int, h: Int): ImageReader {
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ ir ->
            val img = try { ir.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            synchronized(imageLock) {
                latestImage?.close()
                latestImage = img
            }
        }, captureHandler)
        reader = r
        capW = w
        capH = h
        return r
    }

    /** Vid rotation: byt till en inspelning med nya mått (samma MediaProjection). */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val vd = virtualDisplay ?: return
        val (w, h) = captureSize()
        if (w == capW && h == capH) return
        val old = reader
        synchronized(imageLock) { latestImage?.close(); latestImage = null }
        val r = newReader(w, h)
        vd.resize(w, h, resources.displayMetrics.densityDpi)
        vd.surface = r.surface
        old?.setOnImageAvailableListener(null, null)
        old?.close()
        bubbleParams?.let { clampBubble(it); bubble?.let { b -> wm.updateViewLayout(b, it) } }
    }

    /** Tar senaste bilden från inspelningen som JPEG i base64. */
    private fun grabScreenshot(): String? {
        val bmp = synchronized(imageLock) {
            val img = latestImage ?: return null
            val plane = img.planes[0]
            val buffer = plane.buffer
            buffer.rewind()
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val width = img.width
            val height = img.height
            val padded = Bitmap.createBitmap(rowStride / pixelStride, height, Bitmap.Config.ARGB_8888)
            val needed = padded.byteCount
            if (buffer.remaining() >= needed) {
                padded.copyPixelsFromBuffer(buffer)
            } else {
                // Sista raden saknar ibland utfyllnad – kopiera till en buffert med rätt storlek.
                val copy = java.nio.ByteBuffer.allocate(needed)
                copy.put(buffer)
                copy.rewind()
                padded.copyPixelsFromBuffer(copy)
            }
            val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
            if (cropped !== padded) padded.recycle()
            cropped
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun releaseCapture() {
        synchronized(imageLock) { latestImage?.close(); latestImage = null }
        virtualDisplay?.release(); virtualDisplay = null
        reader?.close(); reader = null
        projection?.let { p ->
            projectionCallback?.let { p.unregisterCallback(it) }
            try { p.stop() } catch (_: Exception) {}
        }
        projection = null
        projectionCallback = null
        captureThread?.quitSafely(); captureThread = null
    }

    private fun stopEverything() {
        running = false
        removePanel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        releaseCapture()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        removePanel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        releaseCapture()
        super.onDestroy()
    }

    // ---------- Bubblan ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val size = dp(60)
        val view = PokeballView(this).apply { elevation = dp(6).toFloat() }
        val params = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = settings.bubbleX
            y = settings.bubbleY
        }
        clampBubble(params)

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var dragging = false; var downTime = 0L
        val longPress = Runnable { if (!dragging) onBubbleTap() }

        view.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y
                    dragging = false; downTime = System.currentTimeMillis()
                    main.postDelayed(longPress, 600)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; main.removeCallbacks(longPress) }
                    if (dragging) {
                        params.x = startX + dx.toInt(); params.y = startY + dy.toInt()
                        clampBubble(params)
                        wm.updateViewLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    if (dragging) {
                        dockedX = null
                        snapToEdge(params); wm.updateViewLayout(view, params)
                        settings.bubbleX = params.x; settings.bubbleY = params.y
                    } else if (System.currentTimeMillis() - downTime < 600) {
                        onBubbleTap()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> { main.removeCallbacks(longPress); true }
                else -> false
            }
        }
        wm.addView(view, params)
        bubble = view
        bubbleParams = params
    }

    /** Hur stor del av bollen som göms bakom kanten när den läggs mot en sida. */
    private val hiddenPart = 0.6

    /** Bollen får flyttas fritt, och som mest gömmas till 60 % bakom vänster/höger kant. */
    private fun clampBubble(p: WindowManager.LayoutParams) {
        val (w, h) = screenSize()
        val hide = (p.width * hiddenPart).toInt()
        p.x = p.x.coerceIn(-hide, max(-hide, w - p.width + hide))
        p.y = p.y.coerceIn(0, max(0, h - p.height))
    }

    /**
     * Släpps bollen nära vänster eller höger kant glider den in så att ungefär
     * 60 % döljs bakom kanten. Annars stannar den exakt där man släppte den.
     */
    private fun snapToEdge(p: WindowManager.LayoutParams) {
        val (w, _) = screenSize()
        val hide = (p.width * hiddenPart).toInt()
        val zone = p.width / 2
        if (p.x < zone) p.x = -hide
        else if (p.x + p.width > w - zone) p.x = w - p.width + hide
    }

    /** Var bollen låg gömd mot kanten innan den gled ut (null = inte gömd). */
    private var dockedX: Int? = null

    /** Tryck på bollen: den glider ut från kanten och skannermenyn visas. */
    private fun onBubbleTap() {
        if (busy) return
        if (panel != null) { removePanel(); return }
        // Trycket på bollen stängde nyss panelen (räknades som tryck utanför) – öppna inte igen.
        if (System.currentTimeMillis() - outsideDismissAt < 700) return
        val p = bubbleParams
        val b = bubble
        if (p != null && b != null) {
            val (w, _) = screenSize()
            if (p.x < 0 || p.x + p.width > w) {
                dockedX = p.x
                p.x = if (p.x < 0) 0 else w - p.width
                wm.updateViewLayout(b, p)
            }
        }
        showMenu()
    }

    /** När menyn/resultatet stängs går bollen tillbaka in mot kanten. */
    private fun redock() {
        val x = dockedX ?: return
        dockedX = null
        val p = bubbleParams ?: return
        val b = bubble ?: return
        p.x = x
        try { wm.updateViewLayout(b, p) } catch (_: Exception) {}
    }

    // ---------- Skanning ----------

    private fun scan() {
        if (projection == null) { showMessage("Skärminspelningen är avstängd. Öppna appen och tryck Starta igen."); return }
        busy = true
        // Göm bubblan så den inte kommer med på bilden, vänta på en ny bildruta.
        bubble?.visibility = View.INVISIBLE
        removePanel()
        main.postDelayed({
            val shot = try { grabScreenshot() } catch (e: Exception) { null }
            bubble?.visibility = View.VISIBLE
            if (shot == null) {
                busy = false
                showMessage("Fick ingen bild från skärmen. Prova igen om en sekund.")
                return@postDelayed
            }
            showStatus("Claude letar efter kort…")
            Thread { runScan(shot) }.start()
        }, 450)
    }

    private fun runScan(jpegBase64: String) {
        try {
            val result = ClaudeClient.identifyCards(settings.apiKey, settings.model, jpegBase64)
            if (result.cards.isEmpty()) {
                main.post { busy = false; showResults(emptyList(), result.lotNotes) }
                return
            }
            main.post { showStatus("Hittade ${result.cards.size} kort. Hämtar priser…") }
            val rates = settings.rates()
            val priced = result.cards.map { PriceLookup.price(it, settings.tcgApiKey, rates) }
            main.post { busy = false; showResults(priced, result.lotNotes) }
        } catch (e: Exception) {
            main.post { busy = false; showMessage(e.message ?: "Något gick fel.") }
        }
    }

    // ---------- Paneler ----------

    private fun panelParams(): WindowManager.LayoutParams {
        val (w, h) = screenSize()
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

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(12))
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.WHITE) }
        elevation = dp(10).toFloat()
    }

    private fun text(t: String, size: Float = 14f, bold: Boolean = false, color: Int = Color.rgb(30, 30, 30)) =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun buttonRow(vararg buttons: Pair<String, () -> Unit>) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(8), 0, 0)
        buttons.forEach { (label, action) ->
            addView(Button(this@ScanService, null, android.R.attr.borderlessButtonStyle).apply {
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
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ProgressBar(this).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(28), dp(28)))
        row.addView(text("  $msg", 15f))
        c.addView(row)
        setPanel(c)
        // Statuspanelen ska inte stängas av ett tryck utanför.
        c.setOnTouchListener(null)
    }

    private fun showMessage(msg: String) {
        val c = card()
        c.addView(text("Pokémon-skanner", 16f, true))
        c.addView(text(msg).apply { setPadding(0, dp(6), 0, 0) })
        c.addView(buttonRow("Stäng" to { removePanel() }, "Skanna igen" to { scan() }))
        setPanel(c)
    }

    private fun showMenu() {
        val c = card()
        c.addView(text("Pokémon-skanner", 16f, true))
        c.addView(text("Öppna en annons eller bild med kort och tryck Skanna.", 13f, color = Color.GRAY))
        c.addView(Button(this).apply {
            text = "Skanna skärmen"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(Color.rgb(228, 32, 40)) }
            setOnClickListener { scan() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(10) })
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        lastResults?.let { saved -> actions += "Senaste resultat" to { setPanel(saved) } }
        actions += "Stäng av" to { stopEverything() }
        actions += "Avbryt" to { removePanel() }
        c.addView(buttonRow(*actions.toTypedArray()))
        setPanel(c)
    }

    private fun showResults(cards: List<PricedCard>, lotNotes: String) {
        val c = card()
        val total = cards.sumOf { (it.valueSek ?: 0.0) * it.card.quantity }
        val count = cards.sumOf { it.card.quantity }
        val unknown = cards.count { it.valueSek == null }

        c.addView(text(if (cards.isEmpty()) "Inga kort hittades" else "$count kort · ca ${sek.format(total)} kr", 19f, true))
        if (unknown > 0) c.addView(text("$unknown kort saknar pris och ingår inte i summan.", 12f, color = Color.GRAY))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cards.forEach { list.addView(cardRow(it)) }
        if (lotNotes.isNotBlank()) list.addView(text(lotNotes, 13f, color = Color.DKGRAY).apply { setPadding(0, dp(10), 0, 0) })
        list.addView(text("Pris = Cardmarket trend × skick, omräknat till SEK. Kontrollera alltid själv innan du köper.", 11f, color = Color.GRAY).apply { setPadding(0, dp(10), 0, 0) })

        val (_, h) = screenSize()
        val scroll = ScrollView(this).apply { addView(list) }
        // Begränsa höjden så panelen inte täcker hela skärmen.
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        val holder = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = (h * 0.62).toInt()
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }
        holder.addView(scroll)
        c.addView(holder)
        c.addView(buttonRow("Stäng" to { removePanel() }, "Skanna igen" to { scan() }))
        lastResults = c
        setPanel(c)
    }

    private fun cardRow(p: PricedCard): View {
        val k = p.card
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(9), 0, dp(9))
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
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
            "claude" -> "Claudes uppskattning"
            else -> "Inget pris hittat"
        }
        val warn = if (k.confidence in 0.01..0.59) " · osäker träff" else ""
        left.addView(text(sourceLabel + warn, 11f, color = if (warn.isEmpty()) Color.GRAY else Color.rgb(200, 110, 0)))
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val price = p.valueSek?.let { "${sek.format(it)} kr" } ?: "–"
        row.addView(text(price, 16f, true).apply { gravity = Gravity.END; setPadding(dp(8), 0, 0, 0) })

        p.cardmarketUrl?.let { url ->
            row.setOnClickListener {
                removePanel()
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        return row
    }
}
