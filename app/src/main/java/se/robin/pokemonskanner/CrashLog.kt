package se.robin.pokemonskanner

import android.app.Application
import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Sparar senaste felet så att det kan visas i appen (inga loggar skickas någonstans). */
object CrashLog {
    private const val PREFS = "crash"

    fun save(ctx: Context, t: Throwable) {
        Log.e("PokemonSkanner", "Fel", t)
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
        val text = "$time\n${Log.getStackTraceString(t)}".take(4000)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("last", text).commit()
    }

    fun last(ctx: Context): String? = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", null)

    fun clear(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("last").apply()
}

/** Versionen som visas i appen, t.ex. "0.4 (build 10)". */
fun appVersion(ctx: Context): String = try {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
} catch (_: Exception) { "?" }

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try { CrashLog.save(this, e) } catch (_: Exception) {}
            previous?.uncaughtException(thread, e)
        }
    }
}
