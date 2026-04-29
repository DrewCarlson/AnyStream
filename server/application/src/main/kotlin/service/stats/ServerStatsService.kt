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
package anystream.service.stats

import anystream.di.ServerScope
import anystream.models.api.CpuStats
import anystream.models.api.MemoryStats
import anystream.models.api.NetworkLinkType
import anystream.models.api.NetworkStats
import anystream.models.api.ServerStats
import anystream.models.api.StorageStats
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import oshi.SystemInfo
import oshi.hardware.CentralProcessor
import oshi.hardware.NetworkIF
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

@SingleIn(ServerScope::class)
@Inject
class ServerStatsService(
    private val trafficMeter: ServerTrafficMeter,
) {
    private val systemInfo = SystemInfo()
    private val hardware = systemInfo.hardware
    private val os = systemInfo.operatingSystem
    private val processor: CentralProcessor = hardware.processor
    private val clock = Clock.System

    @Volatile
    private var previousTicks: LongArray = processor.systemCpuLoadTicks

    @Volatile
    private var previousTraffic: TrafficTick? = null

    fun snapshot(): ServerStats {
        return ServerStats(
            cpu = readCpu(),
            memory = readMemory(),
            storage = readStorage(),
            network = readNetwork(),
            processUptime = ManagementFactory.getRuntimeMXBean().uptime.milliseconds,
        )
    }

    private fun readCpu(): CpuStats {
        val utilization = processor.getSystemCpuLoadBetweenTicks(previousTicks) * 100.0
        previousTicks = processor.systemCpuLoadTicks
        return CpuStats(
            name = processor.processorIdentifier.name.trim(),
            physicalCores = processor.physicalProcessorCount,
            logicalCores = processor.logicalProcessorCount,
            utilizationPercent = utilization.coerceIn(0.0, 100.0),
        )
    }

    private fun readMemory(): MemoryStats {
        val memory = hardware.memory
        val process = os.getProcess(os.processId)
        return MemoryStats(
            totalBytes = memory.total,
            usedBytes = memory.total - memory.available,
            processBytes = process?.residentSetSize ?: 0L,
        )
    }

    private fun readStorage(): StorageStats {
        // TODO: Report process holding fs and media storage dirs
        val store = runCatching {
            val root = Paths.get(".").toAbsolutePath().root ?: Paths.get("/")
            Files.getFileStore(root)
        }.getOrNull() ?: return StorageStats()
        return StorageStats(
            totalBytes = store.totalSpace,
            availableBytes = store.usableSpace,
        )
    }

    private data class TrafficTick(
        val receivedBytes: Long,
        val sentBytes: Long,
        val timestampMillis: Long,
    )

    private fun readNetwork(): NetworkStats {
        val primary = hardware.networkIFs
            .also { ifs -> ifs.forEach { it.updateAttributes() } }
            .filter { it.queryNetworkInterface().isUp && !it.queryNetworkInterface().isLoopback }
            .maxByOrNull { it.bytesRecv + it.bytesSent }

        val (rxRate, txRate) = sampleProcessTrafficRates()

        if (primary == null) {
            return NetworkStats(
                bytesPerSecondReceived = rxRate,
                bytesPerSecondSent = txRate,
            )
        }
        return NetworkStats(
            interfaceName = primary.name,
            displayName = primary.displayName,
            bytesPerSecondReceived = rxRate,
            bytesPerSecondSent = txRate,
            linkSpeedBps = primary.speed,
            linkType = classifyLinkType(primary),
        )
    }

    private fun sampleProcessTrafficRates(): Pair<Long, Long> {
        val totals = trafficMeter.totals()
        val now = clock.now().toEpochMilliseconds()
        val prev = previousTraffic
        previousTraffic = TrafficTick(totals.receivedBytes, totals.sentBytes, now)

        if (prev == null) return 0L to 0L
        val elapsedSeconds = (now - prev.timestampMillis) / 1_000.0
        if (elapsedSeconds <= 0.0) return 0L to 0L
        val rxRate = ((totals.receivedBytes - prev.receivedBytes).coerceAtLeast(0L) / elapsedSeconds).toLong()
        val txRate = ((totals.sentBytes - prev.sentBytes).coerceAtLeast(0L) / elapsedSeconds).toLong()
        return rxRate to txRate
    }

    private fun classifyLinkType(iface: NetworkIF): NetworkLinkType {
        val nif = iface.queryNetworkInterface()
        if (nif.isLoopback) return NetworkLinkType.LOOPBACK
        val lowerName = (iface.name + " " + iface.displayName).lowercase()
        return when {
            WIFI_TOKENS.any { it in lowerName } -> NetworkLinkType.WIFI
            ETHERNET_TOKENS.any { it in lowerName } -> NetworkLinkType.ETHERNET
            else -> NetworkLinkType.UNKNOWN
        }
    }

    private companion object {
        val WIFI_TOKENS = listOf("wi-fi", "wifi", "wlan", "wireless", "airport", "802.11")
        val ETHERNET_TOKENS = listOf("ethernet", "eth", "lan", "en0", "en1")
    }
}
