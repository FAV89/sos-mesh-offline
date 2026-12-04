package com.sos.meshoffline

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Aplicația = pagina index.html (din assets) într-un WebView, legată de serviciul nativ prin AndroidBridge:
 * Bluetooth mesh, locație, busolă, lanternă, economie de baterie, clipboard.
 */
class MainActivity : AppCompatActivity(), MeshBus.Listener, SensorEventListener {

    private lateinit var webView: WebView
    private lateinit var sensorManager: SensorManager
    private var locationManager: LocationManager? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var azimuth = -1f          // grade față de nordul adevărat; -1 = încă necunoscut
    private var torchId: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        MapConfig.configure(this)
        Profile.load(this)
        CloudAuth.load(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        findTorch()

        window.statusBarColor = Color.parseColor("#101820")
        window.navigationBarColor = Color.parseColor("#101820")
        applyScreenFlag()
        // depanare (chrome://inspect) doar în build-urile de depanare, nu în APK-ul instalat de utilizatori
        WebView.setWebContentsDebuggingEnabled((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0F14"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                setSupportZoom(false)
                builtInZoomControls = false
                loadsImagesAutomatically = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                setGeolocationEnabled(true)
                mediaPlaybackRequiresUserGesture = false      // sunetul de alarmă nu cere atingere în prealabil
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectNativeBridge()
                }

                // Pagina noastră rămâne în WebView; sms:, tel:, https: se deschid în afara aplicației.
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url ?: return false
                    if (u.scheme == "file") return false
                    openExternal(u.toString())
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                    val granted = ActivityCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
                    callback?.invoke(origin, granted, false)
                }

                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("SOS Mesh")
                        .setMessage(message)
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("SOS Mesh")
                        .setMessage(message)
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setNegativeButton("Anulează") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }

                override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
                    val input = EditText(this@MainActivity).apply { setText(defaultValue ?: "") }
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(message ?: "Introdu valoarea")
                        .setView(input)
                        .setPositiveButton("OK") { _, _ -> result?.confirm(input.text.toString()) }
                        .setNegativeButton("Anulează") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)

        // Butonul Înapoi: mai întâi închide ferestrele din pagină / revine la Hartă, abia apoi iese.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("(window.onNativeBack&&window.onNativeBack())?'1':'0'") { r ->
                    if (r == null || !r.contains("1")) finish()
                }
            }
        })

        registerNetworkWatcher()
        checkPermissions()
    }

    // ---------------------------------------------------------------- bridge pagină <-> aplicație
    inner class AndroidBridge {
        @JavascriptInterface
        fun isNative(): Boolean = true

        /** Jeton și uid ale contului anonim din aplicație: pagina le folosește ca să fie aceeași identitate. */
        @JavascriptInterface
        fun authToken(): String = CloudAuth.token()

        @JavascriptInterface
        fun authUid(): String = CloudAuth.uid()

        /** ANDROID_ID: rămâne la reinstalarea APK-ului (aceeași semnătură), se schimbă doar la resetarea din fabrică. */
        @JavascriptInterface
        fun getDeviceId(): String =
            "apk-" + (Settings.Secure.getString(this@MainActivity.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown")

        /** Aceeași identitate în pagină, în pachetele Bluetooth și în cloud. */
        @JavascriptInterface
        fun syncProfile(name: String, uid: String, group: String, groupName: String, share: Boolean) {
            if (name.length >= 3) Profile.setName(this@MainActivity, name)
            Profile.setUid(this@MainActivity, uid)
            if (group != Profile.group || groupName != Profile.groupName) {
                val changed = group != Profile.group
                Profile.setGroup(this@MainActivity, group, groupName)
                if (changed) MeshBus.dropCloud()
            }
            Profile.setSharePresence(this@MainActivity, share)
        }

        @JavascriptInterface
        fun triggerSos(type: Int, sosId: Int) {
            runOnUiThread {
                val i = Intent(this@MainActivity, MeshForegroundService::class.java).apply {
                    action = MeshForegroundService.ACTION_SOS_START
                    putExtra(MeshForegroundService.EXTRA_TYPE, type)
                    putExtra(MeshForegroundService.EXTRA_ID, sosId)
                }
                ContextCompat.startForegroundService(this@MainActivity, i)
                MeshBus.sosActive = true
            }
        }

        @JavascriptInterface
        fun stopSos() {
            runOnUiThread {
                val i = Intent(this@MainActivity, MeshForegroundService::class.java).apply {
                    action = MeshForegroundService.ACTION_SOS_STOP
                }
                ContextCompat.startForegroundService(this@MainActivity, i)
                MeshBus.sosActive = false
            }
        }

        /** Starea reală: poziție, busolă, Bluetooth, contoare și alarmele primite prin Bluetooth. */
        @JavascriptInterface
        fun getState(): String = buildState()

        @JavascriptInterface
        fun setBattery(on: Boolean) {
            runOnUiThread {
                Profile.setBattery(this@MainActivity, on)
                applyScreenFlag()
            }
        }

        @JavascriptInterface
        fun torch(on: Boolean) { setTorch(on) }

        @JavascriptInterface
        fun copy(text: String) {
            runOnUiThread {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("SOS Mesh", text))
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) { runOnUiThread { openExternal(url) } }

        @JavascriptInterface
        fun toast(msg: String) {
            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun buildState(): String {
        val now = System.currentTimeMillis()
        val o = JSONObject()
        o.put("lat", MeshBus.myLat)
        o.put("lon", MeshBus.myLon)
        o.put("acc", MeshBus.myAcc.toDouble())
        o.put("az", azimuth.toDouble())
        o.put("btOn", isBluetoothOn())
        o.put("btPackets", MeshBus.btPackets)
        o.put("seen", MeshBus.seenIds.size)
        o.put("relayed", MeshBus.relayedIds.size)
        o.put("battery", Profile.battery)
        o.put("sosActive", MeshBus.sosActive)
        val arr = JSONArray()
        for (a in MeshBus.alerts.values) {
            if (a.fromCloud) continue                       // alarmele din cloud le citește pagina singură
            if (a.age(now) >= MeshBus.MAX_AGE_MIN) continue
            arr.put(JSONObject().apply {
                put("id", a.id); put("hops", a.hops); put("type", a.type)
                put("lat", a.lat); put("lon", a.lon)
                put("uid", a.uid); put("name", a.name); put("age", a.age(now))
            })
        }
        o.put("alerts", arr)
        return o.toString()
    }

    private fun isBluetoothOn(): Boolean = try {
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true
    } catch (_: Exception) { false }

    private fun injectNativeBridge() {
        webView.evaluateJavascript("window.isAndroidApp = true;", null)
        if (MeshBus.myLat != 0.0) pushLocation(MeshBus.myLat, MeshBus.myLon, MeshBus.myAcc)
    }

    private fun pushLocation(lat: Double, lon: Double, acc: Float) {
        webView.evaluateJavascript("if(typeof updateLocation==='function') updateLocation($lat, $lon, $acc);", null)
    }

    /** Doar scheme sigure: un link din cloud (alarmă, nume) nu trebuie să lanseze intent:// sau alte aplicații. */
    private val EXTERNAL_SCHEMES = setOf("https", "http", "sms", "tel", "mailto", "geo")

    private fun openExternal(url: String) {
        if (Uri.parse(url).scheme?.lowercase() !in EXTERNAL_SCHEMES) {
            Toast.makeText(this, "Link blocat.", Toast.LENGTH_SHORT).show(); return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(this, "Nu pot deschide linkul.", Toast.LENGTH_SHORT).show()
        }
    }

    /** Ecranul rămâne aprins cât aplicația e deschisă; în modul economic se stinge normal. */
    private fun applyScreenFlag() {
        if (Profile.battery) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---------------------------------------------------------------- rețea: dalele văzute rămân și offline
    private fun updateCacheMode() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val online = cm.activeNetwork != null
        webView.settings.cacheMode = if (online) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
    }

    private fun registerNetworkWatcher() {
        updateCacheMode()
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { runOnUiThread { updateCacheMode() } }
                override fun onLost(network: Network) { runOnUiThread { updateCacheMode() } }
            }
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- lanternă
    private fun findTorch() {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            torchId = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) { torchId = null }
    }

    private fun setTorch(on: Boolean) {
        try {
            val id = torchId ?: return
            (getSystemService(Context.CAMERA_SERVICE) as CameraManager).setTorchMode(id, on)
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- permisiuni
    private fun neededPermissions(): List<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            p.add(Manifest.permission.BLUETOOTH_SCAN)
            p.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            p.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        return p
    }

    private fun checkPermissions() {
        val missing = neededPermissions().filter {
            ActivityCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        else startMeshService()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val core = neededPermissions().filter { it != Manifest.permission.POST_NOTIFICATIONS }
        if (core.all { ActivityCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) {
            startMeshService()
        } else {
            Toast.makeText(this, "Locația și Bluetooth sunt necesare pentru SOS.", Toast.LENGTH_LONG).show()
        }
    }

    private fun startMeshService() {
        startLocalLocation()
        try {
            ContextCompat.startForegroundService(this, Intent(this, MeshForegroundService::class.java))
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- locație (sursa pentru pagină)
    private val localListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            MeshBus.myAcc = loc.accuracy
            MeshBus.location(loc.latitude, loc.longitude)
            pushLocation(loc.latitude, loc.longitude, loc.accuracy)
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    @SuppressLint("MissingPermission")
    private fun startLocalLocation() {
        if (locationManager != null) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            locationManager = lm
            for (prov in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(prov)) lm.requestLocationUpdates(prov, 2000L, 1f, localListener)
            }
            (lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER))?.let { localListener.onLocationChanged(it) }
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- busolă
    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val rot = FloatArray(9)
        val ori = FloatArray(3)
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        SensorManager.getOrientation(rot, ori)
        var az = Math.toDegrees(ori[0].toDouble()).toFloat()
        if (MeshBus.myLat != 0.0) {
            az += GeomagneticField(MeshBus.myLat.toFloat(), MeshBus.myLon.toFloat(), 0f, System.currentTimeMillis()).declination
        }
        az = (az + 360f) % 360f
        if (azimuth < 0f) {
            azimuth = az
        } else {
            var d = az - azimuth
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            azimuth = (azimuth + 0.15f * d + 360f) % 360f
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------------------------------------------------------- MeshBus.Listener (starea ajunge în pagină prin getState)
    override fun onLocation(lat: Double, lon: Double) {}
    override fun onChanged() {}
    override fun onNewAlert(a: MeshBus.Alert) {}
    override fun onStatus(text: String) {}

    // ---------------------------------------------------------------- ciclul de viață
    override fun onStart() {
        super.onStart()
        MeshBus.listener = this
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onStop() {
        if (MeshBus.listener === this) MeshBus.listener = null
        sensorManager.unregisterListener(this)
        setTorch(false)
        super.onStop()
    }

    override fun onDestroy() {
        try { locationManager?.removeUpdates(localListener) } catch (_: Exception) {}
        try {
            netCallback?.let { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onResume() { super.onResume(); webView.onResume() }
    override fun onPause() { super.onPause(); webView.onPause() }
}
