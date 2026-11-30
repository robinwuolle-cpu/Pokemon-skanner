package se.robin.pokemonskanner

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import java.io.File
import java.io.FileOutputStream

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

class AssistSession(context: Context) : VoiceInteractionSession(context) {
    private val main = Handler(Looper.getMainLooper())
    private var screenText: String? = null
    private var screenshot: Bitmap? = null
    private var gotText = false
    private var gotShot = false
    private var launched = false

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        launched = false
        gotText = (showFlags and SHOW_WITH_ASSIST) == 0
        gotShot = (showFlags and SHOW_WITH_SCREENSHOT) == 0
        screenText = null
        screenshot = null
        // Vänta högst 2,5 s på skärmbild och text, öppna sedan med det som finns.
        main.postDelayed({ launch() }, 2500)
        maybeLaunch()
    }

    @Deprecated("Deprecated in Java")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        try {
            val sb = StringBuilder()
            content?.webUri?.let { sb.append(it.toString()).append('\n') }
            structure?.let { s -> for (i in 0 until s.windowNodeCount) collect(s.getWindowNodeAt(i).rootViewNode, sb) }
            screenText = sb.toString().take(12000)
        } catch (e: Exception) {
            CrashLog.save(context, e)
        }
        gotText = true
        maybeLaunch()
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
        maybeLaunch()
    }

    private fun maybeLaunch() {
        if (gotText && gotShot) main.post { launch() }
    }

    private fun launch() {
        if (launched) return
        launched = true
        main.removeCallbacksAndMessages(null)
        val shot = screenshot
        var path: String? = null
        if (shot != null) try {
            val f = File(context.cacheDir, "skarm.png")
            FileOutputStream(f).use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            path = f.absolutePath
        } catch (e: Exception) { CrashLog.save(context, e) }
        val intent = Intent(context, ScreenSearchActivity::class.java)
            .putExtra(ScreenSearchActivity.EXTRA_SHOT, path)
            .putExtra(ScreenSearchActivity.EXTRA_TEXT, screenText ?: "")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        try {
            startAssistantActivity(intent)
        } catch (e: Exception) {
            CrashLog.save(context, e)
            try { context.startActivity(intent) } catch (_: Exception) {}
        }
        hide()
    }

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
