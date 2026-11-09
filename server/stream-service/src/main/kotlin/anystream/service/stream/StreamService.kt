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
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val SEGMENT_DURATION = 6.seconds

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

    /**
     * Get the state of [mediaLinkId], and with [create] start streaming it when that isn't happening yet.
     *
     * @throws StreamStartException when the stream can't be started.
     */
    suspend fun getPlaybackState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        create: Boolean,
        clientCapabilities: ClientCapabilities? = null,
    ): PlaybackState? {
        val state = queries.fetchPlaybackState(mediaLinkId, userId)
        if (!create) return state
        if (state != null && isSessionActive(state.id)) {
            if (getSessionFailure(state.id) == null) return state
            stopSession(state.id, deleteOutput = true)
        }

        val mediaLink = queries.fetchMediaLink(mediaLinkId)
        val file = mediaLink?.filePath?.run(fs::getPath)
        val metadataId = mediaLink?.metadataId
        if (file == null || metadataId == null) throw StreamStartException("The media is not available")

        val info = mediaFileProbe.probeFile(file)
            ?: throw StreamStartException("The media file is missing or can't be read")
        val newState = state ?: PlaybackState(
            id = PlaybackStateId(ObjectId.next()),
            mediaLinkId = mediaLinkId,
            position = ZERO,
            userId = userId,
            metadataId = metadataId,
            runtime = info.runtime,
            createdAt = Clock.System.now(),
            updatedAt = Clock.System.now(),
        )
        transcodeSessionManager.startSession(
            token = newState.id,
            mediaLinkId = mediaLinkId,
            mediaFile = file,
            outputDir = transcodePath.resolve(newState.id.value).resolve(mediaLinkId.value),
            plan = createStreamPlan(info, clientCapabilities, SEGMENT_DURATION) {
                mediaFileProbe.findKeyframes(file, info, SEGMENT_DURATION)
            },
            startAt = newState.position,
            initialState = newState.takeIf { state == null },
        )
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

    fun getPlaylist(
        mediaLinkId: MediaLinkId,
        token: String,
    ): String? {
        val grant = streamTokens.find(token, mediaLinkId) ?: return null
        val plan = transcodeSessionManager.getPlan(grant.playbackStateId) ?: return null
        return createHlsPlaylist(mediaLinkId.value, token, plan)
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

    /** Stop all sessions and delete their files. */
    suspend fun stopAll() = transcodeSessionManager.stopAll()

    /** Why an active session can't continue. */
    fun getSessionFailure(token: PlaybackStateId): String? = transcodeSessionManager.getFailure(token)
}

fun Duration.isPastThreshold(): Boolean {
    return this > REMEMBER_STATE_THRESHOLD
}
