package io.github.pasnya.anarise.ui.screens

import io.github.pasnya.anarise.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.pasnya.anarise.MainViewModel
import io.github.vyomtunnel.sdk.utils.GeoRouting

private val MATCHER_KINDS get() = listOf("geosite" to tr("Сайты", "Sites"), "geoip" to tr("IP-адреса", "IP addresses"))

private val SITE_CATEGORIES get() = listOf(
    "category-ru" to tr("Российские сайты", "Russian sites"),
    "category-ads-all" to tr("Реклама и трекеры", "Ads and trackers"),
    "google" to "Google",
    "telegram" to "Telegram",
    "netflix" to "Netflix",
    "cn" to tr("Китайские сайты", "Chinese sites")
)

private val IP_CATEGORIES get() = listOf(
    "ru" to tr("Россия", "Russia"),
    "ir" to tr("Иран", "Iran"),
    "cn" to tr("Китай", "China"),
    "us" to tr("США", "USA"),
    "private" to tr("Локальная сеть", "Local network"),
    "telegram" to "Telegram"
)

private val ACTIONS get() = listOf(
    "direct" to tr("Напрямую", "Direct"),
    "proxy" to tr("Через VPN", "Via VPN"),
    "block" to tr("Заблокировать", "Block")
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GeoRoutingScreen(viewModel: MainViewModel, onBack: () -> Unit) {
    val savedRules by viewModel.geoRoutingRules.collectAsState()
    val rules = remember(savedRules) {
        runCatching { GeoRouting.parse(savedRules) }.getOrDefault(emptyList())
    }

    var kind by remember { mutableStateOf(MATCHER_KINDS.first().first) }
    var category by remember { mutableStateOf(SITE_CATEGORIES.first().first) }
    var action by remember { mutableStateOf(ACTIONS.first().first) }
    var manual by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val categories = if (kind == "geoip") IP_CATEGORIES else SITE_CATEGORIES

    fun addRule(line: String) {
        val next = (rules.map { it.toString() } + line).joinToString("\n")
        error = viewModel.saveGeoRoutingRules(next)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tr("Гео-маршрутизация", "Geo routing"), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = tr("Назад", "Back"),
                            tint = MaterialTheme.colorScheme.secondary
                        )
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
            Text(
                text = tr("Правила решают, что идёт через VPN, что напрямую, а что отбрасывается. ", "Rules decide which traffic uses the VPN, connects directly or gets blocked. ") +
                    tr("Они проверяются сверху вниз; пустой список отправляет весь внешний трафик через туннель.", "Rules are checked in order. An empty list sends all external traffic through the tunnel."),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = tr("Работает для конфигураций на движке Xray (VLESS, VMess, Trojan). ", "Supported by Xray configurations (VLESS, VMess, Trojan). ") +
                    tr("Hysteria2 и Mieru ведут весь трафик через свой сервер. ", "Hysteria2 and Mieru route all traffic through their own server. ") +
                    tr("Изменения применяются при следующем подключении.", "Changes apply on the next connection."),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(tr("Новое правило", "New rule"), fontWeight = FontWeight.Bold, fontSize = 15.sp)

                    ChoiceRow(
                        label = tr("Что сопоставлять", "Match"),
                        options = MATCHER_KINDS,
                        selected = kind,
                        onSelect = {
                            kind = it
                            category = (if (it == "geoip") IP_CATEGORIES else SITE_CATEGORIES).first().first
                        }
                    )
                    ChoiceRow(
                        label = tr("Категория", "Category"),
                        options = categories,
                        selected = category,
                        onSelect = { category = it }
                    )
                    ChoiceRow(
                        label = tr("Действие", "Action"),
                        options = ACTIONS,
                        selected = action,
                        onSelect = { action = it }
                    )

                    Button(
                        onClick = { addRule("$kind:$category=$action") },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(tr("Добавить правило", "Add rule"))
                    }

                    HorizontalDivider()

                    Text(
                        tr("Своя категория, которой нет в списке:", "Custom category"),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = manual,
                        onValueChange = { manual = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("geosite:youtube=proxy", fontSize = 13.sp) },
                        shape = RoundedCornerShape(12.dp)
                    )
                    TextButton(
                        onClick = {
                            if (manual.isNotBlank()) {
                                addRule(manual.trim())
                                if (error == null) manual = ""
                            }
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(tr("Добавить вручную", "Add manually"))
                    }
                }
            }

            error?.let {
                Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }

            Text(
                text = tr("Правила (${rules.size} из ${GeoRouting.MAX_RULES})", "Rules (${rules.size} of ${GeoRouting.MAX_RULES})"),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.primary
            )

            if (rules.isEmpty()) {
                Text(
                    tr("Пока ни одного правила — весь трафик идёт через VPN.", "No rules yet. All traffic uses the VPN."),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                rules.forEach { rule ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(vertical = 12.dp)) {
                                Text(describe(rule), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    rule.toString(),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = {
                                val next = rules.filter { it != rule }.joinToString("\n") { it.toString() }
                                error = viewModel.saveGeoRoutingRules(next)
                            }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = tr("Удалить правило", "Remove rule"),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (value, title) ->
                FilterChip(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    label = { Text(title, fontSize = 12.sp, maxLines = 1) }
                )
            }
        }
    }
}

private fun describe(rule: GeoRouting.Rule): String {
    val value = rule.matcher.substringAfter(":")
    val subject = if (rule.matcher.startsWith("geoip:")) {
        IP_CATEGORIES.firstOrNull { it.first == value }?.second ?: tr("IP-адреса: $value", "IP addresses: $value")
    } else {
        SITE_CATEGORIES.firstOrNull { it.first == value }?.second ?: tr("Сайты: $value", "Sites: $value")
    }
    val verb = ACTIONS.firstOrNull { it.first == rule.outboundTag }?.second ?: rule.outboundTag
    return "$subject — $verb"
}
