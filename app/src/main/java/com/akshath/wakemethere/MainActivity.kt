package com.akshath.wakemethere

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.chip.ChipGroup
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var tvDest: TextView
    private lateinit var tvStatus: TextView
    private lateinit var chipGroup: ChipGroup
    private lateinit var etLead: EditText
    private lateinit var etRadius: EditText

    private var marker: Marker? = null
    private var destination: GeoPoint? = null
    private var locationOverlay: MyLocationNewOverlay? = null
    private var pendingAction: (() -> Unit)? = null
    private var askedBattery = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasFineLocation()) {
                pendingAction?.invoke()
            } else {
                toast("Precise location permission is required for the alarm to work.")
            }
            pendingAction = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Configuration.getInstance().load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName

        setContentView(R.layout.activity_main)

        map = findViewById(R.id.map)
        tvDest = findViewById(R.id.tvDest)
        tvStatus = findViewById(R.id.tvStatus)
        chipGroup = findViewById(R.id.chipGroup)
        etLead = findViewById(R.id.etLead)
        etRadius = findViewById(R.id.etRadius)

        setupMap()
        setupModeChips()

        findViewById<Button>(R.id.btnStart).setOnClickListener { onStartClicked() }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            startService(Intent(this, TrackingService::class.java).setAction(TrackingService.ACTION_STOP))
        }
        findViewById<Button>(R.id.btnTest).setOnClickListener {
            withPermissions {
                ContextCompat.startForegroundService(
                    this, Intent(this, TrackingService::class.java).setAction(TrackingService.ACTION_TEST)
                )
            }
        }

        // "My location" button: jump the map to the blue dot.
        findViewById<View>(R.id.fabLocate).setOnClickListener {
            withPermissions {
                enableMyLocation()
                val here = locationOverlay?.myLocation
                if (here != null) {
                    map.controller.setZoom(16.0)
                    map.controller.animateTo(here)
                } else {
                    toast("Finding your location... make sure GPS is on.")
                }
            }
        }

        TrackingService.status.observe(this) { tvStatus.text = it }

        // Ask for location as soon as the app opens so the blue dot appears.
        withPermissions { enableMyLocation() }
    }

    private fun setupMap() {
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.controller.setZoom(5.0)
        map.controller.setCenter(GeoPoint(20.5937, 78.9629)) // centre of India

        map.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                setDestination(p)
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean {
                setDestination(p)
                return true
            }
        }))
    }

    // The blue "you are here" dot.
    private fun enableMyLocation() {
        if (locationOverlay != null || !hasFineLocation()) return
        val overlay = MyLocationNewOverlay(GpsMyLocationProvider(this), map)
        overlay.setPersonIcon(makeBlueDot())
        overlay.setPersonAnchor(0.5f, 0.5f)
        overlay.enableMyLocation()
        overlay.runOnFirstFix {
            runOnUiThread {
                val here = overlay.myLocation
                if (here != null && destination == null) {
                    map.controller.setZoom(15.0)
                    map.controller.animateTo(here)
                }
            }
        }
        map.overlays.add(overlay)
        locationOverlay = overlay
    }

    private fun makeBlueDot(): Bitmap {
        val size = 56
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = Color.rgb(66, 133, 244)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f - 7f, paint)
        return bmp
    }

    private fun setDestination(p: GeoPoint) {
        destination = p
        marker?.let { map.overlays.remove(it) }
        marker = Marker(map).apply {
            position = p
            title = "Destination"
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        map.overlays.add(marker)
        map.invalidate()
        tvDest.text = String.format(Locale.US, "Destination set: %.5f, %.5f", p.latitude, p.longitude)
    }

    private fun setupModeChips() {
        etLead.setText("15")
        etRadius.setText("5")
        chipGroup.setOnCheckedStateChangeListener { _, ids ->
            when (ids.firstOrNull()) {
                R.id.chipTrain -> etLead.setText("15")
                R.id.chipFlight -> etLead.setText("30")
                R.id.chipBus -> etLead.setText("10")
                // Custom: leave the boxes for the user to edit
            }
        }
    }

    private fun onStartClicked() {
        val d = destination
        if (d == null) {
            toast("Tap the map to choose a destination first.")
            return
        }
        val lead = etLead.text.toString().toFloatOrNull() ?: 15f
        val radiusKm = etRadius.text.toString().toFloatOrNull() ?: 5f

        withPermissions {
            val begin = {
                val i = Intent(this, TrackingService::class.java)
                    .setAction(TrackingService.ACTION_START)
                    .putExtra(TrackingService.EXTRA_LAT, d.latitude)
                    .putExtra(TrackingService.EXTRA_LON, d.longitude)
                    .putExtra(TrackingService.EXTRA_LEAD_MIN, lead)
                    .putExtra(TrackingService.EXTRA_RADIUS_KM, radiusKm)
                ContextCompat.startForegroundService(this, i)
                toast("Tracking started. You can lock your phone and sleep.")
            }
            askBatteryPermission(begin)
        }
    }

    // ---------- Permissions ----------

    private fun hasFineLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    private fun withPermissions(action: () -> Unit) {
        val needed = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun askBatteryPermission(then: () -> Unit) {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName) || askedBattery) {
            then()
            return
        }
        askedBattery = true
        AlertDialog.Builder(this)
            .setTitle("Keep the alarm alive")
            .setMessage(
                "Your phone may stop this app while you sleep. On the next screen, find " +
                        "\"WakeMeThere\" and choose \"Don't optimize\" / \"Unrestricted\"."
            )
            .setPositiveButton("Open settings") { _, _ ->
                then()
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            .setNegativeButton("Skip") { _, _ -> then() }
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    override fun onResume() {
        super.onResume()
        map.onResume()
        locationOverlay?.enableMyLocation()
    }

    override fun onPause() {
        locationOverlay?.disableMyLocation()
        map.onPause()
        super.onPause()
    }
}