package at.kochdu.printbridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log

/**
 * Hält das WLAN wach, solange die Küche offen ist.
 *
 * Manche Geräte verlieren im Energiesparbetrieb des WLAN-Chips die Verbindung, während Handys im selben Netz
 * verbunden bleiben. Dagegen:
 *  - WifiLock: verhindert den WLAN-Stromsparmodus (Android 10+: Low-Latency-Lock, gilt bei Bildschirm an + App vorne –
 *    beides ist in der Küche der Fall).
 *  - Netzwerk-Anforderung für WLAN: Android trennt bzw. „parkt“ das WLAN sonst eher, wenn es kurz kein Internet erkennt.
 *  - Diagnose: Signalstärke und Zahl der Abbrüche für die Offline-Seite, damit man vor Ort sieht, ob der Empfang schuld ist.
 *
 * Hinweis: Eine normale App darf das WLAN ab Android 10 nicht selbst einschalten oder neu verbinden – das macht Android.
 */
object WifiKeeper {
    private const val TAG = "KochduWifi"

    private var locks = mutableListOf<WifiManager.WifiLock>()
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile var drops = 0
        private set
    @Volatile private var connected = false

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        val wm = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        if (locks.isEmpty()) {
            val modes = mutableListOf<Int>()
            if (Build.VERSION.SDK_INT >= 29) modes += WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            @Suppress("DEPRECATION") modes += WifiManager.WIFI_MODE_FULL_HIGH_PERF
            for (m in modes) {
                try {
                    val l = wm.createWifiLock(m, "kochdu:kitchen-$m")
                    l.setReferenceCounted(false)
                    l.acquire()
                    locks += l
                } catch (e: Exception) { Log.w(TAG, "WifiLock $m nicht möglich", e) }
            }
        }
        if (callback == null) {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { connected = true }
                override fun onLost(network: Network) { if (connected) drops++; connected = false; Log.i(TAG, "WLAN weg (Abbrüche: $drops)") }
            }
            try {
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.requestNetwork(req, cb)
                callback = cb
            } catch (e: Exception) { Log.w(TAG, "WLAN-Anforderung nicht möglich", e) }
        }
    }

    fun stop(ctx: Context) {
        for (l in locks) try { if (l.isHeld) l.release() } catch (_: Exception) {}
        locks.clear()
        val cb = callback ?: return
        try { (ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) } catch (_: Exception) {}
        callback = null
    }

    /** Kurzer Zustandstext für die Offline-Seite, z. B. „WLAN aus“ oder „WLAN verbunden · Signal schwach (-78 dBm) · 3 Abbrüche“. */
    fun status(ctx: Context): String {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return ""
        if (!wm.isWifiEnabled) return "WLAN ist am Gerät ausgeschaltet – bitte in den Einstellungen einschalten."
        @Suppress("DEPRECATION") val info = wm.connectionInfo
        val rssi = info?.rssi ?: -127
        val linked = info != null && info.networkId != -1 && rssi > -127
        val parts = mutableListOf<String>()
        if (!linked) parts += "WLAN an, aber mit keinem Netz verbunden"
        else {
            val q = when { rssi >= -60 -> "gut"; rssi >= -70 -> "mittel"; rssi >= -80 -> "schwach"; else -> "sehr schwach" }
            parts += "WLAN verbunden · Signal $q ($rssi dBm)"
        }
        if (drops > 0) parts += "$drops Abbrüche seit App-Start"
        return parts.joinToString(" · ")
    }
}
