package com.ridemate

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.location.*
import android.os.*

class RideService : Service(), LocationListener {
    companion object {
        const val PREFS = "ride"
        const val CH_RIDE = "ride"
        const val CH_BREAK = "break"
        const val ACTION_START = "com.ridemate.START"
        const val ACTION_STOP = "com.ridemate.STOP"
        const val ACTION_RESET_TRIP = "com.ridemate.RESET_TRIP"

        private const val NOTIF_RIDE = 1
        private const val NOTIF_BREAK = 2
        private const val NOTIF_SERVICE = 3
        private const val MAX_GAP_MS = 15_000L
        private const val MAX_SPEED_MPS = 50.0 // 180 km/h sanity cap for scooter GPS glitches
        private const val MOVING_SPEED_MPS = 1.5
        private const val STOP_RESET_MS = 5 * 60_000L
        private const val BREAK_INTERVAL_MS = 75 * 60_000L
        private const val PERSIST_INTERVAL_MS = 5_000L
        private const val SYNC_INTERVAL_MS = 15_000L
        private const val HOME_RADIUS_M = 150.0

        @Volatile var running = false
        @Volatile var tripM = 0.0
        @Volatile var speed = 0f
        @Volatile var rideMs = 0L
        @Volatile var gpsActive = false
        @Volatile var lastLat = 0.0
        @Volatile var lastLng = 0.0
        @Volatile var hasFix = false

        fun readDouble(p: SharedPreferences, key: String, default: Double = 0.0): Double {
            if (!p.contains(key)) return default
            return try {
                java.lang.Double.longBitsToDouble(p.getLong(key, java.lang.Double.doubleToRawLongBits(default)))
            } catch (_: ClassCastException) {
                p.getFloat(key, default.toFloat()).toDouble()
            }
        }

        fun writeDouble(e: SharedPreferences.Editor, key: String, value: Double): SharedPreferences.Editor =
            e.putLong(key, java.lang.Double.doubleToRawLongBits(value))
    }

    private lateinit var lm: LocationManager
    private lateinit var nm: NotificationManager
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private var last: Location? = null
    private var lastGpsFixMs = 0L
    private var lastPersistMs = 0L
    private var lastSyncMs = 0L
    private var totalKm = 0.0
    private var stoppedMs = 0L
    private var sinceBreakMs = 0L
    private var restLoggedThisStop = false
    private var reachedHomeThisRide = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(LocationManager::class.java)
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_RIDE, "Ride tracking", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_BREAK, "Break alerts", NotificationManager.IMPORTANCE_HIGH)
                .apply { enableVibration(true) }
        )
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (i?.action == ACTION_RESET_TRIP) {
            tripM = 0.0
            rideMs = 0L
            sinceBreakMs = 0L
            stoppedMs = 0L
            last = null
            persistState()
            if (!running) stopSelf()
            return if (running) START_STICKY else START_NOT_STICKY
        }

        val isFreshStart = i?.action == ACTION_START && !running
        totalKm = readDouble(prefs, "totalKm", 0.0)

        if (isFreshStart) {
            tripM = 0.0
            rideMs = 0L
            sinceBreakMs = 0L
            stoppedMs = 0L
            last = null
            prefs.edit()
                .putLong("tripM_bits", java.lang.Double.doubleToRawLongBits(0.0))
                .putLong("rideMs", 0L)
                .putLong("sinceBreakMs", 0L)
                .apply()
        } else if (!running) {
            // Restoring after OS restart
            tripM = java.lang.Double.longBitsToDouble(prefs.getLong("tripM_bits", 0L))
            rideMs = prefs.getLong("rideMs", 0L)
            sinceBreakMs = prefs.getLong("sinceBreakMs", 0L)
        }

        startForeground(NOTIF_RIDE, rideNotification("Starting GPS..."))

        if (!running) {
            val registered = registerLocationUpdates()
            if (!registered) {
                nm.notify(NOTIF_RIDE, rideNotification("Location permission missing"))
                stopSelf()
                return START_NOT_STICKY
            }
            running = true
            lastPersistMs = SystemClock.elapsedRealtime()
        }
        return START_STICKY
    }

    private fun registerLocationUpdates(): Boolean {
        return try {
            var any = false
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, this, Looper.getMainLooper())
                any = true
            }
            if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 5f, this, Looper.getMainLooper())
                any = true
            }
            any
        } catch (_: SecurityException) {
            false
        }
    }

    private fun rideNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, RideService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CH_RIDE)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("RideMate")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
            .build()
    }

    private fun alertNotification(text: String): Notification =
        Notification.Builder(this, CH_BREAK)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("RideMate Break Alert")
            .setContentText(text)
            .setAutoCancel(true)
            .build()

    override fun onLocationChanged(l: Location) {
        val nowMs = SystemClock.elapsedRealtime()
        val isGps = l.provider == LocationManager.GPS_PROVIDER
        if (isGps) {
            if (l.accuracy > 25f) return
            lastGpsFixMs = nowMs
            gpsActive = true
        } else {
            // Use network only as fallback when GPS hasn't updated recently
            if (nowMs - lastGpsFixMs < 15_000L) return
            if (l.accuracy > 40f) return
            gpsActive = false
        }

        val prev = last
        last = l
        lastLat = l.latitude
        lastLng = l.longitude
        hasFix = true
        if (prev == null) {
            speed = if (l.hasSpeed()) l.speed * 3.6f else 0f
            return
        }

        val dt = (l.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1_000_000L
        if (dt <= 0L) return

        // Ignore huge GPS gaps (e.g. tunnel, phone sleep, lost signal) to prevent distance jumps
        if (dt > MAX_GAP_MS) {
            speed = if (l.hasSpeed()) l.speed * 3.6f else 0f
            return
        }

        val d = prev.distanceTo(l).toDouble()
        val impliedMps = d / (dt / 1000.0)
        if (impliedMps > MAX_SPEED_MPS) return

        val mps = if (l.hasSpeed()) l.speed.toDouble() else impliedMps
        speed = (mps * 3.6).toFloat()

        if (mps > MOVING_SPEED_MPS) {
            tripM += d
            totalKm += d / 1000.0
            rideMs += dt
            sinceBreakMs += dt
            stoppedMs = 0L
            restLoggedThisStop = false
        } else {
            stoppedMs += dt
            if (stoppedMs > STOP_RESET_MS) {
                sinceBreakMs = 0L
                if (!restLoggedThisStop) {
                    restLoggedThisStop = true
                    LiveSync.enqueueEvent(prefs, "rest", org.json.JSONObject().apply {
                        put("ts", System.currentTimeMillis())
                        put("lat", lastLat)
                        put("lng", lastLng)
                    })
                }
            }
            checkHomeArrival(l)
        }

        if (sinceBreakMs > BREAK_INTERVAL_MS) {
            nm.notify(NOTIF_BREAK, alertNotification("75 minutes riding. Stop safely and take a break."))
            sinceBreakMs = 0L
        }

        if (nowMs - lastPersistMs >= PERSIST_INTERVAL_MS) {
            persistState()
            checkServiceReminder()
            nm.notify(
                NOTIF_RIDE,
                rideNotification("%.0f km/h · %.2f km · %d min".format(speed, tripM / 1000.0, rideMs / 60_000L))
            )
            lastPersistMs = nowMs
        }

        if (nowMs - lastSyncMs >= SYNC_INTERVAL_MS) {
            pushLive("riding_or_stopped")
            lastSyncMs = nowMs
        }
    }

    private fun checkHomeArrival(l: Location) {
        if (reachedHomeThisRide || tripM < 200.0) return
        val hLat = readDouble(prefs, LiveSync.KEY_HOME_LAT, 0.0)
        val hLng = readDouble(prefs, LiveSync.KEY_HOME_LNG, 0.0)
        if (hLat == 0.0 && hLng == 0.0) return
        val home = Location("home").apply { latitude = hLat; longitude = hLng }
        if (l.distanceTo(home) <= HOME_RADIUS_M) {
            reachedHomeThisRide = true
            LiveSync.enqueueEvent(prefs, "reached", org.json.JSONObject().apply {
                put("ts", System.currentTimeMillis())
                put("lat", l.latitude)
                put("lng", l.longitude)
                put("auto", true)
            })
            nm.notify(NOTIF_BREAK, alertNotification("Reached home safely! Alert sent."))
        }
    }

    private fun pushLive(statusOverride: String) {
        val status = when {
            statusOverride == "offline" -> "offline"
            speed > 5.4f -> "riding"
            else -> "stopped"
        }
        val json = org.json.JSONObject().apply {
            put("lat", lastLat)
            put("lng", lastLng)
            put("speed", speed.toDouble())
            put("tripKm", tripM / 1000.0)
            put("rideMin", rideMs / 60_000L)
            put("status", status)
            put("batteryPct", LiveSync.getBatteryPct(this@RideService))
            put("updatedAt", System.currentTimeMillis())
        }
        LiveSync.pushLiveState(prefs, json)
    }

    private fun checkServiceReminder() {
        val target = readDouble(prefs, RideStore.KEY_SERVICE_TARGET, 0.0)
        if (target <= 0.0) return
        val alerted = readDouble(prefs, RideStore.KEY_SERVICE_ALERTED, -1.0)
        val odo = readDouble(prefs, "base", 0.0) + totalKm
        if (odo >= target && alerted != target) {
            val edit = prefs.edit()
            writeDouble(edit, RideStore.KEY_SERVICE_ALERTED, target)
            edit.apply()
            nm.notify(
                NOTIF_SERVICE,
                alertNotification("Service due at %.0f km (current odo %.1f km).".format(target, odo))
            )
        }
    }

    private fun persistState() {
        val edit = prefs.edit()
        writeDouble(edit, "totalKm", totalKm)
        edit.putLong("tripM_bits", java.lang.Double.doubleToRawLongBits(tripM))
        edit.putLong("rideMs", rideMs)
        edit.putLong("sinceBreakMs", sinceBreakMs)
        edit.apply()
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) gpsActive = true
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) {
            gpsActive = false
            nm.notify(NOTIF_RIDE, rideNotification("GPS is off — turn on Location"))
        }
    }

    override fun onDestroy() {
        try {
            lm.removeUpdates(this)
        } catch (_: SecurityException) {
        }
        RideStore.addRide(prefs, tripM, rideMs)
        persistState()
        pushLive("offline")
        running = false
        gpsActive = false
        speed = 0f
        super.onDestroy()
    }
}
