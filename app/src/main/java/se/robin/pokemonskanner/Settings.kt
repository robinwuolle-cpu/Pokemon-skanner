package se.robin.pokemonskanner

import android.content.Context
import se.robin.pokemonskanner.core.PriceLookup

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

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
}
