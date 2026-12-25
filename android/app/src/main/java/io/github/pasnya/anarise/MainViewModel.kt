package io.github.pasnya.anarise

import android.app.Application
import io.github.pasnya.anarise.data.SettingsProfile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.vyomtunnel.sdk.VyomVpnManager
import io.github.vyomtunnel.sdk.ConnectionQuality
import io.github.vyomtunnel.sdk.utils.GeoRouting
import io.github.vyomtunnel.sdk.VyomState
import io.github.vyomtunnel.sdk.models.VyomIpInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import io.github.pasnya.anarise.data.ConfigHistoryManager
import io.github.pasnya.anarise.data.SecurePreferences
import io.github.pasnya.anarise.data.ExternalSources
import io.github.pasnya.anarise.data.mergeSubscription
import io.github.vyomtunnel.sdk.models.TrafficProbeResult
import io.github.vyomtunnel.sdk.models.TrafficProbeStatus
import kotlinx.coroutines.sync.withLock
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateOffer(val version: String, val releaseUrl: String)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private val LINE_SEPARATOR = 10.toChar().toString()
        const val MAX_SUBSCRIPTION_BYTES = 1 * 1024 * 1024
        const val EXTERNAL_CONFIG_BATCH_SIZE = 200
        const val EXTERNAL_TRAFFIC_BATCH_SIZE = 20

        internal fun normalizeVersionTag(rawTag: String?): String {
            if (rawTag.isNullOrBlank()) return ""
            var clean = rawTag.trim()
            while (clean.startsWith("v", ignoreCase = true)) {
                clean = clean.substring(1).trim()
            }
            val suffixIdx = clean.indexOfAny(charArrayOf('-', '+'))
            if (suffixIdx >= 0) {
                clean = clean.substring(0, suffixIdx).trim()
            }
            return clean
        }

        internal fun parseVersionParts(rawTag: String?): List<Int>? {
            val clean = normalizeVersionTag(rawTag)
            if (clean.isEmpty()) return null
            val parts = clean.split('.').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            val nums = mutableListOf<Int>()
            for (part in parts) {
                val n = part.toIntOrNull() ?: return null
                if (n < 0) return null
                nums.add(n)
            }
            while (nums.size < 3) {
                nums.add(0)
            }
            return nums
        }

        internal fun isNewerVersion(candidateTag: String?, currentVersion: String?): Boolean {
            val cand = parseVersionParts(candidateTag) ?: return false
            val curr = parseVersionParts(currentVersion) ?: return false
            val len = maxOf(cand.size, curr.size)
            for (i in 0 until len) {
                val c = cand.getOrElse(i) { 0 }
                val r = curr.getOrElse(i) { 0 }
                if (c != r) return c > r
            }
            return false
        }
    }

    private val updatePrefs by lazy {
        getApplication<Application>().getSharedPreferences("anarise_update_prefs", android.content.Context.MODE_PRIVATE)
    }

    private val _vpnState = MutableStateFlow(VyomState.DISCONNECTED)
    val vpnState: StateFlow<VyomState> = _vpnState.asStateFlow()

    private val _totalUploadBytes = MutableStateFlow(0L)
    val totalUploadBytes: StateFlow<Long> = _totalUploadBytes.asStateFlow()

    private val _totalDownloadBytes = MutableStateFlow(0L)
    val totalDownloadBytes: StateFlow<Long> = _totalDownloadBytes.asStateFlow()

    private val _connectionDuration = MutableStateFlow(0L)
    val connectionDuration: StateFlow<Long> = _connectionDuration.asStateFlow()

    private val _exitIpInfo = MutableStateFlow<VyomIpInfo?>(null)
    val exitIpInfo: StateFlow<VyomIpInfo?> = _exitIpInfo.asStateFlow()

    private val _pingResults = MutableStateFlow<Map<String, Long>>(emptyMap())
    val pingResults: StateFlow<Map<String, Long>> = _pingResults.asStateFlow()

    private val _pingLoading = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val pingLoading: StateFlow<Map<String, Boolean>> = _pingLoading.asStateFlow()

    data class Subscription(val id: String, val url: String, val updated: Long, val enabled: Boolean,
        val links: List<String>, val failed: Boolean = false)
    private val _subscriptions = MutableStateFlow<List<Subscription>>(emptyList())
    val subscriptions = _subscriptions.asStateFlow()
    private var ownedLinks = emptySet<String>()
    private var subscriptionsReady = false
    private val _speedLink = MutableStateFlow<String?>(null)
    val speedLink = _speedLink.asStateFlow()
    private val _speeds = MutableStateFlow<Map<String, Double>>(emptyMap())
    val speeds = _speeds.asStateFlow()
    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _uploadSpeed = MutableStateFlow(0L)
    val uploadSpeed: StateFlow<Long> = _uploadSpeed.asStateFlow()

    private val _downloadSpeed = MutableStateFlow(0L)
    val downloadSpeed: StateFlow<Long> = _downloadSpeed.asStateFlow()

    private val _vlessLink = MutableStateFlow("")
    val vlessLink: StateFlow<String> = _vlessLink.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    // Configuration History State
    private val _favorites = MutableStateFlow<Set<String>>(emptySet())
    val favorites = _favorites.asStateFlow()
    private val _ratings = MutableStateFlow<Map<String, ConnectionQuality.Sample>>(emptyMap())
    val ratings = _ratings.asStateFlow()

    private val _configHistory = MutableStateFlow<List<String>>(emptyList())
    val configHistory: StateFlow<List<String>> = _configHistory.asStateFlow()

    // Advanced Settings State
    private val _killSwitchEnabled = MutableStateFlow(false)
    val killSwitchEnabled: StateFlow<Boolean> = _killSwitchEnabled.asStateFlow()

    private val _autoStartEnabled = MutableStateFlow(false)
    val autoStartEnabled: StateFlow<Boolean> = _autoStartEnabled.asStateFlow()

    private val _autoReconnectEnabled = MutableStateFlow(false)
    val autoReconnectEnabled: StateFlow<Boolean> = _autoReconnectEnabled.asStateFlow()

    private val appearance = application.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE)
    init { english.value = appearance.getBoolean("english", false) }

    fun setEnglish(enabled: Boolean) {
        appearance.edit().putBoolean("english", enabled).apply()
        english.value = enabled
    }

    private val _theme = MutableStateFlow(appearance.getString("theme", "light")
        ?.takeIf { it in SettingsProfile.themes } ?: "light")
    val theme = _theme.asStateFlow()
    private val _preview = MutableStateFlow<SettingsProfile?>(null)
    val preview = _preview.asStateFlow()

    fun setTheme(value: String) {
        require(value in SettingsProfile.themes)
        appearance.edit().putString("theme", value).apply()
        _theme.value = value
    }

    fun exportSettings(uri: android.net.Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val profile = SettingsProfile(theme.value, killSwitchEnabled.value, autoStartEnabled.value,
                    autoReconnectEnabled.value, geoRoutingRules.value, VyomVpnManager.getExcludedApps(app).toSet())
                withContext(Dispatchers.IO) {
                    val bytes = profile.encode().toByteArray()
                    require(bytes.size <= SettingsProfile.MAX_BYTES)
                    requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }
                notice(tr("Настройки экспортированы", "Settings exported"))
            } catch (_: Exception) { notice(tr("Не удалось сохранить настройки", "Could not save settings")) }
        }
    }

    fun importSettings(uri: android.net.Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                _preview.value = withContext(Dispatchers.IO) {
                    requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                        val bytes = ByteArray(SettingsProfile.MAX_BYTES + 1)
                        var size = 0
                        while (size < bytes.size) {
                            val n = input.read(bytes, size, bytes.size - size)
                            if (n <= 0) break
                            size += n
                        }
                        require(size <= SettingsProfile.MAX_BYTES)
                        SettingsProfile.decode(String(bytes, 0, size, Charsets.UTF_8))
                    }
                }
            } catch (_: Exception) { notice(tr("Не удалось прочитать профиль. Проверьте формат и версию файла.", "Could not read the profile. Check the file format and version.")) }
        }
    }

    fun finishImport(apply: Boolean) {
        val p = _preview.value ?: return
        _preview.value = null
        if (!apply) return
        if (selection?.isActive == true || speedLink.value != null ||
            _vpnState.value !in listOf(VyomState.DISCONNECTED, VyomState.IDLE, VyomState.ERROR)) {
            notice(tr("Перед импортом отключите VPN и дождитесь завершения проверок", "Disconnect the VPN and wait for checks to finish before importing"))
            return
        }
        if (saveGeoRoutingRules(p.geoRoutingRules) != null) {
            notice(tr("Не удалось сохранить правила", "Could not save rules"))
            return
        }
        toggleKillSwitch(p.killSwitch)
        toggleAutoStart(p.autostart)
        toggleAutoReconnect(p.autoreconnect)
        p.excludedApps?.let { VyomVpnManager.replaceExcludedApps(getApplication(), it) }
        setTheme(p.theme)
        notice(tr("Настройки применены", "Settings applied"))
    }

    private val _geoRoutingRules = MutableStateFlow("")
    val geoRoutingRules: StateFlow<String> = _geoRoutingRules.asStateFlow()

    private val listener = object : VyomVpnManager.VyomListener {
        override fun onSmartServer(id: String) {
            _configHistory.value.firstOrNull { ConnectionQuality.id(it) == id }?.let { _vlessLink.value = it }
        }

        override fun onStateChanged(state: VyomState) {
            _vpnState.value = state
            if (state == VyomState.CONNECTED) {
                _totalUploadBytes.value = 0L
                _totalDownloadBytes.value = 0L
                startTimer()
                fetchExitIp()
            } else if (state == VyomState.DISCONNECTED || state == VyomState.ERROR || state == VyomState.IDLE) {
                stopTimer()
                _exitIpInfo.value = null
            }
        }

        override fun onTrafficUpdate(up: Long, down: Long) {
            _uploadSpeed.value = up
            _downloadSpeed.value = down
            if (_vpnState.value == VyomState.CONNECTED) {
                _totalUploadBytes.value += up
                _totalDownloadBytes.value += down
            }
        }

        override fun onLogReceived(message: String) {
            _logs.update { current ->
                val updated = current + message
                if (updated.size > 500) updated.drop(1) else updated
            }
        }
    }

    init {
        // The ViewModel is built while the first frame is composed: a failure in any
        // of this (native engine, keystore, preferences) must degrade, not crash.
        try {
            VyomVpnManager.initialize(application)
            VyomVpnManager.registerListener(application, listener)

            // Load initial state
            _killSwitchEnabled.value = VyomVpnManager.isKillSwitchEnabled(application)
            _autoStartEnabled.value = VyomVpnManager.isAutoStartEnabled(application)
            _autoReconnectEnabled.value = VyomVpnManager.isAutoReconnectEnabled(application)
            _geoRoutingRules.value = VyomVpnManager.getGeoRoutingRules(application)
            loadHistory()
            val saved = org.json.JSONArray(SecurePreferences.getString(application, "favorites") ?: "[]")
            _favorites.value = (0 until saved.length()).map { saved.getString(it) }.toSet()

            // Populate Vless link from latest history item if available
            val history = ConfigHistoryManager.getHistory(application)
            if (history.isNotEmpty()) {
                _vlessLink.value = history.first()
            }

            // Sync initial state if already connected. The service runs in its own
            // process, so a UI process that started mid-session has no state of its
            // own; fall back to what the system reports about the VPN transport.
            val currentState = if (VyomVpnManager.currentState == VyomState.CONNECTED ||
                (VyomVpnManager.wasVpnRunning(application) && VyomVpnManager.isTunnelActive(application))
            ) VyomState.CONNECTED else VyomVpnManager.currentState
            _vpnState.value = currentState
            if (currentState == VyomState.CONNECTED) {
                startTimer()
                fetchExitIp()
            }
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Startup failed", e)
            _logs.update { it + "Ошибка инициализации: ${e.message ?: e.javaClass.simpleName}" }
        }
    }

    init {
        viewModelScope.launch {
            try {
                val data = SecurePreferences.getString(getApplication(), "subscriptions")
                if (data != null) {
                    val json = org.json.JSONObject(data)
                    fun strings(a: org.json.JSONArray) = List(a.length()) { a.getString(it) }
                    ownedLinks = strings(json.getJSONArray("owned")).toSet()
                    val feeds = json.getJSONArray("feeds")
                    _subscriptions.value = List(feeds.length()) { i ->
                        val f = feeds.getJSONObject(i)
                        Subscription(f.getString("id"), f.getString("url"), f.getLong("updated"),
                            f.getBoolean("enabled"), strings(f.getJSONArray("links")), f.optBoolean("failed"))
                    }
                }
                subscriptionsReady = true
            } catch (_: Exception) {
                _logs.update { it + tr("Не удалось прочитать подписки", "Could not read subscriptions") }
                return@launch
            }
            while (isActive) {
                for (feed in _subscriptions.value) {
                    if (!_isImporting.value && feed.enabled && System.currentTimeMillis() - feed.updated >= 21_600_000 &&
                        feed in _subscriptions.value) refreshFeed(feed, false)
                }
                delay(900_000)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        VyomVpnManager.unregisterListener(getApplication(), listener)
        stopTimer()
    }

    fun updateVlessLink(link: String) {
        _vlessLink.value = link
    }

    fun loadHistory() {
        _configHistory.value = ConfigHistoryManager.getHistory(getApplication())
    }

    fun selectConfig(link: String) {
        _vlessLink.value = link
    }

    fun toggleFavorite(link: String) {
        val current = _favorites.value
        val next = if (link in current) current - link else current + link
        try {
            SecurePreferences.putEncrypted(getApplication(), "favorites", org.json.JSONArray(next.toList()).toString())
            _favorites.value = next
        } catch (e: Exception) {
            android.widget.Toast.makeText(getApplication(), tr("Не удалось сохранить избранное", "Could not save favorites"), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    suspend fun refreshRatings(links: Collection<String>) {
        val values = withContext(Dispatchers.IO) { links.associateWith { quality.read(it) } }
        _ratings.update { it + values }
    }

    private val cleanup = io.github.pasnya.anarise.data.HistoryCleanup()

    fun cleanupCandidates(duplicates: Boolean) = cleanup.candidates(
        _configHistory.value, _vlessLink.value, _favorites.value, duplicates)

    fun confirmCleanup(duplicates: Boolean, links: List<String>) {
        if (selection?.isActive == true || speedLink.value != null || _externalLoading.value || _pingLoading.value.values.any { it } ||
            _vpnState.value !in listOf(VyomState.DISCONNECTED, VyomState.IDLE, VyomState.ERROR))
            return notice(tr("Отключите VPN и дождитесь завершения проверок", "Disconnect the VPN and wait for checks to finish"))
        if (links.isEmpty() || links != cleanupCandidates(duplicates))
            return notice(tr("Список изменился. Повторите проверку.", "The list changed. Run the check again."))
        val next = _configHistory.value.toMutableList()
        links.forEach { next.remove(it) }
        try {
            ConfigHistoryManager.replaceSubscriptionHistory(getApplication(), next)
        } catch (_: Exception) {
            return notice(tr("Не удалось сохранить список. Проверьте свободное место.", "Could not save the list. Check available storage."))
        }
        _configHistory.value = next
        for (link in links.toSet() - next.toSet()) {
            runCatching { quality.forget(link) }
            cleanup.checked(link, TrafficProbeStatus.VERIFIED)
            pingChecked.remove(link)
            _ratings.update { it - link }
            _pingResults.update { it - link }
            _verificationStatuses.update { it - link }
            _speeds.update { it - link }
        }
        notice(tr("Список обновлён", "List updated"))
    }

    fun deleteConfigFromHistory(link: String) {
        if (link in _favorites.value) toggleFavorite(link)
        _ratings.update { it - link }
        runCatching { quality.forget(link) }
        ConfigHistoryManager.deleteFromHistory(getApplication(), link)
        loadHistory()
    }

    fun toggleKillSwitch(enabled: Boolean) {
        VyomVpnManager.setKillSwitch(getApplication(), enabled)
        _killSwitchEnabled.value = enabled
    }

    fun toggleAutoStart(enabled: Boolean) {
        VyomVpnManager.setAutoStartEnabled(getApplication(), enabled)
        _autoStartEnabled.value = enabled
    }

    /** @return null when the rules were saved, otherwise the reason they were not. */
    fun saveGeoRoutingRules(rules: String): String? = try {
        GeoRouting.parse(rules)
        val normalized = rules.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(LINE_SEPARATOR)
        VyomVpnManager.setGeoRoutingRules(getApplication(), normalized)
        _geoRoutingRules.value = normalized
        null
    } catch (e: Throwable) {
        tr("Проверьте категорию и маршрут. Удалите повторяющиеся правила.", "Check the category and route. Remove any duplicate rules.")
    }

    fun toggleAutoReconnect(enabled: Boolean) {
        VyomVpnManager.setAutoReconnectEnabled(getApplication(), enabled)
        _autoReconnectEnabled.value = enabled
    }

    private var selection: Job? = null
    private val quality = ConnectionQuality(application)
    private val _smartProgress = MutableStateFlow("")
    val smartProgress = _smartProgress.asStateFlow()

    fun smartConnect(activity: android.app.Activity) {
        if (_speedLink.value != null) return notice(tr("Дождитесь завершения замера", "Wait for the speed test to finish"))
        if (selection?.isActive == true || _vpnState.value !in
            listOf(VyomState.DISCONNECTED, VyomState.IDLE, VyomState.ERROR)) return
        val history = _configHistory.value.distinct()
        if (history.isEmpty()) {
            android.widget.Toast.makeText(activity, tr("Добавьте серверы в историю для автовыбора", "Add servers to history to use Auto"), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        cancelExternalScan()
        selection = viewModelScope.launch {
            try {
                _smartProgress.value = tr("Подбор серверов…", "Selecting servers…")
                val penalties = withContext(Dispatchers.IO) { history.associateWith { quality.read(it).penalty } }
                val links = history.sortedBy { penalties[it] }.take(9)
                val checked = mutableListOf<Pair<String, TrafficProbeResult>>()
                var count = 0
                for (batch in links.chunked(3)) {
                    val results = batch.map { link ->
                        _smartProgress.value = tr("Проверка сервера ", "Checking server ") + (++count) + tr(" из ", " of ") + links.size
                        val result = probeTraffic(link)
                        cleanup.checked(link, result.status)
                        pingChecked[link] = System.currentTimeMillis()
                        _pingResults.update { it + (link to result.latency) }
                        _verificationStatuses.update { it + (link to result.label) }
                        link to result
                    }
                    ensureActive()
                    checked.addAll(results)
                    withContext(Dispatchers.IO) {
                        for ((link, result) in results) {
                            if (link !in _configHistory.value) continue
                            quality.allow(link)
                            if (result.isUsable || result.status in listOf(TrafficProbeStatus.NETWORK_ERROR,
                                TrafficProbeStatus.TIMEOUT, TrafficProbeStatus.UNEXPECTED_RESPONSE))
                                quality.record(link, result.isUsable)
                        }
                    }
                    refreshRatings(batch)
                    if (checked.count { it.second.isUsable } >= 2) break
                }
                if (activity.isFinishing || activity.isDestroyed || _vpnState.value !in
                    listOf(VyomState.DISCONNECTED, VyomState.IDLE, VyomState.ERROR)) {
                    return@launch
                }
                val ranked = TrafficProbeResult.rankUsable(checked, penalties).filter { it in _configHistory.value }
                if (ranked.isEmpty()) {
                    _vpnState.value = VyomState.ERROR
                    android.widget.Toast.makeText(activity, tr("Нет доступных серверов в проверенной группе", "No available servers in the tested group"), android.widget.Toast.LENGTH_LONG).show()
                } else {
                    _vlessLink.value = ranked.first()
                    VyomVpnManager.connectWithPermission(activity, _vlessLink.value, ranked)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _vpnState.value = VyomState.ERROR
                _logs.update { it + tr("Ошибка автовыбора сервера", "Auto selection failed") }
            } finally {
                _smartProgress.value = ""
            }
        }
    }

    fun connect(activity: android.app.Activity) {
        if (_speedLink.value != null) return notice(tr("Дождитесь завершения замера", "Wait for the speed test to finish"))
        if (selection?.isActive == true) {
            selection?.cancel()
            return
        }
        val link = _vlessLink.value
        if (link.isBlank()) return notice(tr("Сначала выберите сервер", "Select a server first"))
        // Called straight from a click handler: nothing below may reach the main thread
        // as an uncaught throwable.
        try {
            VyomVpnManager.connectWithPermission(activity, link)
            ConfigHistoryManager.saveConfigToHistory(activity, link)
            loadHistory()
        } catch (e: Throwable) {
            _logs.update { (it + "Ошибка подключения: ${e.message ?: e.javaClass.simpleName}").takeLast(500) }
            android.widget.Toast.makeText(activity, tr("Проверьте интернет или смените сервер", "Check your internet or switch servers"), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun disconnect() {
        if (selection?.isActive == true) {
            selection?.cancel()
            _smartProgress.value = tr("Остановка проверки…", "Stopping checks…")
            return
        }
        VyomVpnManager.stop(getApplication())
    }

    private var timerJob: kotlinx.coroutines.Job? = null

    private fun startTimer() {
        timerJob?.cancel()
        _connectionDuration.value = 0L
        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                _connectionDuration.value += 1L
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    fun fetchExitIp() {
        _exitIpInfo.value = null
        VyomVpnManager.fetchIpInfo(getApplication()) { info ->
            _exitIpInfo.value = info
        }
    }

    fun checkAllPings(list: Collection<String> = _configHistory.value) {
        viewModelScope.launch {
            list.forEach { link ->
                launch {
                    checkServerPing(link)
                }
            }
        }
    }

    private val probeMutex = kotlinx.coroutines.sync.Mutex()
    private val _verificationStatuses = MutableStateFlow<Map<String, String>>(emptyMap())
    val verificationStatuses = _verificationStatuses.asStateFlow()
    private var externalCheckedAt = 0L
    private var externalAttemptAt = 0L
    fun shouldRefreshExternal() = !_externalLoading.value && _vpnState.value != VyomState.CONNECTED && _vpnState.value != VyomState.CONNECTING &&
        System.currentTimeMillis() - maxOf(externalCheckedAt, externalAttemptAt) >= 15 * 60 * 1000
    private val pingChecked = mutableMapOf<String, Long>()

    fun expireExternalResults() {
        val stale = pingChecked.filterValues { System.currentTimeMillis() - it >= 15 * 60 * 1000 }.keys
        if (stale.isNotEmpty()) {
            pingChecked.keys.removeAll(stale)
            _pingResults.update { it - stale }
            _verificationStatuses.update { it + stale.associateWith { "Проверка устарела" } }
        }
        if (externalCheckedAt > 0 && System.currentTimeMillis() - externalCheckedAt >= 15 * 60 * 1000)
            _verificationStatuses.update { it + _externalConfigs.value.filterNot { config -> config.first in pingChecked }.associate { config -> config.first to "Проверка устарела" } }
    }

    private suspend fun probeTraffic(link: String): TrafficProbeResult = probeMutex.withLock {
        withContext(Dispatchers.IO) { VyomVpnManager.probeConfigTraffic(getApplication(), link) }
    }

    fun checkServerPing(link: String) {
        if (_pingLoading.value[link] == true) return
        _pingLoading.update { it + (link to true) }
        viewModelScope.launch {
            try {
                val result = probeTraffic(link)
                cleanup.checked(link, result.status)
                if (result.isUsable || result.status in listOf(TrafficProbeStatus.NETWORK_ERROR,
                    TrafficProbeStatus.TIMEOUT, TrafficProbeStatus.UNEXPECTED_RESPONSE)) {
                    withContext(Dispatchers.IO) { quality.record(link, result.isUsable) }
                    refreshRatings(listOf(link))
                }
                pingChecked[link] = System.currentTimeMillis()
                _pingResults.update { it + (link to result.latency) }
                _verificationStatuses.update { it + (link to result.label) }
            } finally { _pingLoading.update { it + (link to false) } }
        }
    }
    private fun parseHostPort(link: String): Pair<String, Int>? = try {
        val config = org.json.JSONObject(io.github.vyomtunnel.sdk.utils.LinkParser.parse(link))
        when (config.optString("_protocol")) {
            "__mieru__" -> Pair(config.getString("server_host"), config.getInt("server_port"))
            "__hysteria2__" -> {
                val uri = java.net.URI("udp://" + config.getString("server"))
                Pair(uri.host, uri.port)
            }
            else -> {
                val settings = config.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings")
                val server = (settings.optJSONArray("vnext") ?: settings.getJSONArray("servers")).getJSONObject(0)
                Pair(server.getString("address"), server.getInt("port"))
            }
        }
    } catch (_: Exception) { null }
    private fun notice(text: String) {
        android.widget.Toast.makeText(getApplication(), text, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun saveFeeds(feeds: List<Subscription>, owned: Set<String>) {
        check(subscriptionsReady)
        val array = org.json.JSONArray()
        feeds.forEach { f ->
            array.put(org.json.JSONObject().put("id", f.id).put("url", f.url).put("updated", f.updated)
                .put("enabled", f.enabled).put("failed", f.failed).put("links", org.json.JSONArray(f.links)))
        }
        val data = org.json.JSONObject().put("feeds", array).put("owned", org.json.JSONArray(owned.toList()))
        SecurePreferences.putEncrypted(getApplication(), "subscriptions", data.toString())
        ownedLinks = owned
        _subscriptions.value = feeds
    }

    fun editSubscription(feed: Subscription, remove: Boolean) {
        if (_isImporting.value) return
        val next = if (remove) _subscriptions.value - feed else
            _subscriptions.value.map { if (it.id == feed.id) it.copy(enabled = !it.enabled) else it }
        try { saveFeeds(next, ownedLinks.intersect(next.flatMap { it.links }.toSet())) }
        catch (_: Exception) { notice(tr("Ошибка сохранения подписок", "Could not save subscriptions")) }
    }

    fun importSubscription(address: String, enabled: Boolean, onComplete: () -> Unit = {}) {
        val url = address.trim()
        if (_isImporting.value) return
        if (!runCatching { val uri = java.net.URI(url); uri.scheme in listOf("https", "http") && uri.host != null }.getOrDefault(false)) {
            notice(tr("Введите HTTP или HTTPS адрес подписки", "Enter an HTTP or HTTPS subscription URL"))
            return
        }
        val feed = _subscriptions.value.find { it.url == url }?.copy(enabled = enabled)
            ?: Subscription(java.util.UUID.randomUUID().toString(), url, 0, enabled, emptyList())
        viewModelScope.launch { if (refreshFeed(feed, true)) onComplete() }
    }

    private suspend fun refreshFeed(feed: Subscription, manual: Boolean): Boolean {
        _isImporting.value = true
        try {
            val content = fetchSubscriptionContent(feed.url)
            val links = withContext(Dispatchers.Default) {
                ExternalSources.parse(content).distinct().filter { link ->
                    runCatching { io.github.vyomtunnel.sdk.utils.LinkParser.parse(link) }.isSuccess
                }
            }
            require(links.isNotEmpty())
            val previous = _subscriptions.value
            val oldOwned = ownedLinks
            val feeds = previous.filterNot { it.id == feed.id } + feed.copy(updated = System.currentTimeMillis(),
                failed = false, links = links)
            val all = feeds.flatMap { it.links }.toSet()
            val current = ConfigHistoryManager.getHistory(getApplication())
            val (next, owned, added) = mergeSubscription(current, ownedLinks, all, links)
            saveFeeds(feeds, owned)
            try {
                if (next != current) ConfigHistoryManager.replaceSubscriptionHistory(getApplication(), next)
            } catch (e: Exception) {
                saveFeeds(previous, oldOwned)
                throw e
            }
            _configHistory.value = next
            if (_vpnState.value in listOf(VyomState.IDLE, VyomState.ERROR, VyomState.DISCONNECTED) &&
                _vlessLink.value !in next) _vlessLink.value = next.firstOrNull().orEmpty()
            if (manual) notice(tr("Подписка обновлена. Добавлено серверов: $added", "Subscription updated. Servers added: $added"))
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            runCatching {
                saveFeeds(_subscriptions.value.map { if (it.id == feed.id) it.copy(failed = true) else it }, ownedLinks)
            }
            if (manual) notice(tr("Не удалось обновить подписку. Проверьте адрес и формат.", "Could not update the subscription. Check the URL and format."))
            return false
        } finally { _isImporting.value = false }
    }

    fun testSpeed(link: String) {
        if (_speedLink.value != null) return
        if (selection?.isActive == true || _vpnState.value !in listOf(VyomState.IDLE, VyomState.ERROR, VyomState.DISCONNECTED)) {
            notice(tr("Перед замером отключите VPN", "Disconnect the VPN before testing speed"))
            return
        }
        cancelExternalScan()
        _speedLink.value = link
        viewModelScope.launch {
            try {
                val result = probeMutex.withLock {
                    withContext(Dispatchers.IO) { VyomVpnManager.probeConfigTraffic(getApplication(), link, speed = true) }
                }
                val mbps = result.mbps
                if (mbps != null) {
                    cleanup.checked(link, TrafficProbeStatus.VERIFIED)
                    _speeds.update { it + (link to mbps) }
                    notice(tr("Загрузка: %.1f Мбит/с", "Download: %.1f Mbps").format(mbps))
                } else {
                    _speeds.update { it - link }
                    notice(probeHint(result.label))
                }
            } finally { _speedLink.value = null }
        }
    }

    private suspend fun fetchSubscriptionContent(url: String, maxBytes: Int = MAX_SUBSCRIPTION_BYTES): String = withContext(Dispatchers.IO) {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("User-Agent", "AnariseVPN/1.4.16")
            connection.connect()
            val started = android.os.SystemClock.elapsedRealtime()
            if (connection.contentLengthLong > maxBytes) {
                throw java.io.IOException(tr("Подписка превышает допустимый размер", "Subscription too large"))
            }
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    if (android.os.SystemClock.elapsedRealtime() - started > 20000) throw java.net.SocketTimeoutException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > maxBytes) {
                        throw java.io.IOException(tr("Подписка превышает допустимый размер", "Subscription too large"))
                    }
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }
        } finally {
            connection.disconnect()
        }
    }


    private var updateChecked = false

    fun checkForUpdates(currentVersion: String, onNewVersionAvailable: (AppUpdateOffer) -> Unit) {
        if (updateChecked) return
        updateChecked = true

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val url = java.net.URL("https://api.github.com/repos/pasnya/anarise-vpn/releases?per_page=10")
                val connection = url.openConnection() as java.net.HttpURLConnection
                connection.setRequestProperty("User-Agent", "VlessVPN-App")
                connection.connectTimeout = 5000
                connection.readTimeout = 5000

                if (connection.responseCode == 200) {
                    val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                    val releasesArray = org.json.JSONArray(responseText)
                    val dismissedVersion = updatePrefs.getString("dismissed_update_version", null)

                    var bestVersion = normalizeVersionTag(currentVersion)
                    var bestOffer: AppUpdateOffer? = null

                    for (i in 0 until releasesArray.length()) {
                        val rel = releasesArray.optJSONObject(i) ?: continue
                        if (rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) continue
                        val tag = normalizeVersionTag(rel.optString("tag_name", ""))
                        if (tag.isEmpty() || !isNewerVersion(tag, bestVersion)) continue
                        val assets = rel.optJSONArray("assets") ?: continue
                        // Only offer a release that actually carries an Android build.
                        var hasAndroidAsset = false
                        for (j in 0 until assets.length()) {
                            val asset = assets.optJSONObject(j) ?: continue
                            val assetName = asset.optString("name", "")
                            if (assetName.startsWith("AnariseVPN-Android-arm64-", ignoreCase = true) &&
                                assetName.endsWith(".apk", ignoreCase = true)
                            ) {
                                hasAndroidAsset = true
                                break
                            }
                        }
                        val releaseUrl = rel.optString("html_url", "")
                        if (hasAndroidAsset && releaseUrl.startsWith("https://github.com/")) {
                            bestVersion = tag
                            bestOffer = AppUpdateOffer(tag, releaseUrl)
                        }
                    }

                    val selectedOffer = bestOffer
                    if (selectedOffer != null && selectedOffer.version != dismissedVersion) {
                        withContext(Dispatchers.Main) {
                            onNewVersionAvailable(selectedOffer)
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun dismissUpdateVersion(version: String) {
        updatePrefs.edit().putString("dismissed_update_version", normalizeVersionTag(version)).apply()
    }

    private val _externalConfigs = MutableStateFlow<List<Pair<String, Long>>>(emptyList())
    val externalConfigs: StateFlow<List<Pair<String, Long>>> = _externalConfigs.asStateFlow()

    private val _externalLoading = MutableStateFlow(false)
    val externalLoading: StateFlow<Boolean> = _externalLoading.asStateFlow()

    private val _externalStatusText = MutableStateFlow("")
    val externalStatusText: StateFlow<String> = _externalStatusText.asStateFlow()

    private var externalScanJob: kotlinx.coroutines.Job? = null

    fun cancelExternalScan() {
        externalScanJob?.cancel()
        externalScanJob = null
        _externalLoading.value = false
        _externalStatusText.value = tr("Проверка остановлена пользователем.", "Check canceled.")
    }

    fun fetchAndCheckExternalConfigs(
        customUrl: String? = null,
        customContent: String? = null,
        customName: String? = null
    ) {
        if (_externalLoading.value) return
        if (_vpnState.value == VyomState.CONNECTED || _vpnState.value == VyomState.CONNECTING) {
            _externalStatusText.value = tr("Отключите VPN перед проверкой внешнего списка", "Disconnect the VPN before checking external servers")
            return
        }
        externalAttemptAt = System.currentTimeMillis()
        _externalLoading.value = true
        _externalConfigs.value = emptyList()
        _externalStatusText.value = when {
            !customUrl.isNullOrBlank() -> tr("Загрузка списка по ссылке...", "Loading list from URL...")
            customContent != null -> tr("Чтение списка из файла...", "Reading list from file...")
            else -> tr("Загрузка свежих списков GitHub...", "Loading fresh GitHub lists...")
        }
        externalScanJob = viewModelScope.launch {
            try {
                val loaded: Int
                val totalSources: Int
                val uniqueLinks: List<String>
                if (!customUrl.isNullOrBlank()) {
                    val trimmedUrl = customUrl.trim()
                    if (!trimmedUrl.startsWith("https://", ignoreCase = true) && !trimmedUrl.startsWith("http://", ignoreCase = true)) {
                        _externalStatusText.value = tr("Введите HTTP или HTTPS ссылку", "Enter an HTTP or HTTPS link")
                        return@launch
                    }
                    val content = withContext(Dispatchers.IO) { fetchSubscriptionContent(trimmedUrl, 4 * 1024 * 1024) }
                    val parsed = parseCustomExternalList(content)
                    uniqueLinks = parsed
                    loaded = if (parsed.isNotEmpty()) 1 else 0
                    totalSources = 1
                } else if (customContent != null) {
                    val parsed = parseCustomExternalList(customContent)
                    uniqueLinks = parsed
                    loaded = if (parsed.isNotEmpty()) 1 else 0
                    totalSources = 1
                    val label = customName?.takeIf { it.isNotBlank() } ?: tr("файл", "file")
                    if (parsed.isNotEmpty()) {
                        _logs.update { (it + "$label: ${parsed.size}").takeLast(500) }
                    }
                } else {
                    val sources = ExternalSources.load(getApplication())
                    val sourceLists = coroutineScope {
                        sources.map { source -> async(Dispatchers.IO) {
                            var links: List<String> = emptyList()
                            for (url in listOf(source.url, source.mirrorUrl)) {
                                try {
                                    links = ExternalSources.parse(fetchSubscriptionContent(url, 4 * 1024 * 1024))
                                    if (links.isEmpty()) throw java.io.IOException(tr("Нет поддерживаемых конфигураций", "No supported configurations"))
                                    _logs.update { (it + (tr("${source.name}: ${links.size} конфигураций", "${source.name}: ${links.size} configurations") + if (url == source.url) "" else tr(" (зеркало GitHub)", " (GitHub mirror)"))).takeLast(500) }
                                    break
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) {
                                    _logs.update { (it + ("${source.name}: ошибка загрузки (${e.javaClass.simpleName})" + if (url == source.url) "; проверяю зеркало" else "")).takeLast(500) }
                                }
                            }
                            links
                        } }.awaitAll()
                    }
                    loaded = sourceLists.count { it.isNotEmpty() }
                    totalSources = sources.size
                    uniqueLinks = ExternalSources.interleave(sourceLists)
                }
                if (uniqueLinks.isEmpty()) {
                    _externalStatusText.value = tr("Не удалось получить поддерживаемые конфигурации: источников с ошибками ${totalSources - loaded}/$totalSources. Подробности в логах.", "Could not load supported configurations. Check your internet and retry.")
                    _externalConfigs.value = emptyList()
                    return@launch
                }
                val completedCount = java.util.concurrent.atomic.AtomicInteger(0)
                var trafficChecks = 0
                val verified = mutableListOf<Pair<String, TrafficProbeResult>>()
                val failures = mutableMapOf<TrafficProbeStatus, Int>()
                val semaphore = kotlinx.coroutines.sync.Semaphore(30)
                for (batch in uniqueLinks.chunked(EXTERNAL_CONFIG_BATCH_SIZE)) {
                    _externalStatusText.value = tr("Проверка конфигураций (${completedCount.get()}/${uniqueLinks.size}); источников: $loaded/$totalSources...", "Checking configurations (${completedCount.get()}/${uniqueLinks.size}) · sources $loaded/$totalSources...")
                    val candidates = coroutineScope {
                        batch.map { link -> async(Dispatchers.IO) {
                            semaphore.acquire()
                            try {
                                // Only rank by TCP reachability. QUIC/UDP bypass
                                // the hint, and a failed TCP hint never discards a config.
                                val latency = if (link.startsWith("hysteria2://") || link.startsWith("hy2://")) 0L
                                    else {
                                        val hostPort = parseHostPort(link)
                                        if (hostPort == null) -1L else measureTcpLatency(hostPort.first, hostPort.second)
                                    }
                                val count = completedCount.incrementAndGet()
                                _externalStatusText.value = tr("Проверка конфигураций ($count/${uniqueLinks.size})...", "Checking configurations ($count/${uniqueLinks.size})...")
                                Pair(link, latency)
                            } finally { semaphore.release() }
                        } }.awaitAll()
                    }.sortedBy { if (it.second < 0) Long.MAX_VALUE else it.second }
                    for (trafficBatch in candidates.chunked(EXTERNAL_TRAFFIC_BATCH_SIZE)) {
                        for ((link, _) in trafficBatch) {
                            _externalStatusText.value = tr("Проверка HTTPS через VPN (проверено: $trafficChecks, найдено: ${verified.size})...", "Checking HTTPS via VPN (checked $trafficChecks, found ${verified.size})...")
                            val result = probeTraffic(link)
                            if (result.isUsable) cleanup.checked(link, result.status)
                            trafficChecks++
                            if (result.isUsable) {
                                _verificationStatuses.update { it + (link to result.label) }
                                verified.add(Pair(link, result))
                                _externalConfigs.value = verified.sortedBy { it.second.latency }.map { Pair(it.first, it.second.latency) }
                            } else failures[result.status] = (failures[result.status] ?: 0) + 1
                            if (result.status == TrafficProbeStatus.BUSY) throw IllegalStateException(tr("VPN активен или локальный порт занят", "VPN active or local port in use"))
                        }
                        if (verified.isNotEmpty()) break
                    }
                    if (verified.isNotEmpty()) break
                }
                externalCheckedAt = verified.minOfOrNull { it.second.verifiedAt } ?: System.currentTimeMillis()
                _externalConfigs.value = verified.sortedBy { it.second.latency }.map { Pair(it.first, it.second.latency) }
                val full = verified.count { it.second.status == TrafficProbeStatus.VERIFIED }
                val partial = verified.size - full
                val localErrors = failures.filterKeys { it == TrafficProbeStatus.MISSING_ENGINE || it == TrafficProbeStatus.ENGINE_START_FAILED }.values.sum()
                if (failures.isNotEmpty()) _logs.update { (it + (tr("Результаты проверки: ", "Check results: ") + failures.entries.joinToString { (status, count) -> "${TrafficProbeResult(status).label}: $count" })).takeLast(500) }
                val status = if (verified.isNotEmpty()) tr("Трафик подтверждён: $full, частичная доступность: $partial", "Verified $full, limited $partial")
                    else if (localErrors > 0) tr("Трафик не подтверждён; ошибок проверки: $localErrors. Подробности в логах.", "Could not verify traffic. Check your connection and retry.")
                    else tr("Рабочий HTTPS-трафик не подтверждён", "No verified HTTPS traffic")
                _externalStatusText.value = tr("$status (проверено: $trafficChecks/${uniqueLinks.size}; источников: $loaded/$totalSources)", "$status (checked $trafficChecks/${uniqueLinks.size} · sources $loaded/$totalSources)")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _externalStatusText.value = tr("Проверьте интернет и повторите проверку.", "Check your internet and retry.")
            } finally { _externalLoading.value = false }
        }
    }

    private fun parseCustomExternalList(content: String): List<String> {
        val links = ExternalSources.parse(content).toMutableList()
        if (links.isEmpty()) {
            val trimmed = content.trim()
            val decoded = runCatching {
                String(android.util.Base64.decode(trimmed, android.util.Base64.DEFAULT), Charsets.UTF_8)
            }.getOrDefault(trimmed)
            if (Regex("type:\\s*['\"]?mieru").containsMatchIn(decoded)) {
                links.add(decoded)
            }
        }
        return links.distinct()
    }

    private suspend fun measureTcpLatency(host: String, port: Int): Long = withContext(Dispatchers.IO) {
        val start = android.os.SystemClock.elapsedRealtime()
        try {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, port), 2500) }
            android.os.SystemClock.elapsedRealtime() - start
        } catch (_: Exception) { -1L }
    }
}

