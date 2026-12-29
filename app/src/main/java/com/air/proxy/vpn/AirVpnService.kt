package com.air.proxy.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.air.core.aircore.Aircore
import com.air.core.aircore.Platform
import com.air.proxy.R
import com.air.proxy.core.ConfigGenerator
import com.air.proxy.data.AirStore
import com.air.proxy.data.AppProxyMode
import com.air.proxy.ui.MainActivity
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.InetSocketAddress

class AirVpnService : VpnService(), Platform {

    companion object {
        const val ACTION_START = "com.air.proxy.START"
        const val ACTION_STOP = "com.air.proxy.STOP"
        const val ACTION_STATE = "com.air.proxy.STATE"
        const val EXTRA_STATE = "state"
        const val EXTRA_MESSAGE = "message"

        const val STATE_IDLE = "IDLE"
        const val STATE_CONNECTING = "CONNECTING"
        const val STATE_CONNECTED = "CONNECTED"
        const val STATE_ERROR = "ERROR"

        private const val CHANNEL_ID = "air_vpn_channel"
        private const val NOTIF_ID = 1001
        private const val TAG = "AirVpnService"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunPfd: ParcelFileDescriptor? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private lateinit var store: AirStore

    override fun onCreate() {
        super.onCreate()
        store = AirStore(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startVpn()
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun startVpn() {
        broadcastState(STATE_CONNECTING, "正在启动 sing-box 核心…")
        startForegroundCompat("正在连接…")
        scope.launch {
            try {
                store.reload()
                val state = store.state.value
                Aircore.init(filesDir.absolutePath, state.settings.memLimitMb.toLong())
                val configJson = ConfigGenerator.generate(state)
                registerNetworkMonitor()
                Aircore.start(configJson, this@AirVpnService)
                val activeName = state.profiles.firstOrNull { it.id == state.activeProfileId }?.name ?: "air"
                startForegroundCompat("已连接 · $activeName")
                broadcastState(STATE_CONNECTED, "已连接 · $activeName (${Aircore.version()})")
            } catch (t: Throwable) {
                Log.e(TAG, "startVpn failed", t)
                cleanupResources()
                broadcastState(STATE_ERROR, t.localizedMessage ?: t.javaClass.simpleName)
                stopSelf()
            }
        }
    }

    private fun stopVpn() {
        scope.launch {
            cleanupResources()
            broadcastState(STATE_IDLE, "已断开")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun cleanupResources() {
        unregisterNetworkMonitor()
        runCatching { Aircore.stop() }
        runCatching { tunPfd?.close() }
        tunPfd = null
    }

    override fun onRevoke() {
        stopVpn()
    }

    override fun onDestroy() {
        cleanupResources()
        scope.cancel()
        super.onDestroy()
    }

    // --- aircore.Platform implementation ---

    override fun protect(fd: Int): Boolean = super.protect(fd)

    override fun openTun(mtu: Int): Int {
        val state = store.state.value
        val s = state.settings
        val builder = Builder()
            .setSession("air")
            .setMtu(if (mtu > 0) mtu else s.mtu)
            .addAddress("172.19.0.1", 30)
            .addDnsServer("172.19.0.2")
            .setMetered(false)

        if (s.ipv6) {
            builder.addAddress("fdfe:dcba:9876::1", 126)
        }

        // Native excludeRoute(IpPrefix) on Android 13–17 instead of 100+ inverted routes
        builder.addRoute("0.0.0.0", 0)
        if (s.ipv6) builder.addRoute("::", 0)

        if (s.bypassLan && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                "10.0.0.0" to 8,
                "100.64.0.0" to 10,
                "127.0.0.0" to 8,
                "169.254.0.0" to 16,
                "172.16.0.0" to 12,
                "192.168.0.0" to 16,
                "224.0.0.0" to 4,
                "255.255.255.255" to 32
            ).forEach { (addr, prefix) ->
                builder.excludeRoute(IpPrefix(InetAddress.getByName(addr), prefix))
            }
            builder.addRoute("172.19.0.2", 32)
            if (s.ipv6) {
                listOf("fc00::" to 7, "fe80::" to 10, "ff00::" to 8).forEach { (addr, prefix) ->
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(addr), prefix))
                }
            }
        }

        // Per-App Proxy (分应用代理)
        val appProxy = state.appProxy
        if (appProxy.enabled && appProxy.packages.isNotEmpty()) {
            when (appProxy.mode) {
                AppProxyMode.BYPASS -> {
                    runCatching { builder.addDisallowedApplication(packageName) }
                    appProxy.packages.forEach { pkg ->
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
                AppProxyMode.ALLOW_ONLY -> {
                    appProxy.packages.filter { it != packageName }.forEach { pkg ->
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
                }
            }
        } else {
            runCatching { builder.addDisallowedApplication(packageName) }
        }

        val pfd = builder.establish() ?: error("无法创建 VPN TUN 接口，请检查系统 VPN 权限")
        tunPfd = pfd
        return pfd.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        srcAddr: String,
        srcPort: Int,
        dstAddr: String,
        dstPort: Int
    ): Int {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return -1
        return runCatching {
            cm.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(InetAddress.getByName(srcAddr), srcPort),
                InetSocketAddress(InetAddress.getByName(dstAddr), dstPort)
            )
        }.getOrDefault(-1)
    }

    override fun packageNameByUid(uid: Int): String {
        return runCatching {
            packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty()
        }.getOrDefault("")
    }

    override fun onLog(level: Int, message: String) {
        Log.d(TAG, "[sing-box] $message")
    }

    // --- Underlying network & Notification helpers ---

    private fun registerNetworkMonitor() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runCatching { setUnderlyingNetworks(arrayOf(network)) }
            }
            override fun onLost(network: Network) {
                runCatching { setUnderlyingNetworks(null) }
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkMonitor() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        networkCallback = null
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL_ID, "air VPN 服务", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun startForegroundCompat(text: String) {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, AirVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("air")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "断开", stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun broadcastState(state: String, message: String) {
        sendBroadcast(
            Intent(ACTION_STATE)
                .setPackage(packageName)
                .putExtra(EXTRA_STATE, state)
                .putExtra(EXTRA_MESSAGE, message)
        )
    }
}
