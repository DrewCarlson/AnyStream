/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import anystream.LocalAnyStreamClient
import anystream.components.activity.ActivityCard
import anystream.models.api.NetworkLinkType
import anystream.models.api.NetworkStats
import anystream.models.api.ServerStats
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsStatGrid
import anystream.screens.settings.StatCardData
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@Composable
fun DashboardSection() {
    val client = LocalAnyStreamClient.current
    val serverUrl by client.core.serverUrlFlow.collectAsState()
    val updates by client.admin.serverStats.collectAsState()
    val first = rememberLoaded { client.admin.getServerStats() }
    // The updates start with zeros and take a few seconds.
    val stats = updates.takeIf { it.memory.totalBytes > 0 } ?: first.value
    val host = serverUrl?.substringAfter("://")?.trimEnd('/')

    SettingsSection(
        title = "Dashboard",
        subtitle = listOfNotNull(host, stats?.let { formatUptime(it.processUptime) }).joinToString(" · "),
    ) {
        HealthOverview(hasDetails = false)
        NowPlaying()
        ActivityCard()
        SettingsGroup("System") {
            if (stats == null && first.hasFailed) {
                LoadingState(first, "Couldn't load the server status.")
            } else {
                SettingsStatGrid(stats?.let(::statCards), count = 4)
            }
        }
    }
}

private fun statCards(stats: ServerStats): List<StatCardData> =
    listOf(
        StatCardData(
            label = "CPU",
            value = "${stats.cpu.utilizationPercent.roundToInt()}%",
            sub = cpuSubtitle(stats),
        ),
        StatCardData(
            label = "Memory",
            value = "${formatMemory(stats.memory.usedBytes)} of ${formatMemory(stats.memory.totalBytes)}",
            sub = "${formatMemory(stats.memory.processBytes)} by AnyStream",
        ),
        StatCardData(
            label = "Storage",
            value = "${formatBytes(stats.storage.availableBytes)} free",
            sub = "of ${formatBytes(stats.storage.totalBytes)}",
        ),
        StatCardData(
            label = "Network",
            // Sending is what a server for videos mostly does.
            value = "${formatBitrate(stats.network.bytesPerSecondSent)} sent",
            sub = "${formatBitrate(stats.network.bytesPerSecondReceived)} received · ${networkSubtitle(stats.network)}",
        ),
    )

private fun cpuSubtitle(stats: ServerStats): String {
    val cores = stats.cpu.physicalCores
    return listOf(stats.cpu.name, if (cores == 1) "1 core" else "$cores cores").filter { it.isNotBlank() }.joinToString(" · ")
}

private fun networkSubtitle(net: NetworkStats): String {
    if (net.interfaceName.isBlank()) return "Not connected"
    val typeLabel = when (net.linkType) {
        NetworkLinkType.WIFI -> "Wi-Fi"
        NetworkLinkType.ETHERNET -> "Ethernet"
        NetworkLinkType.LOOPBACK -> "This computer only"
        NetworkLinkType.UNKNOWN -> net.interfaceName
    }
    return listOf(typeLabel, formatLinkSpeed(net.linkSpeedBps))
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

internal fun formatBytes(bytes: Long): String = formatSize(bytes, 1000.0)

/** Memory is sold in powers of two, unlike disks. */
private fun formatMemory(bytes: Long): String = formatSize(bytes, 1024.0)

private fun formatSize(
    bytes: Long,
    step: Double,
): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= step && unitIndex < units.lastIndex) {
        value /= step
        unitIndex++
    }
    val formatted = when {
        value >= 100 -> value.roundToInt().toString()
        value >= 10 -> ((value * 10).roundToInt() / 10.0).toString()
        else -> ((value * 100).roundToInt() / 100.0).toString()
    }
    return "$formatted ${units[unitIndex]}"
}

private fun formatLinkSpeed(bps: Long): String {
    if (bps <= 0L) return ""
    return when {
        bps >= 1_000_000_000L -> "${bps / 1_000_000_000L} Gbps"
        bps >= 1_000_000L -> "${bps / 1_000_000L} Mbps"
        bps >= 1_000L -> "${bps / 1_000L} kbps"
        else -> "$bps bps"
    }
}

private fun formatBitrate(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 bps"
    val bitsPerSec = bytesPerSec * 8.0
    val (value, unit) = when {
        bitsPerSec >= 1_000_000_000.0 -> bitsPerSec / 1_000_000_000.0 to "Gbps"
        bitsPerSec >= 1_000_000.0 -> bitsPerSec / 1_000_000.0 to "Mbps"
        bitsPerSec >= 1_000.0 -> bitsPerSec / 1_000.0 to "kbps"
        else -> bitsPerSec to "bps"
    }
    val formatted = when {
        value >= 100 -> value.roundToInt().toString()
        value >= 10 -> ((value * 10).roundToInt() / 10.0).toString()
        else -> ((value * 100).roundToInt() / 100.0).toString()
    }
    return "$formatted $unit"
}

private fun formatUptime(duration: Duration): String {
    if (duration <= 1.minutes) return "Just started"
    val days = duration.inWholeDays
    val hours = duration.inWholeHours % 24
    val minutes = duration.inWholeMinutes % 60
    return when {
        days > 0 -> "Running for $days d $hours h"
        hours > 0 -> "Running for $hours h $minutes min"
        else -> "Running for $minutes min"
    }
}
