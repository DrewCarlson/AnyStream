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

import anystream.acquisition.migration.CleanText
import anystream.models.ImportProgram
import anystream.service.imports.ImportException
import kotlinx.serialization.Serializable

private const val OLDEST_PROWLARR = 1

@Serializable
internal class ProwlarrSite(
    val id: Int,
    @Serializable(CleanText::class)
    val name: String,
    val enable: Boolean = false,
    val indexerUrls: List<String> = emptyList(),
    val definitionName: String = "",
    val priority: Int = 25,
    val protocol: String = "",
    val appProfileId: Int = 0,
    val fields: ProgramFields = ProgramFields(),
)

@Serializable
internal class ProwlarrAppProfile(
    val id: Int,
    val minimumSeeders: Int = 0,
)

internal class ProwlarrData(
    val status: ProgramStatus,
    val sites: List<ProwlarrSite>,
    val appProfiles: List<ProwlarrAppProfile>,
)

/** Prowlarr 1 and newer. */
internal class ProwlarrProgram(
    private val connection: ProgramConnection,
) {
    /** @throws ImportException when it's something else. */
    suspend fun findStatus(): ProgramStatus =
        connection
            .get(ProgramPath.PROWLARR_STATUS, ProgramStatus.serializer())
            .also { it.require(ImportProgram.PROWLARR, OLDEST_PROWLARR) }

    suspend fun readAll(onProgress: ProgramProgress): ProwlarrData {
        onProgress("Reading the sites", 0, null)
        return ProwlarrData(
            status = findStatus(),
            sites = connection.getList(ProgramPath.PROWLARR_SITES, ProwlarrSite.serializer()),
            appProfiles = connection.getList(ProgramPath.APP_PROFILES, ProwlarrAppProfile.serializer()),
        )
    }
}
