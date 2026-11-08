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

import anystream.di.ServerScope
import anystream.di.TRANSCODE_PATH
import anystream.models.*
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.PlaybackSessions
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

val DEFAULT_THROTTLE_SECONDS = 120.seconds
private val DEFAULT_SEGMENT_DURATION = 6.seconds

/** The required playback seconds to store PlaybackStates. */
private val REMEMBER_STATE_THRESHOLD = 60.seconds

// HLS Spec https://datatracker.ietf.org/doc/html/rfc8216
@SingleIn(ServerScope::class)
@Inject
class StreamService(
    private val queries: StreamServiceQueries,
    private val mediaFileProbe: MediaFileProbe,
    private val transcodeSessionManager: TranscodeSessionManager,
    @param:Named(TRANSCODE_PATH)
    private val transcodePath: Path,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val hlsPlaylistFactory = HlsPlaylistFactory()
    private val streamTokens = StreamTokens()

    suspend fun getPlaybackSessions(): PlaybackSessions {
        val sessionKeys = transcodeSessionManager.allSessionIds()
        val storedPlaybackStates = queries.fetchPlaybackStatesByIds(sessionKeys)
        val playbackStates = storedPlaybackStates + transcodeSessionManager.temporaryPlaybackStates()
        val userIds = playbackStates.map(PlaybackState::userId).distinct()
        val users = queries.fetchUsersByIds(userIds)
        val mediaIds = playbackStates.map(PlaybackState::metadataId).distinct()
        val mediaLookups = mediaIds.associateWith { id ->
            queries.fetchMovieById(id)?.run(::MovieResponse)
                ?: queries.fetchEpisodeById(id)?.let { (episode, show) ->
                    EpisodeResponse(episode, show)
                }
        }
        @Suppress("UNCHECKED_CAST")
        return PlaybackSessions(
            playbackStates = playbackStates,
            transcodeSessions = transcodeSessionManager.getSessionMap(),
            users = users.map(User::toPublic).associateBy(UserPublic::id),
            mediaLookups = mediaLookups.filterValues { it != null } as Map<MetadataId, MediaLookupResponse>,
        )
    }

    suspend fun getPlaybackState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        create: Boolean,
        clientCapabilities: ClientCapabilities? = null,
    ): PlaybackState? {
        val state = queries.fetchPlaybackState(mediaLinkId, userId)
        val mediaLink = checkNotNull(queries.fetchMediaLink(mediaLinkId))
        val fileAndMetadataId = mediaLink.filePath?.let { filePath ->
            fs.getPath(filePath) to checkNotNull(mediaLink.metadataId)
        }
        val newState = if (create && state == null) {
            val (file, metadataId) = fileAndMetadataId ?: return null
            val runtime = mediaFileProbe.getFileDuration(file)
            PlaybackState(
                id = PlaybackStateId(ObjectId.next()),
                mediaLinkId = mediaLinkId,
                position = ZERO,
                userId = userId,
                metadataId = metadataId,
                runtime = runtime,
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
            )
        } else {
            checkNotNull(state)
        }
        if (create && !transcodeSessionManager.allSessionIds().contains(newState.id)) {
            val (file, _) = fileAndMetadataId ?: return null
            val output = transcodePath.resolve(newState.id.value).resolve(mediaLinkId.value)

            val transcodeDecision = determineTranscodeDecision(file, clientCapabilities)

            val mediaInfo = mediaFileProbe.probeFile(file)
            val isHevcVideo = mediaInfo?.isHlsInFmp4 ?: false
            transcodeSessionManager.startTranscode(
                token = newState.id,
                name = mediaLinkId.value,
                mediaFile = file,
                outputDir = output,
                runtime = newState.runtime,
                startAt = newState.position,
                stopAt = newState.position + DEFAULT_THROTTLE_SECONDS,
                segmentDuration = DEFAULT_SEGMENT_DURATION,
                transcodeDecision = transcodeDecision,
                isHlsInFmp4 = isHevcVideo,
                initialState = if (state == null) newState else null,
            )
        }
        return newState
    }

    suspend fun deletePlaybackState(playbackStateId: PlaybackStateId): Boolean {
        return queries.deletePlaybackState(playbackStateId)
    }

    suspend fun updateStatePosition(
        state: PlaybackState,
        position: Duration,
    ): Boolean {
        if (!position.isPastThreshold()) {
            transcodeSessionManager.updateState(state.id, position)
            return false
        } else {
            transcodeSessionManager.removeTemporaryState(state.id)
        }
        if (queries.updatePlaybackState(state.id, position)) {
            return true
        }
        return queries.insertPlaybackState(
            state.copy(
                position = position,
                updatedAt = Clock.System.now(),
            ),
        )
    }

    fun issueStreamToken(state: PlaybackState): String = streamTokens.issue(state)

    /** Revoke [token], and stop the transcode session when no other player is using it. */
    suspend fun releaseStreamToken(token: String) {
        val grant = streamTokens.revoke(token) ?: return
        if (!streamTokens.isInUse(grant.playbackStateId)) {
            stopSession(grant.playbackStateId, deleteOutput = true)
        }
    }

    /** Stops the session if it belongs to [userId], or any session when null. */
    suspend fun stopSession(
        tokenOrId: String,
        userId: UserId?,
        deleteOutput: Boolean,
    ): Boolean {
        val stateId = streamTokens.find(tokenOrId)?.playbackStateId ?: PlaybackStateId(tokenOrId)
        if (!isSessionActive(stateId)) return false
        if (userId != null) {
            val state = queries.fetchPlaybackStateById(stateId)
                ?: transcodeSessionManager.temporaryPlaybackStates().firstOrNull { it.id == stateId }
            if (state?.userId != userId) return false
        }
        streamTokens.revokeAll(stateId)
        stopSession(stateId, deleteOutput)
        return true
    }

    suspend fun getPlaylist(
        mediaLinkId: MediaLinkId,
        token: String,
        clientCapabilities: ClientCapabilities,
    ): String? {
        val playbackStateId = streamTokens.find(token, mediaLinkId)?.playbackStateId ?: return null
        val mediaLink = queries.fetchMediaLink(mediaLinkId) ?: return null
        val file = mediaLink.filePath?.run(fs::getPath) ?: return null

        val runtime = mediaFileProbe.getFileDuration(file)
        val segmentDuration = DEFAULT_SEGMENT_DURATION

        val transcodeDecision = determineTranscodeDecision(file, clientCapabilities)

        val mediaInfo = mediaFileProbe.probeFile(file)
        val isHlsInFmp4 = mediaInfo?.isHlsInFmp4 ?: false

        logger.debug("Media info for {}: codec={}, isHlsInFmp4={}", mediaLinkId, mediaInfo?.videoCodec, isHlsInFmp4)

        if (!transcodeSessionManager.allSessionIds().contains(playbackStateId)) {
            val output = transcodePath.resolve(playbackStateId.value).resolve(mediaLinkId.value)
            transcodeSessionManager.startTranscode(
                token = playbackStateId,
                name = mediaLinkId.value,
                mediaFile = file,
                outputDir = output,
                runtime = runtime,
                segmentDuration = segmentDuration,
                transcodeDecision = transcodeDecision,
                isHlsInFmp4 = isHlsInFmp4,
            )
        }

        return hlsPlaylistFactory.createVariantPlaylist(
            name = mediaLinkId.value,
            mediaFile = file,
            token = token,
            runtime = runtime,
            segmentDuration = segmentDuration,
            isHlsInFmp4 = isHlsInFmp4,
        )
    }

    suspend fun getFilePathForSegment(
        mediaLinkId: MediaLinkId,
        token: String,
        segmentFile: String,
    ): Path? {
        val grant = streamTokens.find(token, mediaLinkId) ?: return null
        return transcodeSessionManager.getFilePathForSegment(grant.playbackStateId, segmentFile)
    }

    fun isSessionActive(token: PlaybackStateId): Boolean {
        return transcodeSessionManager.allSessionIds().contains(token)
    }

    suspend fun stopSession(
        token: PlaybackStateId,
        deleteOutput: Boolean,
    ) {
        return transcodeSessionManager.stopSession(token, deleteOutput)
    }

    private suspend fun determineTranscodeDecision(
        file: Path,
        clientCapabilities: ClientCapabilities?,
    ): TranscodeDecision {
        if (clientCapabilities == null) {
            return TranscodeDecision.FULL
        }

        val mediaInfo = mediaFileProbe.probeFile(file) ?: return TranscodeDecision.FULL
        return mediaFileProbe.determineTranscodeNeeds(
            mediaInfo,
            clientCapabilities.supportedVideoCodecs,
            clientCapabilities.supportedAudioCodecs,
            clientCapabilities.supportedContainers,
        )
    }
}

fun Duration.isPastThreshold(): Boolean {
    return this > REMEMBER_STATE_THRESHOLD
}
