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

import anystream.acquisition.migration.SonarrHistory
import anystream.acquisition.migration.SonarrNames
import anystream.acquisition.migration.SonarrReader
import anystream.acquisition.migration.SonarrRequests
import anystream.acquisition.migration.SonarrShow
import anystream.acquisition.migration.SonarrShowDetails
import anystream.acquisition.migration.SonarrSource
import anystream.models.ImportProgram
import anystream.service.imports.ImportException
import kotlinx.serialization.KSerializer

private const val OLDEST_SONARR = 4

/** Everything that is compared with the server. */
internal class SonarrData(
    val settings: ArrSettings,
    val shows: List<SonarrShowDetails>,
    val names: SonarrNames,
    val blocked: List<ArrBlocked>,
    val history: SonarrHistory,
    /** Of shows that aren't monitored and have no files. Nothing else was read of them. */
    val ignored: List<SonarrShow>,
)

/** Sonarr 4 and newer. */
internal class SonarrProgram(
    private val connection: ProgramConnection,
) {
    val arr = ArrProgram(connection, ImportProgram.SONARR, OLDEST_SONARR)
    val reader = SonarrReader(Requests(connection, arr))

    /** @throws ImportException when it's something else. */
    suspend fun findStatus(): ProgramStatus = arr.findStatus()

    /** @param isKnown whether a show was imported before, also by its TheTVDB id. */
    suspend fun readAll(
        isKnown: (tvdbId: Int) -> Boolean,
        onProgress: ProgramProgress,
    ): SonarrData {
        val settings = arr.readSettings(onProgress)
        val names = connection.get(ProgramPath.NAMES, SonarrNames.serializer())
        onProgress("Reading the shows", 0, null)
        val (used, ignored) = reader.findShows().let { all ->
            val used = all.findUsed()
            all.partition { it in used || isKnown(it.tvdbId) }
        }
        val shows = reader.readShows(used, onProgress)
        return SonarrData(
            settings = settings,
            shows = shows,
            names = names,
            blocked = arr.readBlocked(onProgress),
            history = reader.readHistory(shows, onProgress),
            ignored = ignored,
        )
    }
}

/** Those that are monitored or have files. Others are only listed there. */
internal fun List<SonarrShow>.findUsed(): Set<SonarrShow> {
    val withFiles = findWithFiles()
    return filterTo(mutableSetOf()) { it.monitored || it in withFiles }
}

/** Sonarr says nothing about the files of a show without episodes. When it says nothing about any show, all of them can have files. */
internal fun List<SonarrShow>.findWithFiles(): Set<SonarrShow> {
    val isUnknown = none { it.statistics != null }
    return filterTo(mutableSetOf()) { show -> isUnknown || (show.statistics?.episodeFileCount ?: 0) > 0 }
}

private class Requests(
    private val connection: ProgramConnection,
    private val arr: ArrProgram,
) : SonarrRequests {
    override suspend fun <T> getList(
        source: SonarrSource,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any>,
    ): List<T> = connection.getList(source.path, element, limit, parameters)

    override suspend fun <T> forEachPage(
        source: SonarrSource,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any>,
        block: (records: List<T>, total: Int) -> Unit,
    ) = arr.forEachPage(source.path, element, limit, parameters, block)

    private val SonarrSource.path: ProgramPath
        get() = when (this) {
            SonarrSource.SHOWS -> ProgramPath.SHOWS
            SonarrSource.EPISODES -> ProgramPath.EPISODES
            SonarrSource.FILES -> ProgramPath.EPISODE_FILES
            SonarrSource.HISTORY -> ProgramPath.HISTORY
        }
}
