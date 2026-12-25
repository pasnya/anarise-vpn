package io.github.pasnya.anarise.ui.screens

import io.github.pasnya.anarise.tr
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.pasnya.anarise.MainViewModel
import io.github.pasnya.anarise.R
import io.github.pasnya.anarise.ui.components.ExitIpCard
import io.github.pasnya.anarise.ui.components.ServerCard
import io.github.pasnya.anarise.ui.components.StatCard
import io.github.pasnya.anarise.utils.FormatterUtils.formatBytes
import io.github.pasnya.anarise.utils.FormatterUtils.formatDuration
import io.github.pasnya.anarise.utils.FormatterUtils.formatSpeed
import io.github.pasnya.anarise.utils.FormatterUtils.getDisplayLabel
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.github.vyomtunnel.sdk.VyomState
import io.github.vyomtunnel.sdk.VyomVpnManager

private fun String.containsAny(vararg values: String): Boolean = values.any { contains(it) }

@Composable
private fun ServerChoice(choice: String, options: List<String>, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 10.dp)) {
            Text(choiceLabel(choice) + " ▾", fontSize = 12.sp)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { label ->
                DropdownMenuItem(text = { Text(choiceLabel(label)) }, onClick = { select(label); open = false })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: MainViewModel,
    onDiagnostics: () -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val vpnState by viewModel.vpnState.collectAsState()
    val smartProgress by viewModel.smartProgress.collectAsState()
    val state = if (smartProgress.isNotEmpty()) VyomState.CONNECTING else vpnState
    val vlessLink by viewModel.vlessLink.collectAsState()
    val upSpeed by viewModel.uploadSpeed.collectAsState()
    val downSpeed by viewModel.downloadSpeed.collectAsState()
    val historyList by viewModel.configHistory.collectAsState()

    val totalUp by viewModel.totalUploadBytes.collectAsState()
    val totalDown by viewModel.totalDownloadBytes.collectAsState()
    val duration by viewModel.connectionDuration.collectAsState()
    val exitIpInfo by viewModel.exitIpInfo.collectAsState()
    val pingResults by viewModel.pingResults.collectAsState()
    val verificationStatuses by viewModel.verificationStatuses.collectAsState()
    val pingLoading by viewModel.pingLoading.collectAsState()
    val subscriptions by viewModel.subscriptions.collectAsState()
    val speedLink by viewModel.speedLink.collectAsState()
    val speeds by viewModel.speeds.collectAsState()
    val isImporting by viewModel.isImporting.collectAsState()

    val externalConfigs by viewModel.externalConfigs.collectAsState()
    val externalLoading by viewModel.externalLoading.collectAsState()
    val externalStatusText by viewModel.externalStatusText.collectAsState()

    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val activity = context as? Activity

    val isConnected = state == VyomState.CONNECTED
    var showServers by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = showServers) { showServers = false }
    var selectedTab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    var serverSearch by remember { mutableStateOf("") }
    var serverRegion by remember { mutableStateOf("all") }
    val favorites by viewModel.favorites.collectAsState()
    val ratings by viewModel.ratings.collectAsState()
    var favoritesOnly by remember { mutableStateOf(false) }
    var availableOnly by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf("По умолчанию") }
    var protocol by remember { mutableStateOf("Все протоколы") }
    LaunchedEffect(historyList, favorites, state) {
        viewModel.refreshRatings(historyList.toSet() + favorites)
        while (state == VyomState.CONNECTED) {
            kotlinx.coroutines.delay(30000)
            viewModel.refreshRatings(listOf(viewModel.vlessLink.value))
        }
    }
    val live = remember(externalConfigs, verificationStatuses, pingResults) {
        externalConfigs.filter { verificationStatuses[it.first] != "Проверка устарела" }.toMap() + pingResults
    }
    fun score(link: String): Pair<Int, Long> {
        val sample = ratings[link]
        if (sample != null && sample.checks > 0) return sample.percent to sample.checks
        return if ((live[link] ?: -1) >= 0) 100 to 1L else -1 to 0L
    }
    fun ratingText(link: String): String {
        val (percent, count) = score(link)
        return if (count > 0) tr("Успешно $percent% · проверок: $count", "Success $percent% · checks: $count") else tr("Нет оценок", "No ratings")
    }
    val filteredHistory = remember(historyList, speeds, favorites, favoritesOnly, availableOnly, sort, protocol,
        serverSearch, serverRegion, live, ratings, selectedTab, externalConfigs) {
        val source = when {
            selectedTab == 1 -> externalConfigs.map { it.first }
            favoritesOnly -> favorites.toList()
            else -> historyList
        }
        val matches = source.filter { link ->
            val scheme = when (val raw = link.substringBefore("://").lowercase()) {
                "hy2" -> "hysteria2"
                "mierus" -> "mieru"
                "naive+https", "naive+quic" -> "naive"
                else -> raw
            }
            val value = (getDisplayLabel(link) + " " + scheme + " " + link.substringAfterLast('@', "")).lowercase()
            val region = when {
                value.containsAny("tokyo", "singapore", "seoul", "japan", "asia", "india", "hong kong", "токио", "сингапур", "сеул", "япони", "инди", "гонконг") -> "asia"
                value.containsAny("new york", "los angeles", "chicago", "usa", "canada", "america", "miami", "сша", "канад", "америк", "нью-йорк") -> "america"
                value.containsAny("amsterdam", "frankfurt", "germany", "london", "paris", "europe", "netherlands",
                    "finland", "sweden", "poland", "германи", "нидерланд", "франци", "финлянди", "польш", "европ", "амстердам", "лондон", "париж") -> "europe"
                else -> "unknown"
            }
            (!availableOnly || (live[link] ?: -1) >= 0) &&
                (protocol == "Все протоколы" || scheme == protocol.lowercase()) &&
                (serverRegion == "all" || serverRegion == region) &&
                value.contains(serverSearch.trim().lowercase())
        }
        fun latency(link: String) = live[link]?.takeIf { it >= 0 } ?: Long.MAX_VALUE
        when (sort) {
            "По имени" -> matches.sortedBy { getDisplayLabel(it).lowercase() }
            "По скорости" -> matches.sortedByDescending { speeds[it] ?: -1.0 }
            "По задержке" -> matches.sortedBy { latency(it) }
            "По рейтингу" -> matches.sortedWith(compareByDescending<String> { score(it).first }
                .thenByDescending { score(it).second }.thenBy { latency(it) })
            else -> matches
        }
    }

    var showImportDialog by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<io.github.pasnya.anarise.AppUpdateOffer?>(null) }
    val currentVersion = remember {
        try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.5.0"
        } catch (e: Exception) {
            "1.1.0"
        }
    }

    LaunchedEffect(Unit) {
        viewModel.checkForUpdates(currentVersion) { offer ->
            updateInfo = offer
        }
    }

    LaunchedEffect(selectedTab, showServers) {
        while (true) {
            viewModel.expireExternalResults()
            if (showServers && selectedTab == 1 && viewModel.shouldRefreshExternal()) viewModel.fetchAndCheckExternalConfigs()
            kotlinx.coroutines.delay(60_000)
        }
    }

    if (updateInfo != null) {
        val pendingUpdate = updateInfo!!
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissUpdateVersion(pendingUpdate.version)
                updateInfo = null
            },
            title = { Text(tr("Доступно обновление", "Update available")) },
            text = {
                Text(
                    tr("Доступна новая версия приложения: v${pendingUpdate.version}. ", "Version v${pendingUpdate.version} is available. ") +
                        tr("Откройте страницу релиза, скачайте APK и установите его.", "Open the release page, download the APK and install it.")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(pendingUpdate.releaseUrl))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                            viewModel.dismissUpdateVersion(pendingUpdate.version)
                            updateInfo = null
                        } catch (e: Throwable) {
                            Toast.makeText(context, tr("Не удалось открыть браузер", "Could not open browser"), Toast.LENGTH_LONG).show()
                        }
                    }
                ) {
                    Text(tr("Открыть страницу", "Open page"))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    viewModel.dismissUpdateVersion(pendingUpdate.version)
                    updateInfo = null
                }) {
                    Text(tr("Позже", "Later"))
                }
            }
        )
    }

    var cleanupOpen by remember { mutableStateOf(false) }
    var cleanupType by remember { mutableStateOf<Boolean?>(null) }
    var candidates by remember { mutableStateOf(emptyList<String>()) }
    if (cleanupOpen) {
        fun closeCleanup() { cleanupOpen = false; cleanupType = null }
        AlertDialog(onDismissRequest = { closeCleanup() },
            title = { Text(when (cleanupType) {
                true -> tr("Дубликаты", "Duplicates")
                false -> tr("Недоступные серверы", "Unreachable servers")
                null -> tr("Очистка истории", "Clean up history")
            }) },
            text = {
                Column {
                    if (cleanupType == null) {
                        Text(tr("Выбранный сервер и избранное останутся. Для удаления недоступных нужны две неудачные проверки сети за 15 минут.", "Favorites and the selected server will be kept. Two failed network checks within 15 minutes are required to remove unreachable servers."))
                        for (duplicates in listOf(true, false)) {
                            TextButton(onClick = {
                                candidates = viewModel.cleanupCandidates(duplicates)
                                cleanupType = duplicates
                            }) { Text(if (duplicates) tr("Дубликаты", "Duplicates") else tr("Недоступные серверы", "Unreachable servers")) }
                        }
                    } else if (candidates.isEmpty()) Text(tr("Подходящих серверов нет", "No matching servers"))
                    else {
                        Text(tr("Удалить из истории? Серверы подписок могут вернуться при обновлении.", "Remove from history? Subscription servers may return after an update."))
                        LazyColumn(Modifier.heightIn(max = 220.dp)) {
                            items(candidates) { Text("• " + getDisplayLabel(it)) }
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { closeCleanup() }) { Text(tr("Отмена", "Cancel")) } },
            confirmButton = {
                if (cleanupType != null && candidates.isNotEmpty()) TextButton(onClick = {
                    viewModel.confirmCleanup(cleanupType == true, candidates)
                    closeCleanup()
                }) { Text(tr("Удалить · ", "Remove · ") + candidates.size) }
            })
    }

    if (showImportDialog) {
        var subUrl by remember { mutableStateOf("") }
        var auto by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { if (!isImporting) showImportDialog = false },
            title = { Text(tr("Подписки", "Subscriptions")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    subscriptions.forEachIndexed { i, feed ->
                        val host = android.net.Uri.parse(feed.url).host.orEmpty()
                        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                            java.text.DateFormat.SHORT).format(java.util.Date(feed.updated))
                        Text((i + 1).toString() + ". " + host + " · " + feed.links.size + tr(" серверов", " servers"), fontSize = 14.sp)
                        Text(time + if (feed.failed) tr(" · Ошибка обновления", " · Update failed") else "", fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            TextButton(enabled = !isImporting, onClick = { viewModel.importSubscription(feed.url, feed.enabled) }) {
                                Text(tr("Обновить", "Refresh"), fontSize = 12.sp)
                            }
                            TextButton(enabled = !isImporting, onClick = { viewModel.editSubscription(feed, false) }) {
                                Text(if (feed.enabled) tr("Авто: вкл", "Auto: on") else tr("Авто: выкл", "Auto: off"), fontSize = 12.sp)
                            }
                            TextButton(enabled = !isImporting, onClick = { viewModel.editSubscription(feed, true) }) {
                                Text(tr("Удалить", "Remove"), fontSize = 12.sp)
                            }
                        }
                        HorizontalDivider()
                    }
                    if (subscriptions.isNotEmpty()) Text(tr("Удаление подписки сохранит серверы в истории.", "Removing a subscription keeps its servers in history."), fontSize = 12.sp)
                    OutlinedTextField(
                        value = subUrl,
                        onValueChange = { subUrl = it },
                        label = { Text(tr("URL подписки", "Subscription URL")) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        maxLines = 1,
                        enabled = !isImporting
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = auto, onCheckedChange = { auto = it }, enabled = !isImporting)
                        Text(tr("Обновлять каждые 6 часов при открытом клиенте", "Update every 6 hours while the app is open"), fontSize = 12.sp)
                    }
                    if (isImporting) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            Text(tr("Идет импорт серверов...", "Importing servers..."), fontSize = 14.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.importSubscription(subUrl, auto) { showImportDialog = false }
                    },
                    enabled = subUrl.isNotBlank() && !isImporting
                ) {
                    Text(tr("Импорт", "Import"))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showImportDialog = false },
                    enabled = !isImporting
                ) {
                    Text(tr("Отмена", "Cancel"))
                }
            }
        )
    }

    val homeScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val serverScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(
        state = if (showServers) serverScroll else homeScroll,
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (!showServers) {
            item {
                Spacer(modifier = Modifier.height(12.dp))

                // Header toolbar with settings gear
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ANARISE",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = tr("Настройки", "Settings"),
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(14.dp))

                // Zen status badge & title
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    color = when (state) {
                                        VyomState.CONNECTED -> MaterialTheme.colorScheme.primary
                                        VyomState.CONNECTING -> Color(0xFFD9822B)
                                        VyomState.ERROR -> Color(0xFFB84B4B)
                                        else -> Color(0xFF8B9992)
                                    },
                                    shape = CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when (state) {
                                VyomState.CONNECTED -> tr("Подключено", "Connected")
                                VyomState.CONNECTING -> tr("Подключение...", "Connecting...")
                                VyomState.ERROR -> tr("Ошибка", "Error")
                                else -> tr("Отключено", "Disconnected")
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (state == VyomState.ERROR) {
                    Text(tr("Проверьте интернет или смените сервер", "Check your internet or switch servers"), fontSize = 13.sp)
                    TextButton(onClick = onDiagnostics) { Text(tr("Открыть диагностику", "Open diagnostics")) }
                }
            }

            item {
                Spacer(modifier = Modifier.height(24.dp))

                // Large Circular Power Button
                val isConnecting = state == VyomState.CONNECTING
                Surface(
                    onClick = {
                        if (isConnected || isConnecting) {
                            viewModel.disconnect()
                        } else if (vlessLink.isBlank()) {
                            showServers = true
                        } else {
                            activity?.let { viewModel.connect(it) }
                        }
                    },
                    modifier = Modifier.size(152.dp),
                    shape = CircleShape,
                    color = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        width = 2.dp,
                        color = if (isConnected) MaterialTheme.colorScheme.primary else if (isConnecting) Color(0xFFD9822B) else MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                    ),
                    shadowElevation = if (isConnected) 8.dp else 4.dp
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_power),
                            contentDescription = "Power",
                            tint = if (isConnected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (isConnected) tr("Отключить", "Disconnect") else if (isConnecting) tr("Прервать", "Cancel") else tr("Подключиться", "Connect"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isConnected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(20.dp))

                val selectedConfigLabel = if (vlessLink.isNotBlank()) {
                    getDisplayLabel(vlessLink)
                } else {
                    tr("Сервер не выбран", "No server selected")
                }

                // Active Server Selector Card
                Card(
                    onClick = { showServers = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                                    shape = RoundedCornerShape(10.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_vpn_tile),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tr("Сервер · TUN", "Server · TUN"),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = selectedConfigLabel,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = tr("К списку серверов ›", "Server list ›"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                if (!isConnected) OutlinedButton(
                    onClick = {
                        if (historyList.isEmpty()) showServers = true
                        else activity?.let { viewModel.smartConnect(it) }
                    },
                    enabled = state != VyomState.CONNECTING && state != VyomState.STOPPING,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(smartProgress.ifEmpty { tr("Авто · выбрать сервер из истории", "Auto · choose a saved server") })
                }
            }
            if (isConnected && exitIpInfo != null) {
                item {
                    Spacer(modifier = Modifier.height(16.dp))
                    ExitIpCard(info = exitIpInfo!!)
                }
            }
            if (isConnected) {
                item {
                    Spacer(Modifier.height(16.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatCard("↓ " + formatBytes(totalDown), formatSpeed(downSpeed), Modifier.weight(1f))
                        StatCard("↑ " + formatBytes(totalUp), formatSpeed(upSpeed), Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(10.dp))
                    StatCard(tr("Время подключения", "Connection time"), formatDuration(duration), Modifier.fillMaxWidth())
                }
            }
            return@LazyColumn
        }

        item {
            TextButton(onClick = { showServers = false }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("← На главную", "← Home"))
            }
        }
        item {
            Spacer(modifier = Modifier.height(14.dp))

            // Action Buttons: Paste from Clipboard & Scan QR
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Button 1: Paste from Clipboard
                Button(
                    onClick = {
                      try {
                        val clipboardText = clipboard.getText()?.text
                        if (!clipboardText.isNullOrBlank()) {
                            val trimmed = clipboardText.trim()
                            if (trimmed.startsWith("vless://") || trimmed.startsWith("vmess://") || trimmed.startsWith("naive+https://") || trimmed.startsWith("hysteria2://") || trimmed.startsWith("hy2://") || trimmed.startsWith("mieru://") || trimmed.startsWith("mierus://")) {
                                val duplicate = io.github.pasnya.anarise.data.ConfigHistoryManager.findDuplicate(context, trimmed)
                                if (duplicate != null) {
                                    viewModel.selectConfig(duplicate)
                                    Toast.makeText(context, tr("Конфигурация уже есть, выбрана", "Server already saved and selected"), Toast.LENGTH_SHORT).show()
                                } else {
                                    viewModel.updateVlessLink(trimmed)
                                    io.github.pasnya.anarise.data.ConfigHistoryManager.saveConfigToHistory(context, trimmed)
                                    viewModel.loadHistory()
                                    Toast.makeText(context, tr("Конфигурация добавлена из буфера", "Server added from clipboard"), Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                Toast.makeText(context, tr("Неподдерживаемый формат ссылки в буфере", "Unsupported link in clipboard"), Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            Toast.makeText(context, tr("Буфер обмена пуст", "Clipboard is empty"), Toast.LENGTH_SHORT).show()
                        }
                      } catch (e: Throwable) {
                        Toast.makeText(context, tr("Ссылка повреждена. Импортируйте её заново.", "Invalid link. Import it again."), Toast.LENGTH_LONG).show()
                      }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(11.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_paste),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tr("Вставить", "Paste"), fontSize = 13.sp)
                }

                // Button 2: Scan QR Code.
                // The ML Kit client needs Google Play services; on a device without
                // them (or with them disabled) creating it throws, so a failure leaves
                // the button in place and only reports itself when tapped.
                val scanner = remember { runCatching { GmsBarcodeScanning.getClient(context) }.getOrNull() }
                Button(
                    onClick = {
                        if (scanner == null) {
                            Toast.makeText(context, tr("Сканер QR недоступен: нужны сервисы Google Play", "Install Google Play services to use the QR scanner"), Toast.LENGTH_LONG).show()
                            return@Button
                        }
                        scanner.startScan()
                            .addOnSuccessListener { barcode ->
                              try {
                                val rawValue = barcode.rawValue
                                if (!rawValue.isNullOrBlank()) {
                                    val trimmed = rawValue.trim()
                                    if (trimmed.startsWith("vless://") || trimmed.startsWith("vmess://") || trimmed.startsWith("naive+https://") || trimmed.startsWith("hysteria2://") || trimmed.startsWith("hy2://") || trimmed.startsWith("mieru://") || trimmed.startsWith("mierus://")) {
                                        val duplicate = io.github.pasnya.anarise.data.ConfigHistoryManager.findDuplicate(context, trimmed)
                                        if (duplicate != null) {
                                            viewModel.selectConfig(duplicate)
                                            Toast.makeText(context, tr("Конфигурация уже есть, выбрана", "Server already saved and selected"), Toast.LENGTH_SHORT).show()
                                        } else {
                                            viewModel.updateVlessLink(trimmed)
                                            io.github.pasnya.anarise.data.ConfigHistoryManager.saveConfigToHistory(context, trimmed)
                                            viewModel.loadHistory()
                                            Toast.makeText(context, tr("Конфигурация добавлена через QR-код", "Server added from QR code"), Toast.LENGTH_SHORT).show()
                                        }
                                    } else {
                                        Toast.makeText(context, tr("Неподдерживаемый формат QR-кода", "Unsupported QR code"), Toast.LENGTH_SHORT).show()
                                    }
                                }
                              } catch (e: Throwable) {
                                Toast.makeText(context, tr("Ссылка повреждена. Импортируйте её заново.", "Invalid link. Import it again."), Toast.LENGTH_LONG).show()
                              }
                            }
                            .addOnFailureListener { e ->
                                Toast.makeText(context, tr("Не удалось прочитать QR-код. Попробуйте ещё раз.", "Could not read the QR code. Try again."), Toast.LENGTH_SHORT).show()
                            }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(11.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_qr_code),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tr("QR-код", "QR code"), fontSize = 13.sp)
                }
            }
        }
        item {
            Spacer(modifier = Modifier.height(24.dp))

            PrimaryTabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth()
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text(tr("Серверы", "Servers"), fontWeight = FontWeight.Bold, fontSize = 14.sp) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { favoritesOnly = false; selectedTab = 1 },
                    text = { Text(tr("Внешние", "External"), fontWeight = FontWeight.Bold, fontSize = 14.sp) }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }

        item {
            OutlinedTextField(
                value = serverSearch,
                onValueChange = { serverSearch = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text(tr("Поиск по городам и странам...", "Search cities and countries..."), fontSize = 12.sp) },
                shape = RoundedCornerShape(12.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                listOf("all" to tr("Все", "All"), "europe" to tr("Европа", "Europe"), "asia" to tr("Азия", "Asia"), "america" to tr("Америка", "Americas")).forEach { (region, label) ->
                    FilterChip(
                        selected = serverRegion == region,
                        onClick = { serverRegion = region },
                        label = { Text(label, fontSize = 11.sp, maxLines = 1) }
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = favoritesOnly, onClick = {
                    favoritesOnly = !favoritesOnly
                    selectedTab = 0
                }, label = { Text(tr("★ Избранное", "★ Favorites"), fontSize = 12.sp) })
                FilterChip(selected = availableOnly, onClick = { availableOnly = !availableOnly },
                    label = { Text(tr("Доступные", "Available"), fontSize = 12.sp) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ServerChoice(sort, listOf("По умолчанию", "По рейтингу", "По задержке", "По скорости", "По имени")) { sort = it }
                ServerChoice(protocol, listOf("Все протоколы", "VLESS", "VMess", "Hysteria2", "Mieru", "Naive", "Trojan", "SS")) { protocol = it }
            }
        }
        if (selectedTab == 0) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = (if (favoritesOnly) tr("Избранное", "Favorites") else tr("Серверы", "Servers")) + " · " + filteredHistory.size,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { viewModel.checkAllPings(if (favoritesOnly) favorites else historyList) }) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = tr("Проверить доступность всех серверов", "Check all servers"),
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        TextButton(onClick = { showImportDialog = true }) { Text(tr("Подписки", "Subscriptions")) }
                    }
                }
                if (!favoritesOnly) TextButton(onClick = { cleanupOpen = true }) { Text(tr("Очистка истории", "Clean up history")) }
            }

            if (filteredHistory.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                favoritesOnly && favorites.isEmpty() -> tr("Отметьте сервер звёздочкой", "Star a server to save it")
                                !favoritesOnly && historyList.isEmpty() -> tr("Список серверов пуст", "No servers yet")
                                else -> tr("По фильтру серверы не найдены", "No servers match these filters")
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp
                        )
                    }
                }
            } else {
                items(filteredHistory) { item ->
                    val ping = live[item]
                    val pingLoad = pingLoading[item] == true
                    ServerCard(
                        favorite = item in favorites,
                        onFavorite = { viewModel.toggleFavorite(item) },
                        rating = ratingText(item),
                        speed = speeds[item],
                        testing = speedLink == item,
                        speedBusy = speedLink != null,
                        onSpeed = { viewModel.testSpeed(item) },
                        verificationStatus = verificationStatuses[item],
                        displayName = getDisplayLabel(item),
                        link = item,
                        isSelected = item.trim() == vlessLink.trim(),
                        ping = ping,
                        pingLoading = pingLoad,
                        onSelect = {
                            viewModel.selectConfig(item)
                            showServers = false
                            activity?.let { viewModel.connect(it) }
                        },
                        onDelete = if (favoritesOnly) null else ({ viewModel.deleteConfigFromHistory(item) }),
                        onPingCheck = { viewModel.checkServerPing(item) },
                        onShare = {
                            val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_TEXT, item)
                            }
                            context.startActivity(android.content.Intent.createChooser(sendIntent, tr("Поделиться конфигурацией", "Share configuration")))
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        } else if (selectedTab == 1) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = tr("Внешние списки", "External lists"),
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (externalLoading) {
                            TextButton(onClick = { viewModel.cancelExternalScan() }) {
                                Text(tr("Стоп", "Stop"), color = MaterialTheme.colorScheme.error, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        IconButton(
                            onClick = { viewModel.fetchAndCheckExternalConfigs() },
                            enabled = !externalLoading
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = tr("Обновить списки", "Refresh lists"),
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                var customListUrl by remember { mutableStateOf("") }
                val filePicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        runCatching {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                                val max = 4 * 1024 * 1024
                                val out = java.io.ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    if (out.size() + n > max) error(tr("Размер списка превышает 4 МиБ.", "The list file exceeds 4 MiB."))
                                    out.write(buf, 0, n)
                                }
                                out.toByteArray()
                            } ?: error(tr("Не удалось прочитать файл", "Could not read file"))
                            viewModel.fetchAndCheckExternalConfigs(
                                customContent = String(bytes, Charsets.UTF_8),
                                customName = uri.lastPathSegment ?: "file"
                            )
                        }.onFailure { err ->
                            Toast.makeText(context, err.message ?: tr("Не удалось прочитать файл", "Could not read file"), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                OutlinedTextField(
                    value = customListUrl,
                    onValueChange = { customListUrl = it },
                    placeholder = { Text(tr("Ссылка на свой список (https://...)", "Custom list URL (https://...)"), fontSize = 12.sp) },
                    singleLine = true,
                    enabled = !externalLoading,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val url = customListUrl.trim()
                            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
                                Toast.makeText(context, tr("Введите HTTP или HTTPS ссылку", "Enter an HTTP or HTTPS link"), Toast.LENGTH_SHORT).show()
                            } else {
                                viewModel.fetchAndCheckExternalConfigs(customUrl = url)
                            }
                        },
                        enabled = !externalLoading,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(tr("Проверить", "Check"), fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        enabled = !externalLoading,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(tr("Из файла", "From file"), fontSize = 13.sp)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (externalLoading) {
                item {
                    val scanTips = remember {
                        listOf(
                            tr(
                                "Обычный пинг показывает почти все публичные серверы рабочими, но при реальном подключении многие не открывают ни одного сайта. Поэтому здесь каждый сервер проходит настоящую проверку трафика.",
                                "A plain ping makes most public servers look alive, even though many fail to load any site when you connect. Here, each server goes through a real traffic check."
                            ),
                            tr(
                                "Публичные списки быстро устаревают: часть адресов уже не отвечает, часть режется по дороге. Проверка запускает ядро и пробует загрузить тестовые страницы через туннель.",
                                "Public lists go stale quickly: some servers go offline, others get blocked along the way. The check starts the core and loads test pages through the tunnel."
                            ),
                            tr(
                                "Показываем только серверы, через которые действительно открываются сайты. Так проще сразу подключиться, а не перебирать десятки пустых карточек вручную.",
                                "Only servers that actually load pages show up here. It saves you from tapping through dozens of dead entries."
                            ),
                            tr(
                                "Проверка занимает время, потому что серверы тестируются по очереди реальными HTTPS-запросами. Как только найдутся рабочие, они появятся в списке сразу.",
                                "This takes a while because servers are tested one by one with real HTTPS requests. Working ones appear in the list as soon as they are found."
                            ),
                            tr(
                                "Если ждать не хочется, нажмите «Стоп» и подключитесь к любому уже найденному серверу из списка.",
                                "If you do not want to wait, tap Stop and connect to any server already found in the list."
                            )
                        )
                    }
                    var tipIndex by remember { mutableStateOf(0) }
                    LaunchedEffect(externalLoading) {
                        while (externalLoading) {
                            kotlinx.coroutines.delay(7000)
                            tipIndex = (tipIndex + 1) % scanTips.size
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .background(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                                RoundedCornerShape(10.dp)
                            )
                            .padding(10.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = scanTips[tipIndex],
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }

            if ((externalLoading || externalStatusText.startsWith(tr("Загрузка", "Download")) || externalStatusText.startsWith(tr("Проверка", "Checking"))) && externalConfigs.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(36.dp))
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = externalStatusText,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp
                        )
                    }
                }
            } else if (filteredHistory.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (externalConfigs.isEmpty()) externalStatusText.ifBlank { tr("Список пуст", "Empty list") } else tr("По фильтру серверы не найдены", "No servers match these filters"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp
                        )
                    }
                }
            } else {
                item {
                    Text(
                        text = externalStatusText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                    )
                }
                items(filteredHistory) { item ->
                    val ping = live[item]
                    ServerCard(
                        favorite = item in favorites,
                        onFavorite = { viewModel.toggleFavorite(item) },
                        rating = ratingText(item),
                        speed = speeds[item],
                        testing = speedLink == item,
                        speedBusy = speedLink != null,
                        onSpeed = { viewModel.testSpeed(item) },
                        verificationStatus = verificationStatuses[item],
                        displayName = getDisplayLabel(item),
                        link = item,
                        isSelected = item.trim() == vlessLink.trim(),
                        ping = ping,
                        pingLoading = pingLoading[item] == true,
                        onSelect = {
                            viewModel.selectConfig(item)
                            showServers = false
                            activity?.let { viewModel.connect(it) }
                        },
                        onDelete = null,
                        onPingCheck = { viewModel.checkServerPing(item) },
                        onShare = {
                            val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_TEXT, item)
                            }
                            context.startActivity(android.content.Intent.createChooser(sendIntent, tr("Поделиться конфигурацией", "Share configuration")))
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun DiagnosticsDialog(viewModel: MainViewModel, onClose: () -> Unit) {
    val logs by viewModel.logs.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding().padding(16.dp)) {
                TextButton(onClick = onClose) { Text(tr("← Назад", "← Back")) }
                LazyColumn {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(tr("Логи", "Logs"), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            Row {
                                TextButton(onClick = {
                                    clipboard.setText(AnnotatedString(logs.joinToString("\n")))
                                }) {
                                    Text(tr("Скопировать", "Copy"))
                                }
                                TextButton(onClick = {
                                    val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(android.content.Intent.EXTRA_TEXT, logs.joinToString("\n"))
                                    }
                                    context.startActivity(android.content.Intent.createChooser(shareIntent, tr("Поделиться логами", "Share logs")))
                                }) {
                                    Text(tr("Поделиться", "Share"))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    if (logs.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(150.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = tr("Логи отсутствуют", "No logs yet"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    } else {
                        items(logs) { log ->
                            Text(
                                text = log,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 11.sp,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f))
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun choiceLabel(key: String) = when (key) {
    "По умолчанию" -> tr(key, "Default")
    "Все протоколы" -> tr(key, "All protocols")
    "По рейтингу" -> tr(key, "Rating")
    "По задержке" -> tr(key, "Latency")
    "По скорости" -> tr(key, "Speed")
    "По имени" -> tr(key, "Name")
    else -> key
}
