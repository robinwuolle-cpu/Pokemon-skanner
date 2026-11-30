package se.robin.pokemonskanner

import android.accessibilityservice.AccessibilityService
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Smidigt läge: Pokébollen visas så länge tillgänglighetstjänsten är på.
 * Skärmbilden tas med AccessibilityService.takeScreenshot (Android 11+), så
 * ingen fråga om skärminspelning dyker upp, och texten på skärmen läses direkt
 * från apparna så att rubrik, beskrivning och kortnummer kan läsas direkt som text.
 */
class ScanAccessibilityService : AccessibilityService(), ScreenSource {

    companion object {
        @Volatile var instance: ScanAccessibilityService? = null
        private const val MAX_EDGE = 2000
        private const val MAX_TEXT = 6000
    }

    private var overlay: OverlayController? = null
    private val executor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Skärminspelningsläget behövs inte när det här läget är på.
        if (ScanService.running) {
            startService(android.content.Intent(this, ScanService::class.java).setAction(ScanService.ACTION_STOP))
        }
        overlay = OverlayController(this, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, this).also { it.show() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
    }

    override fun onDestroy() {
        overlay?.hide()
        overlay = null
        instance = null
        executor.shutdown()
        super.onDestroy()
    }

    // ---------- ScreenSource ----------

    override fun capture(callback: (Capture?) -> Unit) {
        val text = try { readScreenText() } catch (_: Exception) { "" }
        if (Build.VERSION.SDK_INT < 30) {
            callback(Capture(null, text))
            return
        }
        takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val jpeg = try {
                    val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    result.hardwareBuffer.close()
                    hw?.let { toJpegBase64(it) }
                } catch (_: Exception) { null }
                callback(Capture(jpeg, text))
            }

            override fun onFailure(errorCode: Int) {
                // Ingen bild (t.ex. skyddad app) – försök ändå med texten.
                callback(if (text.isBlank()) null else Capture(null, text))
            }
        })
    }

    override fun unavailableMessage() =
        "Kunde inte läsa skärmen. Vissa appar (t.ex. bank- och streamingappar) blockerar skärmbilder. Prova igen om en sekund."

    override fun stop() {
        overlay?.hide()
        overlay = null
        // Stänger av tjänsten. Slå på den igen i appen eller under Tillgänglighet.
        disableSelf()
    }

    private fun toJpegBase64(hardware: Bitmap): String {
        val soft = hardware.copy(Bitmap.Config.ARGB_8888, false)
        hardware.recycle()
        val scale = min(1.0, MAX_EDGE.toDouble() / max(soft.width, soft.height))
        val bmp = if (scale < 1.0) {
            Bitmap.createScaledBitmap(soft, (soft.width * scale).roundToInt(), (soft.height * scale).roundToInt(), true)
                .also { if (it !== soft) soft.recycle() }
        } else soft
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** Samlar all synlig text från apparna på skärmen (utom vår egen). */
    private fun readScreenText(): String {
        val sb = StringBuilder()
        val roots = windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(rootInActiveWindow) }
        for (root in roots) {
            if (root.packageName?.toString() == packageName) continue
            collect(root, sb, 0)
            if (sb.length >= MAX_TEXT) break
        }
        return sb.toString().take(MAX_TEXT).trim()
    }

    private fun collect(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (node == null || depth > 40 || sb.length >= MAX_TEXT) return
        if (node.isVisibleToUser) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) sb.append(t).append('\n')
            if (d.isNotEmpty() && d != t) sb.append(d).append('\n')
        }
        for (i in 0 until node.childCount) collect(node.getChild(i), sb, depth + 1)
    }
}
