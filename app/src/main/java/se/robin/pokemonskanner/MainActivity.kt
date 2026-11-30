package se.robin.pokemonskanner

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var tcgInput: EditText
    private lateinit var overlayStatus: TextView
    private lateinit var a11yStatus: TextView
    private lateinit var startButton: Button

    private val isXiaomi = Build.MANUFACTURER.equals("Xiaomi", true) ||
        Build.BRAND.equals("Redmi", true) || Build.BRAND.equals("POCO", true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        fun heading(t: String) = TextView(this).apply {
            text = t; textSize = 17f; setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(18), 0, dp(6)); setTextColor(Color.BLACK)
        }
        fun body(t: String) = TextView(this).apply { text = t; textSize = 14f; setTextColor(Color.DKGRAY) }

        root.addView(TextView(this).apply {
            text = "Pokémon-skanner"; textSize = 26f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.BLACK)
        })
        root.addView(TextView(this).apply {
            text = "Version ${appVersion(this@MainActivity)} · gratis, ingen nyckel behövs"; textSize = 13f; setTextColor(Color.GRAY)
        })
        root.addView(body("En Pokéboll ligger ovanpå andra appar. Tryck på den och sedan Skanna, så läser appen kortnumren på skärmen (t.ex. 025/198) och visar vad korten är värda i kronor (Cardmarket-pris). Helt gratis – inget konto eller nyckel behövs."))

        root.addView(heading("1. Pokémon TCG API-nyckel (valfri)"))
        root.addView(body("Behövs inte, men ger fler prisuppslag per dag. Gratis på dev.pokemontcg.io."))
        tcgInput = EditText(this).apply {
            hint = "valfri"; inputType = InputType.TYPE_CLASS_TEXT; setText(settings.tcgApiKey)
        }
        root.addView(tcgInput)

        root.addView(Button(this).apply { text = "Spara"; setOnClickListener { save(); toast("Sparat") } })

        root.addView(heading("2. Slå på Pokébollen (rekommenderas)"))
        root.addView(body("Pokébollen körs som en tillgänglighetstjänst. Då behövs ingen fråga om skärminspelning: tryck på bollen och sedan Skanna. Appen läser bara skärmen när du själv trycker Skanna."))
        a11yStatus = body("")
        root.addView(a11yStatus)
        root.addView(Button(this).apply {
            text = "Öppna Tillgänglighet"
            setOnClickListener { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        root.addView(body(
            if (isXiaomi) "Xiaomi: Inställningar → Ytterligare inställningar → Tillgänglighet → Nedladdade appar → Pokémon-skanner → på."
            else "Samsung: Tillgänglighet → Installerade appar → Pokémon-skanner (Pokébollen) → på."
        ).apply { textSize = 12f })
        root.addView(body("Är reglaget grått eller står det \"Begränsad inställning\"? Tryck på knappen nedan, sedan ⋮ uppe till höger → \"Tillåt begränsade inställningar\", och försök igen.").apply { textSize = 12f })
        root.addView(Button(this).apply {
            text = "Öppna appinfo"
            setOnClickListener { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        })

        root.addView(heading("3. Prishistorik"))
        root.addView(body("Varje skanning sparas i telefonen, så att du kan se hur priset på dina kort ändras."))
        root.addView(Button(this).apply {
            text = "Visa prishistorik"
            setOnClickListener { startActivity(Intent(this@MainActivity, HistoryActivity::class.java)) }
        })

        root.addView(heading("Reserv: skärminspelning"))
        root.addView(body("Om tillgänglighetstjänsten inte går att slå på kan du köra bollen med skärminspelning i stället. Då frågar Android varje gång bollen startas – välj \"Hela skärmen\"."))
        overlayStatus = body("")
        root.addView(overlayStatus)
        root.addView(Button(this).apply {
            text = "Tillåt visning över andra appar"
            setOnClickListener {
                startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        })
        if (isXiaomi) {
            root.addView(body("Xiaomi: slå också på \"Visa popup-fönster när appen körs i bakgrunden\" och \"Visa popup-fönster\" under Andra behörigheter."))
            root.addView(Button(this).apply { text = "Öppna Xiaomi-behörigheter"; setOnClickListener { openXiaomiPermissions() } })
        }
        startButton = Button(this).apply { text = "Starta med skärminspelning"; setOnClickListener { start() } }
        root.addView(startButton)
        root.addView(Button(this).apply {
            text = "Stäng den bollen"
            setOnClickListener { startService(Intent(this@MainActivity, ScanService::class.java).setAction(ScanService.ACTION_STOP)) }
        })

        root.addView(body("\nPriserna är Cardmarkets trendpris omräknat till kronor och justerat för skick. Står skicket inte i annonsen används Near Mint-pris. Allt är gratis: textigenkänningen sker i telefonen och priserna kommer från pokemontcg.io.").apply { textSize = 12f })

        CrashLog.last(this)?.let { err ->
            root.addView(heading("Senaste fel"))
            root.addView(body("Om bollen försvann eller appen kraschade står felet här. Tryck Kopiera och klistra in det i chatten.").apply { textSize = 12f })
            root.addView(TextView(this).apply {
                text = err; textSize = 10f; setTextIsSelectable(true); setTextColor(Color.DKGRAY)
                typeface = Typeface.MONOSPACE
            })
            root.addView(Button(this).apply {
                text = "Kopiera fel"
                setOnClickListener {
                    val cm = getSystemService(android.content.ClipboardManager::class.java)!!
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("fel", err))
                    toast("Kopierat")
                }
            })
            root.addView(Button(this).apply { text = "Rensa fel"; setOnClickListener { CrashLog.clear(this@MainActivity); recreate() } })
        }

        return ScrollView(this).apply { addView(root); setBackgroundColor(Color.WHITE); isFillViewport = true }
    }

    private fun save() {
        settings.tcgApiKey = tcgInput.text.toString()
    }

    private fun refreshStatus() {
        val ok = AndroidSettings.canDrawOverlays(this)
        overlayStatus.text = if (ok) "✓ Bubblan får visas över andra appar." else "✗ Appen saknar behörighet att visa bubblan. Tryck på knappen nedan och slå på den."
        overlayStatus.setTextColor(if (ok) Color.rgb(0, 128, 0) else Color.rgb(190, 0, 0))
        startButton.text = if (ScanService.running) "Starta om med skärminspelning" else "Starta med skärminspelning"
        val a11yOn = ScanAccessibilityService.instance != null
        a11yStatus.text = if (a11yOn) "✓ Pokébollen är på. Byt till valfri app och tryck på bollen." else "✗ Inte påslagen än. Tryck Öppna Tillgänglighet och slå på Pokémon-skanner."
        a11yStatus.setTextColor(if (a11yOn) Color.rgb(0, 128, 0) else Color.rgb(190, 0, 0))
    }

    private fun openXiaomiPermissions() {
        val miui = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            putExtra("extra_pkgname", packageName)
        }
        try {
            startActivity(miui)
        } catch (_: Exception) {
            startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun start() {
        save()
        if (!AndroidSettings.canDrawOverlays(this)) { toast("Tillåt visning över andra appar först."); return }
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
        if (resultCode != RESULT_OK || data == null) { toast("Skärminspelning nekades. Bubblan behöver den för att kunna skanna."); return }
        val svc = Intent(this, ScanService::class.java)
            .setAction(ScanService.ACTION_START)
            .putExtra(ScanService.EXTRA_CODE, resultCode)
            .putExtra(ScanService.EXTRA_DATA, data)
        startForegroundService(svc)
        toast("Bubblan är igång. Öppna en annons och tryck på bubblan.")
        moveTaskToBack(true)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_CAPTURE = 1
        private const val REQ_NOTIF = 2
    }
}
