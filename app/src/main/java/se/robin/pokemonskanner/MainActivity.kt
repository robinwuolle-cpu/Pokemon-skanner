package se.robin.pokemonskanner

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import se.robin.pokemonskanner.core.FreeScanner
import se.robin.pokemonskanner.core.OcrLine
import se.robin.pokemonskanner.core.PricedCard
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Appen fungerar som Google Lens: kameran är igång direkt, och så fort kortnumret
 * (t.ex. 146/128) syns i bilden letas kortet upp och priset visas längst ner.
 * Man kan också trycka på Pokébollen för en noggrannare läsning, välja en bild
 * från galleriet eller dela en bild hit från en annan app.
 */
class MainActivity : ComponentActivity() {

    private enum class Mode { LIVE, BUSY, RESULT }

    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { main.post(it) }
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private lateinit var ui: Ui
    private lateinit var panel: ResultPanel
    private lateinit var settings: Settings

    private lateinit var preview: PreviewView
    private lateinit var frozen: ImageView
    private lateinit var finder: FinderView
    private lateinit var hint: TextView
    private lateinit var sheet: LinearLayout
    private lateinit var sheetContent: FrameLayout
    private lateinit var permissionBox: LinearLayout
    private lateinit var torchButton: TextView
    private lateinit var assistBanner: TextView

    private var camera: Camera? = null
    private var cameraStarting = false
    private var analysis: ImageAnalysis? = null
    private var torchOn = false
    private var zoom = 0f

    @Volatile private var mode = Mode.LIVE
    @Volatile private var latestFrame: Bitmap? = null
    private var lastFrameAt = 0L
    private var lastKey = ""
    private var sameKeyFrames = 0
    /** Nummer som nyss inte gav någon träff – slå inte upp dem igen direkt. */
    private val recentlyFailed = HashMap<String, Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        settings = Settings(this)
        panel = ResultPanel(ui, onRescan = { backToLive() }, onHistory = { openHistory() })
        window.statusBarColor = Color.BLACK
        setContentView(buildLayout())
        if (!handleShare(intent)) startCameraOrAsk()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (mode != Mode.LIVE) backToLive() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        analysis?.targetRotation = displayRotation()
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = try { windowManager.defaultDisplay.rotation } catch (_: Exception) { Surface.ROTATION_0 }

    private fun dp(v: Int) = ui.dp(v)

    // ---------- Layout ----------

    private fun buildLayout(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val match = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        preview = PreviewView(this)
        root.addView(preview, match)
        frozen = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        root.addView(frozen, match)
        finder = FinderView(this)
        root.addView(finder, match)

        // Nyp för att zooma in på kortnumret.
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom = (zoom + (detector.scaleFactor - 1f) * 0.6f).coerceIn(0f, 1f)
                try { camera?.cameraControl?.setLinearZoom(zoom) } catch (_: Exception) {}
                return true
            }
        })
        finder.setOnTouchListener { _, e -> scaleDetector.onTouchEvent(e); true }

        // Överst: namn, ficklampa, info.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(28), dp(8), dp(8))
        }
        top.addView(ui.text("Pokémon-skanner", 18f, true, Color.WHITE), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        torchButton = roundIcon("⚡") { toggleTorch() }
        top.addView(torchButton)
        top.addView(roundIcon("ⓘ") { showInfo() })
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Tips om "Ringa in och sök" tills appen är vald som digital assistent.
        assistBanner = ui.text("", 13f, false, Color.WHITE).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = ui.pill(Color.argb(220, 228, 32, 40), 14)
            setOnClickListener { onBannerTap() }
            visibility = View.GONE
        }
        root.addView(assistBanner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            topMargin = dp(84); leftMargin = dp(16); rightMargin = dp(16)
        })

        // Nederst: tips, galleri – Pokéboll – historik.
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), 0, dp(16), dp(28))
        }
        hint = ui.text("Rikta kameran mot kortet", 14f, false, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = ui.pill(Color.argb(150, 0, 0, 0), 18)
        }
        bottom.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16) })
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        controls.addView(labeledIcon("🖼", "Bild") { pickImage() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val ball = PokeballView(this).apply {
            contentDescription = "Skanna noggrant"
            setOnClickListener { shutter() }
        }
        controls.addView(ball, LinearLayout.LayoutParams(dp(76), dp(76)))
        controls.addView(labeledIcon("📈", "Historik") { openHistory() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // Resultatarket (som i Google Lens) glider upp nedifrån.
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
                val maxH = (resources.displayMetrics.heightPixels * 0.6).toInt()
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }
        sheet.addView(sheetContent)
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // Visas om kameran inte är tillåten.
        permissionBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            visibility = View.GONE
            isClickable = true
            setBackgroundColor(Color.rgb(20, 20, 24))
        }
        permissionBox.addView(PokeballView(this), LinearLayout.LayoutParams(dp(96), dp(96)).apply { bottomMargin = dp(20) })
        permissionBox.addView(ui.text("Rikta kameran mot ett Pokémon-kort så visas priset direkt – som Google Lens.", 17f, true, Color.WHITE).apply { gravity = Gravity.CENTER })
        permissionBox.addView(ui.text("Appen behöver kameran för det. Bilderna lämnar aldrig telefonen; bara kortnumret slås upp.", 14f, false, Color.LTGRAY).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(20)) })
        permissionBox.addView(ui.redButton("Tillåt kameran") { askCamera() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))
        permissionBox.addView(ui.flatButton("Välj en bild i stället") { pickImage() }.apply { setTextColor(Color.WHITE) })
        root.addView(permissionBox, match)
        return root
    }

    private fun roundIcon(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        background = ui.pill(Color.argb(120, 0, 0, 0), 22)
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun labeledIcon(icon: String, label: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(TextView(this@MainActivity).apply {
            text = icon; textSize = 22f; gravity = Gravity.CENTER
            background = ui.pill(Color.argb(120, 0, 0, 0), 24)
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(ui.text(label, 12f, false, Color.WHITE).apply { gravity = Gravity.CENTER })
        setOnClickListener { onClick() }
    }

    // ---------- Kameran ----------

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun startCameraOrAsk() {
        if (hasCamera()) { permissionBox.visibility = View.GONE; startCamera() }
        else { permissionBox.visibility = View.VISIBLE; askCamera() }
    }

    private var askedCamera = false

    private fun askCamera() {
        // Nekat för gott: öppna appens inställningar i stället för att fråga igen.
        if (askedCamera && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
            return
        }
        askedCamera = true
        requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
    }

    override fun onResume() {
        super.onResume()
        updateBanner()
        if (camera == null && hasCamera()) { permissionBox.visibility = View.GONE; startCamera() }
    }

    private fun startCamera() {
        if (cameraStarting || camera != null) return
        cameraStarting = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val p = Preview.Builder().build()
                p.setSurfaceProvider(preview.surfaceProvider)
                @Suppress("DEPRECATION")
                val a = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1440, 1920))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                a.targetRotation = displayRotation()
                a.setAnalyzer(analysisExecutor) { proxy -> analyze(proxy) }
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, p, a)
                analysis = a
                torchButton.visibility = if (camera?.cameraInfo?.hasFlashUnit() == true) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                CrashLog.save(this, e)
                setHint("Kameran gick inte att starta. Välj en bild i stället.")
            } finally {
                cameraStarting = false
            }
        }, mainExecutor)
    }

    private fun toggleTorch() {
        torchOn = !torchOn
        try { camera?.cameraControl?.enableTorch(torchOn) } catch (_: Exception) {}
        torchButton.background = ui.pill(if (torchOn) Color.argb(220, 255, 200, 0) else Color.argb(120, 0, 0, 0), 22)
    }

    /** Körs på analys-tråden för varje bildruta från kameran. */
    private fun analyze(proxy: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (mode != Mode.LIVE || now - lastFrameAt < 400) return
            lastFrameAt = now
            val frame = rotate(proxy.toBitmap(), proxy.imageInfo.rotationDegrees)
            latestFrame = frame
            val lines = TextOcr.quick(frame)
            onLiveText(lines, frame)
        } catch (t: Throwable) {
            CrashLog.save(this, t)
        } finally {
            proxy.close()
        }
    }

    private fun onLiveText(lines: List<OcrLine>, frame: Bitmap) {
        val text = FreeScanner.fixDigits(lines.joinToString("\n") { it.text })
        val numbers = FreeScanner.findNumbers(text)
        if (numbers.isEmpty()) {
            sameKeyFrames = 0
            setHint(if (lines.size >= 3) "Kom närmare så att numret längst ner (t.ex. 146/128) syns" else "Rikta kameran mot kortet")
            return
        }
        val key = numbers.joinToString(",") { (n, t) -> if (t != null) "$n/$t" else n }
        sameKeyFrames = if (key == lastKey) sameKeyFrames + 1 else 1
        lastKey = key
        val failedAt = recentlyFailed[key]
        if (failedAt != null && System.currentTimeMillis() - failedAt < 8000) {
            setHint("Hittade inte $key. Tryck på Pokébollen för att läsa noggrant.")
            return
        }
        // Samma nummer i två bildrutor i rad = säker läsning.
        if (sameKeyFrames < 2) { setHint("Läser $key …"); return }
        mode = Mode.BUSY
        main.post {
            showFrozen(frame)
            showSheet(panel.progress("Hittade $key – hämtar priset…"))
        }
        val r = try { FreeScanner.scan("", lines, "", settings.rates()) } catch (e: Exception) { CrashLog.save(this, e); null }
        if (r == null || (r.cards.isEmpty() && r.alternatives.isEmpty())) {
            recentlyFailed[key] = System.currentTimeMillis()
            main.post { if (mode == Mode.BUSY) backToLive() }
            return
        }
        val listing = ResultPanel.listingSek(r.listing, settings.rates())
        saveScan(r.cards)
        main.post { showResults(r.cards, r.notes, listing, r.alternatives) }
    }

    /** Pokébollen: noggrann läsning av bilden just nu (läser också kortnamnet). */
    private fun shutter() {
        if (mode == Mode.RESULT) { backToLive(); return }
        if (mode != Mode.LIVE) return
        val frame = latestFrame
        if (frame == null) { pickImage(); return }
        mode = Mode.BUSY
        showFrozen(frame)
        showSheet(panel.progress("Läser kortet noggrant…"))
        Thread { scanBitmaps(listOf(frame)) }.start()
    }

    // ---------- Bilder från galleriet eller delade från andra appar ----------

    private fun pickImage() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { @Suppress("DEPRECATION") startActivityForResult(Intent.createChooser(i, "Välj bild med kort"), REQ_PICK) }
        catch (_: Exception) { setHint("Hittade ingen bildväljare.") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { uris += it } }
        if (uris.isEmpty()) data.data?.let { uris += it }
        if (uris.isNotEmpty()) scanUris(uris)
    }

    /** Bild som delats hit ("Dela → Pokémon-skanner"). Returnerar true om det var en delning. */
    @Suppress("DEPRECATION")
    private fun handleShare(intent: Intent?): Boolean {
        intent ?: return false
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            else -> return false
        }
        if (uris.isEmpty()) return false
        // Hantera samma delning bara en gång (t.ex. vid skärmrotation).
        intent.action = Intent.ACTION_MAIN
        if (hasCamera()) startCamera()
        scanUris(uris)
        return true
    }

    private fun scanUris(uris: List<Uri>) {
        mode = Mode.BUSY
        permissionBox.visibility = View.GONE
        showSheet(panel.progress("Öppnar bilden…"))
        Thread {
            val bitmaps = uris.take(6).mapNotNull { u -> try { loadBitmap(u) } catch (e: Throwable) { CrashLog.save(this, e); null } }
            if (bitmaps.isEmpty()) {
                main.post { showMessage("Kunde inte öppna bilden", "Prova att spara bilden först och välj den från galleriet.") }
                return@Thread
            }
            main.post { showFrozen(bitmaps.first()); showSheet(panel.progress("Läser kortet…")) }
            scanBitmaps(bitmaps)
        }.start()
    }

    /** Läser en bild i hög upplösning (högst ca 3000 px), rättvänd enligt EXIF. */
    private fun loadBitmap(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 2000) sample *= 2
        val bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val degrees = try {
            contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Exception) { 0 }
        return rotate(bmp, degrees)
    }

    /** Noggrann läsning (hela bilden + förstorade rutor), sedan uppslag på nummer och namn. */
    private fun scanBitmaps(bitmaps: List<Bitmap>) {
        try {
            val lines = bitmaps.flatMap { TextOcr.thorough(it) }
            main.post { showSheet(panel.progress("Slår upp kortet…")) }
            val rates = settings.rates()
            val r = FreeScanner.scan("", lines, "", rates)
            val listing = ResultPanel.listingSek(r.listing, rates)
            if (r.cards.isEmpty() && r.alternatives.isEmpty()) {
                val msg = if (lines.isEmpty()) "Ingen text syntes i bilden. Gå närmare kortet eller tänd ficklampan."
                else r.notes.ifBlank { "Kunde inte känna igen kortet." } + "\n\nTips: håll kortet rakt och nära så att namnet överst och numret längst ner syns tydligt."
                main.post { showMessage("Hittade inget kort", msg) }
                return
            }
            saveScan(r.cards)
            main.post { showResults(r.cards, r.notes, listing, r.alternatives) }
        } catch (e: Throwable) {
            CrashLog.save(this, e)
            main.post { showMessage("Något gick fel", (e.message ?: e.javaClass.simpleName) + "\n\nKontrollera att du är uppkopplad och försök igen.") }
        }
    }

    // ---------- Resultat ----------

    private fun showResults(cards: List<PricedCard>, notes: String, listing: Listing?, alternatives: List<PricedCard>) {
        mode = Mode.RESULT
        showSheet(panel.results(cards, notes, listing, alternatives,
            onPick = { picked ->
                Thread { saveScan(listOf(picked)) }.start()
                showResults(listOf(picked), "", listing, emptyList())
            },
            onSaveListing = { price, value ->
                Thread {
                    try { HistoryDb(this).saveListing(System.currentTimeMillis(), listing?.source?.title ?: "", listing?.source?.type ?: "", price, null, value) } catch (_: Exception) {}
                }.start()
            }))
    }

    private fun showMessage(title: String, msg: String) {
        mode = Mode.RESULT
        showSheet(panel.message(title, msg))
    }

    private fun saveScan(cards: List<PricedCard>) {
        if (cards.isEmpty()) return
        try { HistoryDb(this).saveScan(cards) } catch (_: Exception) {}
    }

    private fun showSheet(content: View) {
        sheetContent.removeAllViews()
        sheetContent.addView(ScrollView(this).apply { addView(content) })
        if (sheet.visibility != View.VISIBLE) {
            sheet.visibility = View.VISIBLE
            sheet.translationY = dp(300).toFloat()
            sheet.animate().translationY(0f).setDuration(220).start()
        }
        hint.visibility = View.INVISIBLE
    }

    private fun showFrozen(b: Bitmap) {
        frozen.setImageBitmap(b)
        frozen.visibility = View.VISIBLE
        finder.visibility = View.INVISIBLE
    }

    private fun backToLive() {
        sheet.visibility = View.GONE
        frozen.visibility = View.GONE
        frozen.setImageDrawable(null)
        finder.visibility = View.VISIBLE
        hint.visibility = View.VISIBLE
        sameKeyFrames = 0
        lastKey = ""
        latestFrame = null
        if (!hasCamera()) permissionBox.visibility = View.VISIBLE
        currentFocus?.clearFocus()
        mode = Mode.LIVE
    }

    private fun setHint(msg: String) = main.post { if (hint.text != msg) hint.text = msg }

    private fun openHistory() = startActivity(Intent(this, HistoryActivity::class.java))

    /** Två steg för Pokébollen: 1) digital assistent, 2) visa över andra appar. */
    private fun updateBanner() {
        val assistant = AssistSession.isAssistant(this)
        val overlay = BallOverlay.canShow(this)
        assistBanner.text = when {
            !assistant -> "Pokébollen, steg 1 av 2: välj Pokémon-skanner som digital assistent, så kan bollen läsa hela sidan du tittar på. Tryck här →"
            !overlay -> "Pokébollen, steg 2 av 2: tillåt \"Visa över andra appar\" så syns bollen ovanpå Vinted, Tradera m.fl. Tryck här →"
            else -> ""
        }
        assistBanner.visibility = if (assistant && overlay) View.GONE else View.VISIBLE
        if (assistant && overlay) AssistService.instance?.refreshBall()
    }

    private fun onBannerTap() {
        if (!AssistSession.isAssistant(this)) { showAssistantSetup(); return }
        if (!BallOverlay.canShow(this)) {
            val xiaomi = android.os.Build.MANUFACTURER.equals("Xiaomi", true) || android.os.Build.MANUFACTURER.equals("Redmi", true) || android.os.Build.MANUFACTURER.equals("POCO", true)
            val extra = if (xiaomi) "\n\nXiaomi: slå också på \"Visa popup-fönster när appen körs i bakgrunden\" under Appbehörigheter → Andra behörigheter." else ""
            AlertDialog.Builder(this).setTitle("Visa Pokébollen")
                .setMessage("Slå på Pokémon-skanner i listan \"Visa över andra appar\" och gå sedan tillbaka hit.$extra")
                .setPositiveButton("Öppna inställningen") { _, _ ->
                    try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                    catch (_: Exception) { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                }
                .setNegativeButton("Inte nu", null).show()
        }
    }

    private fun showAssistantSetup() {
        val msg = "Då kan Pokébollen läsa hela sidan du tittar på – med Androids egen assistent-funktion, samma som Gemini använder. " +
            "Ingen skärminspelning, och Android håller bollen igång.\n\n" +
            "1. Tryck Öppna inställningar.\n" +
            "2. Välj Digital assistent-app (Samsung: Appar → Välj standardappar → Digital assistent-app; Xiaomi: Ytterligare inställningar → Assistent).\n" +
            "3. Välj Pokémon-skanner och slå på \"Analysera text på skärmen\" och \"Använd skärmbild\".\n\n" +
            "Extra: att hålla in sidoknappen gör samma sak som att trycka på bollen (Samsung: Avancerade funktioner → Sidoknapp → Digital assistent).\n\n" +
            "Du kan alltid byta tillbaka till Gemini på samma ställe."
        AlertDialog.Builder(this).setTitle("Sök på skärmen")
            .setMessage(msg)
            .setPositiveButton("Öppna inställningar") { _, _ -> AssistSession.openAssistantSettings(this) }
            .setNegativeButton("Inte nu", null)
            .show()
    }

    private fun showInfo() {
        val crash = CrashLog.last(this)
        val msg = buildString {
            append("Version ${appVersion(this@MainActivity)}\n\n")
            append("• Rikta kameran mot kortet. När numret längst ner (t.ex. 146/128) syns visas priset direkt.\n")
            append("• Tryck på Pokébollen för att läsa noggrant – då känns kortet igen på namnet också.\n")
            append("• Nyp för att zooma. ⚡ tänder ficklampan.\n")
            append("• Pokébollen: tryck på den när du ser en annons så läses hela sidan. Dra den vart du vill. Vill du bara söka på ett kort, ringa in det med fingret.\n")
            append("• Eller håll fingret på en bild / dela annonslänken → Pokémon-skanner, eller välj en bild under Bild.\n")
            append("• Skriv annonspriset i resultatet så ser du om det är ett fynd.\n\n")
            append("Priser: Cardmarket via pokemontcg.io, omräknat till kronor. Gratis, inget konto.")
            if (crash != null) append("\n\nSenaste fel:\n${crash.take(1200)}")
        }
        val b = AlertDialog.Builder(this).setTitle("Pokémon-skanner").setMessage(msg).setPositiveButton("Ok", null)
        val on = BallOverlay.enabled(this)
        b.setNegativeButton(if (on) "Göm Pokébollen" else "Visa Pokébollen") { _, _ ->
            BallOverlay.setEnabled(this, !on)
            AssistService.instance?.refreshBall()
            updateBanner()
        }
        if (crash != null) b.setNeutralButton("Rensa fel") { _, _ -> CrashLog.clear(this) }
        b.show()
    }

    private fun rotate(b: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return b
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        if (r !== b) b.recycle()
        return r
    }

    companion object {
        private const val REQ_CAMERA = 1
        private const val REQ_PICK = 2
    }
}

/** Mörkar ner runt en kortformad ruta i mitten, så man ser var kortet ska vara. */
class FinderView(context: android.content.Context) : View(context) {
    private val dim = Paint().apply { color = Color.argb(90, 0, 0, 0) }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // Ett Pokémon-kort är 63 × 88 mm.
        var cw = min(w * 0.78f, h * 0.55f * 63f / 88f)
        var ch = cw * 88f / 63f
        if (ch > h * 0.6f) { ch = h * 0.6f; cw = ch * 63f / 88f }
        val left = (w - cw) / 2f
        val top = (h - ch) / 2f - h * 0.04f
        rect.set(left, top, left + cw, top + ch)
        val r = cw * 0.05f
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, w, h, Path.Direction.CW)
        path.addRoundRect(rect, r, r, Path.Direction.CW)
        canvas.drawPath(path, dim)
        corner.strokeWidth = cw * 0.02f
        val l = cw * 0.14f
        canvas.drawLine(rect.left, rect.top + l, rect.left, rect.top, corner); canvas.drawLine(rect.left, rect.top, rect.left + l, rect.top, corner)
        canvas.drawLine(rect.right - l, rect.top, rect.right, rect.top, corner); canvas.drawLine(rect.right, rect.top, rect.right, rect.top + l, corner)
        canvas.drawLine(rect.left, rect.bottom - l, rect.left, rect.bottom, corner); canvas.drawLine(rect.left, rect.bottom, rect.left + l, rect.bottom, corner)
        canvas.drawLine(rect.right - l, rect.bottom, rect.right, rect.bottom, corner); canvas.drawLine(rect.right, rect.bottom - l, rect.right, rect.bottom, corner)
    }
}
