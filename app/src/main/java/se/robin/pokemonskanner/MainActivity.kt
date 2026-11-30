package se.robin.pokemonskanner

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Startsidan. Själva appen är Pokébollen som ligger ovanpå andra appar; här
 * slår man på de två inställningar som behövs, och hittar historik och fel.
 */
class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var step1: View
    private lateinit var step2: View
    private lateinit var ready: View
    private lateinit var ballToggle: TextView
    private val main = Handler(Looper.getMainLooper())

    private val poll = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        window.statusBarColor = Color.WHITE
        setContentView(build())
    }

    override fun onResume() { super.onResume(); main.post(poll) }
    override fun onPause() { super.onPause(); main.removeCallbacks(poll) }

    private fun dp(v: Int) = ui.dp(v)

    private fun build(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(36), dp(22), dp(24))
            setBackgroundColor(Color.WHITE)
        }
        col.addView(PokeballView(this), LinearLayout.LayoutParams(dp(84), dp(84)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12) })
        col.addView(ui.text("Pokémon-skanner", 26f, true).apply { gravity = Gravity.CENTER })
        col.addView(ui.text("Tryck på Pokébollen när du tittar på en annons. Appen läser kortets namn och nummer och visar vad det är värt enligt Cardmarket, TCGplayer, PriceCharting och sålda eBay-annonser.", 15f, color = Color.DKGRAY).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(20))
        })

        step1 = step("1", "Låt bollen läsa skärmen",
            "Välj Pokémon-skanner som digital assistent-app. Det är Androids egen funktion för att läsa skärmen (samma som Gemini använder) – ingen skärminspelning.",
            "Öppna inställningen") { showAssistantSetup() }
        step2 = step("2", "Visa bollen över andra appar",
            "Slå på Pokémon-skanner under \"Visa över andra appar\"." + if (isXiaomi()) " Xiaomi: slå också på \"Visa popup-fönster när appen körs i bakgrunden\"." else "",
            "Öppna inställningen") { openOverlaySettings() }
        col.addView(step1)
        col.addView(step2)

        ready = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = ui.pill(Color.rgb(232, 246, 236), 16)
            addView(ui.text("✓ Klart!", 18f, true, Color.rgb(0, 120, 50)))
            addView(ui.text("Pokébollen ligger nu ovanpå andra appar. Öppna en annons i Vinted, Tradera, Blocket eller webbläsaren och tryck på bollen. Dra den vart du vill – vid kanten glider den in till hälften.", 14f, color = Color.DKGRAY))
        }
        col.addView(ready, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(ui.flatButton("Prishistorik") { startActivity(Intent(this, HistoryActivity::class.java)) })
        ballToggle = ui.flatButton("") {
            BallOverlay.setEnabled(this, !BallOverlay.enabled(this))
            AssistService.instance?.refreshBall()
            refresh()
        }
        row.addView(ballToggle)
        row.addView(ui.flatButton("Om / fel") { showInfo() })
        col.addView(row)
        col.addView(ui.text("Version ${appVersion(this)}", 12f, color = Color.GRAY).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        return ScrollView(this).apply { setBackgroundColor(Color.WHITE); addView(col) }
    }

    private fun step(n: String, title: String, body: String, button: String, action: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = ui.pill(Color.rgb(246, 246, 248), 16)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        box.addView(ui.text("Steg $n: $title", 17f, true))
        box.addView(ui.text(body, 14f, color = Color.DKGRAY).apply { setPadding(0, dp(4), 0, dp(10)) })
        box.addView(ui.redButton(button, action), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)))
        return box
    }

    private fun refresh() {
        val assistant = AssistSession.isAssistant(this)
        val overlay = BallOverlay.canShow(this)
        step1.visibility = if (assistant) View.GONE else View.VISIBLE
        step2.visibility = if (overlay) View.GONE else View.VISIBLE
        ready.visibility = if (assistant && overlay) View.VISIBLE else View.GONE
        ballToggle.text = if (BallOverlay.enabled(this)) "Göm bollen" else "Visa bollen"
        if (assistant && overlay) AssistService.instance?.refreshBall()
    }

    private fun isXiaomi() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

    private fun openOverlaySettings() {
        try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (_: Exception) {
            try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
        }
    }

    private fun showAssistantSetup() {
        val samsung = Build.MANUFACTURER.equals("samsung", true)
        val where = when {
            samsung -> "Samsung: Appar → Välj standardappar → Digital assistent-app → Enhetens assistansapp → Pokémon-skanner."
            isXiaomi() -> "Xiaomi: Appar → Hantera appar → ⋮ → Standardappar → Assistent → Pokémon-skanner."
            else -> "Välj Digital assistent-app → Pokémon-skanner."
        }
        AlertDialog.Builder(this).setTitle("Digital assistent")
            .setMessage("$where\n\nSlå sedan på \"Analysera text på skärmen\" och \"Använd skärmbild\" om de finns. Gå tillbaka hit när du är klar.\n\nDu kan byta tillbaka till Gemini när du vill.")
            .setPositiveButton("Öppna inställningar") { _, _ -> AssistSession.openAssistantSettings(this) }
            .setNegativeButton("Avbryt", null)
            .show()
    }

    private fun showInfo() {
        val crash = CrashLog.last(this)
        val msg = buildString {
            append("Version ${appVersion(this@MainActivity)}\n\n")
            append("Tryck på Pokébollen så tar Android en skärmbild och läser texten på skärmen. Appen letar efter kortnummer (t.ex. 146/128) och kortnamn med textigenkänning i telefonen, ")
            append("slår upp kortet i TCGdex och pokemontcg.io och hämtar priser från Cardmarket, TCGplayer, PriceCharting och sålda eBay-annonser. Ungefärligt värde = mittenvärdet.\n\n")
            append("Gratis, inget konto, ingen nyckel. Skärmbilden lämnar aldrig telefonen.")
            if (crash != null) append("\n\nSenaste fel:\n${crash.take(1500)}")
        }
        val b = AlertDialog.Builder(this).setTitle("Pokémon-skanner").setMessage(msg).setPositiveButton("Ok", null)
        if (crash != null) b.setNeutralButton("Rensa fel") { _, _ -> CrashLog.clear(this) }
        b.show()
    }
}
