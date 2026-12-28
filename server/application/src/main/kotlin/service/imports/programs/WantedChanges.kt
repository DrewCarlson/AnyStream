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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.wanted.WantedItems
import anystream.commands.WorkerOutcome
import anystream.commands.fold
import anystream.di.ServerScope
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderQuery
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.WantedVersionId
import anystream.models.api.AutomationPreview
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.WantedKey
import anystream.service.acquisition.TitleImporter
import anystream.service.acquisition.WantedLists
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** What the import needs of the wanted movies and shows. */
interface WantedChanges {
    /**
     * Adds a movie or show that the server doesn't have. Throws an [AcquisitionException] when that isn't possible.
     *
     * @param store adds it to a library.
     */
    suspend fun <T> add(
        id: RemoteId,
        userId: UserId?,
        store: suspend (MetadataId) -> T,
    ): T

    /** Brings the files and dates of the movies and shows up to date. */
    suspend fun refresh(ids: Collection<MetadataId>)

    /** The same for shows whose choices were stored. */
    suspend fun refreshShows(ids: Collection<MetadataId>)

    /**
     * Looks for a show by the ids that other services have for it. The title only helps to find it.
     *
     * @return its TMDB id, null when there is no such show or nobody answers.
     */
    suspend fun findShow(
        title: String,
        year: Int?,
        tvdbId: Int?,
        imdbId: String?,
    ): Int?

    /** Where TheTVDB has the episodes of a show. Null when that isn't known. */
    suspend fun findAiredOrder(showId: RemoteId): List<RemotePlace>?

    /** What would be downloaded for the versions. @param without episodes that aren't, although they are missing. */
    suspend fun preview(
        access: ContentAccess,
        versionIds: Collection<WantedVersionId>,
        without: Set<WantedKey> = emptySet(),
    ): AutomationPreview
}

/** Where an order has an episode, null when the show itself doesn't have it. */
class RemotePlace(
    val season: Int,
    val number: Int,
    val episodeId: RemoteId?,
)

private const val PROVIDER = "wire"
private const val TVDB = "tvdb"

@SingleIn(ServerScope::class)
@ContributesBinding(ServerScope::class)
@Inject
class StoredWantedChanges(
    private val items: WantedItems,
    private val lists: WantedLists,
    private val titles: TitleImporter,
    private val metadata: CoreMetadataService,
) : WantedChanges {
    override suspend fun <T> add(
        id: RemoteId,
        userId: UserId?,
        store: suspend (MetadataId) -> T,
    ): T = titles.import(id, userId, store)

    override suspend fun refresh(ids: Collection<MetadataId>) = items.refresh(ids)

    override suspend fun refreshShows(ids: Collection<MetadataId>) = items.refreshAll(ids)

    override suspend fun findShow(
        title: String,
        year: Int?,
        tvdbId: Int?,
        imdbId: String?,
    ): Int? {
        val query = ProviderQuery(
            mediaKind = MediaKind.TV,
            text = title,
            externalIds = ExternalIds(imdb = imdbId, tvdb = tvdbId),
            year = year,
            firstResultOnly = true,
        )
        val found = metadata
            .search(query)
            .valueOrNull()
            .orEmpty()
            .map { it.remoteId }
            .distinct()
        return found
            .singleOrNull()
            ?.takeIf { it.provider == PROVIDER }
            ?.id
            ?.toIntOrNull()
    }

    override suspend fun findAiredOrder(showId: RemoteId): List<RemotePlace>? =
        metadata
            .findOrders(showId)
            .valueOrNull()
            ?.others
            ?.find { it.source.equals(TVDB, ignoreCase = true) && it.kind == EpisodeOrderKind.AIRED }
            ?.episodes
            ?.map { RemotePlace(it.seasonNumber, it.episodeNumber, it.remoteId) }

    override suspend fun preview(
        access: ContentAccess,
        versionIds: Collection<WantedVersionId>,
        without: Set<WantedKey>,
    ): AutomationPreview = lists.preview(access, versionIds, without)
}

private fun <T> WorkerOutcome<T>.valueOrNull(): T? = fold({ it }, { null })
