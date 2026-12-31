package com.ridemate

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

object RideStore {
    private const val KEY_RIDES = "ride_history"
    private const val KEY_FUELS = "fuel_history"
    const val KEY_SERVICE_TARGET = "service_target_km"
    const val KEY_SERVICE_INTERVAL = "service_interval_km"
    const val KEY_SERVICE_ALERTED = "service_alerted_target"
    const val DEFAULT_SERVICE_INTERVAL = 3000.0

    fun addRide(p: SharedPreferences, tripM: Double, rideMs: Long) {
        if (tripM < 50.0 && rideMs < 10_000L) return
        val arr = readArray(p, KEY_RIDES)
        val hours = rideMs / 3_600_000.0
        val km = tripM / 1000.0
        val avgKmh = if (hours > 0.001) km / hours else 0.0
        arr.put(JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("km", km)
            put("min", rideMs / 60_000L)
            put("avg", avgKmh)
        })
        p.edit().putString(KEY_RIDES, arr.toString()).apply()
    }

    fun addFuel(p: SharedPreferences, odoKm: Double, litres: Double, mileage: Double?) {
        val arr = readArray(p, KEY_FUELS)
        arr.put(JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("odo", odoKm)
            put("litres", litres)
            if (mileage != null) put("mileage", mileage)
        })
        p.edit().putString(KEY_FUELS, arr.toString()).apply()
    }

    fun formatRideHistory(p: SharedPreferences): String {
        val arr = readArray(p, KEY_RIDES)
        if (arr.length() == 0) return "No completed rides yet."
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val sb = StringBuilder()
        for (i in arr.length() - 1 downTo 0) {
            val o = arr.getJSONObject(i)
            sb.append(df.format(Date(o.optLong("ts"))))
                .append("  ·  %.2f km  ·  %d min  ·  avg %.1f km/h\n".format(
                    o.optDouble("km"), o.optLong("min"), o.optDouble("avg")
                ))
        }
        return sb.toString().trim()
    }

    fun buildCsv(p: SharedPreferences): String {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val sb = StringBuilder()
        sb.append("type,date,distance_or_odo_km,duration_min_or_litres,avg_kmh_or_mileage\n")
        val rides = readArray(p, KEY_RIDES)
        for (i in 0 until rides.length()) {
            val o = rides.getJSONObject(i)
            sb.append("ride,%s,%.2f,%d,%.1f\n".format(
                df.format(Date(o.optLong("ts"))),
                o.optDouble("km"),
                o.optLong("min"),
                o.optDouble("avg")
            ))
        }
        val fuels = readArray(p, KEY_FUELS)
        for (i in 0 until fuels.length()) {
            val o = fuels.getJSONObject(i)
            val m = if (o.has("mileage")) "%.1f".format(o.optDouble("mileage")) else ""
            sb.append("fuel,%s,%.1f,%.2f,%s\n".format(
                df.format(Date(o.optLong("ts"))),
                o.optDouble("odo"),
                o.optDouble("litres"),
                m
            ))
        }
        return sb.toString()
    }

    fun saveCsvToFile(ctx: Context, csv: String): java.io.File {
        val file = java.io.File(ctx.getExternalFilesDir(null), "ridemate_export.csv")
        file.writeText(csv)
        return file
    }

    private fun readArray(p: SharedPreferences, key: String): JSONArray {
        val raw = p.getString(key, null) ?: return JSONArray()
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }
}
