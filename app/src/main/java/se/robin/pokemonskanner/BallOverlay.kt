package se.robin.pokemonskanner

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs

/**
 * Den flytande Pokébollen. Den bor i assistenttjänsten, som Android själv håller
 * igång så länge appen är vald som digital assistent – därför stängs den inte av
 * batterisparläget. Dra den vart du vill; nära kanten glider den in till hälften.
 * Tryck = skanna hela sidan.
 */
class BallOverlay(private val ctx: Context, private val onTap: () -> Unit) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = ctx.getSharedPreferences("ball", Context.MODE_PRIVATE)
    private var ball: PokeballView? = null
    private var params: WindowManager.LayoutParams? = null
    private val size get() = (56 * ctx.resources.displayMetrics.density).toInt()

    val isShowing get() = ball?.isAttachedToWindow == true

    companion object {
        fun enabled(ctx: Context) = ctx.getSharedPreferences("ball", Context.MODE_PRIVATE).getBoolean("enabled", true)
        fun setEnabled(ctx: Context, on: Boolean) = ctx.getSharedPreferences("ball", Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
        fun canShow(ctx: Context) = Build.VERSION.SDK_INT < 23 || AndroidSettings.canDrawOverlays(ctx)
    }

    private fun screen(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels to m.heightPixels
        }
    }

    /** Lägger till bollen om den saknas. Säker att anropa ofta. */
    fun ensureShown() {
        if (!enabled(ctx) || !canShow(ctx)) { hide(); return }
        if (isShowing) return
        hide()
        try { show() } catch (e: Exception) { CrashLog.save(ctx, e); ball = null }
    }

    fun hide() {
        ball?.let { try { wm.removeViewImmediate(it) } catch (_: Exception) {} }
        ball = null
    }

    /** Göm bollen en kort stund (så den inte kommer med på skärmbilden). */
    fun setHidden(hidden: Boolean) {
        ball?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show() {
        val (sw, sh) = screen()
        val p = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", sw - size).coerceIn(0, sw - size)
            y = prefs.getInt("y", (sh * 0.35).toInt()).coerceIn(0, sh - size)
        }
        val v = PokeballView(ctx).apply {
            contentDescription = "Skanna sidan"
            elevation = 8f * ctx.resources.displayMetrics.density
        }
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragging = false
                    v.animate().translationX(0f).alpha(1f).setDuration(120).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        val (w, h) = screen()
                        p.x = (startX + dx).toInt().coerceIn(0, w - size)
                        p.y = (startY + dy).toInt().coerceIn(0, h - size)
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        snapToEdge(v, p)
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        onTap()
                        v.postDelayed({ dock(v, p) }, 1500)
                    }
                }
            }
            true
        }
        // Om systemet tar bort fönstret läggs bollen tillbaka.
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {}
            override fun onViewDetachedFromWindow(view: View) {
                if (ball === view) { ball = null; view.postDelayed({ ensureShown() }, 1000) }
            }
        })
        wm.addView(v, p)
        ball = v
        params = p
        dock(v, p)
    }

    /** Släpps bollen nära kanten fäster den där. */
    private fun snapToEdge(v: View, p: WindowManager.LayoutParams) {
        val (w, _) = screen()
        p.x = if (p.x + size / 2 < w / 2) 0 else w - size
        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
        prefs.edit().putInt("x", p.x).putInt("y", p.y).apply()
        dock(v, p)
    }

    /** Vid kanten glider bollen in så att ungefär halva syns. */
    private fun dock(v: View, p: WindowManager.LayoutParams) {
        val (w, _) = screen()
        val shift = size * 0.45f
        val tx = when (p.x) {
            0 -> -shift
            w - size -> shift
            else -> 0f
        }
        v.animate().translationX(tx).alpha(if (tx != 0f) 0.85f else 1f).setDuration(200).start()
    }
}
