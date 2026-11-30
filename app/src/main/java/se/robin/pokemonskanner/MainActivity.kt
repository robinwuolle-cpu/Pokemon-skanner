package se.robin.pokemonskanner

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Startskärmen är en steg-för-steg-guide: ett steg i taget, en stor knapp som öppnar
 * rätt inställningssida, och appen går själv vidare när behörigheten är beviljad.
 */
class MainActivity : Activity() {

    private lateinit var settings: Settings
    private val prefs by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private var showSettings = false

    private val isXiaomi = Build.MANUFACTURER.equals("Xiaomi", true) ||
        Build.BRAND.equals("Redmi", true) || Build.BRAND.equals("POCO", true)

    /** true om användaren valt reservläget med skärminspelning. */
    private var useProjection: Boolean
        get() = prefs.getBoolean("useProjection", false)
        set(v) = prefs.edit().putBoolean("useProjection", v).apply()

    private var xiaomiPopupDone: Boolean
        get() = prefs.getBoolean("xiaomiPopupDone", false)
        set(v) = prefs.edit().putBoolean("xiaomiPopupDone", v).apply()

    /** Kontrollera om användaren slagit på något medan guiden visas. */
    private val poll = object : Runnable {
        override fun run() {
            val key = stateKey()
            if (key != lastState) render()
            main.postDelayed(this, 1000)
        }
    }
    private var lastState = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
    }

    override fun onResume() {
        super.onResume()
        render()
        main.postDelayed(poll, 1000)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(poll)
    }

    @Deprecated("Activity-API")
    override fun onBackPressed() {
        if (showSettings) { showSettings = false; render() } else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- Status ----------

    private fun a11yEnabled(): Boolean {
        if (ScanAccessibilityService.instance != null) return true
        val enabled = AndroidSettings.Secure.getString(contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, ScanAccessibilityService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun overlayOk() = AndroidSettings.canDrawOverlays(this)

    private fun stateKey() = "${a11yEnabled()}${overlayOk()}${ScanService.running}${useProjection}${xiaomiPopupDone}"

    // ---------- UI-byggstenar ----------

    private fun tv(t: String, size: Float = 15f, bold: Boolean = false, color: Int = Color.rgb(40, 40, 40)) =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.15f)
        }

    private fun bigButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 17f; isAllCaps = false; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(Color.rgb(228, 32, 40)) }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(20) }
    }

    private fun linkButton(label: String, onClick: () -> Unit) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = label; isAllCaps = false; textSize = 14f; setTextColor(Color.rgb(200, 25, 35))
        setOnClickListener { onClick() }
    }

    private fun stepHeader(root: LinearLayout, step: Int, total: Int, title: String) {
        root.addView(tv("Steg $step av $total", 13f, color = Color.GRAY))
        root.addView(tv(title, 24f, true, Color.BLACK).apply { setPadding(0, dp(4), 0, dp(12)) })
    }

    private fun card(root: LinearLayout, text: String) {
        root.addView(tv(text).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.rgb(246, 246, 246)) }
        })
    }

    // ---------- Rendering ----------

    private fun render() {
        lastState = stateKey()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(36), dp(24), dp(32))
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(PokeballView(this@MainActivity), LinearLayout.LayoutParams(dp(36), dp(36)))
            addView(tv("  Pokémon-skanner", 20f, true, Color.BLACK))
        })
        root.addView(tv("Version ${appVersion(this)}", 12f, color = Color.GRAY).apply { setPadding(0, dp(2), 0, dp(24)) })

        when {
            showSettings -> settingsPage(root)
            useProjection -> projectionFlow(root)
            !a11yEnabled() -> a11yStep(root)
            else -> donePage(root, "Pokébollen ligger nu på skärmen och startar av sig själv även efter omstart.")
        }
        setContentView(ScrollView(this).apply { addView(root); setBackgroundColor(Color.WHITE); isFillViewport = true })
    }

    /** Huvudvägen: tillgänglighetstjänsten (ingen fråga om skärminspelning). */
    private fun a11yStep(root: LinearLayout) {
        stepHeader(root, 1, 1, "Slå på Pokébollen")
        card(root, "Tryck på knappen. Slå sedan på Pokémon-skanner och tryck Tillåt.\n\nKom sedan tillbaka hit, så går appen vidare av sig själv.")
        root.addView(bigButton("Öppna inställningen") { openA11ySettings() })

        if (Build.VERSION.SDK_INT >= 33) {
            root.addView(tv("\nÄr reglaget grått eller står det \"Begränsad inställning\"?", 15f, true))
            root.addView(tv(
                "Android skyddar appar som inte kommer från Play Butik. Tryck på knappen nedan, sedan ⋮ uppe till höger → " +
                    "\"Tillåt begränsade inställningar\". Gå tillbaka och försök igen.", 14f, color = Color.DKGRAY
            ))
            root.addView(linkButton("Öppna appinfo") { openAppInfo() })
        }
        root.addView(tv("\nFungerar det inte alls?", 15f, true))
        root.addView(linkButton("Använd skärminspelning i stället") { useProjection = true; render() })
        root.addView(linkButton("Inställningar") { showSettings = true; render() })
    }

    /** Reservvägen: visa över andra appar (+ Xiaomi-popup) och skärminspelning. */
    private fun projectionFlow(root: LinearLayout) {
        val steps = mutableListOf<String>()
        steps += "overlay"
        if (isXiaomi) steps += "xiaomi"
        steps += "start"
        val total = steps.size
        when {
            !overlayOk() -> {
                stepHeader(root, steps.indexOf("overlay") + 1, total, "Tillåt bollen ovanpå andra appar")
                card(root, "Tryck på knappen, leta upp Pokémon-skanner och slå på reglaget. Kom sedan tillbaka hit.")
                root.addView(bigButton("Öppna inställningen") {
                    startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                })
            }
            isXiaomi && !xiaomiPopupDone -> {
                stepHeader(root, steps.indexOf("xiaomi") + 1, total, "Xiaomi: tillåt popup-fönster")
                card(root, "Slå på:\n• Visa popup-fönster när appen körs i bakgrunden\n• Visa popup-fönster (om det finns)\n\nUtan dem gömmer HyperOS bollen när du byter app.")
                root.addView(bigButton("Öppna Xiaomi-behörigheter") { openXiaomiPermissions() })
                root.addView(linkButton("Klart – nästa steg") { xiaomiPopupDone = true; render() })
            }
            !ScanService.running -> {
                stepHeader(root, total, total, "Starta Pokébollen")
                card(root, "Android frågar om skärminspelning. Välj \"Hela skärmen\" och tryck Starta.\n\nFrågan kommer varje gång bollen startas, och bollen stängs när skärmen låses.")
                root.addView(bigButton("Starta Pokébollen") { startProjection() })
            }
            else -> {
                donePage(root, "Pokébollen är igång (med skärminspelning). Starta den här igen efter att skärmen varit låst.")
                return
            }
        }
        root.addView(tv("\n"))
        root.addView(linkButton("Tillbaka till det smidiga läget") { useProjection = false; render() })
        root.addView(linkButton("Inställningar") { showSettings = true; render() })
    }

    private fun donePage(root: LinearLayout, msg: String) {
        root.addView(tv("✓ Allt klart!", 28f, true, Color.rgb(0, 140, 60)))
        card(root, "$msg\n\nSå här gör du:\n1. Öppna en annons (Tradera, Vinted, Blocket …)\n2. Tryck på Pokébollen\n3. Tryck Skanna skärmen\n\nDra bollen mot kanten för att gömma den till hälften.")
        root.addView(bigButton("Visa prishistorik") { startActivity(Intent(this, HistoryActivity::class.java)) })
        root.addView(linkButton("Inställningar") { showSettings = true; render() })
        CrashLog.last(this)?.let { root.addView(tv("\nEtt fel har sparats – se Inställningar.", 13f, color = Color.rgb(200, 110, 0))) }
    }

    private fun settingsPage(root: LinearLayout) {
        root.addView(tv("Inställningar", 24f, true, Color.BLACK).apply { setPadding(0, 0, 0, dp(12)) })

        root.addView(tv("Skanningsläge", 16f, true))
        root.addView(tv(
            if (useProjection) "Skärminspelning (reserv)." else "Tillgänglighetstjänst (rekommenderas) – ingen fråga om skärminspelning.",
            14f, color = Color.DKGRAY
        ))
        root.addView(linkButton(if (useProjection) "Byt till det smidiga läget" else "Byt till skärminspelning") {
            useProjection = !useProjection; showSettings = false; render()
        })
        if (ScanService.running) root.addView(linkButton("Stäng bollen (skärminspelning)") {
            startService(Intent(this, ScanService::class.java).setAction(ScanService.ACTION_STOP))
        })
        root.addView(linkButton("Öppna tillgänglighetsinställningen") { openA11ySettings() })

        root.addView(tv("\nPokébollen", 16f, true))
        root.addView(linkButton("Flytta tillbaka bollen till startläget") {
            settings.bubbleX = 0; settings.bubbleY = dp(160)
            toast("Bollen hamnar i startläget nästa gång den startas.")
        })

        root.addView(tv("\nPrishistorik", 16f, true))
        root.addView(linkButton("Visa prishistorik") { startActivity(Intent(this, HistoryActivity::class.java)) })

        CrashLog.last(this)?.let { err ->
            root.addView(tv("\nSenaste fel", 16f, true))
            root.addView(tv("Tryck Kopiera och klistra in felet i chatten.", 13f, color = Color.GRAY))
            root.addView(TextView(this).apply {
                text = err; textSize = 10f; setTextIsSelectable(true); setTextColor(Color.DKGRAY); typeface = Typeface.MONOSPACE
            })
            root.addView(linkButton("Kopiera fel") {
                val cm = getSystemService(android.content.ClipboardManager::class.java)!!
                cm.setPrimaryClip(android.content.ClipData.newPlainText("fel", err))
                toast("Kopierat")
            })
            root.addView(linkButton("Rensa fel") { CrashLog.clear(this); render() })
        }

        root.addView(tv(
            "\nOm appen: kortnumren läses med textigenkänning i telefonen och priserna kommer från Cardmarket via " +
                "pokemontcg.io. Allt är gratis och skärmbilden lämnar aldrig telefonen. Står skicket inte i annonsen används Near Mint-pris.",
            12f, color = Color.GRAY
        ))
        root.addView(linkButton("← Tillbaka") { showSettings = false; render() })
    }

    // ---------- Öppna rätt inställningssida ----------

    private fun openA11ySettings() {
        val me = ComponentName(this, ScanAccessibilityService::class.java).flattenToString()
        val direct = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").apply {
            putExtra(Intent.EXTRA_COMPONENT_NAME, me)
            data = Uri.parse("package:$packageName")
        }
        try {
            startActivity(direct)
        } catch (_: Exception) {
            try {
                startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    // Markerar vår tjänst i listan på många telefoner.
                    val args = Bundle().apply { putString(":settings:fragment_args_key", me) }
                    putExtra(":settings:fragment_args_key", me)
                    putExtra(":settings:show_fragment_args", args)
                })
            } catch (_: Exception) {
                startActivity(Intent(AndroidSettings.ACTION_SETTINGS))
            }
        }
    }

    private fun openAppInfo() {
        startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun openXiaomiPermissions() {
        val miui = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            putExtra("extra_pkgname", packageName)
        }
        try {
            startActivity(miui)
        } catch (_: Exception) {
            openAppInfo()
        }
    }

    // ---------- Skärminspelning (reserv) ----------

    private fun startProjection() {
        if (!overlayOk()) { render(); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            return
        }
        requestCapture()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) requestCapture() // fungerar även om notiser nekas
    }

    private fun requestCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)!!
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_CAPTURE)
    }

    @Deprecated("Activity-API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) { toast("Skärminspelning nekades. Bollen behöver den i det här läget."); return }
        val svc = Intent(this, ScanService::class.java)
            .setAction(ScanService.ACTION_START)
            .putExtra(ScanService.EXTRA_CODE, resultCode)
            .putExtra(ScanService.EXTRA_DATA, data)
        startForegroundService(svc)
        toast("Pokébollen är igång. Öppna en annons och tryck på bollen.")
        moveTaskToBack(true)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_CAPTURE = 1
        private const val REQ_NOTIF = 2
    }
}
