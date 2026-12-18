package io.github.pasnya.anarise.ui.components

import io.github.pasnya.anarise.tr

import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import io.github.pasnya.anarise.probeHint
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import io.github.vyomtunnel.sdk.models.VyomIpInfo

data class AppInfo(
    val label: String,
    val packageName: String
)

@Composable
fun ServerCard(
    displayName: String,
    link: String,
    isSelected: Boolean,
    ping: Long?,
    pingLoading: Boolean,
    onSelect: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onPingCheck: () -> Unit,
    onShare: (() -> Unit)? = null,
    favorite: Boolean,
    onFavorite: () -> Unit,
    rating: String,
    speed: Double?,
    testing: Boolean,
    speedBusy: Boolean,
    onSpeed: () -> Unit,
    verificationStatus: String? = null
) {
    var expanded by remember(link) { mutableStateOf(false) }
    var menu by remember(link) { mutableStateOf(false) }
    var deleting by remember(link) { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        border = if (isSelected) androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = displayName,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    
                    if (pingLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (ping != null) {
                        val pingColor = when {
                            ping < 0 -> MaterialTheme.colorScheme.error
                            verificationStatus != "Трафик подтверждён" -> Color(0xFFFF9800)
                            ping < 150 -> MaterialTheme.colorScheme.secondary
                            ping < 300 -> Color(0xFFFF9800)
                            else -> MaterialTheme.colorScheme.error
                        }
                        val pingText = if (ping < 0) tr("Нет подтверждения", "Unverified") else "HTTPS ${ping}ms"
                        Text(
                            text = pingText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = pingColor,
                            modifier = Modifier
                                .background(pingColor.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = rating + (speed?.let { tr(" · %.1f Мбит/с", " · %.1f Mbps").format(it) } ?: ""),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Box {
                TextButton(enabled = !speedBusy && !pingLoading, onClick = { menu = true }) {
                    Text(if (testing) tr("Замер…", "Testing…") else tr("Проверить ▾", "Test ▾"), fontSize = 12.sp)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(tr("Доступность и задержка", "Availability and latency")) }, onClick = { menu = false; onPingCheck() })
                    DropdownMenuItem(text = { Text(tr("Скорость загрузки · 2 МБ", "Download speed · 2 MB")) }, onClick = { menu = false; onSpeed() })
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onFavorite) { Text(if (favorite) tr("★ В избранном", "★ Saved") else tr("☆ В избранное", "☆ Favorite"), fontSize = 12.sp) }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) tr("Скрыть ▴", "Hide ▴") else tr("Подробнее ▾", "Details ▾")) }
        }
        if (expanded) {
            HorizontalDivider()
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val endpoint = remember(link) {
                    val protocol = link.substringBefore("://", "VPN").uppercase()
                    val uri = android.net.Uri.parse(link)
                    val address = if (protocol == "VMESS" || uri.userInfo == null) "" else
                        uri.host.orEmpty() + if (uri.port > 0) ":" + uri.port else ""
                    "$protocol $address"
                }
                Text(endpoint + "\n" + probeHint(verificationStatus ?: tr("Не проверен", "Not checked")), Modifier.weight(1f),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (onShare != null) {
                    IconButton(onClick = onShare) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = tr("Поделиться", "Share"),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (onDelete != null) {
                    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
                        title = { Text(tr("Удалить этот сервер из списка?", "Remove this server from the list?")) },
                        text = { Text(displayName) },
                        confirmButton = { TextButton(onClick = { deleting = false; onDelete() }) { Text(tr("Удалить", "Remove")) } },
                        dismissButton = { TextButton(onClick = { deleting = false }) { Text(tr("Отмена", "Cancel")) } })
                    IconButton(onClick = { deleting = true }) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = tr("Удалить", "Remove"),
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StatCard(title: String, value: String, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        Text(text = title, color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = value, color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SettingSwitchCard(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Card(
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
            Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                Text(
                    text = title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = description,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.secondary,
                    checkedTrackColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)
                )
            )
        }
    }
}

@Composable
fun AppRow(
    app: AppInfo,
    packageManager: PackageManager,
    isExcluded: Boolean,
    onExclusionToggle: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onExclusionToggle() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIcon(packageName = app.packageName, packageManager = packageManager)

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = app.packageName,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Checkbox(
                checked = isExcluded,
                onCheckedChange = { onExclusionToggle() },
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.secondary
                )
            )
        }
    }
}

@Composable
fun AppIcon(packageName: String, packageManager: PackageManager) {
    val iconBitmap = remember(packageName) {
        try {
            val drawable = packageManager.getApplicationIcon(packageName)
            drawable.toBitmap(width = 96, height = 96).asImageBitmap()
        } catch (e: Exception) {
            null
        }
    }

    if (iconBitmap != null) {
        Image(
            bitmap = iconBitmap,
            contentDescription = null,
            modifier = Modifier.size(40.dp)
        )
    } else {
        Icon(
            imageVector = Icons.Default.Info,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun ExitIpCard(info: VyomIpInfo) {
    val flag = try {
        if (info.countryCode.length >= 2) {
            val codePoints = info.countryCode.uppercase()
            val firstChar = Character.codePointAt(codePoints, 0) - 0x41 + 0x1F1E6
            val secondChar = Character.codePointAt(codePoints, 1) - 0x41 + 0x1F1E6
            String(Character.toChars(firstChar)) + String(Character.toChars(secondChar))
        } else {
            ""
        }
    } catch (e: Exception) {
        ""
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tr("Информация о выходе (IP)", "Exit IP details"),
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.primary
                )
                if (flag.isNotEmpty()) {
                    Text(text = flag, fontSize = 24.sp)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.1f))
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = tr("IP-адрес:", "IP address:"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(text = info.ip, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = tr("Страна:", "Country:"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(text = "${info.country} (${info.countryCode})", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            if (info.region.isNotEmpty() || info.city.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = tr("Регион/Город:", "Region/City:"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val location = listOf(info.region, info.city).filter { it.isNotEmpty() }.joinToString(", ")
                    Text(text = location, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            if (info.isp.isNotEmpty() && info.isp != "Unknown") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = tr("Провайдер:", "Provider:"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(text = info.isp, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
    }
}
