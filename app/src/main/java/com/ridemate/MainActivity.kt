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
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.*
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

class MainActivity : Activity() {
    // Exact ridemate.html palette
    private val cBg = Color.parseColor("#0D0E11")
    private val cCard = Color.parseColor("#161920")
    private val cGlass = Color.parseColor("#D6161920")
    private val cSur = Color.parseColor("#1F242E")
    private val cLine = Color.parseColor("#2B3240")
    private val cAmb = Color.parseColor("#F59E0B")
    private val cGlow = Color.parseColor("#29F59E0B")
    private val cEm = Color.parseColor("#10B981")
    private val cEmSoft = Color.parseColor("#2410B981")
    private val cSky = Color.parseColor("#38BDF8")
    private val cSkySoft = Color.parseColor("#2438BDF8")
    private val cRed = Color.parseColor("#EF4444")
    private val cRedSoft = Color.parseColor("#26EF4444")
    private val cTx = Color.parseColor("#F8FAFC")
    private val cT2 = Color.parseColor("#94A3B8")
    private val cT3 = Color.parseColor("#64748B")
    private val cDock = Color.parseColor("#101318")

    private val styleUrl = "https://tiles.openfreemap.org/styles/liberty"
    private lateinit var mapView: MapView
    private lateinit var pill: TextView
    private lateinit var sosHeaderBtn: Button
    private lateinit var toastView: TextView

    // Rider HUD views
    private lateinit var riderHud: LinearLayout
    private lateinit var spdTxt: TextView
    private lateinit var timeBadge: TextView
    private val tickBars = mutableListOf<View>()
    private lateinit var tripVal: TextView
    private lateinit var odoVal: TextView
    private lateinit var mileVal: TextView
    private lateinit var rideCta: Button

    // Viewer HUD views
    private lateinit var viewerHud: LinearLayout
    private lateinit var vSpd: TextView
    private lateinit var vTrip: TextView
    private lateinit var vBatCard: LinearLayout
    private lateinit var vBat: TextView
    private lateinit var vSeen: TextView
    private lateinit var vFuel: TextView
    private lateinit var vRest: TextView
    private lateinit var vBanner: TextView

    // Overlays
    private lateinit var settingsOverlay: ScrollView
    private lateinit var featureOverlay: ScrollView
    private lateinit var sheetShade: FrameLayout
    private lateinit var sheetBody: LinearLayout
    private lateinit var statusBar: TextView

    private var map: MapLibreMap? = null
    private var activeDownload: OfflineRegion? = null
    private var dlProgressBar: View? = null
    private var dlStatusTxt: TextView? = null
    private var lastViewerPollMs = 0L
    private var lastMomCheckMs = 0L
    private var momWatching = false
    private var lastViewerData: org.json.JSONObject? = null
    private var viewerErr: String? = null
    private var destLat: Double? = null
    private var destLng: Double? = null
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

    private fun topRounded(fill: Int, radiusDp: Int) =
        GradientDrawable().apply {
            setColor(fill)
            val r = dp(radiusDp).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setStroke(dp(1), cLine)
        }

    private val tick = object : Runnable {
        override fun run() {
            if (isViewerMode()) {
                riderHud.visibility = View.GONE
                viewerHud.visibility = View.VISIBLE
                pill.text = "VIEWER · RIDING"
                pill.setTextColor(cSky)
                pill.background = rounded(cSkySoft, 20)
                sosHeaderBtn.visibility = View.GONE

                val now = System.currentTimeMillis()
                if (now - lastViewerPollMs >= 5_000L) {
                    lastViewerPollMs = now
                    pollViewerState()
                }
                renderViewer()
            } else {
                riderHud.visibility = View.VISIBLE
                viewerHud.visibility = View.GONE
                sosHeaderBtn.visibility = View.VISIBLE

                val running = RideService.running
                val now = System.currentTimeMillis()
                if (LiveSync.isConfigured(prefs) && now - lastMomCheckMs >= 15_000L) {
                    lastMomCheckMs = now
                    LiveSync.fetchRideState(prefs) { d, _ ->
                        val vts = d?.optLong("viewerLastSeen", 0L) ?: 0L
                        momWatching = vts > 0L && (System.currentTimeMillis() - vts) < 35_000L
                    }
                }
                pill.text = when {
                    momWatching -> "● MOM WATCHING"
                    !running -> "READY"
                    RideService.gpsActive -> "● LIVE GPS"
                    else -> "WAITING GPS"
                }
                pill.setTextColor(when {
                    momWatching -> cSky
                    running && RideService.gpsActive -> cEm
                    else -> cT2
                })
                pill.background = rounded(when {
                    momWatching -> cSkySoft
                    running && RideService.gpsActive -> cEmSoft
                    else -> cSur
                }, 20)

                val spd = RideService.speed
                spdTxt.text = "%.0f".format(spd)
                timeBadge.text = "${RideService.rideMs / 60_000L}m"

                val lit = (spd / 80f * tickBars.size).toInt().coerceIn(0, tickBars.size)
                for (i in tickBars.indices) {
                    tickBars[i].background = rounded(if (i < lit) cAmb else cSur, 2)
                }

                val base = RideService.readDouble(prefs, "base", 0.0)
                val totalKm = RideService.readDouble(prefs, "totalKm", 0.0)
                val mileage = RideService.readDouble(prefs, "mileage", 0.0)
                tripVal.text = "%.1f km".format(RideService.tripM / 1000.0)
                odoVal.text = "%,.1f km".format(base + totalKm)
                mileVal.text = if (mileage > 0.0) "%.1f km/l".format(mileage) else "— km/l"

                rideCta.text = if (running) "Stop Ride" else "Start Ride"
                if (running) {
                    rideCta.setTextColor(cAmb)
                    rideCta.background = rounded(cSur, 28, cAmb, 1)
                } else {
                    rideCta.setTextColor(Color.parseColor("#14100A"))
                    rideCta.background = rounded(cAmb, 28)
                }
            }
            ui.postDelayed(this, 1000)
        }
    }

    private fun renderViewer() {
        val data = lastViewerData
        if (data == null) {
            vSpd.text = "—"
            vTrip.text = "—"
            vBat.text = "—"
            vSeen.text = "—"
            vFuel.text = "—"
            vRest.text = "—"
            vBanner.text = viewerErr ?: "Waiting for live ride data..."
            vBanner.setTextColor(cT2)
            vBanner.background = rounded(cSur, 16)
            return
        }
        val speed = data.optDouble("speed", 0.0)
        val tripKm = data.optDouble("tripKm", 0.0)
        val bat = data.optInt("batteryPct", -1)
        val updatedAt = data.optLong("updatedAt", 0L)
        val agoSec = if (updatedAt > 0L) ((System.currentTimeMillis() - updatedAt) / 1000L).coerceAtLeast(0L) else -1L

        vSpd.text = "%.0f".format(speed)
        vTrip.text = "%.1f".format(tripKm)
        vBat.text = if (bat >= 0) "$bat%" else "—"
        val lowBat = bat in 0..20
        vBat.setTextColor(if (lowBat) cRed else cTx)
        vBatCard.background = rounded(cSur, 18, if (lowBat) cRed else 0, if (lowBat) 1 else 0)
        vSeen.text = if (agoSec >= 0) {
            if (agoSec < 60) "${agoSec}s ago" else "${agoSec / 60}m ago"
        } else "—"

        val fuelObj = data.optJSONObject("lastFuelStop")
        vFuel.text = if (fuelObj != null) "${formatAgo(fuelObj.optLong("ts"))} · %.1fL".format(fuelObj.optDouble("litres")) else "—"
        val restObj = data.optJSONObject("lastRestStop")
        vRest.text = if (restObj != null) formatAgo(restObj.optLong("ts")) else "—"

        when {
            data.has("sosAlert") -> {
                vBanner.text = "⚠ SOS from rider (${formatAgo(data.getJSONObject("sosAlert").optLong("ts"))}). Call now."
                vBanner.setTextColor(cRed)
                vBanner.background = rounded(cRedSoft, 16)
            }
            data.has("reachedSafely") -> {
                vBanner.text = "✓ Reached safely (${formatAgo(data.getJSONObject("reachedSafely").optLong("ts"))})"
                vBanner.setTextColor(cEm)
                vBanner.background = rounded(cEmSoft, 16)
            }
            else -> {
                val st = data.optString("status", "riding").uppercase()
                vBanner.text = "Live status: $st"
                vBanner.setTextColor(cSky)
                vBanner.background = rounded(cSkySoft, 16)
            }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = cBg
        window.navigationBarColor = cDock
        MapLibre.getInstance(this)
        try {
            OfflineManager.getInstance(applicationContext).setOfflineMapboxTileCountLimit(100_000L)
        } catch (_: Exception) {
        }

        val root = FrameLayout(this).apply { setBackgroundColor(cBg) }

        // 1. Full-bleed Map
        mapView = MapView(this)
        root.addView(mapView, FrameLayout.LayoutParams(-1, -1))

        // 2. Floating Glass Pill Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(cGlass, 27, cLine, 1)
            setPadding(dp(18), 0, dp(8), 0)
        }
        val brand = TextView(this).apply {
            text = "RideMate"
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(cTx)
        }
        pill = TextView(this).apply {
            text = "READY"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cT2)
            background = rounded(cSur, 20)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        sosHeaderBtn = Button(this).apply {
            text = "SOS"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(cRed, 20)
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { confirmSos() }
        }
        val searchBtn = Button(this).apply {
            text = "⌕"
            textSize = 20f
            setTextColor(cTx)
            background = null
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { openSearchSheet() }
        }
        val menuBtn = Button(this).apply {
            text = "☰"
            textSize = 18f
            setTextColor(cTx)
            background = null
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { openSettings() }
        }
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(pill)
        header.addView(View(this), LinearLayout.LayoutParams(dp(4), 1))
        header.addView(sosHeaderBtn)
        header.addView(searchBtn)
        header.addView(menuBtn)
        val headerLp = FrameLayout.LayoutParams(-1, dp(54)).apply {
            gravity = Gravity.TOP
            setMargins(dp(14), dp(42), dp(14), 0)
        }
        root.addView(header, headerLp)

        // Floating toast pill
        toastView = TextView(this).apply {
            textSize = 13f
            setTextColor(cTx)
            gravity = Gravity.CENTER
            background = rounded(cGlass, 16, cLine, 1)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
        }
        val toastLp = FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.TOP
            setMargins(dp(30), dp(104), dp(30), 0)
        }
        root.addView(toastView, toastLp)

        // Floating download status pill
        statusBar = TextView(this).apply {
            textSize = 12f
            setTextColor(cAmb)
            gravity = Gravity.CENTER
            background = rounded(cGlass, 16, cAmb, 1)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
        }
        val statusLp = FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.TOP
            setMargins(dp(24), dp(104), dp(24), 0)
        }
        root.addView(statusBar, statusLp)

        // 3. Rider Mode Bottom Sheet HUD
        riderHud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = topRounded(cCard, 26)
        }
        // Speed row
        val spdRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(22), dp(18), dp(22), 0)
        }
        spdTxt = TextView(this).apply {
            text = "0"
            textSize = 72f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(cTx)
            includeFontPadding = false
        }
        val kmhLbl = TextView(this).apply {
            text = "km/h"
            textSize = 15f
            setTextColor(cT2)
            setPadding(dp(6), 0, 0, dp(10))
        }
        timeBadge = TextView(this).apply {
            text = "0m"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cEm)
            background = rounded(cEmSoft, 16)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        spdRow.addView(spdTxt)
        spdRow.addView(kmhLbl, LinearLayout.LayoutParams(0, -2, 1f))
        spdRow.addView(timeBadge)
        riderHud.addView(spdRow)

        // 32-tick Amber Gold speed gauge
        val ticksRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(22), dp(10), dp(22), 0)
        }
        for (i in 0 until 32) {
            val bar = View(this).apply { background = rounded(cSur, 2) }
            tickBars.add(bar)
            ticksRow.addView(bar, LinearLayout.LayoutParams(0, dp(11), 1f).apply {
                if (i < 31) rightMargin = dp(3)
            })
        }
        riderHud.addView(ticksRow)

        // 3-column stats row
        val statsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
        }
        fun statCol(label: String, color: Int, divider: Boolean): TextView {
            if (divider) {
                statsRow.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(dp(1), dp(36)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                })
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val v = TextView(this).apply {
                text = "0"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(color)
                gravity = Gravity.CENTER
            }
            val l = TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(cT3)
                gravity = Gravity.CENTER
            }
            col.addView(v); col.addView(l)
            statsRow.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            return v
        }
        tripVal = statCol("Trip", cTx, false)
        odoVal = statCol("Odometer", cTx, true)
        mileVal = statCol("Mileage", cSky, true)
        riderHud.addView(statsRow)

        // Full-width CTA pill
        rideCta = Button(this).apply {
            text = "Start Ride"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(Color.parseColor("#14100A"))
            background = rounded(cAmb, 28)
            setOnClickListener { if (RideService.running) stopRide() else startRide() }
        }
        riderHud.addView(rideCta, LinearLayout.LayoutParams(-1, dp(54)).apply {
            setMargins(dp(16), 0, dp(16), dp(12))
        })

        // Bottom dock
        riderHud.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(-1, dp(1)))
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cDock)
            setPadding(dp(4), dp(8), dp(4), dp(14))
        }
        fun dockBtn(icon: String, label: String, onClick: () -> Unit) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(4), dp(2), dp(4))
                setOnClickListener { onClick() }
            }
            col.addView(TextView(this).apply { text = icon; textSize = 17f; setTextColor(cT2); gravity = Gravity.CENTER })
            col.addView(TextView(this).apply { text = label; textSize = 11f; setTextColor(cT2); gravity = Gravity.CENTER })
            dock.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }
        dockBtn("↓", "Save Map") { showSaveMapDialog() }
        dockBtn("◫", "Maps") { manageMaps() }
        dockBtn("⛽", "Petrol") { openPetrolScreen() }
        dockBtn("☰", "History") { openHistoryScreen() }
        dockBtn("⚙", "Settings") { openSettings() }
        riderHud.addView(dock)
        root.addView(riderHud, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })

        // 4. Viewer Mode (Mom's Phone) Bottom Sheet HUD
        viewerHud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = topRounded(cCard, 26)
            setPadding(dp(16), dp(16), dp(16), dp(20))
            visibility = View.GONE
        }
        fun makeVCard(label: String): Pair<LinearLayout, TextView> {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cSur, 18)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            card.addView(TextView(this).apply { text = label; textSize = 12f; setTextColor(cT3) })
            val v = TextView(this).apply { text = "—"; textSize = 26f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx) }
            card.addView(v)
            return Pair(card, v)
        }
        val (vc1, vv1) = makeVCard("Speed (km/h)"); vSpd = vv1
        val (vc2, vv2) = makeVCard("Trip (km)"); vTrip = vv2
        val (vc3, vv3) = makeVCard("Phone battery"); vBatCard = vc3; vBat = vv3
        val (vc4, vv4) = makeVCard("Last seen"); vSeen = vv4
        val vr1 = LinearLayout(this).apply {
            addView(vc1, LinearLayout.LayoutParams(0, -2, 1f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(10), 1))
            addView(vc2, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val vr2 = LinearLayout(this).apply {
            setPadding(0, dp(10), 0, dp(10))
            addView(vc3, LinearLayout.LayoutParams(0, -2, 1f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(10), 1))
            addView(vc4, LinearLayout.LayoutParams(0, -2, 1f))
        }
        viewerHud.addView(vr1); viewerHud.addView(vr2)

        val stopBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0, 18, cLine, 1)
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        fun stopRow(lbl: String): TextView {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(12))
            }
            r.addView(TextView(this).apply { text = lbl; textSize = 14f; setTextColor(cT2) }, LinearLayout.LayoutParams(0, -2, 1f))
            val v = TextView(this).apply { text = "—"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx) }
            r.addView(v)
            stopBox.addView(r)
            return v
        }
        vFuel = stopRow("Last fuel stop")
        stopBox.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(-1, dp(1)))
        vRest = stopRow("Last rest stop")
        viewerHud.addView(stopBox)

        vBanner = TextView(this).apply {
            text = "Waiting for live ride data..."
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cEm)
            background = rounded(cEmSoft, 16)
            setPadding(dp(16), dp(13), dp(16), dp(13))
        }
        viewerHud.addView(vBanner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        root.addView(viewerHud, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })

        // 5. Full-screen Settings & Feature Overlays (matching ridemate.html grouped cards)
        settingsOverlay = ScrollView(this).apply {
            setBackgroundColor(cBg)
            visibility = View.GONE
        }
        root.addView(settingsOverlay, FrameLayout.LayoutParams(-1, -1))

        featureOverlay = ScrollView(this).apply {
            setBackgroundColor(cBg)
            visibility = View.GONE
        }
        root.addView(featureOverlay, FrameLayout.LayoutParams(-1, -1))

        // 6. Dark Bottom Sheet Modal (Save Map, Set Odo, etc.)
        sheetShade = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#A6050608"))
            visibility = View.GONE
            setOnClickListener { closeSheet() }
        }
        sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = topRounded(cCard, 26)
            setPadding(dp(18), dp(18), dp(18), dp(26))
            isClickable = true
        }
        sheetShade.addView(sheetBody, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })
        root.addView(sheetShade, FrameLayout.LayoutParams(-1, -1))

        // Keep toast & status pills above all overlays
        toastView.bringToFront()
        statusBar.bringToFront()

        setContentView(root)
        mapView.onCreate(b)
        mapView.getMapAsync { m ->
            map = m
            m.cameraPosition = CameraPosition.Builder().target(LatLng(20.6, 79.0)).zoom(4.0).build()
            m.setStyle(styleUrl) { showMe(it) }
        }
        requestRequiredPermissions()
    }

    private fun openSettings() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(42), dp(14), dp(30))
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(12))
        }
        val back = Button(this).apply {
            text = "‹ Back"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setTextColor(cAmb)
            background = null
            setOnClickListener { settingsOverlay.visibility = View.GONE }
        }
        val ttl = TextView(this).apply {
            text = "Settings"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(cTx)
            gravity = Gravity.CENTER
        }
        hdr.addView(back)
        hdr.addView(ttl, LinearLayout.LayoutParams(0, -2, 1f))
        hdr.addView(View(this), LinearLayout.LayoutParams(dp(64), 1))
        wrap.addView(hdr)

        fun sectionHeader(t: String) {
            wrap.addView(TextView(this).apply {
                text = t
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(cT2)
                setPadding(dp(6), dp(16), dp(6), dp(8))
            })
        }
        fun groupCard(vararg rows: View) {
            val g = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cCard, 18, cLine, 1)
                setPadding(dp(14), dp(2), dp(14), dp(2))
            }
            rows.forEachIndexed { idx, v ->
                if (idx > 0) g.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(-1, dp(1)))
                g.addView(v)
            }
            wrap.addView(g)
        }
        fun settingRow(title: String, sub: String? = null, btnLabel: String, onClick: () -> Unit): LinearLayout {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(12))
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(TextView(this).apply { text = title; textSize = 14f; setTextColor(cTx) })
            if (!sub.isNullOrEmpty()) left.addView(TextView(this).apply { text = sub; textSize = 12f; setTextColor(cT3) })
            val act = Button(this).apply {
                text = btnLabel
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                setTextColor(cAmb)
                background = null
                setOnClickListener { onClick() }
            }
            r.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(act)
            return r
        }

        sectionHeader("Mode")
        groupCard(
            settingRow(
                if (isViewerMode()) "Viewer mode (ON)" else "Viewer mode (OFF)",
                "Off means Rider mode",
                if (isViewerMode()) "Switch to Rider" else "Switch to Viewer"
            ) {
                toggleMode()
                openSettings()
            }
        )

        sectionHeader("Family live sync")
        val urlIn = EditText(this).apply {
            hint = "Firebase URL"
            setText(prefs.getString(LiveSync.KEY_DB_URL, LiveSync.DEFAULT_DB_URL))
            setTextColor(cTx); setHintTextColor(cT3); textSize = 13f
            background = rounded(cSur, 9); setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val codeIn = EditText(this).apply {
            hint = "Ride code (e.g. naman-2026)"
            setText(prefs.getString(LiveSync.KEY_RIDE_CODE, ""))
            setTextColor(cTx); setHintTextColor(cT3); textSize = 13f
            background = rounded(cSur, 9); setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val phoneIn = EditText(this).apply {
            hint = "Mom's phone (+91...)"
            inputType = InputType.TYPE_CLASS_PHONE
            setText(prefs.getString(LiveSync.KEY_MOM_PHONE, ""))
            setTextColor(cTx); setHintTextColor(cT3); textSize = 13f
            background = rounded(cSur, 9); setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val syncBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            addView(urlIn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            addView(codeIn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            addView(phoneIn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            addView(Button(this@MainActivity).apply {
                text = "Save sync settings"
                textSize = 13f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
                setTextColor(Color.parseColor("#14100A")); background = rounded(cAmb, 20)
                setOnClickListener {
                    prefs.edit()
                        .putString(LiveSync.KEY_DB_URL, LiveSync.normalizeUrl(urlIn.text.toString()))
                        .putString(LiveSync.KEY_RIDE_CODE, codeIn.text.toString().trim())
                        .putString(LiveSync.KEY_MOM_PHONE, phoneIn.text.toString().trim())
                        .apply()
                    lastViewerPollMs = 0L
                    toast("Family sync settings saved")
                }
            }, LinearLayout.LayoutParams(-1, dp(42)))
        }
        groupCard(syncBox)

        sectionHeader("Scooter")
        groupCard(
            settingRow("Set odometer", "Calibrate scooter reading (km)", "Set") { openSetOdoSheet() },
            settingRow("Service reminder", "Alert by odometer interval (km)", "Set") { setServiceReminder() },
            settingRow("Reset trip", "Clear current trip & timer", "Reset") { resetTrip() }
        )

        val pm = getSystemService(PowerManager::class.java)
        val battOn = pm.isIgnoringBatteryOptimizations(packageName)
        val battToggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val battLeft = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        battLeft.addView(TextView(this).apply { text = "Battery optimization"; textSize = 14f; setTextColor(cTx) })
        battLeft.addView(TextView(this).apply {
            text = if (battOn) "Exempt (GPS runs in background)" else "Tap to allow background GPS"
            textSize = 12f; setTextColor(if (battOn) cEm else cT3)
        })
        val battToggle = Switch(this).apply {
            isChecked = battOn
            setOnClickListener {
                promptBatteryOptimization()
                ui.postDelayed({ openSettings() }, 800)
            }
        }
        battToggleRow.addView(battLeft, LinearLayout.LayoutParams(0, -2, 1f))
        battToggleRow.addView(battToggle)

        sectionHeader("Safety")
        groupCard(
            settingRow("Set home spot", "Auto arrival alert within 150m", "Use current") { saveHomeSpot() },
            settingRow("Reached safely", "Send alert to Mom now", "Send") { sendReachedSafely() },
            battToggleRow
        )

        sectionHeader("Data")
        groupCard(
            settingRow("Ride & fuel data", "Share as CSV file", "Export CSV") { exportCsv() }
        )

        settingsOverlay.removeAllViews()
        settingsOverlay.addView(wrap)
        settingsOverlay.visibility = View.VISIBLE
    }

    private fun confirmSos() {
        AlertDialog.Builder(this)
            .setTitle("Send SOS?")
            .setMessage("Your live GPS location goes to Mom's phone.")
            .setPositiveButton("Send SOS") { _, _ -> sendSos() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun closeSheet() {
        sheetShade.visibility = View.GONE
    }

    private fun openSheet(title: String, build: (LinearLayout) -> Unit) {
        sheetBody.removeAllViews()
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        hdr.addView(TextView(this).apply {
            text = title; textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        hdr.addView(Button(this).apply {
            text = "✕"; textSize = 16f; setTextColor(cT2); background = null
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { closeSheet() }
        })
        sheetBody.addView(hdr)
        build(sheetBody)
        sheetShade.visibility = View.VISIBLE
        toastView.bringToFront()
        statusBar.bringToFront()
    }

    private fun openSetOdoSheet() {
        val currentOdo = RideService.readDouble(prefs, "base", 0.0) + RideService.readDouble(prefs, "totalKm", 0.0)
        openSheet("Set Odometer") { body ->
            body.addView(TextView(this).apply {
                text = "Current reading: %.1f km".format(currentOdo)
                textSize = 13f; setTextColor(cT2); setPadding(0, 0, 0, dp(10))
            })
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText("%.1f".format(currentOdo))
                setTextColor(cTx); textSize = 22f; typeface = Typeface.DEFAULT_BOLD
                background = rounded(cSur, 14, cLine, 1)
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            body.addView(input, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
            body.addView(Button(this).apply {
                text = "Save Odometer"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
                setTextColor(Color.parseColor("#14100A")); background = rounded(cAmb, 24)
                setOnClickListener {
                    val v = input.text.toString().toDoubleOrNull()
                    if (v == null || v < 0.0) toast("Enter a valid odometer reading")
                    else { setOdometer(v); closeSheet() }
                }
            }, LinearLayout.LayoutParams(-1, dp(50)))
        }
    }

    private fun makeBarChart(values: List<Double>, labels: List<String>, barColor: Int): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            background = rounded(cCard, 18, cLine, 1)
            setPadding(dp(12), dp(16), dp(12), dp(12))
        }
        val maxV = (values.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        val count = values.size.coerceAtMost(8)
        val start = values.size - count
        for (i in start until values.size) {
            val v = values[i]
            val hDp = (8 + (v / maxV) * 86).toInt()
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
            col.addView(TextView(this).apply {
                text = if (v >= 10) "%.0f".format(v) else "%.1f".format(v)
                textSize = 9f; setTextColor(cT2); gravity = Gravity.CENTER
            })
            col.addView(View(this).apply {
                background = rounded(barColor, 4)
            }, LinearLayout.LayoutParams(dp(18), dp(hDp)).apply { topMargin = dp(3); bottomMargin = dp(4) })
            col.addView(TextView(this).apply {
                text = labels.getOrElse(i) { "" }
                textSize = 9f; setTextColor(cT3); gravity = Gravity.CENTER
            })
            wrap.addView(col, LinearLayout.LayoutParams(0, dp(128), 1f))
        }
        return wrap
    }

    private fun openPetrolScreen() {
        val fuels = RideStore.getFuels(prefs)
        val totalL = fuels.sumOf { it.optDouble("litres", 0.0) }
        val totalCost = fuels.sumOf { it.optDouble("cost", 0.0) }
        val mileages = fuels.mapNotNull { if (it.has("mileage")) it.optDouble("mileage") else null }
        val avgMile = if (mileages.isNotEmpty()) mileages.average() else 0.0

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(42), dp(14), dp(30))
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(14))
        }
        hdr.addView(Button(this).apply {
            text = "‹ Back"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
            setTextColor(cAmb); background = null
            setOnClickListener { featureOverlay.visibility = View.GONE }
        })
        hdr.addView(TextView(this).apply {
            text = "Petrol & Mileage"; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, -2, 1f))
        hdr.addView(View(this), LinearLayout.LayoutParams(dp(64), 1))
        wrap.addView(hdr)

        // Summary Row
        val sumRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(12)) }
        fun sumCard(lbl: String, v: String, col: Int): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(cCard, 16, cLine, 1); setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(TextView(this@MainActivity).apply { text = lbl; textSize = 10f; setTextColor(cT3) })
            addView(TextView(this@MainActivity).apply { text = v; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(col) })
        }
        sumRow.addView(sumCard("AVG MILEAGE", if (avgMile > 0) "%.1f km/l".format(avgMile) else "—", cSky), LinearLayout.LayoutParams(0, -2, 1f))
        sumRow.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        sumRow.addView(sumCard("TOTAL SPEND", "₹%.0f".format(totalCost), cAmb), LinearLayout.LayoutParams(0, -2, 1f))
        sumRow.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        sumRow.addView(sumCard("LITRES", "%.1f L".format(totalL), cEm), LinearLayout.LayoutParams(0, -2, 1f))
        wrap.addView(sumRow)

        // Log Fill-up Card
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(cCard, 18, cLine, 1); setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        form.addView(TextView(this).apply { text = "Log Full Tank Fill-up"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx); setPadding(0, 0, 0, dp(8)) })
        val fRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val litIn = EditText(this).apply {
            hint = "Litres (e.g. 4.2)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(cTx); setHintTextColor(cT3); background = rounded(cSur, 10); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val costIn = EditText(this).apply {
            hint = "Cost ₹ (optional)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(cTx); setHintTextColor(cT3); background = rounded(cSur, 10); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        fRow.addView(litIn, LinearLayout.LayoutParams(0, -2, 1f))
        fRow.addView(View(this), LinearLayout.LayoutParams(dp(8), 1))
        fRow.addView(costIn, LinearLayout.LayoutParams(0, -2, 1f))
        form.addView(fRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        form.addView(Button(this).apply {
            text = "Save Fill-up"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
            setTextColor(Color.parseColor("#14100A")); background = rounded(cAmb, 22)
            setOnClickListener {
                val l = litIn.text.toString().toDoubleOrNull()
                if (l == null || l <= 0.0) { toast("Enter valid litres"); return@setOnClickListener }
                val c = costIn.text.toString().toDoubleOrNull() ?: 0.0
                fuel(l, c)
                openPetrolScreen()
            }
        }, LinearLayout.LayoutParams(-1, dp(46)))
        wrap.addView(form, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        // Mileage Graph
        if (mileages.isNotEmpty()) {
            wrap.addView(TextView(this).apply { text = "Mileage Trend (km/l)"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cT2); setPadding(dp(4), 0, 0, dp(6)) })
            val lbls = mileages.indices.map { "#${it + 1}" }
            wrap.addView(makeBarChart(mileages, lbls, cSky), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }

        // Fuel Logs
        wrap.addView(TextView(this).apply { text = "Recent Fill-ups"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cT2); setPadding(dp(4), 0, 0, dp(6)) })
        val listCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(cCard, 18, cLine, 1); setPadding(dp(14), dp(4), dp(14), dp(4)) }
        if (fuels.isEmpty()) {
            listCard.addView(TextView(this).apply { text = "No petrol logs yet."; textSize = 13f; setTextColor(cT3); setPadding(0, dp(14), 0, dp(14)) })
        } else {
            val df = java.text.SimpleDateFormat("dd MMM", java.util.Locale.getDefault())
            fuels.reversed().forEachIndexed { idx, o ->
                if (idx > 0) listCard.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(-1, dp(1)))
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
                val mStr = if (o.has("mileage")) " · %.1f km/l".format(o.optDouble("mileage")) else ""
                val cVal = o.optDouble("cost", 0.0)
                val cStr = if (cVal > 0) "₹%.0f".format(cVal) else ""
                val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                left.addView(TextView(this).apply { text = "${df.format(java.util.Date(o.optLong("ts")))} · %.1f L".format(o.optDouble("litres")); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx) })
                left.addView(TextView(this).apply { text = "Odo %.1f km$mStr".format(o.optDouble("odo")); textSize = 12f; setTextColor(cT3) })
                r.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(TextView(this).apply { text = cStr; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cAmb) })
                listCard.addView(r)
            }
        }
        wrap.addView(listCard)

        featureOverlay.removeAllViews(); featureOverlay.addView(wrap); featureOverlay.visibility = View.VISIBLE
        toastView.bringToFront(); statusBar.bringToFront()
    }

    private fun openHistoryScreen() {
        val rides = RideStore.getRides(prefs)
        val fuels = RideStore.getFuels(prefs)
        val totalKm = rides.sumOf { it.optDouble("km", 0.0) }
        val totalCost = fuels.sumOf { it.optDouble("cost", 0.0) }
        val avgSpd = if (rides.isNotEmpty()) rides.map { it.optDouble("avg", 0.0) }.average() else 0.0
        val mileages = fuels.mapNotNull { if (it.has("mileage")) it.optDouble("mileage") else null }
        val avgMile = if (mileages.isNotEmpty()) mileages.average() else 0.0

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(42), dp(14), dp(30))
        }
        val hdr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(14)) }
        hdr.addView(Button(this).apply {
            text = "‹ Back"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
            setTextColor(cAmb); background = null
            setOnClickListener { featureOverlay.visibility = View.GONE }
        })
        hdr.addView(TextView(this).apply {
            text = "History & Insights"; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, -2, 1f))
        hdr.addView(Button(this).apply {
            text = "CSV"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
            setTextColor(cAmb); background = null; setOnClickListener { exportCsv() }
        })
        wrap.addView(hdr)

        fun iCard(lbl: String, v: String, col: Int): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(cCard, 16, cLine, 1); setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(TextView(this@MainActivity).apply { text = lbl; textSize = 10f; setTextColor(cT3) })
            addView(TextView(this@MainActivity).apply { text = v; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(col) })
        }
        val r1 = LinearLayout(this).apply {
            addView(iCard("TOTAL RIDES", "${rides.size}", cTx), LinearLayout.LayoutParams(0, -2, 1f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(8), 1))
            addView(iCard("DISTANCE", "%.1f km".format(totalKm), cEm), LinearLayout.LayoutParams(0, -2, 1f))
        }
        val r2 = LinearLayout(this).apply {
            setPadding(0, dp(8), 0, dp(14))
            addView(iCard("AVG SPEED", "%.1f km/h".format(avgSpd), cSky), LinearLayout.LayoutParams(0, -2, 1f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(8), 1))
            addView(iCard("FUEL COST", "₹%.0f".format(totalCost), cAmb), LinearLayout.LayoutParams(0, -2, 1f))
        }
        wrap.addView(r1); wrap.addView(r2)

        if (avgMile > 0.0) {
            wrap.addView(TextView(this).apply {
                text = "Insight: Avg mileage %.1f km/l · Est. cost/km ₹%.2f".format(avgMile, if (totalKm > 0 && totalCost > 0) totalCost / totalKm else 0.0)
                textSize = 12f; setTextColor(cEm); background = rounded(cEmSoft, 14); setPadding(dp(14), dp(10), dp(14), dp(10))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }

        if (rides.isNotEmpty()) {
            wrap.addView(TextView(this).apply { text = "Recent Ride Distances (km)"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cT2); setPadding(dp(4), 0, 0, dp(6)) })
            val df = java.text.SimpleDateFormat("dd", java.util.Locale.getDefault())
            val vals = rides.map { it.optDouble("km", 0.0) }
            val lbls = rides.map { df.format(java.util.Date(it.optLong("ts"))) }
            wrap.addView(makeBarChart(vals, lbls, cAmb), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }

        wrap.addView(TextView(this).apply { text = "Completed Rides"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cT2); setPadding(dp(4), 0, 0, dp(6)) })
        val listCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(cCard, 18, cLine, 1); setPadding(dp(14), dp(4), dp(14), dp(4)) }
        if (rides.isEmpty()) {
            listCard.addView(TextView(this).apply { text = "No completed rides yet."; textSize = 13f; setTextColor(cT3); setPadding(0, dp(14), 0, dp(14)) })
        } else {
            val df = java.text.SimpleDateFormat("dd MMM · HH:mm", java.util.Locale.getDefault())
            rides.reversed().forEachIndexed { idx, o ->
                if (idx > 0) listCard.addView(View(this).apply { setBackgroundColor(cLine) }, LinearLayout.LayoutParams(-1, dp(1)))
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
                val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                left.addView(TextView(this).apply { text = df.format(java.util.Date(o.optLong("ts"))); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx) })
                left.addView(TextView(this).apply { text = "%d min · avg %.1f km/h".format(o.optLong("min"), o.optDouble("avg")); textSize = 12f; setTextColor(cT3) })
                r.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(TextView(this).apply { text = "%.2f km".format(o.optDouble("km")); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cEm) })
                listCard.addView(r)
            }
        }
        wrap.addView(listCard)

        featureOverlay.removeAllViews(); featureOverlay.addView(wrap); featureOverlay.visibility = View.VISIBLE
        toastView.bringToFront(); statusBar.bringToFront()
    }

    private fun showSaveMapDialog() {
        val existing = activeDownload
        if (existing != null) {
            try { existing.setDownloadState(OfflineRegion.STATE_INACTIVE) } catch (_: Exception) {}
            activeDownload = null
            setStatus(null)
            toast("Download cancelled")
            return
        }
        val m = map
        if (m == null || m.style?.isFullyLoaded != true) {
            toast("Wait for the map to finish loading first")
            return
        }
        var selected = 0
        openSheet("Save offline map") { body ->
            val opt1 = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cGlow, 18, cAmb, 1)
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            opt1.addView(TextView(this).apply { text = "Save ~500 sq km around center"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx) })
            opt1.addView(TextView(this).apply { text = "Zoom 9–13 · ~22.4 × 22.4 km"; textSize = 12f; setTextColor(cT2) })

            val opt2 = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cSur, 18, cLine, 1)
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            opt2.addView(TextView(this).apply { text = "Save current visible area"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(cTx) })
            opt2.addView(TextView(this).apply { text = "Zoom 10–14 · Screen bounds"; textSize = 12f; setTextColor(cT2) })

            opt1.setOnClickListener {
                selected = 0
                opt1.background = rounded(cGlow, 18, cAmb, 1)
                opt2.background = rounded(cSur, 18, cLine, 1)
            }
            opt2.setOnClickListener {
                selected = 1
                opt2.background = rounded(cGlow, 18, cAmb, 1)
                opt1.background = rounded(cSur, 18, cLine, 1)
            }

            body.addView(opt1, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            body.addView(opt2, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
            body.addView(Button(this).apply {
                text = "Download map"; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
                setTextColor(Color.parseColor("#14100A")); background = rounded(cAmb, 26)
                setOnClickListener {
                    closeSheet()
                    if (selected == 0) {
                        val center = m.cameraPosition.target ?: return@setOnClickListener
                        val halfLat = 0.101
                        val cosLat = Math.cos(Math.toRadians(center.latitude)).coerceAtLeast(0.2)
                        val halfLng = 0.101 / cosLat
                        val bounds = LatLngBounds.Builder()
                            .include(LatLng(center.latitude + halfLat, center.longitude + halfLng))
                            .include(LatLng(center.latitude - halfLat, center.longitude - halfLng))
                            .build()
                        startOfflineDownload(bounds, 9.0, 13.0)
                    } else {
                        val zoom = m.cameraPosition.zoom
                        if (zoom < 8.0) {
                            toast("Zoom in first (zoom ≥ 8)")
                            return@setOnClickListener
                        }
                        val bounds = try { m.projection.visibleRegion.latLngBounds } catch (_: Exception) { null }
                        if (bounds == null || bounds.latitudeNorth <= bounds.latitudeSouth || bounds.longitudeEast <= bounds.longitudeWest) {
                            toast("Could not read map area — move map slightly")
                            return@setOnClickListener
                        }
                        startOfflineDownload(bounds, zoom.coerceIn(8.0, 14.0), 14.0)
                    }
                }
            }, LinearLayout.LayoutParams(-1, dp(52)))
        }
    }

    private fun startOfflineDownload(bounds: LatLngBounds, minZoom: Double, maxZoom: Double) {
        val pixelRatio = resources.displayMetrics.density.coerceAtLeast(1f)
        setStatus("Preparing offline map download...")
        try {
            val offlineMgr = OfflineManager.getInstance(applicationContext)
            offlineMgr.setOfflineMapboxTileCountLimit(100_000L)
            val region = OfflineTilePyramidRegionDefinition(styleUrl, bounds, minZoom, maxZoom, pixelRatio)
            offlineMgr.createOfflineRegion(region, ByteArray(0), object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    activeDownload = offlineRegion
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        var done = false
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            val req = status.requiredResourceCount
                            if (status.isComplete && !done) {
                                done = true
                                activeDownload = null
                                setStatus(null)
                                ui.post { toast("Map saved for offline use") }
                            } else if (req > 0 && !done) {
                                val pct = (100.0 * status.completedResourceCount / req).toInt().coerceIn(0, 100)
                                setStatus("Downloading $pct% (tap Save Map to cancel)")
                            }
                        }
                        override fun onError(error: OfflineRegionError) {
                            activeDownload = null; setStatus(null)
                            ui.post { toast("Download error: ${error.message}") }
                        }
                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            activeDownload = null; setStatus(null)
                            ui.post { toast("Area too big (limit: $limit tiles)") }
                        }
                    })
                    try {
                        offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                    } catch (e: Exception) {
                        activeDownload = null; setStatus(null)
                        toast("Download failed: ${e.message}")
                    }
                }
                override fun onError(error: String) {
                    setStatus(null); ui.post { toast(error) }
                }
            })
        } catch (e: Exception) {
            activeDownload = null; setStatus(null)
            toast("Save map error: ${e.message}")
        }
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun hasFineLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isLocationEnabled(): Boolean {
        val lm = getSystemService(LocationManager::class.java)
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun showMe(style: Style) {
        val m = map ?: return
        if (!hasFineLocation() || isViewerMode()) return
        try {
            m.locationComponent.activateLocationComponent(LocationComponentActivationOptions.builder(this, style).build())
            m.locationComponent.isLocationComponentEnabled = true
            m.locationComponent.cameraMode = CameraMode.TRACKING
        } catch (_: SecurityException) {}
    }

    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        map?.style?.let { showMe(it) }
    }

    private fun startRide() {
        if (!hasFineLocation()) { toast("Allow precise location in settings"); requestRequiredPermissions(); return }
        if (!isLocationEnabled()) {
            AlertDialog.Builder(this).setTitle("Turn on Location")
                .setMessage("Enable Location services to track your ride.")
                .setPositiveButton("Open Settings") { _, _ -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                .setNegativeButton("Cancel", null).show()
            return
        }
        startForegroundService(Intent(this, RideService::class.java).apply { action = RideService.ACTION_START })
        toast("Ride started")
    }

    private fun stopRide() {
        startService(Intent(this, RideService::class.java).apply { action = RideService.ACTION_STOP })
        toast("Ride saved to history")
    }

    private fun toast(s: String) {
        ui.post {
            toastView.text = s
            toastView.visibility = View.VISIBLE
            toastView.bringToFront()
            ui.postDelayed({ toastView.visibility = View.GONE }, 2400)
        }
    }

    private fun setStatus(msg: String?) {
        ui.post {
            if (msg.isNullOrEmpty()) statusBar.visibility = View.GONE
            else { statusBar.text = msg; statusBar.visibility = View.VISIBLE; statusBar.bringToFront() }
        }
    }

    private fun ask(title: String, done: (Double) -> Unit) {
        val e = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
        AlertDialog.Builder(this).setTitle(title).setView(e)
            .setPositiveButton("OK") { _, _ ->
                val v = e.text.toString().toDoubleOrNull()
                if (v == null || v <= 0.0) toast("Enter a valid positive number") else done(v)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun setOdometer(readingKm: Double) {
        val totalKm = RideService.readDouble(prefs, "totalKm", 0.0)
        val edit = prefs.edit()
        RideService.writeDouble(edit, "base", readingKm - totalKm)
        edit.apply()
        toast("Odometer updated")
    }

    private fun fuel(litres: Double, cost: Double = 0.0) {
        val base = RideService.readDouble(prefs, "base", 0.0)
        val totalKm = RideService.readDouble(prefs, "totalKm", 0.0)
        val lastFill = RideService.readDouble(prefs, "lastFill", -1.0)
        val edit = prefs.edit()
        RideService.writeDouble(edit, "lastFill", totalKm)
        val mileage = if (lastFill >= 0.0 && totalKm > lastFill) (totalKm - lastFill) / litres else null
        if (mileage != null) RideService.writeDouble(edit, "mileage", mileage)
        edit.apply()
        RideStore.addFuel(prefs, base + totalKm, litres, mileage, cost)
        LiveSync.enqueueEvent(prefs, "fuel", org.json.JSONObject().apply {
            put("ts", System.currentTimeMillis()); put("odo", base + totalKm)
            put("litres", litres); put("cost", cost); put("lat", RideService.lastLat); put("lng", RideService.lastLng)
        })
        toast(if (mileage != null) "Logged %.1f L (%.1f km/l)".format(litres, mileage) else "Logged %.1f L".format(litres))
    }

    private fun toggleMode() {
        val next = if (isViewerMode()) "rider" else "viewer"
        prefs.edit().putString(LiveSync.KEY_MODE, next).apply()
        lastViewerPollMs = 0L
        toast(if (next == "viewer") "Viewer Mode enabled" else "Rider Mode enabled")
    }

    private fun saveHomeSpot() {
        var lat = RideService.lastLat
        var lng = RideService.lastLng
        var ok = RideService.hasFix
        if (!ok && hasFineLocation()) {
            try {
                val lm = getSystemService(LocationManager::class.java)
                val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (loc != null) { lat = loc.latitude; lng = loc.longitude; ok = true }
            } catch (_: SecurityException) {}
        }
        if (!ok) {
            val target = map?.cameraPosition?.target
            if (target != null && (target.latitude != 0.0 || target.longitude != 0.0)) {
                lat = target.latitude; lng = target.longitude; ok = true
            }
        }
        if (!ok) { toast("Could not get location — enable GPS or move map"); return }
        val edit = prefs.edit()
        RideService.writeDouble(edit, LiveSync.KEY_HOME_LAT, lat)
        RideService.writeDouble(edit, LiveSync.KEY_HOME_LNG, lng)
        edit.apply()
        toast("Home spot saved (%.4f, %.4f)".format(lat, lng))
    }

    private fun sendReachedSafely() {
        if (!LiveSync.isConfigured(prefs)) {
            toast("Set your Ride Code in Family live sync first")
            return
        }
        LiveSync.enqueueEvent(prefs, "reached", org.json.JSONObject().apply {
            put("ts", System.currentTimeMillis()); put("lat", RideService.lastLat); put("lng", RideService.lastLng); put("auto", false)
        })
        toast("Reached safely alert sent")
    }

    private fun sendSos() {
        val lat = RideService.lastLat; val lng = RideService.lastLng
        val mapsLink = if (RideService.hasFix) "https://maps.google.com/?q=$lat,$lng" else "Location unavailable"
        LiveSync.enqueueEvent(prefs, "sos", org.json.JSONObject().apply {
            put("ts", System.currentTimeMillis()); put("lat", lat); put("lng", lng)
            put("batteryPct", LiveSync.getBatteryPct(this@MainActivity))
        })
        val msg = "SOS from RideMate! I need help. My location: $mapsLink"
        val phone = (prefs.getString(LiveSync.KEY_MOM_PHONE, "") ?: "").replace(Regex("[^0-9+]"), "")
        if (phone.isNotEmpty()) {
            try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://wa.me/$phone?text=${android.net.Uri.encode(msg)}"))); return } catch (_: Exception) {}
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, msg) }, "Send SOS"))
    }

    private fun ensureMapOverlays(style: Style) {
        try {
            if (style.getSource("rm-route-src") == null) {
                style.addSource(GeoJsonSource("rm-route-src"))
                style.addLayer(
                    LineLayer("rm-route-layer", "rm-route-src").withProperties(
                        PropertyFactory.lineColor(Color.parseColor("#F59E0B")),
                        PropertyFactory.lineWidth(4.5f),
                        PropertyFactory.lineCap("round"),
                        PropertyFactory.lineJoin("round")
                    )
                )
            }
            if (style.getSource("rm-live-src") == null) {
                style.addSource(GeoJsonSource("rm-live-src"))
                style.addLayer(
                    CircleLayer("rm-live-halo", "rm-live-src").withProperties(
                        PropertyFactory.circleRadius(18f),
                        PropertyFactory.circleColor(Color.parseColor("#38BDF8")),
                        PropertyFactory.circleOpacity(0.28f)
                    )
                )
                style.addLayer(
                    CircleLayer("rm-live-dot", "rm-live-src").withProperties(
                        PropertyFactory.circleRadius(7f),
                        PropertyFactory.circleColor(Color.parseColor("#38BDF8")),
                        PropertyFactory.circleStrokeWidth(2.5f),
                        PropertyFactory.circleStrokeColor(Color.WHITE)
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun updateLiveMarker(lat: Double, lng: Double) {
        val style = map?.style ?: return
        ensureMapOverlays(style)
        try {
            val src = style.getSourceAs<GeoJsonSource>("rm-live-src")
            src?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(lng, lat)))
        } catch (_: Exception) {
        }
    }

    private fun updateRouteLine(fromLat: Double, fromLng: Double, toLat: Double, toLng: Double) {
        val style = map?.style ?: return
        ensureMapOverlays(style)
        try {
            val line = LineString.fromLngLats(listOf(Point.fromLngLat(fromLng, fromLat), Point.fromLngLat(toLng, toLat)))
            val src = style.getSourceAs<GeoJsonSource>("rm-route-src")
            src?.setGeoJson(Feature.fromGeometry(line))
        } catch (_: Exception) {
        }
    }

    private fun openSearchSheet() {
        openSheet("Search destination") { body ->
            val input = EditText(this).apply {
                hint = "e.g. India Gate, Jaipur, Station"
                setTextColor(cTx); setHintTextColor(cT3); textSize = 15f
                background = rounded(cSur, 14, cLine, 1)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            body.addView(input, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            body.addView(Button(this).apply {
                text = "Search"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = false
                setTextColor(Color.parseColor("#14100A")); background = rounded(cAmb, 22)
                setOnClickListener {
                    val q = input.text.toString()
                    resultsBox.removeAllViews()
                    toast("Searching...")
                    LiveSync.searchPlace(q) { list, err ->
                        ui.post {
                            if (err != null || list.isEmpty()) {
                                toast(err ?: "No places found")
                                return@post
                            }
                            for ((name, lat, lng) in list) {
                                val row = TextView(this@MainActivity).apply {
                                    text = name
                                    textSize = 13f; setTextColor(cTx)
                                    background = rounded(cSur, 12, cLine, 1)
                                    setPadding(dp(12), dp(10), dp(12), dp(10))
                                    setOnClickListener {
                                        destLat = lat; destLng = lng
                                        closeSheet()
                                        map?.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lng)).zoom(14.0).build()
                                        val sLat = if (RideService.hasFix) RideService.lastLat else map?.cameraPosition?.target?.latitude ?: lat
                                        val sLng = if (RideService.hasFix) RideService.lastLng else map?.cameraPosition?.target?.longitude ?: lng
                                        updateRouteLine(sLat, sLng, lat, lng)
                                        toast("Route line drawn")
                                    }
                                }
                                resultsBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                            }
                        }
                    }
                }
            }, LinearLayout.LayoutParams(-1, dp(46)))
            body.addView(resultsBox)
        }
    }

    private fun pollViewerState() {
        LiveSync.touchViewer(prefs)
        LiveSync.fetchRideState(prefs) { data, err ->
            ui.post {
                lastViewerData = data; viewerErr = err
                if (data != null) {
                    val lat = data.optDouble("lat", 0.0); val lng = data.optDouble("lng", 0.0)
                    if (lat != 0.0 || lng != 0.0) {
                        updateLiveMarker(lat, lng)
                        map?.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lng)).zoom(15.0).build()
                    }
                }
                renderViewer()
            }
        }
    }

    private fun formatAgo(ts: Long): String {
        if (ts <= 0L) return "—"
        val min = ((System.currentTimeMillis() - ts) / 60_000L).coerceAtLeast(0L)
        return if (min < 1) "just now" else if (min < 60) "${min}m ago" else "${min / 60}h ${min % 60}m ago"
    }

    private fun showHistory() {
        val view = ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply { text = RideStore.formatRideHistory(prefs); textSize = 14f; setPadding(dp(20), dp(14), dp(20), dp(14)) })
        }
        AlertDialog.Builder(this).setTitle("Ride history").setView(view)
            .setPositiveButton("OK", null).setNeutralButton("Export CSV") { _, _ -> exportCsv() }.show()
    }

    private fun manageMaps() {
        try {
            OfflineManager.getInstance(applicationContext).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    val list = offlineRegions ?: emptyArray()
                    if (list.isEmpty()) { ui.post { toast("No saved offline maps yet") }; return }
                    val labels = Array(list.size) { i ->
                        val b = (list[i].definition as? OfflineTilePyramidRegionDefinition)?.bounds
                        if (b != null) "Map #${i + 1} (%.2f,%.2f – %.2f,%.2f)".format(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast) else "Map #${i + 1}"
                    }
                    ui.post {
                        AlertDialog.Builder(this@MainActivity).setTitle("Offline maps (tap to delete)").setItems(labels) { _, idx ->
                            list[idx].delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                                override fun onDelete() { ui.post { toast("Deleted ${labels[idx]}") } }
                                override fun onError(error: String) { ui.post { toast("Delete failed: $error") } }
                            })
                        }.setNegativeButton("Close", null).show()
                    }
                }
                override fun onError(error: String) { ui.post { toast("Could not list maps: $error") } }
            })
        } catch (e: Exception) { toast("Offline maps unavailable: ${e.message}") }
    }

    private fun setServiceReminder() {
        val odo = RideService.readDouble(prefs, "base", 0.0) + RideService.readDouble(prefs, "totalKm", 0.0)
        ask("Service interval in km (default 3000)") { intervalKm ->
            val edit = prefs.edit()
            RideService.writeDouble(edit, RideStore.KEY_SERVICE_INTERVAL, intervalKm)
            RideService.writeDouble(edit, RideStore.KEY_SERVICE_TARGET, odo + intervalKm)
            RideService.writeDouble(edit, RideStore.KEY_SERVICE_ALERTED, -1.0)
            edit.apply()
            toast("Service reminder set for %.0f km".format(odo + intervalKm))
        }
    }

    private fun promptBatteryOptimization() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) { toast("Already exempt from battery optimization"); return }
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = android.net.Uri.parse("package:$packageName") }) }
        catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { toast("Open Settings > Battery") } }
    }

    private fun resetTrip() {
        val intent = Intent(this, RideService::class.java).apply { action = RideService.ACTION_RESET_TRIP }
        if (RideService.running) startService(intent)
        else { RideService.tripM = 0.0; RideService.rideMs = 0L; prefs.edit().putLong("tripM_bits", 0L).putLong("rideMs", 0L).putLong("sinceBreakMs", 0L).apply() }
        toast("Trip reset")
    }

    private fun exportCsv() {
        val csv = RideStore.buildCsv(prefs)
        val file = try { RideStore.saveCsvToFile(this, csv) } catch (_: Exception) { null }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"; putExtra(Intent.EXTRA_SUBJECT, "RideMate Export"); putExtra(Intent.EXTRA_TEXT, csv)
        }, "Export RideMate CSV"))
        if (file != null) toast("Saved copy: ${file.name}")
    }

    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() { super.onResume(); mapView.onResume(); ui.post(tick) }
    override fun onPause() { ui.removeCallbacks(tick); mapView.onPause(); super.onPause() }
    override fun onStop() { mapView.onStop(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); mapView.onSaveInstanceState(outState) }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onDestroy() { activeDownload?.setObserver(null); mapView.onDestroy(); super.onDestroy() }
}
