package io.github.vyomtunnel.sdk

import android.app.Application.getProcessName
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import hev.htproxy.TProxyService
import io.github.vyomtunnel.core.NativeEngine
import io.github.vyomtunnel.sdk.utils.HysteriaEngine
import io.github.vyomtunnel.sdk.utils.LinkParser
import io.github.vyomtunnel.sdk.utils.LocalSocksAuth
import io.github.vyomtunnel.sdk.utils.MieruEngine
import io.github.vyomtunnel.sdk.utils.VyomLogger
import java.io.File
import java.util.Timer
import java.util.TimerTask
import kotlin.concurrent.thread

class VyomVpnService : TProxyService() {

    companion object {
        private const val TAG = "VyomVpnService"
        private const val NOTIFICATION_CHANNEL_ID = "io.github.vyomtunnel.vpn"
        private const val NOTIFICATION_ID = 1
        private const val DEFAULT_MTU = 1280
        private const val LOCAL_ADDRESS = "172.19.0.1"
        private const val BRIDGE_PORT = 20808
        private const val BRIDGE_ADDRESS = "127.0.0.1"

        // Intent Keys
        const val EXTRA_CONFIG = "EXTRA_CONFIG"
        const val NOTIF_TITLE = "NOTIF_TITLE"
        const val NOTIF_CONTENT = "NOTIF_CONTENT"
        const val NOTIF_ICON = "NOTIF_ICON"
        const val NOTIF_CHANNEL = "NOTIF_CHANNEL"
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val quality by lazy { ConnectionQuality(this) }
    private val reserves = ArrayDeque<String>()
    private var activeLink: String? = null
    private var monitor: Timer? = null
    @Volatile private var generation = 0

    private fun resetSelection() {
        generation++
        monitor?.cancel()
        monitor = null
        activeLink = null
        reserves.clear()
    }

    private fun tryReserve(): Boolean {
        while (reserves.isNotEmpty()) {
            val next = reserves.removeFirst()
            if (!quality.available(next)) continue
            val config = runCatching { LinkParser.parse(next) }.getOrNull() ?: continue
            generation++
            monitor?.cancel()
            stopStatsTicker()
            activeLink = next
            VyomLogger.i(this, "Авто: переход на резервный сервер")
            notifyStatus(VyomState.CONNECTING)
            startVpn(config)
            return true
        }
        return false
    }

    private fun startMonitor(link: String) {
        val session = generation
        monitor?.cancel()
        monitor = Timer("SmartTraffic", true).apply {
            schedule(object : TimerTask() {
                private var failures = 0
                override fun run() {
                    if (session != generation) return
                    val online = runCatching {
                        connectivityManager.allNetworks.any { network ->
                            val caps = connectivityManager.getNetworkCapabilities(network)
                            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        }
                    }.getOrDefault(false)
                    if (!online) {
                        failures = 0
                        return
                    }
                    val ok = runCatching { VyomVpnManager.checkActiveTraffic(monitor = true).isUsable }
                        .getOrElse { return }
                    if (session != generation) return
                    quality.record(link, ok)
                    failures = if (ok) 0 else failures + 1
                    if (failures < 3) return
                    if (failures == 3) VyomLogger.i(this@VyomVpnService, "Три проверки трафика не прошли")
                    if (VyomVpnManager.smartReconnect(this@VyomVpnService)) main.post {
                        if (session == generation && VyomVpnManager.smartReconnect(this@VyomVpnService)) tryReserve()
                    }
                }
            }, 30000L, 30000L)
        }
    }

    private var statsTimer: Timer? = null
    private var lastUp: Long = 0
    private var lastDown: Long = 0
    private var tunInterface: ParcelFileDescriptor? = null

    private val connectivityManager by lazy {
        getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        // Connectivity callbacks run on a system-managed thread; a throw here would
        // take the service process down on every network change.
        override fun onAvailable(network: Network) {
            super.onAvailable(network)
            try {
                handleNetworkAvailable()
            } catch (e: Throwable) {
                VyomLogger.e(this@VyomVpnService, "Reconnect after a network change failed", e)
            }
        }

        private fun handleNetworkAvailable() {
            if (!VyomVpnManager.isAutoReconnectEnabled(this@VyomVpnService)) {
                VyomLogger.i(this@VyomVpnService, "Auto-reconnect disabled by user")
                return
            }

            if (!VyomVpnManager.wasVpnRunning(this@VyomVpnService)) {
                VyomLogger.i(this@VyomVpnService, "VPN not marked alive, skipping reconnect")
                return
            }

            if (VyomVpnManager.currentState != VyomState.CONNECTED) return

            val config = VyomVpnManager.getLastConfig(this@VyomVpnService) ?: return

            VyomLogger.i(this@VyomVpnService, "Network changed → restarting VPN engine")

            when {
                LinkParser.isMieruConfig(config) || LinkParser.isHysteria2Config(config) -> startVpn(config)
                else -> startVpn(config)
            }
        }

        override fun onLost(network: Network) {
            super.onLost(network)
            VyomLogger.e(this@VyomVpnService, "Network connection lost", throwable = null)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Promoting to foreground can be refused by the system (missing notification
        // permission, background start limits). That must not kill the service.
        try {
            setupForegroundService(intent)
        } catch (e: Throwable) {
            VyomLogger.e(this, "Failed to start in the foreground", e)
        }

        try {
            when (intent?.action) {
                "START_VPN" -> {
                    resetSelection()
                    val links = intent.getStringArrayListExtra("smart").orEmpty()
                    activeLink = links.firstOrNull()
                    reserves.addAll(links.drop(1))
                    val config = intent.getStringExtra(EXTRA_CONFIG) ?: ""
                    if (activeLink != null) notifyStatus(VyomState.CONNECTING)
                    startVpn(config)
                }
                "STOP_VPN" -> stopVpn()
            }
        } catch (e: Throwable) {
            VyomLogger.e(this, "Failed to handle ${intent?.action}", e)
            this.notifyStatus(VyomState.ERROR)
        }
        return START_STICKY
    }

    private fun startupStatus(session: Int, state: VyomState) {
        main.post { if (generation == session) notifyStatus(state) }
    }

    private fun startVpn(config: String) {
        val isHysteria2 = LinkParser.isHysteria2Config(config)
        val isMieru = LinkParser.isMieruConfig(config)

        if (isMieru) {
            startMieruVpn(config)
        } else if (isHysteria2) {
            startHysteria2Vpn(config)
        } else {
            startXrayVpn(config)
        }
    }

    /**
     * Starts VPN with Mieru engine.
     * Mieru binary runs as a SOCKS5 proxy on 127.0.0.1:20808.
     */
    private fun startMieruVpn(configJson: String) {
        val sessionName = VyomVpnManager.getCustomName(this) ?: "Vyom VPN"
        VyomLogger.i(this, "=== START VPN (Mieru) ===")

        val session = generation
        thread(name = "VyomMieruStartup") {
            try {
                // Stop any existing engines
                NativeEngine.stopXray()
                HysteriaEngine.stop()
                MieruEngine.stop()
                LocalSocksAuth.clear(this)
                TProxyStopService()
                closeTun()
                Thread.sleep(500)

                // Parse Mieru config and resolve server hostname via DoH
                val obj = org.json.JSONObject(configJson)
                val serverHost = obj.getString("server_host")
                val serverPort = obj.getInt("server_port")
                val resolvedHost = resolveDoh(serverHost)
                val server = "$resolvedHost:$serverPort"
                val username = obj.getString("username")
                val password = obj.getString("password")
                val multiplexing = obj.optString("multiplexing", "MULTIPLEXING_LOW")
                val transport = obj.optString("transport", "TCP")

                // Generate random per-session credentials for local SOCKS5 bridge
                val socksAuth = LocalSocksAuth.generate()
                LocalSocksAuth.save(this, socksAuth)

                // Start Mieru engine
                MieruEngine.start(
                    context = this,
                    server = server,
                    username = username,
                    password = password,
                    multiplexing = multiplexing,
                    transport = transport,
                    socksUsername = socksAuth.username,
                    socksPassword = socksAuth.password,
                    logCallback = { msg ->
                        VyomLogger.i(this, msg)
                    }
                )

                if (!waitForSocks5(20808, 5000)) {
                    VyomLogger.e(this, "SOCKS5 proxy not available after Mieru start, aborting")
                    MieruEngine.stop()
                    startupStatus(session, VyomState.ERROR)
                    return@thread
                }

                VyomLogger.i(this, "Mieru started, SOCKS5 ready, setting up TUN")

                val builder = Builder()
                    .setSession(sessionName)
                    .addAddress("26.26.26.1", 24)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("8.8.8.8")
                    .addDisallowedApplication(packageName)
                    .setMtu(1350)

                val excludedApps = VyomVpnManager.getExcludedApps(this)
                for (pkg in excludedApps) {
                    try {
                        if (pkg != packageName) {
                            builder.addDisallowedApplication(pkg)
                        }
                    } catch (e: Exception) {
                        VyomLogger.e(this, "Failed to exclude $pkg", e)
                    }
                }

                if (VyomVpnManager.isKillSwitchEnabled(this)) {
                    builder.setBlocking(true)
                }

                if (generation != session) return@thread
                tunInterface = builder.establish()
                val fd = tunInterface?.fd ?: throw IllegalStateException("TUN failed")
                VyomLogger.i(this, "TUN OK FD=$fd")

                val tunFile = File(filesDir, "tun.yaml")
                tunFile.writeText(LocalSocksAuth.tunYaml(socksAuth))
                tunFile.setReadable(false, false)
                tunFile.setReadable(true, true)

                TProxyStartService(tunFile.absolutePath, fd)

                startStatsTicker()
                startupStatus(session, VyomState.CONNECTED)
                VyomLogger.i(this, "=== VPN CONNECTED (Mieru) ===")

            } catch (e: Throwable) {
                // Throwable, not Exception: a missing native engine raises
                // UnsatisfiedLinkError, and an uncaught one on this thread kills the app.
                VyomLogger.e(this, "VPN START FAILED (Mieru)", e)
                runCatching { MieruEngine.stop() }
                startupStatus(session, VyomState.ERROR)
            }
        }
    }

    /**
     * Starts VPN with Hysteria2 engine.
     * Hysteria2 binary runs as a SOCKS5 proxy on 127.0.0.1:20808.
     */
    private fun startHysteria2Vpn(configJson: String) {
        val sessionName = VyomVpnManager.getCustomName(this) ?: "Vyom VPN"
        VyomLogger.i(this, "=== START VPN (Hysteria2) ===")

        val session = generation
        thread(name = "VyomHysteria2Startup") {
            try {
                // Stop any existing engines
                NativeEngine.stopXray()
                HysteriaEngine.stop()
                MieruEngine.stop()
                LocalSocksAuth.clear(this)
                TProxyStopService()
                closeTun()
                Thread.sleep(500)

                // Parse Hysteria2 config and resolve server hostname via DoH
                val obj = org.json.JSONObject(configJson)
                val serverHost = obj.getString("server_host")
                val serverPort = obj.getInt("server_port")
                val resolvedHost = resolveDoh(serverHost)
                val server = "$resolvedHost:$serverPort"
                val auth = obj.getString("auth")
                val sni = obj.optString("sni", serverHost).ifEmpty { serverHost }
                val insecure = obj.optBoolean("insecure", false)
                val obfsType = obj.optString("obfs_type", "")
                val obfsPassword = obj.optString("obfs_password", "")
                val alpn = obj.optString("alpn", "")

                // Generate random per-session credentials for local SOCKS5 bridge
                val socksAuth = LocalSocksAuth.generate()
                LocalSocksAuth.save(this, socksAuth)

                // Start Hysteria2 engine
                HysteriaEngine.start(
                    context = this,
                    server = server,
                    auth = auth,
                    sni = sni,
                    insecure = insecure,
                    obfsType = obfsType,
                    obfsPassword = obfsPassword,
                    alpn = alpn,
                    socksUsername = socksAuth.username,
                    socksPassword = socksAuth.password,
                    logCallback = { msg ->
                        VyomLogger.i(this, msg)
                    }
                )

                if (!waitForSocks5(20808, 5000)) {
                    VyomLogger.e(this, "SOCKS5 proxy not available after Hysteria2 start, aborting")
                    HysteriaEngine.stop()
                    startupStatus(session, VyomState.ERROR)
                    return@thread
                }

                VyomLogger.i(this, "Hysteria2 started, SOCKS5 ready, setting up TUN")

                val builder = Builder()
                    .setSession(sessionName)
                    .addAddress("26.26.26.1", 24)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("8.8.8.8")
                    .addDisallowedApplication(packageName)
                    .setMtu(1350)

                val excludedApps = VyomVpnManager.getExcludedApps(this)
                for (pkg in excludedApps) {
                    try {
                        if (pkg != packageName) {
                            builder.addDisallowedApplication(pkg)
                        }
                    } catch (e: Exception) {
                        VyomLogger.e(this, "Failed to exclude $pkg", e)
                    }
                }

                if (VyomVpnManager.isKillSwitchEnabled(this)) {
                    builder.setBlocking(true)
                }

                if (generation != session) return@thread
                tunInterface = builder.establish()
                val fd = tunInterface?.fd ?: throw IllegalStateException("TUN failed")
                VyomLogger.i(this, "TUN OK FD=$fd")

                val tunFile = File(filesDir, "tun.yaml")
                tunFile.writeText(LocalSocksAuth.tunYaml(socksAuth))
                tunFile.setReadable(false, false)
                tunFile.setReadable(true, true)

                TProxyStartService(tunFile.absolutePath, fd)

                startStatsTicker()
                startupStatus(session, VyomState.CONNECTED)
                VyomLogger.i(this, "=== VPN CONNECTED (Hysteria2) ===")

            } catch (e: Throwable) {
                VyomLogger.e(this, "VPN START FAILED (Hysteria2)", e)
                runCatching { HysteriaEngine.stop() }
                startupStatus(session, VyomState.ERROR)
            }
        }
    }

    /**
     * Starts VPN with Xray engine (VLESS, VMess, NaiveProxy).
     * Original implementation, unchanged.
     */
    private fun startXrayVpn(xrayConfig: String) {
        val assetPath = filesDir.absolutePath
        val sessionName = VyomVpnManager.getCustomName(this) ?: "Vyom VPN"
        VyomLogger.i(this, "=== START VPN ===")

        val session = generation
        thread(name = "VyomStartup") {
            try {
                NativeEngine.stopXray()
                HysteriaEngine.stop()
                MieruEngine.stop()
                LocalSocksAuth.clear(this)
                TProxyStopService()
                closeTun()
                Thread.sleep(500)

                NativeEngine.initNative(this)
                val socksAuth = LocalSocksAuth.generate()
                LocalSocksAuth.save(this, socksAuth)
                val resolvedXrayConfig = LocalSocksAuth.applyToXrayConfig(
                    applyGeoRouting(resolveXrayConfigDoh(xrayConfig)),
                    socksAuth
                )

                val result = NativeEngine.startXray(resolvedXrayConfig, assetPath)
                VyomLogger.i(this, "Xray started: $result")

                if (!waitForSocks5(20808, 5000)) {
                    VyomLogger.e(this, "SOCKS5 proxy not available after 5s, aborting")
                    NativeEngine.stopXray()
                    startupStatus(session, VyomState.ERROR)
                    return@thread
                }

                val builder = Builder()
                    .setSession(sessionName)
                    .addAddress("26.26.26.1", 24)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("8.8.8.8")
                    .addDisallowedApplication(packageName)
                    .setMtu(1350)

                val excludedApps = VyomVpnManager.getExcludedApps(this)
                for (pkg in excludedApps) {
                    try {
                        if (pkg != packageName) {
                            builder.addDisallowedApplication(pkg)
                            VyomLogger.i(this, "SplitTunnel EXCLUDE: $pkg")
                        }
                    } catch (e: Exception) {
                        VyomLogger.e(this, "Failed to exclude $pkg", e)
                    }
                }

                if (VyomVpnManager.isKillSwitchEnabled(this)) {
                    builder.setBlocking(true)
                }

                if (generation != session) return@thread
                tunInterface = builder.establish()
                val fd = tunInterface?.fd ?: throw IllegalStateException("TUN failed")
                VyomLogger.i(this, "TUN OK FD=$fd")

                val tunFile = File(filesDir, "tun.yaml")
                tunFile.writeText(LocalSocksAuth.tunYaml(socksAuth))
                tunFile.setReadable(false, false)
                tunFile.setReadable(true, true)

                TProxyStartService(tunFile.absolutePath, fd)

                startStatsTicker()
                startupStatus(session, VyomState.CONNECTED)
                VyomLogger.i(this, "=== VPN CONNECTED ===")

            } catch (e: Throwable) {
                VyomLogger.e(this, "VPN START FAILED", e)
                startupStatus(session, VyomState.ERROR)
            }
        }
    }

    /**
     * Releases the previous TUN descriptor. Without this a restart leaves the old
     * interface behind (visible as a second, dead tunN device) and leaks its fd.
     */
    private fun closeTun() {
        runCatching { tunInterface?.close() }
        tunInterface = null
    }

    private fun waitForSocks5(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                val socket = java.net.Socket()
                socket.connect(java.net.InetSocketAddress("127.0.0.1", port), 500)
                socket.close()
                VyomLogger.i(this, "SOCKS5 on port $port is ready")
                return true
            } catch (_: Exception) {
                Thread.sleep(200)
            }
        }
        return false
    }

    private fun stopVpn() {
        resetSelection()
        notifyStatus(VyomState.STOPPING)

        thread(start = true, name = "VyomShutdownThread") {
            try {
                stopStatsTicker()
                closeTun()

                this@VyomVpnService.TProxyStopService()
                NativeEngine.stopXray()
                HysteriaEngine.stop()
                MieruEngine.stop()
                LocalSocksAuth.clear(this)

                notifyStatus(VyomState.DISCONNECTED)
                stopSelf()
            } catch (e: Throwable) {
                VyomLogger.e(this, "Vpn stop crash", e)
                notifyStatus(VyomState.DISCONNECTED)
                runCatching { stopSelf() }
            }
        }
    }

    private fun startStatsTicker() {
        statsTimer?.cancel()
        statsTimer = Timer()
        statsTimer?.scheduleAtFixedRate(object : TimerTask() {
            // An exception thrown inside a TimerTask kills the timer thread and the
            // process with it, so the native stats call is guarded.
            override fun run() {
                try {
                    val stats = this@VyomVpnService.TProxyGetStats()
                    if (stats.size >= 4) {
                        val currentUp = stats[1]
                        val currentDown = stats[3]

                        val speedUp = if (lastUp > 0) currentUp - lastUp else 0
                        val speedDown = if (lastDown > 0) currentDown - lastDown else 0

                        lastUp = currentUp
                        lastDown = currentDown

                        notifyTraffic(speedUp, speedDown)
                    }
                } catch (e: Throwable) {
                    VyomLogger.e(this@VyomVpnService, "Traffic stats tick failed", e)
                }
            }
        }, 0L, 1000L)
    }

    private fun stopStatsTicker() {
        statsTimer?.cancel()
        statsTimer = null
        lastUp = 0
        lastDown = 0
    }

    private fun setupForegroundService(intent: Intent?) {
        val customName = VyomVpnManager.getCustomName(this)
        val customIcon = VyomVpnManager.getCustomIcon(this)
        val appLabel = applicationInfo.loadLabel(packageManager).toString()
        val title = customName ?: appLabel
        val content = intent?.getStringExtra(NOTIF_CONTENT) ?: "VPN is active"
        val iconRes = if (customIcon != 0) customIcon else applicationInfo.icon
        val channelName = intent?.getStringExtra(NOTIF_CHANNEL) ?: "VPN Service"

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val pendingIntent = PendingIntent.getActivity(this, 0, launchIntent, PendingIntent.FLAG_IMMUTABLE)

        createNotificationChannel(channelName)

        val notificationBuilder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = notificationBuilder
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(iconRes)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel(channelName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(NOTIFICATION_CHANNEL_ID, channelName, NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    override fun onCreate() {
        super.onCreate()
        NativeEngine.vpnService = this
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(request, networkCallback)
        } catch (e: Throwable) {
            VyomLogger.e(this, "Failed to watch network changes", e)
        }
    }

    override fun onDestroy() {
        resetSelection()
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun protect(fd: Int): Boolean {
        return super.protect(fd)
    }

    private fun notifyStatus(state: VyomState) {
        val intent = Intent(VyomVpnManager.ACTION_VPN_STATE).setPackage(packageName)
        activeLink?.let { link ->
            if (state == VyomState.ERROR && tryReserve()) return
            if (state == VyomState.CONNECTED) startMonitor(link)
            intent.putExtra("smartId", ConnectionQuality.id(link))
        }
        intent.putExtra("STATE", state.name)
        sendBroadcast(intent, "$packageName.permission.INTERNAL_VPN_EVENTS")
    }

    private fun notifyTraffic(up: Long, down: Long) {
        val intent = Intent(VyomVpnManager.ACTION_VPN_TRAFFIC).setPackage(packageName)
        intent.putExtra("UP", up)
        intent.putExtra("DOWN", down)
        sendBroadcast(intent, "$packageName.permission.INTERNAL_VPN_EVENTS")
    }

    private fun resolveDoh(hostname: String): String {
        val trimmed = hostname.trim()
        if (trimmed.isEmpty() || trimmed.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) || trimmed.contains(":")) {
            return trimmed
        }
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=${java.net.URLEncoder.encode(trimmed, "UTF-8")}&type=A",
            "https://8.8.8.8/resolve?name=${java.net.URLEncoder.encode(trimmed, "UTF-8")}&type=A"
        )
        for (endpoint in endpoints) {
            try {
                val conn = (java.net.URL(endpoint).openConnection(java.net.Proxy.NO_PROXY) as javax.net.ssl.HttpsURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/dns-json")
                    connectTimeout = 4000
                    readTimeout = 4000
                }
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = org.json.JSONObject(body)
                    val answers = json.optJSONArray("Answer")
                    if (answers != null) {
                        for (i in 0 until answers.length()) {
                            val ans = answers.getJSONObject(i)
                            if (ans.optInt("type") == 1) {
                                val ip = ans.optString("data").trim()
                                if (ip.isNotEmpty()) {
                                    VyomLogger.i(this, "[DoH] $trimmed -> $ip")
                                    return ip
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return trimmed
    }

    /**
     * Applies the user's geo rules to the config before the engine starts.
     * Only Xray-based protocols pass through here: Hysteria2 and Mieru run as
     * separate engines with no routing table of their own.
     */
    private fun applyGeoRouting(config: String): String = try {
        val rules = VyomVpnManager.getGeoRoutingRules(this)
        if (rules.isBlank()) {
            config
        } else {
            // geoip.dat / geosite.dat normally land in filesDir when the app starts,
            // but a boot-time start can reach the service first.
            io.github.vyomtunnel.sdk.utils.AssetUtils.copyAssets(this)
            val applied = io.github.vyomtunnel.sdk.utils.GeoRouting.applyToXrayConfig(config, rules)
            VyomLogger.i(this, "Geo routing applied: ${rules.lines().count { it.isNotBlank() }} rule(s)")
            applied
        }
    } catch (e: Throwable) {
        VyomLogger.e(this, "Failed to apply geo routing, falling back to the plain config", e)
        config
    }

    private fun resolveXrayConfigDoh(config: String): String {
        return try {
            val obj = org.json.JSONObject(config)
            val outbounds = obj.optJSONArray("outbounds") ?: return config
            if (outbounds.length() > 0) {
                val settings = outbounds.getJSONObject(0).optJSONObject("settings")
                val vnext = settings?.optJSONArray("vnext")
                if (vnext != null && vnext.length() > 0) {
                    val vnextObj = vnext.getJSONObject(0)
                    val host = vnextObj.optString("address")
                    if (host.isNotEmpty()) {
                        vnextObj.put("address", resolveDoh(host))
                    }
                }
                val servers = settings?.optJSONArray("servers")
                if (servers != null && servers.length() > 0) {
                    val srvObj = servers.getJSONObject(0)
                    val host = srvObj.optString("address")
                    if (host.isNotEmpty()) {
                        srvObj.put("address", resolveDoh(host))
                    }
                }
            }
            obj.toString()
        } catch (_: Exception) {
            config
        }
    }

    private fun extractServerIp(config: String): String? {
        return try {
            val obj = org.json.JSONObject(config)

            // Mieru config
            if (obj.optString("_protocol") == LinkParser.PROTOCOL_MIERU) {
                return obj.optString("server_host").takeIf { it.isNotEmpty() }
            }

            // Hysteria2 config
            if (obj.optString("_protocol") == LinkParser.PROTOCOL_HYSTERIA2) {
                return obj.optString("server_host").takeIf { it.isNotEmpty() }
            }

            // Xray config
            val outbounds = obj.getJSONArray("outbounds")

            for (i in 0 until outbounds.length()) {
                val outbound = outbounds.getJSONObject(i)
                val settings = outbound.optJSONObject("settings") ?: continue

                // Try vnext (VLESS/VMess)
                val vnext = settings.optJSONArray("vnext")
                if (vnext != null && vnext.length() > 0) {
                    return vnext.getJSONObject(0).getString("address")
                }

                // Try servers (HTTP/Naive)
                val servers = settings.optJSONArray("servers")
                if (servers != null && servers.length() > 0) {
                    return servers.getJSONObject(0).getString("address")
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }
}
