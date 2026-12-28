package com.iosmaps.beacontest

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Two things: listen for tunnel beacons, or pretend to be a row of them. While listening it also shows the phone's own location,
 * from every source Android has, and how far that is from the beacon heard last: with no GPS around, a position that follows the
 * beacons means that Android uses them by itself.
 */
@SuppressLint("MissingPermission", "SetTextI18n") // every start goes through whenAllowed()
class MainActivity : Activity() {
    private class Heard(val place: TunnelBeacons.Place?, var rssi: Int, var at: Long, var times: Int)

    private val main = Handler(Looper.getMainLooper())
    private val places by lazy { assets.open("tunnel-beacons.json").bufferedReader().use { TunnelBeacons.read(it.readText()) } }
    private val byNumber by lazy { places.associateBy { it.number } }
    private val heard = LinkedHashMap<Long, Heard>()
    private val sources = LinkedHashMap<String, String>()
    private val lastLogged = HashMap<String, Long>()
    private var last: TunnelBeacons.Place? = null
    private var mode = "Off"
    private var sent = 0
    private var afterPermission: (() -> Unit)? = null
    private lateinit var status: TextView
    private lateinit var list: TextView

    private val bluetooth get() = getSystemService(BluetoothManager::class.java)?.adapter
    private val locations get() = getSystemService(LocationManager::class.java)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val pad = (16 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 18f }
        list = TextView(this).apply { textSize = 15f }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
            addView(button("Listen") { listen() })
            addView(button("Pretend to be beacons") { pretend() })
            addView(button("Stop") { stop(); show() })
            addView(status)
            addView(list)
        }
        setContentView(ScrollView(this).apply { addView(column) })
        show()
    }

    private fun button(text: String, tap: () -> Unit) = Button(this).apply { this.text = text; isAllCaps = false; setOnClickListener { tap() } }

    private fun say(text: String) { mode = text; BoxLog.line(text); show() }

    private fun whenAllowed(vararg wanted: String, go: () -> Unit) {
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return go()
        afterPermission = go
        requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        val go = afterPermission.also { afterPermission = null }
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) go?.invoke()
        else say("Not allowed: " + names.filterIndexed { i, _ -> results.getOrNull(i) != PackageManager.PERMISSION_GRANTED }.joinToString())
    }

    // ---- Listen ----

    private val ears = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val n = TunnelBeacons.number(r.scanRecord?.getServiceData(TunnelBeacons.SERVICE)) ?: return
            val now = SystemClock.elapsedRealtime()
            val h = heard.getOrPut(n) { Heard(byNumber[n], r.rssi, now, 0) }
            h.rssi = r.rssi; h.at = now; h.times++
            if (h.place != null) last = h.place
            if (h.times == 1) BoxLog.line("heard $n rssi=${r.rssi} known=${h.place != null}")
        }

        override fun onScanFailed(error: Int) = say("Listening failed, Android error $error")
    }

    private val whereabouts = LocationListener { l -> onLocation(l) }

    private fun listen() = whenAllowed(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) {
        stop()
        val scanner = bluetooth?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return@whenAllowed say("Bluetooth is off")
        heard.clear(); sources.clear(); lastLogged.clear(); last = null
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(TunnelBeacons.SERVICE).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), ears,
        )
        for (p in listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            val there = p in locations.allProviders
            sources[p] = if (!there) "not on this phone" else if (!locations.isProviderEnabled(p)) "off" else "nothing yet"
            if (there) locations.requestLocationUpdates(p, 1000L, 0f, whereabouts, Looper.getMainLooper())
        }
        say("Listening")
        BoxLog.line("location sources $sources")
        main.post(tick)
    }

    private fun onLocation(l: Location) {
        val provider = l.provider ?: "?"
        val metres = last?.let { p -> FloatArray(1).also { Location.distanceBetween(l.latitude, l.longitude, p.lat, p.lng, it) }[0].toInt() }
        val text = "accuracy ${l.accuracy.toInt()} m" + if (metres == null) "" else ", $metres m from the beacon heard last (${last?.number})"
        sources[provider] = text
        val now = SystemClock.elapsedRealtime()
        if (now - (lastLogged[provider] ?: -10_000L) >= 2000) { lastLogged[provider] = now; BoxLog.line("location $provider $text") }
    }

    // ---- Pretend ----

    private val voice = object : AdvertiseCallback() {
        override fun onStartFailure(error: Int) = say("Sending failed, Android error $error")
    }

    private fun pretend() = whenAllowed(Manifest.permission.BLUETOOTH_ADVERTISE) {
        stop()
        if (bluetooth?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser == null) return@whenAllowed say("Bluetooth is off, or this phone cannot send")
        sent = 0
        say("Pretending")
        main.post(next)
    }

    /** One beacon every 2 seconds: they hang about 30 m apart, so this is a car at about 54 km/h. */
    private val next = object : Runnable {
        override fun run() {
            val sender = bluetooth?.bluetoothLeAdvertiser ?: return say("Bluetooth was turned off")
            sender.stopAdvertising(voice)
            val p = places[sent++ % places.size]
            sender.startAdvertising(
                AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(false).build(),
                AdvertiseData.Builder().addServiceUuid(TunnelBeacons.SERVICE).addServiceData(TunnelBeacons.SERVICE, TunnelBeacons.frame(p.number)).build(), voice,
            )
            BoxLog.line("sending ${p.number}")
            show()
            main.postDelayed(this, 2000)
        }
    }

    // ---- Both ----

    private val tick = object : Runnable { override fun run() { show(); main.postDelayed(this, 500) } }

    private fun stop() {
        main.removeCallbacks(tick); main.removeCallbacks(next)
        if (mode == "Off") return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) bluetooth?.bluetoothLeScanner?.stopScan(ears)
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED) bluetooth?.bluetoothLeAdvertiser?.stopAdvertising(voice)
        locations.removeUpdates(whereabouts)
        mode = "Off"
    }

    private fun show() {
        val now = SystemClock.elapsedRealtime()
        status.text = mode + if (mode == "Pretending" && sent > 0) ": beacon ${places[(sent - 1) % places.size].number}" else ""
        list.text = buildString {
            if (sources.isNotEmpty()) { append("\nThe phone's own location\n"); sources.forEach { (p, t) -> append("$p: $t\n") } }
            if (mode == "Listening") append("\nBeacons heard: ${heard.size}\n")
            heard.entries.sortedByDescending { it.value.at }.take(30).forEach { (n, h) ->
                append("$n  ${h.rssi} dBm  ${(now - h.at) / 1000} s ago  ${if (h.place != null) "place known" else "place unknown"}\n")
            }
        }
    }

    override fun onDestroy() { stop(); super.onDestroy() }
}
