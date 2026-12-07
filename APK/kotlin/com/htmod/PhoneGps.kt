/*
 * HTMOD Android : position du telephone (GPS + reseau, LocationManager, sans Google Play). Suivie tant que
 * l'appli est a l'ecran ; derniere position gardee (Prefs) pour la carte, le partage WhatsApp et la
 * position d'observation des satellites (qui suit le telephone sauf position saisie a la main).
 */
package com.htmod

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper

object PhoneGps {
    class Fix(val lat: Double, val lon: Double, val accuracyM: Float, val time: Long, val provider: String)

    @Volatile var fix: Fix? = null
        private set
    /** Incremente a chaque nouvelle position (la carte se redessine). */
    @Volatile var version = 0L
        private set
    private var lm: LocationManager? = null
    private var running = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) = offer(l)
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
    }

    init {
        val la = Prefs.get("phoneLat", "").toDoubleOrNull()
        val lo = Prefs.get("phoneLon", "").toDoubleOrNull()
        if (la != null && lo != null) fix = Fix(la, lo, Prefs.get("phoneAcc", "9999").toFloatOrNull() ?: 9999f, Prefs.get("phoneTime", "0").toLongOrNull() ?: 0L, "memo")
    }

    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Position recente (moins de 10 min) ? */
    fun fresh(): Boolean { val f = fix ?: return false; return System.currentTimeMillis() - f.time < 600_000 }

    @SuppressLint("MissingPermission")
    @Synchronized fun start(c: Context) {
        if (running || !allowed(c)) return
        val m = c.applicationContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager? ?: return
        lm = m
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            try { m.getLastKnownLocation(p)?.let { offer(it) } } catch (e: Exception) {}
        }
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try { if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, 3000L, 3f, listener, Looper.getMainLooper()) } catch (e: Exception) {}
        }
        running = true
    }

    @Synchronized fun stop() {
        if (!running) return
        try { lm?.removeUpdates(listener) } catch (e: Exception) {}
        running = false
    }

    fun enabled(c: Context): Boolean {
        val m = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager? ?: return false
        return try { m.isProviderEnabled(LocationManager.GPS_PROVIDER) || m.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (e: Exception) { false }
    }

    /** Distance en km (formule de haversine). */
    fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = Math.PI / 180
        val a = Math.sin((lat2 - lat1) * r / 2).let { it * it } +
            Math.cos(lat1 * r) * Math.cos(lat2 * r) * Math.sin((lon2 - lon1) * r / 2).let { it * it }
        return 12742.0 * Math.asin(Math.min(1.0, Math.sqrt(a)))
    }

    private fun offer(l: Location) {
        val old = fix
        val acc = if (l.hasAccuracy()) l.accuracy else 500f
        // une position reseau imprecise ne remplace pas une position GPS precise de moins de 30 s
        if (old != null && old.provider != "memo" && l.time - old.time < 30_000 && acc > old.accuracyM * 2 && acc > 50) return
        if (old != null && l.time < old.time - 1000) return
        val f = Fix(l.latitude, l.longitude, acc, if (l.time > 0) l.time else System.currentTimeMillis(), l.provider ?: "?")
        fix = f
        version++
        Prefs.put("phoneLat", f.lat.toString()); Prefs.put("phoneLon", f.lon.toString())
        Prefs.put("phoneAcc", f.accuracyM.toString()); Prefs.put("phoneTime", f.time.toString())
        HtService.engine?.sats?.followPhone(f.lat, f.lon)
    }
}
