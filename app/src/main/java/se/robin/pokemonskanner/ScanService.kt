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
 * Pokébollen ovanpå andra appar. Reservläget när tillgänglighetstjänsten inte används.
 */
class ScanService : Service(), ScreenSource {

    companion object {
        const val ACTION_START = "se.robin.pokemonskanner.START"
        const val ACTION_STOP = "se.robin.pokemonskanner.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "scanner"
        private const val NOTIF_ID = 1
        /** Längsta sida på skärmdumpen som skickas till textigenkänningen. */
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

    private var overlay: OverlayController? = null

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
            stopEverything()
            return START_NOT_STICKY
        }
        val o = overlay ?: OverlayController(this, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, this).also { overlay = it }
        o.show()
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

    /** Storlek på inspelningen: skärmens proportioner, längsta sida högst MAX_EDGE. */
    private fun captureSize(): Pair<Int, Int> {
        val (w, h) = screenSize(wm)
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
                CrashLog.save(this@ScanService, IllegalStateException("Skärminspelningen stoppades av systemet (t.ex. när skärmen låstes) – bollen stängdes."))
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
        overlay?.onConfigurationChanged()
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
        overlay?.hide()
        overlay = null
        releaseCapture()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        overlay?.hide()
        overlay = null
        releaseCapture()
        super.onDestroy()
    }


    // ---------- ScreenSource ----------

    override fun capture(callback: (Capture?) -> Unit) {
        if (projection == null) { callback(null); return }
        val shot = try { grabScreenshot() } catch (_: Exception) { null }
        callback(shot?.let { Capture(it, "") })
    }

    override fun unavailableMessage() =
        if (projection == null) "Skärminspelningen är avstängd. Öppna appen och starta igen."
        else "Fick ingen bild från skärmen. Prova igen om en sekund."

    override fun stop() = stopEverything()
}
