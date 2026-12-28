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
package anystream.service.imports.programs

import anystream.acquisition.migration.ArrProfile
import anystream.acquisition.migration.CleanText
import anystream.models.ImportProgram
import anystream.service.imports.ImportException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlin.time.Instant

private const val PAGE_SIZE = 1000
private const val MAX_BLOCKED = 20_000

@Serializable
internal class ProgramStatus(
    val appName: String,
    @Serializable(CleanText::class)
    val instanceName: String? = null,
    @Serializable(CleanText::class)
    val version: String,
)

@Serializable
internal class ArrDelay(
    val preferredProtocol: String = "",
    val enableUsenet: Boolean = true,
    val enableTorrent: Boolean = true,
    val usenetDelay: Int = 0,
    val torrentDelay: Int = 0,
    val order: Int = 0,
    val tags: List<Int> = emptyList(),
)

@Serializable
internal class ArrFolder(
    val path: String,
)

@Serializable
internal class ArrClient(
    @Serializable(CleanText::class)
    val name: String = "",
    val enable: Boolean = false,
    val protocol: String = "",
    val fields: ProgramFields = ProgramFields(),
) {
    /** Each program has names of its own for them. */
    val categories: List<String>
        get() = listOf(FIELD_CATEGORY, FIELD_IMPORTED_CATEGORY, FIELD_SHOW_CATEGORY, FIELD_IMPORTED_SHOW_CATEGORY).mapNotNull(fields::text)
}

@Serializable
internal class ArrSite(
    val id: Int,
    @Serializable(CleanText::class)
    val name: String,
    val enableRss: Boolean = false,
    val enableAutomaticSearch: Boolean = false,
    val enableInteractiveSearch: Boolean = false,
    val priority: Int = 25,
    val protocol: String = "",
    val fields: ProgramFields = ProgramFields(),
)

@Serializable
private class ArrReleaseProfile(
    val enabled: Boolean = false,
)

@Serializable
internal class ArrBlocked(
    val id: Int,
    val movieId: Int = 0,
    val seriesId: Int = 0,
    @Serializable(CleanText::class)
    val sourceTitle: String = "",
    val date: Instant? = null,
    val protocol: String = "",
)

@Serializable
private class ArrPage<T>(
    val records: List<T>,
    val totalRecords: Int = 0,
)

@Serializable
private class ArrQueue(
    /** Without downloads that belong to nothing, which may never end. */
    val count: Int? = null,
    val totalCount: Int = 0,
)

/** What the programs for movies and shows have in common. */
internal class ArrSettings(
    val status: ProgramStatus,
    val profiles: List<ArrProfile>,
    val waitMinutes: Int,
    val hasReleaseProfiles: Boolean,
    val sites: List<ArrSite>,
)

/** Called with what is done, and with the total when it is known. */
internal typealias ProgramProgress = (step: String, done: Int, total: Int?) -> Unit

/** Reads what Radarr and Sonarr answer alike. */
internal class ArrProgram(
    private val connection: ProgramConnection,
    private val program: ImportProgram,
    private val oldestVersion: Int,
) {
    /** @throws ImportException when it's something else. */
    suspend fun findStatus(): ProgramStatus =
        connection.get(ProgramPath.STATUS, ProgramStatus.serializer()).also { it.require(program, oldestVersion) }

    suspend fun findProfiles(): List<ArrProfile> = connection.getList(ProgramPath.PROFILES, ArrProfile.serializer())

    suspend fun findFolders(): List<ArrFolder> = connection.getList(ProgramPath.FOLDERS, ArrFolder.serializer())

    suspend fun findClients(): List<ArrClient> = connection.getList(ProgramPath.CLIENTS, ArrClient.serializer())

    suspend fun countDownloads(): Int = connection.get(ProgramPath.QUEUE, ArrQueue.serializer()).run { count ?: totalCount }

    /** How long it waits for a better release, by the rule for all titles. */
    suspend fun findWaitMinutes(): Int {
        val delay = connection
            .getList(ProgramPath.DELAYS, ArrDelay.serializer())
            .filter { it.tags.isEmpty() }
            .maxByOrNull { it.order } ?: return 0
        val prefersUsenet = delay.preferredProtocol.equals("usenet", ignoreCase = true)
        val usesUsenet = if (prefersUsenet) delay.enableUsenet else !delay.enableTorrent
        return (if (usesUsenet) delay.usenetDelay else delay.torrentDelay).coerceAtLeast(0)
    }

    suspend fun readSettings(onProgress: ProgramProgress): ArrSettings {
        onProgress("Reading the settings", 0, null)
        return ArrSettings(
            status = findStatus(),
            profiles = findProfiles(),
            waitMinutes = findWaitMinutes(),
            hasReleaseProfiles = connection
                .getList(ProgramPath.RELEASE_PROFILES, ArrReleaseProfile.serializer())
                .any { it.enabled },
            sites = connection.getList(ProgramPath.SITES, ArrSite.serializer()),
        )
    }

    suspend fun readBlocked(onProgress: ProgramProgress): List<ArrBlocked> =
        buildList {
            forEachPage(ProgramPath.BLOCKED, ArrBlocked.serializer(), MAX_BLOCKED) { records, total ->
                addAll(records)
                onProgress("Reading the blocked releases", size, total)
            }
        }

    /** The newest first. Older ones than the [limit] are left out. */
    suspend fun <T> forEachPage(
        path: ProgramPath,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any> = emptyMap(),
        block: (records: List<T>, total: Int) -> Unit,
    ) {
        val answer: DeserializationStrategy<ArrPage<T>> = ArrPage.serializer(element)
        val order = mapOf("pageSize" to PAGE_SIZE, "sortKey" to "date", "sortDirection" to "descending")
        var read = 0
        var page = 1
        while (read < limit) {
            val result = connection.get(path, answer, parameters + order + ("page" to page))
            if (result.records.isEmpty()) return
            read += result.records.size
            block(result.records, result.totalRecords.coerceAtMost(limit))
            if (read >= result.totalRecords) return
            page++
        }
    }
}

/** @throws ImportException when another program answers, or one that is too old. */
internal fun ProgramStatus.require(
    program: ImportProgram,
    oldestVersion: Int,
) {
    if (!appName.equals(program.label, ignoreCase = true)) {
        throw ImportException("${appName.take(50)} is at this address, not ${program.label}.")
    }
    val major = version.substringBefore('.').toIntOrNull()
    if (program == ImportProgram.SONARR && major != null && major < oldestVersion) {
        throw ImportException("This Sonarr is too old. Version $oldestVersion or newer is needed.")
    }
    if (major == null || major < oldestVersion) throw ImportException("This version of ${program.label} isn't supported yet.")
}
