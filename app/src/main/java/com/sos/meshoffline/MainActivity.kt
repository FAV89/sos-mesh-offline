package com.sos.meshoffline

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity(), MeshBus.Listener {

    private lateinit var webView: WebView
    private var locationManager: LocationManager? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        MapConfig.configure(this)
        Profile.load(this)

        webView = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                setSupportZoom(true)
                builtInZoomControls = false
                loadsImagesAutomatically = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                setGeolocationEnabled(true)
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectNativeBridge()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    callback?.invoke(origin, true, true)
                }

                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    AlertDialog.Builder(context)
                        .setTitle("SOS Mesh")
                        .setMessage(message)
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setCancelable(false)
                        .show()
                    return true
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    AlertDialog.Builder(context)
                        .setTitle("SOS Mesh")
                        .setMessage(message)
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setNegativeButton("Anulează") { _, _ -> result?.cancel() }
                        .setCancelable(false)
                        .show()
                    return true
                }

                override fun onJsPrompt(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    defaultValue: String?,
                    result: android.webkit.JsPromptResult?
                ): Boolean {
                    val input = EditText(context).apply {
                        setText(defaultValue ?: "")
                    }
                    AlertDialog.Builder(context)
                        .setTitle(message ?: "Introduceți valoarea")
                        .setView(input)
                        .setPositiveButton("OK") { _, _ -> result?.confirm(input.text.toString()) }
                        .setNegativeButton("Anulează") { _, _ -> result?.cancel() }
                        .setCancelable(false)
                        .show()
                    return true
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(webView)
        checkPermissions()
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun triggerSos(type: Int) {
            runOnUiThread {
                val i = Intent(this@MainActivity, MeshForegroundService::class.java).apply {
                    action = MeshForegroundService.ACTION_SOS_START
                    putExtra(MeshForegroundService.EXTRA_TYPE, type)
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

        @JavascriptInterface
        fun toast(msg: String) {
            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun injectNativeBridge() {
        webView.evaluateJavascript("window.isAndroidApp = true;", null)
    }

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
        }
    }

    private fun startMeshService() {
        startLocalLocation()
        try {
            ContextCompat.startForegroundService(this, Intent(this, MeshForegroundService::class.java))
        } catch (_: Exception) {}
    }

    private val localListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            MeshBus.location(loc.latitude, loc.longitude)
            webView.evaluateJavascript("if(typeof updateLocation==='function') updateLocation(${loc.latitude}, ${loc.longitude});", null)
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

    override fun onLocation(lat: Double, lon: Double) {}
    override fun onChanged() {}
    override fun onNewAlert(a: MeshBus.Alert) {}
    override fun onStatus(text: String) {}

    override fun onStart() {
        super.onStart()
        MeshBus.listener = this
    }

    override fun onStop() {
        if (MeshBus.listener === this) MeshBus.listener = null
        super.onStop()
    }

    override fun onDestroy() {
        try { locationManager?.removeUpdates(localListener) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onResume() { super.onResume(); webView.onResume() }
    override fun onPause() { super.onPause(); webView.onPause() }
}
