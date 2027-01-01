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
package anystream.service.subtitles

import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.db.TrackPreferencesDao
import anystream.di.ServerScope
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.UserId
import anystream.models.api.DownloadedSubtitle
import anystream.models.api.OnlineSubtitle
import anystream.models.api.SubtitleDownloads
import anystream.models.filename
import anystream.models.normalizeLanguage
import anystream.service.stream.StreamService
import anystream.service.stream.subtitle.SubtitleStore
import anystream.service.stream.subtitle.toTrack
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.nio.file.FileSystem

private const val DEFAULT_LANGUAGE = "eng"

/** Finds subtitles for videos and stores them for all players. */
@SingleIn(ServerScope::class)
@Inject
class SubtitleService(
    private val providers: SubtitleProviders,
    private val store: SubtitleStore,
    private val metadataDao: MetadataDao,
    private val showOrderDao: ShowOrderDao,
    private val trackPreferencesDao: TrackPreferencesDao,
    private val streamService: StreamService,
    private val fs: FileSystem,
) {
    /** Downloads are limited, so the same subtitle must not be requested twice. */
    private val downloadLock = Mutex()

    suspend fun findDownloads(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): SubtitleDownloads {
        val preferences = trackPreferencesDao.find(userId)
        return SubtitleDownloads(
            problem = providers.findProblem(),
            language = (preferences.subtitleLanguages + preferences.audioLanguages).firstNotNullOfOrNull(::normalizeLanguage)
                ?: DEFAULT_LANGUAGE,
            subtitles = store.find(mediaLinkId),
        )
    }

    /**
     * @param onlyCertain leaves out what could be for another episode, as the number of this one isn't known.
     * @throws SubtitleProviderException with a text for users.
     */
    suspend fun search(
        mediaLink: MediaLink,
        language: String,
        onlyCertain: Boolean = false,
    ): List<OnlineSubtitle> {
        val (query, isKnown) = createQuery(mediaLink, language)
        return providers.search(query).filter { isKnown || !onlyCertain || it.isExactMatch }
    }

    /** With whether it's a movie or the number of the episode is known. */
    private suspend fun createQuery(
        mediaLink: MediaLink,
        language: String,
    ): Pair<SubtitleQuery, Boolean> {
        val metadata = mediaLink.metadataId?.let { metadataDao.find(it) }
            ?: throw SubtitleProviderException("Match this file to a title to search for subtitles.")
        val isEpisode = metadata.mediaType == MediaType.TV_EPISODE
        val title = (if (isEpisode) metadata.rootId?.let { metadataDao.find(it) } else metadata)
            ?: throw SubtitleProviderException("Match this file to a show to search for subtitles.")
        val number = if (isEpisode) showOrderDao.findDefaultNumber(metadata) else null
        // The ids of a show say nothing without the number.
        val isKnown = !isEpisode || number != null
        val query = SubtitleQuery(
            language = language,
            fileName = mediaLink.filename,
            title = title.title.orEmpty(),
            year = title.firstAvailableAt?.run { toLocalDateTime(TimeZone.UTC).year },
            hash = mediaLink.filePath?.let { findMovieHash(fs.getPath(it)) },
            imdbId = title.imdbId?.takeIf { isKnown },
            tmdbId = title.tmdbId?.takeIf { it > 0 && isKnown },
            season = number?.season,
            episode = number?.episode,
        )
        return query to isKnown
    }

    /**
     * Store [subtitle] for [mediaLinkId], where players that are open can show it at once.
     *
     * @throws SubtitleProviderException with a text for users.
     */
    suspend fun download(
        mediaLinkId: MediaLinkId,
        subtitle: OnlineSubtitle,
    ): DownloadedSubtitle {
        val downloaded = downloadLock.withLock {
            store.findStored(mediaLinkId, subtitle) ?: store.add(mediaLinkId, subtitle, providers.download(subtitle))
        } ?: throw SubtitleProviderException("Couldn't read these subtitles. Try different ones.")
        streamService.addSubtitle(mediaLinkId, downloaded.toTrack(), store.findFile(downloaded))
        return downloaded
    }

    /** @return false when [mediaLinkId] has no such subtitle. */
    suspend fun delete(
        mediaLinkId: MediaLinkId,
        id: String,
    ): Boolean = store.delete(mediaLinkId, id)
}
