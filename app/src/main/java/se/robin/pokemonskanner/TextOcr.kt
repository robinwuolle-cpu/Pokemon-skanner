package se.robin.pokemonskanner

import android.graphics.BitmapFactory
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/** Textigenkänning med Google ML Kit – körs i telefonen, gratis och utan nyckel. */
object TextOcr {
    /** Får inte anropas på huvudtråden. */
    fun recognize(jpegBase64: String): String {
        val bytes = Base64.decode(jpegBase64, Base64.NO_WRAP)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            return Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)), 30, TimeUnit.SECONDS).text
        } finally {
            recognizer.close()
            bmp.recycle()
        }
    }
}
