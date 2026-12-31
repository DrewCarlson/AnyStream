/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.stream

import anystream.db.TitleTracks
import anystream.models.*
import anystream.models.ORIGINAL_LANGUAGE
import anystream.models.TrackPreferences
import java.nio.file.Path
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

interface StreamServiceQueries {
    suspend fun fetchUsersByIds(ids: List<UserId>): List<User>

    suspend fun fetchMovieById(id: MetadataId): Movie?

    suspend fun fetchEpisodeById(id: MetadataId): Pair<Episode, TvShow>?

    suspend fun fetchShowById(id: MetadataId): TvShow?

    /** Of a track or audiobook. */
    suspend fun fetchAudioTitle(id: MetadataId): AudioTitle?

    /** What applies to a user who signed in with [permissions]. */
    suspend fun fetchAccess(
        userId: UserId,
        permissions: Set<Permission>,
    ): ContentAccess

    suspend fun fetchMediaLink(
        mediaLinkId: MediaLinkId,
        access: ContentAccess,
    ): MediaLink?

    /** The movie or episodes in a file. */
    suspend fun fetchTitleIds(mediaLinkId: MediaLinkId): List<MetadataId>

    /** The other files of the same movie or episode that the user can see, and of the same title for extras. */
    suspend fun fetchRelatedFiles(
        mediaLink: MediaLink,
        access: ContentAccess,
    ): List<MediaLink>

    /** Like [fetchRelatedFiles] by the ids of [mediaLinks]. */
    suspend fun fetchAllRelatedFiles(
        mediaLinks: List<MediaLink>,
        access: ContentAccess,
    ): Map<MediaLinkId, List<MediaLink>>

    /** Files that the user can see, also missing ones. */
    suspend fun fetchMediaLinksById(
        mediaLinkIds: List<MediaLinkId>,
        access: ContentAccess,
    ): List<MediaLink>

    /** Subtitles from online providers, which are not next to the video. */
    suspend fun fetchDownloadedSubtitles(mediaLinkId: MediaLinkId): Map<SubtitleTrack, Path>

    /** By [mediaLinkIds], without files that have none. */
    suspend fun fetchDownloadedSubtitles(mediaLinkIds: Collection<MediaLinkId>): Map<MediaLinkId, Map<SubtitleTrack, Path>>

    /** What was found by analyzing this version of a file, see [fileVersion]. */
    suspend fun fetchDetectedMarkers(
        mediaLinkId: MediaLinkId,
        fileVersion: String,
    ): List<MediaMarker>

    /** By the ids of [fileVersions], without files that have none. */
    suspend fun fetchDetectedMarkers(fileVersions: Map<MediaLinkId, String>): Map<MediaLinkId, List<MediaMarker>>

    /** The files that were converted from this version of a file in advance, with the quality that they were ordered in. */
    suspend fun fetchPreparedFiles(
        mediaLinkId: MediaLinkId,
        fileVersion: String,
    ): Map<Path, VideoQuality>

    suspend fun fetchTrackPreferences(userId: UserId): TrackPreferences

    /** An ISO 639 code of a movie or show, null when it isn't known. */
    suspend fun fetchOriginalLanguage(titleId: MetadataId): String?

    /** @param titleId of a movie or show. */
    suspend fun fetchTitleTracks(
        userId: UserId,
        titleId: MetadataId,
    ): TitleTracks

    suspend fun saveTitleTracks(
        userId: UserId,
        titleId: MetadataId,
        tracks: TitleTracks,
    )

    /** What applies to a user who is at home or somewhere else. */
    suspend fun fetchLimits(
        userId: UserId,
        isAtHome: Boolean,
    ): StreamLimits

    /** How many streams may encode video at the same time, 0 for no limit. */
    suspend fun fetchMaxVideoEncodings(): Int

    suspend fun fetchPlaybackState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): PlaybackState?

    /** The latest position in the file or another version of the same cut, see [anystream.db.PlaybackStatesDao.findByFile]. */
    suspend fun fetchLatestPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        runtime: Duration,
    ): PlaybackState?

    /** Of all users. */
    suspend fun fetchPlaybackStates(): List<PlaybackState>

    suspend fun fetchPlaybackStates(
        userId: UserId,
        mediaLinkIds: List<MediaLinkId>,
    ): List<PlaybackState>

    suspend fun insertPlaybackState(playbackState: PlaybackState): Boolean

    /** False when there is no such state. */
    suspend fun updatePlaybackState(
        stateId: PlaybackStateId,
        position: Duration,
        updatedAt: Instant = Clock.System.now(),
    ): Boolean

    /** Where the user is in a file of an audiobook, null unless they have played it last. */
    suspend fun fetchAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): Duration?

    /** @param startsBook whether this can be the first position in the book, see [anystream.db.AudiobookDao.savePosition]. */
    suspend fun saveAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        position: Duration,
        startsBook: Boolean,
    ): Boolean

    /** What was played without a connection, see [anystream.db.AudiobookDao.saveOfflinePosition]. */
    suspend fun insertAudiobookListen(
        userId: UserId,
        bookId: MetadataId,
        startedAt: Instant,
        endedAt: Instant,
        listened: Duration,
        device: String?,
        client: String?,
    ): Int?

    /** Whether the user hasn't removed it. */
    suspend fun hasAudiobookListen(id: Int): Boolean

    /** Returns false when the user has removed it. */
    suspend fun updateAudiobookListen(
        id: Int,
        endedAt: Instant,
        listened: Duration,
    ): Boolean

    suspend fun saveOfflineAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        position: Duration,
        startsBook: Boolean,
        playedAt: Instant,
    )

    /** When the user last decided about one of these titles or watched it to the end, null if never. */
    suspend fun fetchLastDecision(
        userId: UserId,
        titleIds: List<MetadataId>,
    ): Instant?

    /** Mark the media as watched, with all episodes in its file, and forget its position. False when that failed. */
    suspend fun completePlayback(playbackState: PlaybackState): Boolean
}

/** Null as well when the [preferences] don't ask for it. */
internal suspend fun StreamServiceQueries.fetchOriginalLanguage(
    titleId: MetadataId,
    preferences: TrackPreferences,
): String? = if (ORIGINAL_LANGUAGE in preferences.audioLanguages) fetchOriginalLanguage(titleId) else null
