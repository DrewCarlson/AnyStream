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
package anystream.models.api

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO

@Poko
@Serializable
class ServerStats(
    val cpu: CpuStats = CpuStats(),
    val memory: MemoryStats = MemoryStats(),
    val storage: StorageStats = StorageStats(),
    val network: NetworkStats = NetworkStats(),
    val processUptime: Duration = ZERO,
)

@Poko
@Serializable
class CpuStats(
    val name: String = "",
    val physicalCores: Int = 0,
    val logicalCores: Int = 0,
    val utilizationPercent: Double = 0.0,
)

@Poko
@Serializable
class MemoryStats(
    val totalBytes: Long = 0L,
    val usedBytes: Long = 0L,
    val processBytes: Long = 0L,
)

@Poko
@Serializable
class StorageStats(
    val totalBytes: Long = 0L,
    val availableBytes: Long = 0L,
)

@Poko
@Serializable
class NetworkStats(
    val interfaceName: String = "",
    val displayName: String = "",
    val bytesPerSecondReceived: Long = 0L,
    val bytesPerSecondSent: Long = 0L,
    val linkSpeedBps: Long = 0L,
    val linkType: NetworkLinkType = NetworkLinkType.UNKNOWN,
)

@Serializable
enum class NetworkLinkType {
    ETHERNET,
    WIFI,
    LOOPBACK,
    UNKNOWN,
}
