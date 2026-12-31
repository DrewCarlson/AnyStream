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
package anystream.metadata.core.api

import anystream.commands.WorkerOutcome
import anystream.commands.map
import anystream.models.MediaKind
import anystream.models.RemoteId

/**
 * The DTO-only provider contract.
 *
 * Providers never write to the database, never touch on-disk image stores,
 * and never throw. Persistence is the job of the metadata-manager core.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.6.
 */
interface MetadataProvider {
    val id: ProviderId

    val mediaKinds: Set<MediaKind>

    suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>>

    suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord>

    /** Like [fetch], for a provider that would otherwise answer with an older copy. */
    suspend fun fetchCurrent(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = fetch(remoteId)

    /**
     * The show [showId] with its seasons and episodes arranged in the [order]. [ProviderRecord.TvShow.order] is null when the
     * provider returns the default order instead, because it doesn't have this one now. Episodes have the same ids in all orders.
     */
    suspend fun fetchInOrder(
        showId: RemoteId,
        order: String,
        isCurrent: Boolean = false,
    ): WorkerOutcome<ProviderRecord> = if (isCurrent) fetchCurrent(showId) else fetch(showId)

    /** All ways to arrange the episodes of the show [showId], null when the provider only knows one. */
    suspend fun findOrders(showId: RemoteId): WorkerOutcome<ProviderOrders?> = WorkerOutcome.Success(null)

    /**
     * The voice actors of the anime [remoteId] in the original language and in that of a dub. Null when the provider doesn't
     * have them.
     *
     * @param dubLanguage an ISO 639-1 code.
     */
    suspend fun findCast(
        remoteId: RemoteId,
        dubLanguage: String,
    ): WorkerOutcome<ProviderCast?> = WorkerOutcome.Success(null)

    /**
     * The pictures to choose from for a title, whose id is [remoteId] and that of its movie or show [rootId].
     * A provider that has more than those in its [ProviderRecord] can return all of them here.
     */
    suspend fun findImages(
        remoteId: RemoteId,
        rootId: RemoteId = remoteId,
    ): WorkerOutcome<List<ProviderImageSource>> = fetch(rootId).map { it.imagesOf(remoteId) }

    suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes>
}

private fun ProviderRecord.imagesOf(id: RemoteId): List<ProviderImageSource> =
    when (this) {
        is ProviderRecord.Movie -> images
        is ProviderRecord.TvShow -> if (remoteId == id) images else seasons.findImagesOf(id)
        is ProviderRecord.TvSeason -> if (remoteId == id) images else episodes.findImagesOf(id)
        is ProviderRecord.TvEpisode -> if (remoteId == id) images else emptyList()
    }

private fun List<ProviderRecord>.findImagesOf(id: RemoteId): List<ProviderImageSource> =
    firstNotNullOfOrNull { record -> record.imagesOf(id).ifEmpty { null } }.orEmpty()
