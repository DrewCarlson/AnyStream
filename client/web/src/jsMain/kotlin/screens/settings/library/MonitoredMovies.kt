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
package anystream.screens.settings.library

import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WantedVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** How many are asked for at the same time. */
private const val CONCURRENT_REQUESTS = 5

/**
 * What deleting the only files of movies means for the downloads that the server starts itself.
 *
 * @param ids those that are monitored, with those that nobody knows it of.
 * @param managedBy the program that takes care of at least one of them and could download it again.
 */
internal class MonitoredMovies(
    val ids: List<MetadataId>,
    val managedBy: String?,
    val hasFailed: Boolean,
)

/** Those of [ids] that the server or another program looks for. */
internal suspend fun AnyStreamClient.findMonitored(ids: List<MetadataId>): MonitoredMovies {
    val requests = Semaphore(CONCURRENT_REQUESTS)
    val versions = coroutineScope { ids.map { id -> async { requests.withPermit { findVersions(id) } } }.awaitAll() }
    val monitored = ids.zip(versions).filter { (_, found) -> found == null || found.any { it.isMonitored && it.managedBy == null } }
    return MonitoredMovies(
        ids = monitored.map { it.first },
        managedBy = versions.firstNotNullOfOrNull { found -> found?.firstNotNullOfOrNull { it.managedBy } },
        hasFailed = null in versions,
    )
}

/** Null when it couldn't be loaded. */
private suspend fun AnyStreamClient.findVersions(id: MetadataId): List<WantedVersion>? =
    try {
        // Only movies have a state.
        acquisitions
            .getWanted(id)
            ?.versions
            .orEmpty()
            .filter { it.status != null }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

internal suspend fun AnyStreamClient.stopMonitoring(ids: List<MetadataId>) =
    acquisitions.updateMonitoring(UpdateMonitoringBody(ids, isMonitored = false))
