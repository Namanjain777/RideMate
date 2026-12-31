package com.ridemate

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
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
    // Gaddi Twilight Gold Palette
    private val cBg = Color.parseColor("#0D0E11")
    private val cCard = Color.parseColor("#161920")
    private val cCardAlt = Color.parseColor("#1F242E")
    private val cBorder = Color.parseColor("#2B3240")
    private val cGold = Color.parseColor("#F59E0B")
    private val cGoldSoft = Color.parseColor("#33F59E0B")
    private val cGreen = Color.parseColor("#10B981")
    private val cGreenSoft = Color.parseColor("#2910B981")
    private val cCyan = Color.parseColor("#38BDF8")
    private val cDanger = Color.parseColor("#EF4444")
    private val cDangerSoft = Color.parseColor("#33EF4444")
    private val cText = Color.parseColor("#F8FAFC")
    private val cSub = Color.parseColor("#94A3B8")
    private val cMuted = Color.parseColor("#64748B")
    private val cTabBar = Color.parseColor("#101318")

    private val styleUrl = "https://tiles.openfreemap.org/styles/liberty"
    private lateinit var mapView: MapView
    private lateinit var modeBadge: TextView
    private lateinit var statusBanner: TextView
    private lateinit var viewerStrip: TextView

    // 2x2 Metric Card Views
    private lateinit var m1Label: TextView
    private lateinit var m1Value: TextView
    private lateinit var m1Unit: TextView
    private lateinit var m2Label: TextView
    private lateinit var m2Value: TextView
    private lateinit var m2Unit: TextView
    private lateinit var m3Label: TextView
    private lateinit var m3Value: TextView
    private lateinit var m3Unit: TextView
    private lateinit var m4Label: TextView
    private lateinit var m4Value: TextView
    private lateinit var m4Unit: TextView

    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var rideRow: LinearLayout

    private var map: MapLibreMap? = null
    private var activeDownload: OfflineRegion? = null
    private var lastViewerPollMs = 0L
    private var lastViewerData: org.json.JSONObject? = null
    private var viewerErr: String? = null
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(RideService.PREFS, MODE_PRIVATE) }

    private fun isViewerMode() = prefs.getString(LiveSync.KEY_MODE, "rider") == "viewer"

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != 0 && strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
        }

    private val tick = object : Runnable {
        override fun run() {
            if (isViewerMode()) {
                modeBadge.text = "  VIEWER  "
                modeBadge.setTextColor(cCyan)
                modeBadge.background = rounded(Color.parseColor("#2938BDF8"), 12, cCyan, 1)
                rideRow.visibility = View.GONE
                viewerStrip.visibility = View.VISIBLE

                val now = System.currentTimeMillis()
                if (now - lastViewerPollMs >= 5_000L) {
                    lastViewerPollMs = now
                    pollViewerState()
                }
                renderViewerCards()
                ui.postDelayed(this, 1000)
                return
            }

            rideRow.visibility = View.VISIBLE
            viewerStrip.visibility = View.GONE

            val base = RideService.readDouble(prefs, "base", 0.0)
            val totalKm = RideService.readDouble(prefs, "totalKm", 0.0)
            val mileage = RideService.readDouble(prefs, "mileage", 0.0)
            val odo = base + totalKm

            when {
                !RideService.running -> {
                    modeBadge.text = "  READY  "
                    modeBadge.setTextColor(cGold)
                    modeBadge.background = rounded(cGoldSoft, 12, cGold, 1)
                }
                RideService.gpsActive -> {
                    modeBadge.text = "  ● LIVE GPS  "
                    modeBadge.setTextColor(cGreen)
                    modeBadge.background = rounded(cGreenSoft, 12, cGreen, 1)
                }
                else -> {
                    modeBadge.text = "  WAITING GPS  "
                    modeBadge.setTextColor(cGold)
                    modeBadge.background = rounded(cGoldSoft, 12, cGold, 1)
                }
            }

            m1Label.text = "SPEED"
            m1Value.text = "%.0f".format(RideService.speed)
            m1Value.setTextColor(cText)
            m1Unit.text = "km/h"

            m2Label.text = "TRIP · ${RideService.rideMs / 60_000L}m"
            m2Value.text = "%.2f".format(RideService.tripM / 1000.0)
            m2Value.setTextColor(cGreen)
            m2Unit.text = "km"

            m3Label.text = "ODOMETER"
            m3Value.text = "%.1f".format(odo)
            m3Value.setTextColor(cGold)
            m3Unit.text = "km"

            m4Label.text = "MILEAGE"
            m4Value.text = if (mileage > 0.0) "%.1f".format(mileage) else "—"
            m4Value.setTextColor(cCyan)
            m4Unit.text = "km/l"

            startBtn.isEnabled = !RideService.running
            startBtn.alpha = if (RideService.running) 0.45f else 1f
            stopBtn.isEnabled = RideService.running
            stopBtn.alpha = if (RideService.running) 1f else 0.45f

            ui.postDelayed(this, 1000)
        }
    }

    private fun renderViewerCards() {
        val data = lastViewerData
        if (data == null) {
            m1Label.text = "STATUS"; m1Value.text = "—"; m1Unit.text = ""
            m2Label.text = "TRIP"; m2Value.text = "—"; m2Unit.text = "km"
            m3Label.text = "BATTERY"; m3Value.text = "—"; m3Unit.text = "%"
            m4Label.text = "LAST SEEN"; m4Value.text = "—"; m4Unit.text = ""
            viewerStrip.text = viewerErr ?: "Waiting for live ride data..."
            viewerStrip.setTextColor(cSub)
            return
        }
        val speed = data.optDouble("speed", 0.0)
        val tripKm = data.optDouble("tripKm", 0.0)
        val status = data.optString("status", "unknown").uppercase()
        val bat = data.optInt("batteryPct", -1)
        val updatedAt = data.optLong("updatedAt", 0L)
        val agoSec = if (updatedAt > 0L) ((System.currentTimeMillis() - updatedAt) / 1000L).coerceAtLeast(0L) else -1L

        m1Label.text = status
        m1Value.text = "%.0f".format(speed)
        m1Value.setTextColor(cText)
        m1Unit.text = "km/h"

        m2Label.text = "TRIP"
        m2Value.text = "%.2f".format(tripKm)
        m2Value.setTextColor(cGreen)
        m2Unit.text = "km"

        m3Label.text = "BATTERY"
        m3Value.text = if (bat >= 0) "$bat" else "—"
        m3Value.setTextColor(if (bat in 0..20) cDanger else cGold)
        m3Unit.text = "%"

        m4Label.text = "LAST SEEN"
        m4Value.text = if (agoSec >= 0) {
            if (agoSec < 60) "${agoSec}s" else "${agoSec / 60}m"
        } else "—"
        m4Value.setTextColor(cCyan)
        m4Unit.text = "ago"

        val fuelObj = data.optJSONObject("lastFuelStop")
        val fuelStr = if (fuelObj != null) "Fuel: ${formatAgo(fuelObj.optLong("ts"))} (%.1fL)".format(fuelObj.optDouble("litres")) else "Fuel: —"
        val restObj = data.optJSONObject("lastRestStop")
        val restStr = if (restObj != null) "Rest: ${formatAgo(restObj.optLong("ts"))}" else "Rest: —"

        val alertLine = when {
            data.has("sosAlert") -> "\n⚠ SOS Alert: ${formatAgo(data.getJSONObject("sosAlert").optLong("ts"))}"
            data.has("reachedSafely") -> "\n✓ Reached safely: ${formatAgo(data.getJSONObject("reachedSafely").optLong("ts"))}"
            else -> ""
        }
        viewerStrip.text = "$fuelStr   ·   $restStr$alertLine"
        viewerStrip.setTextColor(if (data.has("sosAlert")) cDanger else cSub)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = cBg
        window.navigationBarColor = cTabBar
        MapLibre.getInstance(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            fitsSystemWindows = true
        }

        // 1. Header Bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleText = TextView(this).apply {
            text = "RideMate"
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(cText)
        }
        modeBadge = TextView(this).apply {
            text = "  READY  "
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cGold)
            background = rounded(cGoldSoft, 12, cGold, 1)
            setPadding(dp(6), dp(3), dp(6), dp(3))
        }
        titleRow.addView(titleText)
        titleRow.addView(View(this), LinearLayout.LayoutParams(dp(10), 1))
        titleRow.addView(modeBadge)
        titleCol.addView(titleRow)
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))

        val sosBtn = Button(this).apply {
            text = "SOS"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(cDanger, 18)
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { sendSos() }
        }
        val moreBtn = Button(this).apply {
            text = "⋯"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cText)
            background = rounded(cCardAlt, 18, cBorder, 1)
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { showMoreMenu() }
        }
        header.addView(sosBtn)
        header.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        header.addView(moreBtn)
        root.addView(header)

        // 2. Status Banner (only shown during offline download)
        statusBanner = TextView(this).apply {
            textSize = 12f
            setTextColor(cGold)
            background = rounded(cCardAlt, 12, cGold, 1)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
        }
        val bannerWrap = LinearLayout(this).apply {
            setPadding(dp(16), 0, dp(16), dp(8))
            addView(statusBanner, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(bannerWrap)

        // 3. Map Card (rounded border frame) — airy, dominates upper screen
        val mapCard = FrameLayout(this).apply {
            background = rounded(cCard, 20, cBorder, 1)
            clipToOutline = true
            setPadding(dp(1), dp(1), dp(1), dp(1))
        }
        mapView = MapView(this)
        mapCard.addView(mapView, FrameLayout.LayoutParams(-1, -1))
        val mapWrap = LinearLayout(this).apply {
            setPadding(dp(12), 0, dp(12), dp(8))
            addView(mapCard, LinearLayout.LayoutParams(-1, -1))
        }
        root.addView(mapWrap, LinearLayout.LayoutParams(-1, 0, 1.45f))

        // 4. Viewer Mode Info Strip (Fuel / Rest / Alerts)
        viewerStrip = TextView(this).apply {
            textSize = 12f
            setTextColor(cSub)
            gravity = Gravity.CENTER
            background = rounded(cCard, 12, cBorder, 1)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        val stripWrap = LinearLayout(this).apply {
            setPadding(dp(16), 0, dp(16), dp(8))
            addView(viewerStrip, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(stripWrap)

        // 5. 2x2 Telemetry Metric Cards (Gaddi style)
        fun makeCard(): Triple<LinearLayout, TextView, Pair<TextView, TextView>> {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cCard, 16, cBorder, 1)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            val label = TextView(this).apply {
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(cMuted)
                letterSpacing = 0.08f
            }
            val valRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
            }
            val value = TextView(this).apply {
                text = "0"
                textSize = 24f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(cText)
            }
            val unit = TextView(this).apply {
                textSize = 11f
                setTextColor(cSub)
                setPadding(dp(5), 0, 0, dp(3))
            }
            valRow.addView(value)
            valRow.addView(unit)
            card.addView(label)
            card.addView(valRow)
            return Triple(card, label, Pair(value, unit))
        }

        val (c1, l1, vu1) = makeCard(); m1Label = l1; m1Value = vu1.first; m1Unit = vu1.second
        val (c2, l2, vu2) = makeCard(); m2Label = l2; m2Value = vu2.first; m2Unit = vu2.second
        val (c3, l3, vu3) = makeCard(); m3Label = l3; m3Value = vu3.first; m3Unit = vu3.second
        val (c4, l4, vu4) = makeCard(); m4Label = l4; m4Value = vu4.first; m4Unit = vu4.second

        val gRow1 = LinearLayout(this).apply {
            setPadding(dp(16), 0, dp(16), dp(8))
            addView(c1, LinearLayout.LayoutParams(0, -2, 1f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(8), 1))
            addView(c2, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val gRow2 = LinearLayout(this).apply {
            setPadding(dp(16), 0, dp(16), dp(10))
            addView(c3, LinearLayout.LayoutParams(0, -2, 1f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(8), 1))
            addView(c4, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(gRow1)
        root.addView(gRow2)

        // 6. Primary Start / Stop Action Row
        rideRow = LinearLayout(this).apply {
            setPadding(dp(16), 0, dp(16), dp(10))
        }
        startBtn = Button(this).apply {
            text = "▶  Start Ride"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.parseColor("#0D0E11"))
            background = rounded(cGold, 14)
            setPadding(0, dp(11), 0, dp(11))
            setOnClickListener { startRide() }
        }
        stopBtn = Button(this).apply {
            text = "■  Stop"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(cText)
            background = rounded(cCardAlt, 14, cBorder, 1)
            setPadding(0, dp(11), 0, dp(11))
            setOnClickListener { stopRide() }
        }
        rideRow.addView(startBtn, LinearLayout.LayoutParams(0, -2, 1.4f))
        rideRow.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        rideRow.addView(stopBtn, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(rideRow)

        // 7. Bottom Dock Bar (Gaddi style tab bar)
        val divider = View(this).apply { setBackgroundColor(cBorder) }
        root.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))

        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cTabBar)
            setPadding(dp(6), dp(6), dp(6), dp(8))
        }
        fun dockItem(icon: String, label: String, action: () -> Unit) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener { action() }
            }
            val ic = TextView(this).apply {
                text = icon
                textSize = 16f
                gravity = Gravity.CENTER
            }
            val tx = TextView(this).apply {
                text = label
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(cSub)
                gravity = Gravity.CENTER
            }
            col.addView(ic)
            col.addView(tx)
            dock.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }
        dockItem("↓", "Save Map") { saveMap() }
        dockItem("◫", "Maps") { manageMaps() }
        dockItem("⛽", "Petrol") { ask("Litres filled (full tank)") { fuel(it) } }
        dockItem("☰", "History") { showHistory() }
        dockItem("⚙", "Settings") { showMoreMenu() }
        root.addView(dock)

        // Raise MapLibre offline tile limit so large 500 sq km regions download cleanly
        try {
            OfflineManager.getInstance(applicationContext).setOfflineMapboxTileCountLimit(100_000L)
        } catch (_: Exception) {
        }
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
        if (!hasFineLocation() || isViewerMode()) return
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
                statusBanner.visibility = View.GONE
            } else {
                statusBanner.text = msg
                statusBanner.visibility = View.VISIBLE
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
            "Set odometer reading",
            "Reached safely (send alert)",
            "Set Home spot (auto arrival alert)",
            "Service reminder",
            "Battery optimization",
            "Reset trip",
            "Export CSV (rides & fuel)"
        )
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> toggleMode()
                    1 -> showFamilySetup()
                    2 -> ask("Scooter odometer now (km)") { setOdometer(it) }
                    3 -> sendReachedSafely()
                    4 -> saveHomeSpot()
                    5 -> setServiceReminder()
                    6 -> promptBatteryOptimization()
                    7 -> resetTrip()
                    8 -> exportCsv()
                }
            }
            .setNegativeButton("Close", null)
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
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        val urlInput = EditText(this).apply {
            hint = "Firebase RTDB URL"
            setText(prefs.getString(LiveSync.KEY_DB_URL, LiveSync.DEFAULT_DB_URL))
        }
        val codeInput = EditText(this).apply {
            hint = "Secret Ride Code (e.g. mom-2026)"
            setText(prefs.getString(LiveSync.KEY_RIDE_CODE, ""))
        }
        val phoneInput = EditText(this).apply {
            hint = "Mom's phone for WhatsApp SOS (+91...)"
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
        LiveSync.enqueueEvent(prefs, "reached", org.json.JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("lat", RideService.lastLat)
            put("lng", RideService.lastLng)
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
                lastViewerData = data
                viewerErr = err
                if (data != null) {
                    val lat = data.optDouble("lat", 0.0)
                    val lng = data.optDouble("lng", 0.0)
                    if (lat != 0.0 || lng != 0.0) {
                        map?.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lng)).zoom(15.0).build()
                    }
                }
                renderViewerCards()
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
                setPadding(dp(20), dp(14), dp(20), dp(14))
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
        try {
            OfflineManager.getInstance(applicationContext).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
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
        } catch (e: Exception) {
            toast("Offline maps unavailable: ${e.message}")
        }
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
            try {
                existing.setDownloadState(OfflineRegion.STATE_INACTIVE)
            } catch (_: Exception) {
            }
            activeDownload = null
            setStatus("Offline map download cancelled")
            return
        }
        val m = map
        if (m == null || m.style?.isFullyLoaded != true) {
            toast("Wait for the map to finish loading first")
            return
        }
        val options = arrayOf(
            "Save ~500 sq km around center (zoom 9–13)",
            "Save current visible area (zoom 10–14)"
        )
        AlertDialog.Builder(this)
            .setTitle("Save Offline Map")
            .setItems(options) { _, which ->
                if (which == 0) {
                    val center = m.cameraPosition.target ?: return@setItems
                    // ~22.4 km x 22.4 km = ~500 sq km
                    val halfLat = 0.101
                    val cosLat = Math.cos(Math.toRadians(center.latitude)).coerceAtLeast(0.2)
                    val halfLng = 0.101 / cosLat
                    val bounds = org.maplibre.android.geometry.LatLngBounds.Builder()
                        .include(LatLng(center.latitude + halfLat, center.longitude + halfLng))
                        .include(LatLng(center.latitude - halfLat, center.longitude - halfLng))
                        .build()
                    startOfflineDownload(bounds, 9.0, 13.0)
                } else {
                    val zoom = m.cameraPosition.zoom
                    if (zoom < 8.0) {
                        toast("Zoom in to your city or route first (zoom ≥ 8)")
                        return@setItems
                    }
                    val bounds = try { m.projection.visibleRegion.latLngBounds } catch (_: Exception) { null }
                    if (bounds == null || bounds.latitudeNorth <= bounds.latitudeSouth || bounds.longitudeEast <= bounds.longitudeWest) {
                        toast("Could not read map area — try moving the map slightly")
                        return@setItems
                    }
                    startOfflineDownload(bounds, zoom.coerceIn(8.0, 14.0), 14.0)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startOfflineDownload(
        bounds: org.maplibre.android.geometry.LatLngBounds,
        minZoom: Double,
        maxZoom: Double
    ) {
        val pixelRatio = resources.displayMetrics.density.coerceAtLeast(1f)
        setStatus("Preparing offline map download...")
        try {
            val offlineMgr = OfflineManager.getInstance(applicationContext)
            offlineMgr.setOfflineMapboxTileCountLimit(100_000L)
            val region = OfflineTilePyramidRegionDefinition(
                styleUrl,
                bounds,
                minZoom,
                maxZoom,
                pixelRatio
            )
            offlineMgr.createOfflineRegion(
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
                                    setStatus("Downloading map: $pct% (tap Save Map to cancel)")
                                }
                            }

                            override fun onError(error: OfflineRegionError) {
                                activeDownload = null
                                setStatus("Download error: ${error.message}")
                                ui.post { toast("Download problem: ${error.message}") }
                            }

                            override fun mapboxTileCountLimitExceeded(limit: Long) {
                                activeDownload = null
                                setStatus("Area too big — try 500 sq km or zoom in")
                                ui.post { toast("Area too big (limit: $limit tiles)") }
                            }
                        })
                        try {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                        } catch (e: Exception) {
                            activeDownload = null
                            setStatus("Download failed: ${e.message}")
                        }
                    }

                    override fun onError(error: String) {
                        setStatus("Download failed: $error")
                        ui.post { toast(error) }
                    }
                }
            )
        } catch (e: Exception) {
            activeDownload = null
            setStatus("Offline map unavailable: ${e.message}")
            toast("Save map error: ${e.message}")
        }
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
