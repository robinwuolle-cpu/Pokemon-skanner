package se.robin.pokemonskanner

import android.content.Context
import se.robin.pokemonskanner.core.PriceLookup

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString("apiKey", "") ?: ""
        set(v) = prefs.edit().putString("apiKey", v.trim()).apply()

    var model: String
        get() = prefs.getString("model", MODELS[0].first) ?: MODELS[0].first
        set(v) = prefs.edit().putString("model", v).apply()

    var tcgApiKey: String
        get() = prefs.getString("tcgApiKey", "") ?: ""
        set(v) = prefs.edit().putString("tcgApiKey", v.trim()).apply()

    var bubbleX: Int
        get() = prefs.getInt("bubbleX", 0)
        set(v) = prefs.edit().putInt("bubbleX", v).apply()

    var bubbleY: Int
        get() = prefs.getInt("bubbleY", 400)
        set(v) = prefs.edit().putInt("bubbleY", v).apply()

    /** Växelkurser cachas i 12 timmar. */
    fun rates(): PriceLookup.Rates {
        val time = prefs.getLong("fxTime", 0L)
        val sek = prefs.getFloat("fxSek", 0f).toDouble()
        val usd = prefs.getFloat("fxUsd", 0f).toDouble()
        if (sek > 0 && System.currentTimeMillis() - time < 12 * 3600 * 1000L) return PriceLookup.Rates(sek, usd)
        val fresh = PriceLookup.fetchRates()
        if (fresh != null) {
            prefs.edit().putLong("fxTime", System.currentTimeMillis())
                .putFloat("fxSek", fresh.sekPerEur.toFloat())
                .putFloat("fxUsd", fresh.usdPerEur.toFloat()).apply()
            return fresh
        }
        return if (sek > 0) PriceLookup.Rates(sek, usd) else PriceLookup.FALLBACK_RATES
    }

    companion object {
        val MODELS = listOf(
            "claude-opus-5-5" to "Claude Opus 5.5 (bäst, standard)",
            "claude-sonnet-5-5" to "Claude Sonnet 5.5 (billigare)",
            "claude-haiku-5-5" to "Claude Haiku 5.5 (billigast, sämre på svåra bilder)",
        )
    }
}
