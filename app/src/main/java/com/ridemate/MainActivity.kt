package com.ridemate

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.*
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.*

class MainActivity : Activity() {
    private val styleUrl = "https://tiles.openfreemap.org/styles/liberty"
    private lateinit var mapView: MapView
    private lateinit var info: TextView
    private lateinit var statusText: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private var map: MapLibreMap? = null
    private var activeDownload: OfflineRegion? = null
    private var lastViewerPollMs = 0L
    private var viewerText = "Viewer mode — set Firebase URL & Ride Code in More"
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(RideService.PREFS, MODE_PRIVATE) }

    private fun isViewerMode() = prefs.getString(LiveSync.KEY_MODE, "rider") == "viewer"

    private val tick = object : Runnable {
        override fun run() {
            if (isViewerMode()) {
                info.text = viewerText
                startBtn.isEnabled = false
                stopBtn.isEnabled = false
                val now = System.currentTimeMillis()
                if (now - lastViewerPollMs >= 5_000L) {
                    lastViewerPollMs = now
                    pollViewerState()
                }
                ui.postDelayed(this, 1000)
                return
            }
            val base = RideService.readDouble(prefs, "base", 0.0)
            val totalKm = RideService.readDouble(prefs, "totalKm", 0.0)
            val mileage = RideService.readDouble(prefs, "mileage", 0.0)
            val odo = base + totalKm
            val stateLabel = when {
                !RideService.running -> "Idle"
                RideService.gpsActive -> "GPS"
                else -> "Waiting GPS"
            }
            info.text = "Speed %.0f km/h   Trip %.2f km   Ride %d min   [%s]\nOdo %.1f km   Mileage %.1f km/l".format(
                RideService.speed, RideService.tripM / 1000.0, RideService.rideMs / 60_000L,
                stateLabel, odo, mileage
            )
            startBtn.isEnabled = !RideService.running
            stopBtn.isEnabled = RideService.running
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        MapLibre.getInstance(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        info = TextView(this).apply {
            textSize = 17f
            setPadding(24, 24, 24, 12)
        }
        statusText = TextView(this).apply {
            textSize = 13f
            setPadding(24, 0, 24, 12)
            visibility = View.GONE
        }
        mapView = MapView(this)
        root.addView(info)
        root.addView(statusText)
        root.addView(mapView, LinearLayout.LayoutParams(-1, 0, 1f))

        val r1 = LinearLayout(this)
        startBtn = Button(this).apply { text = "Start"; setOnClickListener { startRide() } }
        stopBtn = Button(this).apply { text = "Stop"; setOnClickListener { stopRide() } }
        r1.addView(startBtn, LinearLayout.LayoutParams(0, -2, 1f))
        r1.addView(stopBtn, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(r1)

        fun row(vararg items: Pair<String, () -> Unit>) {
            val r = LinearLayout(this)
            for ((name, action) in items) {
                r.addView(Button(this).apply {
                    text = name
                    setOnClickListener { action() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            root.addView(r)
        }
        row(
            "Save map" to { saveMap() },
            "Petrol" to { ask("Litres filled (full tank)") { fuel(it) } },
            "Set odo" to { ask("Scooter odometer now (km)") { setOdometer(it) } }
        )
        row(
            "Maps" to { manageMaps() },
            "History" to { showHistory() },
            "SOS" to { sendSos() },
            "More" to { showMoreMenu() }
        )

        setContentView(root)
        mapView.onCreate(b)
        mapView.getMapAsync { m ->
            map = m
            m.cameraPosition = CameraPosition.Builder().target(LatLng(20.6, 79.0)).zoom(4.0).build()
            m.setStyle(styleUrl) { showMe(it) }
        }
        requestRequiredPermissions()
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun hasFineLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isLocationEnabled(): Boolean {
        val lm = getSystemService(LocationManager::class.java)
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun showMe(style: Style) {
        val m = map ?: return
        if (!hasFineLocation()) return
        try {
            m.locationComponent.activateLocationComponent(
                LocationComponentActivationOptions.builder(this, style).build()
            )
            m.locationComponent.isLocationComponentEnabled = true
            m.locationComponent.cameraMode = CameraMode.TRACKING
        } catch (_: SecurityException) {
        }
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        map?.style?.let { showMe(it) }
    }

    private fun startRide() {
        if (!hasFineLocation()) {
            toast("Allow precise location in phone settings")
            requestRequiredPermissions()
            return
        }
        if (!isLocationEnabled()) {
            AlertDialog.Builder(this)
                .setTitle("Turn on Location")
                .setMessage("GPS is off. Enable Location services to track your ride.")
                .setPositiveButton("Open Settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val intent = Intent(this, RideService::class.java).apply { action = RideService.ACTION_START }
        startForegroundService(intent)
        startBtn.isEnabled = false
        stopBtn.isEnabled = true
    }

    private fun stopRide() {
        val intent = Intent(this, RideService::class.java).apply { action = RideService.ACTION_STOP }
        startService(intent)
        stopBtn.isEnabled = false
        startBtn.isEnabled = true
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun setStatus(msg: String?) {
        ui.post {
            if (msg.isNullOrEmpty()) {
                statusText.visibility = View.GONE
            } else {
                statusText.text = msg
                statusText.visibility = View.VISIBLE
            }
        }
    }

    private fun ask(title: String, done: (Double) -> Unit) {
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(e)
            .setPositiveButton("OK") { _, _ ->
                val v = e.text.toString().toDoubleOrNull()
                if (v == null || v <= 0.0) toast("Enter a valid positive number")
                else done(v)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setOdometer(readingKm: Double) {
        val totalKm = RideService.readDouble(prefs, "totalKm", 0.0)
        val edit = prefs.edit()
        RideService.writeDouble(edit, "base", readingKm - totalKm)
        edit.apply()
        toast("Odometer set to %.1f km".format(readingKm))
    }

    private fun fuel(litres: Double) {
        val base = RideService.readDouble(prefs, "base", 0.0)
        val totalKm = RideService.readDouble(prefs, "totalKm", 0.0)
        val lastFill = RideService.readDouble(prefs, "lastFill", -1.0)
        val edit = prefs.edit()
        RideService.writeDouble(edit, "lastFill", totalKm)
        if (lastFill >= 0.0 && totalKm > lastFill) {
            val mileage = (totalKm - lastFill) / litres
            RideService.writeDouble(edit, "mileage", mileage)
            edit.apply()
            RideStore.addFuel(prefs, base + totalKm, litres, mileage)
            LiveSync.enqueueEvent(prefs, "fuel", org.json.JSONObject().apply {
                put("ts", System.currentTimeMillis())
                put("odo", base + totalKm)
                put("litres", litres)
                put("lat", RideService.lastLat)
                put("lng", RideService.lastLng)
            })
            toast("Mileage updated: %.1f km/l".format(mileage))
        } else {
            edit.apply()
            RideStore.addFuel(prefs, base + totalKm, litres, null)
            LiveSync.enqueueEvent(prefs, "fuel", org.json.JSONObject().apply {
                put("ts", System.currentTimeMillis())
                put("odo", base + totalKm)
                put("litres", litres)
                put("lat", RideService.lastLat)
                put("lng", RideService.lastLng)
            })
            toast("Saved first fill. Mileage appears from the second full tank.")
        }
    }

    private fun showMoreMenu() {
        val modeLabel = if (isViewerMode()) "Switch to Rider Mode" else "Switch to Viewer Mode (Mom)"
        val items = arrayOf(
            modeLabel,
            "Family sync setup (Firebase & code)",
            "Reached safely (send alert)",
            "Set Home spot (auto arrival alert)",
            "Service reminder",
            "Battery optimization",
            "Reset trip",
            "Export CSV (rides & fuel)"
        )
        AlertDialog.Builder(this)
            .setTitle("RideMate")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> toggleMode()
                    1 -> showFamilySetup()
                    2 -> sendReachedSafely()
                    3 -> saveHomeSpot()
                    4 -> setServiceReminder()
                    5 -> promptBatteryOptimization()
                    6 -> resetTrip()
                    7 -> exportCsv()
                }
            }
            .show()
    }

    private fun toggleMode() {
        val next = if (isViewerMode()) "rider" else "viewer"
        prefs.edit().putString(LiveSync.KEY_MODE, next).apply()
        lastViewerPollMs = 0L
        toast(if (next == "viewer") "Viewer Mode enabled" else "Rider Mode enabled")
    }

    private fun showFamilySetup() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 8)
        }
        val urlInput = EditText(this).apply {
            hint = "Firebase RTDB URL (https://xxx.firebaseio.com)"
            setText(prefs.getString(LiveSync.KEY_DB_URL, LiveSync.DEFAULT_DB_URL))
        }
        val codeInput = EditText(this).apply {
            hint = "Secret Ride Code (e.g. mom-2026)"
            setText(prefs.getString(LiveSync.KEY_RIDE_CODE, ""))
        }
        val phoneInput = EditText(this).apply {
            hint = "Mom's phone for WhatsApp SOS (optional)"
            inputType = InputType.TYPE_CLASS_PHONE
            setText(prefs.getString(LiveSync.KEY_MOM_PHONE, ""))
        }
        layout.addView(urlInput)
        layout.addView(codeInput)
        layout.addView(phoneInput)
        AlertDialog.Builder(this)
            .setTitle("Family Live Sync")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit()
                    .putString(LiveSync.KEY_DB_URL, LiveSync.normalizeUrl(urlInput.text.toString()))
                    .putString(LiveSync.KEY_RIDE_CODE, codeInput.text.toString().trim())
                    .putString(LiveSync.KEY_MOM_PHONE, phoneInput.text.toString().trim())
                    .apply()
                lastViewerPollMs = 0L
                toast("Family sync settings saved")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveHomeSpot() {
        if (!RideService.hasFix) {
            toast("Start a ride briefly so GPS gets your Home location first")
            return
        }
        val edit = prefs.edit()
        RideService.writeDouble(edit, LiveSync.KEY_HOME_LAT, RideService.lastLat)
        RideService.writeDouble(edit, LiveSync.KEY_HOME_LNG, RideService.lastLng)
        edit.apply()
        toast("Home spot saved (%.4f, %.4f)".format(RideService.lastLat, RideService.lastLng))
    }

    private fun sendReachedSafely() {
        val lat = RideService.lastLat
        val lng = RideService.lastLng
        LiveSync.enqueueEvent(prefs, "reached", org.json.JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("lat", lat)
            put("lng", lng)
            put("auto", false)
        })
        toast("Reached safely alert sent")
    }

    private fun sendSos() {
        val lat = RideService.lastLat
        val lng = RideService.lastLng
        val mapsLink = if (RideService.hasFix) "https://maps.google.com/?q=$lat,$lng" else "Location unavailable"
        LiveSync.enqueueEvent(prefs, "sos", org.json.JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("lat", lat)
            put("lng", lng)
            put("batteryPct", LiveSync.getBatteryPct(this@MainActivity))
        })
        val msg = "SOS from RideMate! I need help. My location: $mapsLink"
        val phone = (prefs.getString(LiveSync.KEY_MOM_PHONE, "") ?: "").replace(Regex("[^0-9+]"), "")
        if (phone.isNotEmpty()) {
            try {
                val waUrl = "https://wa.me/$phone?text=${android.net.Uri.encode(msg)}"
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(waUrl)))
                return
            } catch (_: Exception) {
            }
        }
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, msg)
        }
        startActivity(Intent.createChooser(share, "Send SOS"))
    }

    private fun pollViewerState() {
        LiveSync.fetchRideState(prefs) { data, err ->
            ui.post {
                if (data == null) {
                    viewerText = "Viewer: ${err ?: "No data"}"
                    return@post
                }
                val lat = data.optDouble("lat", 0.0)
                val lng = data.optDouble("lng", 0.0)
                val speed = data.optDouble("speed", 0.0)
                val tripKm = data.optDouble("tripKm", 0.0)
                val status = data.optString("status", "unknown")
                val bat = data.optInt("batteryPct", -1)
                val updatedAt = data.optLong("updatedAt", 0L)
                val agoSec = if (updatedAt > 0L) ((System.currentTimeMillis() - updatedAt) / 1000L).coerceAtLeast(0L) else -1L
                val agoStr = if (agoSec >= 0) "${agoSec}s ago" else "—"

                val fuelObj = data.optJSONObject("lastFuelStop")
                val fuelStr = if (fuelObj != null) "Fuel: ${formatAgo(fuelObj.optLong("ts"))} (%.1fL)".format(fuelObj.optDouble("litres")) else "Fuel: —"
                val restObj = data.optJSONObject("lastRestStop")
                val restStr = if (restObj != null) "Rest: ${formatAgo(restObj.optLong("ts"))}" else "Rest: —"
                val batStr = if (bat >= 0) "$bat%" else "—"

                val alertLine = when {
                    data.has("sosAlert") -> "\n⚠ SOS: ${formatAgo(data.getJSONObject("sosAlert").optLong("ts"))}"
                    data.has("reachedSafely") -> "\n✓ Reached safely: ${formatAgo(data.getJSONObject("reachedSafely").optLong("ts"))}"
                    else -> ""
                }

                viewerText = "[Viewer · $status] %.0f km/h · %.2f km · Bat $batStr · $agoStr\n$fuelStr   $restStr$alertLine".format(speed, tripKm)
                if (lat != 0.0 || lng != 0.0) {
                    map?.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lng)).zoom(15.0).build()
                }
            }
        }
    }

    private fun formatAgo(ts: Long): String {
        if (ts <= 0L) return "—"
        val min = ((System.currentTimeMillis() - ts) / 60_000L).coerceAtLeast(0L)
        return when {
            min < 1 -> "just now"
            min < 60 -> "${min}m ago"
            else -> "${min / 60}h ${min % 60}m ago"
        }
    }

    private fun showHistory() {
        val msg = RideStore.formatRideHistory(prefs)
        val view = ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = msg
                textSize = 14f
                setPadding(36, 24, 36, 24)
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Ride history")
            .setView(view)
            .setPositiveButton("OK", null)
            .setNeutralButton("Export CSV") { _, _ -> exportCsv() }
            .show()
    }

    private fun manageMaps() {
        OfflineManager.getInstance(this).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val list = offlineRegions ?: emptyArray()
                if (list.isEmpty()) {
                    ui.post { toast("No saved offline maps yet") }
                    return
                }
                val labels = Array(list.size) { i ->
                    val def = list[i].definition as? OfflineTilePyramidRegionDefinition
                    val b = def?.bounds
                    if (b != null) {
                        "Map #${i + 1} (%.2f,%.2f – %.2f,%.2f)".format(
                            b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast
                        )
                    } else "Map #${i + 1}"
                }
                ui.post {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Saved offline maps (tap to delete)")
                        .setItems(labels) { _, idx ->
                            list[idx].delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                                override fun onDelete() { ui.post { toast("Deleted ${labels[idx]}") } }
                                override fun onError(error: String) { ui.post { toast("Delete failed: $error") } }
                            })
                        }
                        .setNegativeButton("Close", null)
                        .show()
                }
            }

            override fun onError(error: String) {
                ui.post { toast("Could not list maps: $error") }
            }
        })
    }

    private fun setServiceReminder() {
        val currentTarget = RideService.readDouble(prefs, RideStore.KEY_SERVICE_TARGET, 0.0)
        val odo = RideService.readDouble(prefs, "base", 0.0) + RideService.readDouble(prefs, "totalKm", 0.0)
        val hint = if (currentTarget > 0.0) "Next service at %.0f km".format(currentTarget)
        else "Interval from current odo (default %.0f km)".format(RideStore.DEFAULT_SERVICE_INTERVAL)
        ask("Service reminder — $hint (enter interval km)") { intervalKm ->
            val nextTarget = odo + intervalKm
            val edit = prefs.edit()
            RideService.writeDouble(edit, RideStore.KEY_SERVICE_INTERVAL, intervalKm)
            RideService.writeDouble(edit, RideStore.KEY_SERVICE_TARGET, nextTarget)
            RideService.writeDouble(edit, RideStore.KEY_SERVICE_ALERTED, -1.0)
            edit.apply()
            toast("Service reminder set for odo %.0f km".format(nextTarget))
        }
    }

    private fun promptBatteryOptimization() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("RideMate is already exempt from battery optimization")
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = android.net.Uri.parse("package:$packageName")
            })
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                toast("Open Settings > Battery to exempt RideMate")
            }
        }
    }

    private fun resetTrip() {
        val intent = Intent(this, RideService::class.java).apply { action = RideService.ACTION_RESET_TRIP }
        if (RideService.running) {
            startService(intent)
        } else {
            RideService.tripM = 0.0
            RideService.rideMs = 0L
            prefs.edit()
                .putLong("tripM_bits", 0L)
                .putLong("rideMs", 0L)
                .putLong("sinceBreakMs", 0L)
                .apply()
        }
        toast("Trip reset")
    }

    private fun exportCsv() {
        val csv = RideStore.buildCsv(prefs)
        val file = try { RideStore.saveCsvToFile(this, csv) } catch (_: Exception) { null }
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "RideMate Export")
            putExtra(Intent.EXTRA_TEXT, csv)
        }
        startActivity(Intent.createChooser(share, "Export RideMate CSV"))
        if (file != null) toast("Saved copy: ${file.name}")
    }

    private fun saveMap() {
        val existing = activeDownload
        if (existing != null) {
            existing.setDownloadState(OfflineRegion.STATE_INACTIVE)
            activeDownload = null
            setStatus("Offline map download cancelled")
            return
        }
        val m = map ?: return
        if (m.cameraPosition.zoom < 10) {
            toast("Zoom in to your city or route first")
            return
        }
        val region = OfflineTilePyramidRegionDefinition(
            styleUrl,
            m.projection.visibleRegion.latLngBounds,
            m.cameraPosition.zoom,
            14.0,
            resources.displayMetrics.density
        )
        setStatus("Preparing offline map download...")
        OfflineManager.getInstance(this).createOfflineRegion(
            region,
            ByteArray(0),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    activeDownload = offlineRegion
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        var done = false
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            val req = status.requiredResourceCount
                            if (status.isComplete && !done) {
                                done = true
                                activeDownload = null
                                setStatus("Map saved for offline use")
                                ui.post { toast("Map saved for offline") }
                            } else if (req > 0 && !done) {
                                val pct = (100.0 * status.completedResourceCount / req).toInt().coerceIn(0, 100)
                                setStatus("Downloading map: $pct% (tap Save map to cancel)")
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            activeDownload = null
                            setStatus("Download error: ${error.message}")
                            ui.post { toast("Download problem: ${error.message}") }
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            activeDownload = null
                            setStatus("Area too big — zoom in more")
                            ui.post { toast("Area too big, zoom in") }
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    setStatus("Download failed: $error")
                    ui.post { toast(error) }
                }
            }
        )
    }

    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() { super.onResume(); mapView.onResume(); ui.post(tick) }
    override fun onPause() { ui.removeCallbacks(tick); mapView.onPause(); super.onPause() }
    override fun onStop() { mapView.onStop(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }
    override fun onDestroy() {
        activeDownload?.setObserver(null)
        mapView.onDestroy()
        super.onDestroy()
    }
}
