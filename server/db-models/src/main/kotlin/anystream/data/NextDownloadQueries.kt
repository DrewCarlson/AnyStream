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
package anystream.data

import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.WatchedMediaDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Episode
import anystream.models.MediaLink
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.NextDownloads
import anystream.models.isDisc
import anystream.models.toTvEpisodeModel
import anystream.models.toTvShowModel
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** What users watch next, for devices that keep it for the time without a connection. */
@SingleIn(ServerScope::class)
@Inject
class NextDownloadQueries(
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val watchedMediaDao: WatchedMediaDao,
) {
    /**
     * The files of the next episodes that weren't watched after the one that was watched last, without specials. Null when
     * the user can't see the show.
     *
     * @param count how many files, which can have several episodes.
     */
    suspend fun find(
        showId: MetadataId,
        userId: UserId,
        access: ContentAccess,
        count: Int,
    ): NextDownloads? {
        val show = metadataDao.find(showId, access)?.takeIf { it.mediaType == MediaType.TV_SHOW } ?: return null
        val episodes = metadataDao
            .findAllByRootIdAndType(show.id, MediaType.TV_EPISODE)
            .map(Metadata::toTvEpisodeModel)
            .filter { it.seasonNumber != 0 }
            .sortedWith(EPISODE_ORDER)
        val watchedAt = watchedMediaDao.findWatchedAt(userId, episodes.map(Episode::id))
        // Those of a season that was marked as watched have the same time.
        val last = episodes.withIndex().filter { it.value.id in watchedAt }.maxWithOrNull(
            compareBy<IndexedValue<Episode>>({ watchedAt.getValue(it.value.id) }, { it.index }),
        )
        val links = mediaLinkDao
            .findFilesToPlay(episodes.map(Episode::id), access, userId)
            // Only the server can play discs.
            .filter { it.descriptor == Descriptor.VIDEO && it.type == MediaLinkType.LOCAL && !it.isDisc }
        val files = links.groupBy(MediaLink::metadataId)
        val episodeIds = links.groupBy(MediaLink::id, MediaLink::metadataId)
        return NextDownloads(
            show = show.toTvShowModel(),
            files = episodes
                .drop(if (last == null) 0 else last.index + 1)
                .filter { it.id !in watchedAt }
                .mapNotNull { files[it.id]?.first()?.id }
                .distinct()
                .take(count)
                .map { id -> NextDownloads.File(id, episodes.filter { it.id in episodeIds.getValue(id) }) },
            watched = episodeIds.filterValues { ids -> ids.all { it in watchedAt } }.keys,
        )
    }
}
