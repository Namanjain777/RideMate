package com.ridemate

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Dependency-free Firebase Realtime Database REST sync + offline event queue.
 * Format: <baseUrl>/rides/<rideCode>.json
 */
object LiveSync {
    const val DEFAULT_DB_URL = "https://ridemate-1d9d1-default-rtdb.asia-southeast1.firebasedatabase.app"
    const val KEY_DB_URL = "firebase_db_url"
    const val KEY_RIDE_CODE = "ride_code"
    const val KEY_MODE = "app_mode" // "rider" or "viewer"
    const val KEY_MOM_PHONE = "mom_phone"
    const val KEY_HOME_LAT = "home_lat"
    const val KEY_HOME_LNG = "home_lng"
    private const val KEY_QUEUE = "sync_queue"

    private val io = Executors.newSingleThreadExecutor()

    fun getBatteryPct(ctx: Context): Int {
        return try {
            val bm = ctx.getSystemService(BatteryManager::class.java)
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (pct in 0..100) pct else {
                val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) (level * 100) / scale else -1
            }
        } catch (_: Exception) {
            -1
        }
    }

    fun normalizeUrl(raw: String): String = raw.trim().trimEnd('/')

    private fun buildEndpoint(p: SharedPreferences): String? {
        val base = normalizeUrl(p.getString(KEY_DB_URL, DEFAULT_DB_URL) ?: DEFAULT_DB_URL)
        val code = (p.getString(KEY_RIDE_CODE, "") ?: "").trim()
        if (base.isEmpty() || code.isEmpty()) return null
        return "$base/rides/$code.json"
    }

    fun isConfigured(p: SharedPreferences): Boolean = buildEndpoint(p) != null

    /** Queue an event (fuel/rest/sos/reached_home) and flush queue in background. */
    fun enqueueEvent(p: SharedPreferences, type: String, payload: JSONObject) {
        val arr = readQueue(p)
        arr.put(JSONObject().apply {
            put("type", type)
            put("ts", System.currentTimeMillis())
            put("data", payload)
        })
        // Keep last 50 events max
        val trimmed = if (arr.length() > 50) {
            JSONArray().also { out -> for (i in arr.length() - 50 until arr.length()) out.put(arr.get(i)) }
        } else arr
        p.edit().putString(KEY_QUEUE, trimmed.toString()).apply()
        flushQueue(p)
    }

    fun flushQueue(p: SharedPreferences) {
        val endpoint = buildEndpoint(p) ?: return
        io.execute {
            val arr = readQueue(p)
            if (arr.length() == 0) return@execute
            val remaining = JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val type = item.optString("type")
                val data = item.optJSONObject("data") ?: continue
                val patch = JSONObject()
                when (type) {
                    "fuel" -> patch.put("lastFuelStop", data)
                    "rest" -> patch.put("lastRestStop", data)
                    "sos" -> patch.put("sosAlert", data)
                    "reached" -> patch.put("reachedSafely", data)
                    else -> patch.put(type, data)
                }
                if (!httpPatch(endpoint, patch.toString())) {
                    remaining.put(item)
                }
            }
            p.edit().putString(KEY_QUEUE, remaining.toString()).apply()
        }
    }

    fun pushLiveState(p: SharedPreferences, state: JSONObject) {
        val endpoint = buildEndpoint(p) ?: return
        io.execute {
            httpPatch(endpoint, state.toString())
            // Opportunistically flush buffered events when network works
            if (readQueue(p).length() > 0) flushQueue(p)
        }
    }

    fun touchViewer(p: SharedPreferences) {
        val endpoint = buildEndpoint(p) ?: return
        io.execute {
            val json = JSONObject().put("viewerLastSeen", System.currentTimeMillis())
            httpPatch(endpoint, json.toString())
        }
    }

    /** Free OpenStreetMap Nominatim place search (no API key required). */
    fun searchPlace(query: String, onResult: (List<Triple<String, Double, Double>>, String?) -> Unit) {
        val q = query.trim()
        if (q.isEmpty()) { onResult(emptyList(), "Enter a place name"); return }
        io.execute {
            try {
                val enc = java.net.URLEncoder.encode(q, "UTF-8")
                val url = "https://nominatim.openstreetmap.org/search?q=$enc&format=json&limit=5"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "RideMate-Android/1.0")
                }
                val code = conn.responseCode
                if (code !in 200..299) { conn.disconnect(); onResult(emptyList(), "Search failed (HTTP $code)"); return@execute }
                val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                conn.disconnect()
                val arr = JSONArray(body)
                val out = mutableListOf<Triple<String, Double, Double>>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    out.add(Triple(o.optString("display_name"), o.optString("lat").toDouble(), o.optString("lon").toDouble()))
                }
                onResult(out, null)
            } catch (e: Exception) {
                onResult(emptyList(), e.message ?: "Network error")
            }
        }
    }

    fun fetchRideState(p: SharedPreferences, onResult: (JSONObject?, String?) -> Unit) {
        val endpoint = buildEndpoint(p)
        if (endpoint == null) {
            onResult(null, "Set Firebase URL and Ride Code first")
            return
        }
        io.execute {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6000
                    readTimeout = 6000
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    onResult(null, "HTTP $code")
                    return@execute
                }
                val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                conn.disconnect()
                if (body.isBlank() || body == "null") {
                    onResult(null, "No data for this Ride Code yet")
                } else {
                    onResult(JSONObject(body), null)
                }
            } catch (e: Exception) {
                onResult(null, e.message ?: "Network error")
            }
        }
    }

    private fun httpPatch(url: String, jsonBody: String): Boolean {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                doOutput = true
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream).use { it.write(jsonBody) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (_: Exception) {
            false
        }
    }

    private fun readQueue(p: SharedPreferences): JSONArray {
        val raw = p.getString(KEY_QUEUE, null) ?: return JSONArray()
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }
}
