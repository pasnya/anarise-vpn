package io.github.pasnya.anarise.ui.screens

import io.github.pasnya.anarise.tr
import io.github.pasnya.anarise.english

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.github.pasnya.anarise.data.SettingsProfile
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.pasnya.anarise.MainViewModel
import io.github.pasnya.anarise.ui.components.SettingSwitchCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    onNavigateToSplitTunneling: () -> Unit,
    onNavigateToGeoRouting: () -> Unit,
    advanced: Boolean,
    onSectionChange: (Boolean) -> Unit,
    onDiagnostics: () -> Unit,
    onBack: () -> Unit
) {
    val killSwitch by viewModel.killSwitchEnabled.collectAsState()
    val autoStart by viewModel.autoStartEnabled.collectAsState()
    val autoReconnect by viewModel.autoReconnectEnabled.collectAsState()
    val geoRouting by viewModel.geoRoutingRules.collectAsState()

    val theme by viewModel.theme.collectAsState()
    val preview by viewModel.preview.collectAsState()
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(viewModel::importSettings)
    }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let(viewModel::exportSettings)
    }
    preview?.let { p ->
        fun flag(value: Boolean) = if (value) tr("вкл", "on") else tr("выкл", "off")
        AlertDialog(
            onDismissRequest = { viewModel.finishImport(false) },
            title = { Text(tr("Применить настройки?", "Apply settings?")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("Тема · ", "Theme · ") + SettingsProfile.themes[p.theme])
                    Text(tr("Блокировка без VPN · ", "Kill switch · ") + flag(p.killSwitch))
                    Text(tr("Автостарт · ", "Start on boot · ") + flag(p.autostart))
                    Text(tr("Автопереподключение · ", "Auto reconnect · ") + flag(p.autoreconnect))
                    Text(tr("Геомаршрутизация", "Geo routing"), fontWeight = FontWeight.Bold)
                    Text(p.geoRoutingRules.ifBlank { tr("Без правил", "No rules") })
                    p.excludedApps?.let { apps ->
                        Text(tr("Исключения из VPN", "VPN exclusions"), fontWeight = FontWeight.Bold)
                        Text(apps.joinToString("\n").ifBlank { tr("Нет исключений", "No exclusions") })
                    }
                    Text(tr("Серверы и подписки останутся без изменений.", "Servers and subscriptions will stay unchanged."))
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.finishImport(true) }) { Text(tr("Применить", "Apply")) } },
            dismissButton = { TextButton(onClick = { viewModel.finishImport(false) }) { Text(tr("Отмена", "Cancel")) } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tr("Настройки", "Settings"), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Назад", "Back"), tint = MaterialTheme.colorScheme.secondary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PrimaryTabRow(selectedTabIndex = if (advanced) 1 else 0) {
                Tab(selected = !advanced, onClick = { onSectionChange(false) }, text = { Text(tr("Основные", "Basic")) })
                Tab(selected = advanced, onClick = { onSectionChange(true) }, text = { Text(tr("Расширенные", "Advanced")) })
            }
            if (!advanced) {
                Text(tr("Язык", "Language"), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (en in listOf(false, true)) {
                        FilterChip(selected = english.value == en, onClick = { viewModel.setEnglish(en) },
                            label = { Text(if (en) "English" else "Русский") })
                    }
                }
                Text(tr("Тема", "Theme"), fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsProfile.themes.forEach { (id, title) ->
                        FilterChip(selected = theme == id, onClick = { viewModel.setTheme(id) },
                            label = { Text(title, fontSize = 12.sp) })
                    }
                }
                SettingSwitchCard(
                    title = tr("Блокировка без VPN", "Kill switch"),
                    description = tr("Отключать интернет, если VPN неожиданно прервётся", "Block internet access if the VPN disconnects unexpectedly"),
                    checked = killSwitch,
                    onCheckedChange = { viewModel.toggleKillSwitch(it) }
                )

                SettingSwitchCard(
                    title = tr("Автостарт при загрузке", "Start on boot"),
                    description = tr("Запускать VPN автоматически после включения устройства", "Start the VPN when the device boots"),
                    checked = autoStart,
                    onCheckedChange = { viewModel.toggleAutoStart(it) }
                )

                SettingSwitchCard(
                    title = tr("Авто-переподключение", "Auto reconnect"),
                    description = tr("Восстанавливать VPN при смене сети и переключаться на резерв в режиме «Авто»", "Reconnect after network changes and switch to a backup server in Auto mode"),
                    checked = autoReconnect,
                    onCheckedChange = { viewModel.toggleAutoReconnect(it) }
                )
            } else {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("Перенос настроек", "Transfer settings"), fontWeight = FontWeight.Bold)
                        Text(tr("JSON включает правила маршрутизации и список исключённых приложений. Пароли, серверы и подписки не сохраняются в файл.", "JSON includes routing rules and excluded apps. Passwords, servers and subscriptions are excluded."),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { openFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                                modifier = Modifier.weight(1f)) { Text(tr("Импорт", "Import")) }
                            OutlinedButton(onClick = { saveFile.launch("Anarise-settings.json") },
                                modifier = Modifier.weight(1f)) { Text(tr("Экспорт", "Export")) }
                        }
                    }
                }
                Text(tr("Режим подключения · Системный VPN-туннель", "Connection mode · System VPN tunnel"), style = MaterialTheme.typography.bodyMedium)
                Card(
                    onClick = onNavigateToGeoRouting,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tr("Гео-маршрутизация", "Geo routing"),
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (geoRouting.isBlank()) tr("Весь трафик идёт через VPN", "All traffic uses the VPN")
                                else tr("Правил: ${geoRouting.lines().count { it.isNotBlank() }}", "Rules: ${geoRouting.lines().count { it.isNotBlank() }}"),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = tr("Перейти", "Open")
                        )
                    }
                }

                Card(
                    onClick = onNavigateToSplitTunneling,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tr("Раздельное туннелирование", "Split tunneling"),
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = tr("Исключить приложения из VPN туннеля", "Exclude apps from the VPN tunnel"),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = tr("Перейти", "Open")
                        )
                    }
                }
                OutlinedButton(onClick = onDiagnostics, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Диагностика · журнал соединения", "Diagnostics · Connection log"))
                }
                val appContext = LocalContext.current
                val appVersion = remember(appContext) {
                    runCatching {
                        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: ""
                    }.getOrDefault("")
                }
                if (appVersion.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = tr("Версия: v$appVersion", "Version: v$appVersion"),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
        }
    }
}
