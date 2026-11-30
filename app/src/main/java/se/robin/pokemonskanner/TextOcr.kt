package se.robin.pokemonskanner

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import se.robin.pokemonskanner.core.OcrLine
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Textigenkänning med Google ML Kit – körs i telefonen, gratis och utan nyckel.
 * Ingen funktion här får anropas på huvudtråden.
 */
object TextOcr {
    private val recognizer: TextRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /** Snabb läsning av en kamerabild (en gång per bildruta). */
    fun quick(bmp: Bitmap): List<OcrLine> {
        val out = mutableListOf<OcrLine>()
        run(bmp, 1f, out)
        return out
    }

    /**
     * Noggrann läsning av en bild: hela bilden + överlappande rutor som förstoras,
     * så att små texter som kortnumret i kortets nedre hörn också hittas.
     */
    fun thorough(bmp: Bitmap): List<OcrLine> {
        val out = mutableListOf<OcrLine>()
        run(bmp, 1f, out)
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
            var tile: Bitmap? = null
            var big: Bitmap? = null
            try {
                tile = Bitmap.createBitmap(bmp, x, y, w, h)
                big = if (scale > 1.1f) Bitmap.createScaledBitmap(tile, (w * scale).roundToInt(), (h * scale).roundToInt(), true) else tile
                run(big, if (big === tile) 1f else scale, out)
            } catch (_: Throwable) {
                // En ruta som inte går att läsa (t.ex. ont om minne) hoppas över.
            } finally {
                if (big != null && big !== tile) big.recycle()
                if (tile != null && tile !== bmp) tile.recycle()
            }
        }
        return out
    }

    private fun run(b: Bitmap, scale: Float, out: MutableList<OcrLine>) {
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(b, 0)), 20, TimeUnit.SECONDS)
        for (block in text.textBlocks) for (line in block.lines) {
            val h = line.boundingBox?.height() ?: 0
            out += OcrLine(line.text, (h / scale).roundToInt())
        }
    }
}
