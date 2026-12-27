/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.NetworkLinkType
import anystream.models.api.NetworkStats
import anystream.models.api.ServerStats
import anystream.presentation.account.count
import anystream.presentation.core.LastLoaded
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val BYTES_PER_GB = 1024.0 * 1024 * 1024

/** Whether the server works, and what it needs. The log is only on web. */
data class HealthModel(
    override val isForbidden: Boolean = false,
    /** Like "Everything works", null until it is known. */
    val summary: String? = null,
    /** Those that need somebody are first. */
    val checks: List<HealthCheck>? = null,
    val isChecking: Boolean = false,
    val hasFailed: Boolean = false,
    val checkedAt: Instant? = null,
    /** Null until they are loaded. */
    val system: List<SystemRow>? = null,
    val hasSystemFailed: Boolean = false,
    /** Where a browser shows this page with the log. */
    val webAddress: String? = null,
    val onCheckAgain: () -> Unit = {},
) : OverviewPageModel {
    /** Those that aren't all right. */
    val problems: List<HealthCheck> get() = checks.orEmpty().filter { it.status != HealthStatus.OK }

    companion object {
        const val CHECK_AGAIN = "Check again"
        const val CHECKING = "Checking…"
        const val FAILED = "Couldn't check the server."
        const val SYSTEM = "System"
        const val SYSTEM_FAILED = "Couldn't load the numbers of the server."
        const val LOG = "Log"
    }
}

data class SystemRow(
    val title: String,
    val value: String,
    val help: String? = null,
)

/** For those who configure the server. */
@Composable
fun health(client: AnyStreamClient): HealthModel = health(client, remember(client) { LastLoaded() })

private class CheckedHealth(
    val checks: List<HealthCheck>,
    val checkedAt: Instant,
)

@Composable
internal fun health(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
): HealthModel {
    val scope = rememberCoroutineScope()
    val health = lastLoaded.at("checks").rememberServerContent { CheckedHealth(client.admin.getHealth(), Clock.System.now()) }
    val first = lastLoaded.at("system").rememberServerContent(client.admin::getServerStats)
    var isChecking by remember { mutableStateOf(false) }

    // The server starts FFmpeg and looks at all folders each time.
    suspend fun check() {
        if (isChecking) return
        isChecking = true
        try {
            health.load()
        } finally {
            isChecking = false
        }
    }
    LaunchedEffect(health) { check() }
    LaunchedEffect(first) { first.load() }

    val updates by client.admin.serverStats.collectAsState()
    // The updates start with zeros and take a few seconds.
    val stats = updates.takeIf { it.memory.totalBytes > 0 } ?: first.value
    val address by client.core.serverUrlFlow.collectAsState()
    val loaded = health.value
    return HealthModel(
        isForbidden = health.isForbidden,
        summary = loaded?.checks?.summary,
        checks = remember(loaded) { loaded?.checks?.sortedBy { it.order } },
        isChecking = isChecking,
        hasFailed = health.hasFailed,
        checkedAt = loaded?.checkedAt,
        system = remember(stats, address) { stats?.toRows(address) },
        hasSystemFailed = stats == null && first.hasFailed,
        webAddress = address?.let { "$it/settings/overview/health" },
        onCheckAgain = { scope.launch { check() } },
    )
}

private val HealthCheck.order: Int
    get() = when (status) {
        HealthStatus.ERROR -> 0
        HealthStatus.WARNING, null -> 1
        HealthStatus.OK -> 2
    }

/** @param address of the server. */
internal fun ServerStats.toRows(address: String?): List<SystemRow> =
    listOf(
        SystemRow(address?.substringAfter("://")?.trimEnd('/') ?: "Server", uptimeLabel(processUptime)),
        SystemRow(
            title = "CPU",
            value = "${cpu.utilizationPercent.roundToInt()}%",
            help = listOfNotNull(cpu.name.ifBlank { null }, cpu.physicalCores.takeIf { it > 0 }?.let { count(it.toLong(), "core") })
                .joinToString(" · ")
                .ifEmpty { null },
        ),
        SystemRow(
            title = "Memory",
            value = "${gigabytes(memory.usedBytes)} of ${gigabytes(memory.totalBytes)} GB",
            help = "${gigabytes(memory.processBytes)} GB used by AnyStream",
        ),
        SystemRow(
            title = "Network",
            // Sending is what a server for videos mostly does.
            value = "${mbpsLabel(network.bytesPerSecondSent * 8)} sent",
            help = "${mbpsLabel(network.bytesPerSecondReceived * 8)} received · ${network.connectionLabel}",
        ),
    )

/** Memory is sold in powers of two, unlike disks. */
private fun gigabytes(bytes: Long): String {
    val tenths = (bytes / BYTES_PER_GB * 10).roundToInt()
    return if (tenths % 10 == 0 || tenths >= 1000) "${(tenths / 10.0).roundToInt()}" else "${tenths / 10}.${tenths % 10}"
}

private val NetworkStats.connectionLabel: String
    get() {
        if (interfaceName.isBlank()) return "Not connected"
        val type = when (linkType) {
            NetworkLinkType.WIFI -> "Wi-Fi"
            NetworkLinkType.ETHERNET -> "Ethernet"
            NetworkLinkType.LOOPBACK -> "This computer only"
            NetworkLinkType.UNKNOWN -> interfaceName
        }
        val speed = when {
            linkSpeedBps < 1_000_000 -> null
            linkSpeedBps % 1_000_000_000 == 0L -> "${linkSpeedBps / 1_000_000_000} Gbps"
            else -> mbpsLabel(linkSpeedBps)
        }
        return listOfNotNull(type, speed).joinToString()
    }

private fun uptimeLabel(uptime: Duration): String =
    when {
        uptime < 2.minutes -> "Just started"
        uptime < 1.hours -> "Running for ${count(uptime.inWholeMinutes, "minute")}"
        uptime < 1.days -> "Running for ${count(uptime.inWholeHours, "hour")}"
        else -> "Running for ${count(uptime.inWholeDays, "day")}"
    }
