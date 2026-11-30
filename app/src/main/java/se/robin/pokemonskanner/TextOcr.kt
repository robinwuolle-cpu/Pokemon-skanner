package se.robin.pokemonskanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import se.robin.pokemonskanner.core.OcrLine
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Textigenkänning med Google ML Kit – körs i telefonen, gratis och utan nyckel.
 * Små texter (som kortnumret i kortets nedre hörn) missas ofta på hela skärmbilden,
 * så bilden läses också i överlappande rutor som förstoras upp.
 */
object TextOcr {
    /** Får inte anropas på huvudtråden. */
    fun recognize(jpegBase64: String): List<OcrLine> {
        val bytes = Base64.decode(jpegBase64, Base64.NO_WRAP)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return emptyList()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val out = mutableListOf<OcrLine>()
        try {
            run(recognizer, bmp, 1f, out)
            // 3×3 rutor med överlapp, förstorade ca 2,5 gånger.
            val grid = 3
            val tw = bmp.width / grid
            val th = bmp.height / grid
            val ox = (tw * 0.2).toInt()
            val oy = (th * 0.2).toInt()
            for (gy in 0 until grid) for (gx in 0 until grid) {
                val x = max(0, gx * tw - ox)
                val y = max(0, gy * th - oy)
                val w = min(bmp.width - x, tw + 2 * ox)
                val h = min(bmp.height - y, th + 2 * oy)
                if (w < 40 || h < 40) continue
                val scale = min(2.5f, 2200f / max(w, h))
                val tile = Bitmap.createBitmap(bmp, x, y, w, h)
                val big = if (scale > 1.1f) Bitmap.createScaledBitmap(tile, (w * scale).roundToInt(), (h * scale).roundToInt(), true) else tile
                try {
                    run(recognizer, big, if (big === tile) 1f else scale, out)
                } catch (_: Exception) {
                } finally {
                    if (big !== tile) big.recycle()
                    tile.recycle()
                }
            }
        } finally {
            recognizer.close()
            bmp.recycle()
        }
        return out
    }

    private fun run(recognizer: com.google.mlkit.vision.text.TextRecognizer, b: Bitmap, scale: Float, out: MutableList<OcrLine>) {
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(b, 0)), 20, TimeUnit.SECONDS)
        for (block in text.textBlocks) for (line in block.lines) {
            val h = line.boundingBox?.height() ?: 0
            out += OcrLine(line.text, (h / scale).roundToInt())
        }
    }
}
