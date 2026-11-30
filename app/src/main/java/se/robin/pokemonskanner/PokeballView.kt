package se.robin.pokemonskanner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.min

/** En platt 2D-Pokéboll som ritas direkt på en Canvas. */
class PokeballView(context: Context) : View(context) {
    private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(228, 32, 40) }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 25) }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 25); style = Paint.Style.STROKE }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 255, 255, 255) }
    private val oval = RectF()

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val stroke = size * 0.06f
        val r = size / 2f - stroke / 2f
        oval.set(cx - r, cy - r, cx + r, cy + r)

        canvas.drawArc(oval, 180f, 180f, true, red)   // övre halvan
        canvas.drawArc(oval, 0f, 180f, true, white)   // nedre halvan
        // Glans uppe till vänster
        canvas.drawCircle(cx - r * 0.45f, cy - r * 0.5f, r * 0.16f, shine)
        // Svart band
        black.strokeWidth = 0f
        canvas.drawRect(cx - r, cy - stroke * 0.8f, cx + r, cy + stroke * 0.8f, black)
        // Kantlinje
        outline.strokeWidth = stroke
        canvas.drawCircle(cx, cy, r, outline)
        // Knappen i mitten
        canvas.drawCircle(cx, cy, r * 0.32f, black)
        canvas.drawCircle(cx, cy, r * 0.22f, white)
        outline.strokeWidth = stroke * 0.4f
        canvas.drawCircle(cx, cy, r * 0.13f, outline)
    }
}
