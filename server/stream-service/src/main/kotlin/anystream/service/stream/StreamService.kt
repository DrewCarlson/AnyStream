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

import anystream.db.PlaybackDetails
import anystream.di.ServerScope
import anystream.di.TRANSCODE_PATH
import anystream.disc.DiscException
import anystream.models.*
import anystream.models.Descriptor
import anystream.models.MetadataId
import anystream.models.SubtitleCues
import anystream.models.TrackChoice
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.PlaybackProgress
import anystream.models.api.PlaybackSessions
import anystream.models.api.TvShowResponse
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.SessionQualities
import anystream.service.stream.encoding.fits
import anystream.service.stream.prepared.PreparedCandidate
import anystream.service.stream.prepared.findBestPrepared
import anystream.service.stream.subtitle.EXTERNAL_PREFIX
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.service.stream.subtitle.belongsTo
import anystream.service.stream.subtitle.describeSubtitleFile
import anystream.service.stream.subtitle.writeWebVtt
import anystream.util.FileUse
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jooq.exception.DataAccessException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val SEGMENT_DURATION = 6.seconds

/** Players have to wait longer than they should. */
private val SLOW_START = 5.seconds

/** The required playback seconds to store PlaybackStates. */
private val REMEMBER_STATE_THRESHOLD = 60.seconds

private val AUDIO_KINDS = setOf(MediaKind.MUSIC, MediaKind.AUDIOBOOK)

private val FREE_STREAM_INTERVAL = 100.milliseconds

/** Large files are read for minutes before all subtitles are known, and players wait 10 seconds at most. */
private val SUBTITLE_TIMEOUT = 1.seconds

/** For players that load all of it at once, reading a large file takes long. */
private val WHOLE_SUBTITLE_TIMEOUT = 2.minutes

/** Leaves time to play the original, as apps give up after 60 seconds. */
private val SUBTITLES_START_TIMEOUT = 30.seconds

// DASH Spec https://www.iso.org/standard/83314.html
// HLS Spec https://datatracker.ietf.org/doc/html/rfc8216
@SingleIn(ServerScope::class)
@Inject
class StreamService(
    private val queries: StreamServiceQueries,
    private val mediaFileProbe: MediaFileProbe,
    private val transcodeSessionManager: TranscodeSessionManager,
    private val subtitleExtractor: SubtitleExtractor,
    private val recorder: PlaybackRecorder,
    private val listenRecorder: MusicListenRecorder,
    @param:Named(TRANSCODE_PATH)
    private val transcodePath: Path,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** By token. */
    private val sessions = ConcurrentHashMap<String, PlayerSession>()

    /** Guards the position of a user and file, which several sessions can share. */
    val fileUse = FileUse()
    private val stateLock = Mutex()

    private val bookRecorder = AudiobookListenRecorder(queries)

    private val titleTracksLock = Mutex()

    private val startCount = AtomicLong()

    /** How long a new stream waits for the end of another one when the user can't have more. */
    internal var freeStreamTimeout = 5.seconds

    internal var subtitlesStartTimeout = SUBTITLES_START_TIMEOUT

    suspend fun getPlaybackSessions(): PlaybackSessions {
        val players = activeSessions().sortedBy { it.id.value }
        val activeSessions = players.map { session ->
            PlaybackSession(
                id = session.id,
                state = session.state,
                method = session.method,
                reasons = session.reasons,
                // Nobody has to know where the files are.
                transcode = transcodeSessionManager.getSession(session.id)?.copy(mediaPath = "", outputPath = "", ffmpegCommand = ""),
                isPaused = session.isPaused,
                device = session.device,
                client = session.client,
                channelId = session.channelId,
                audioTitle = if (session.isVideo) null else queries.fetchAudioTitle(session.state.metadataId),
                source = session.mediaFile.info.describe(),
                output = transcodeSessionManager.getPlan(session.id)?.describeOutput() ?: session.preparedInfo?.describe(),
                isOptimized = session.preparedFile != null,
                isRemote = session.isRemote,
                startedAt = session.startedAt,
                bandwidth = session.activity.averageBandwidth(),
                replaces = session.replacedId,
            )
        }
        val users = queries.fetchUsersByIds(activeSessions.map { it.state.userId }.distinct())
        // Older clients don't know the models for music and audiobooks.
        val mediaIds = players.filter(PlayerSession::isVideo).map { it.state.metadataId }.distinct()
        val mediaLookups = mediaIds.mapNotNull { id ->
            val media: MediaLookupResponse? = queries.fetchMovieById(id)?.run(::MovieResponse)
                ?: queries.fetchEpisodeById(id)?.let { (episode, show) ->
                    EpisodeResponse(episode, show)
                }
                // Extras only belong to the show.
                ?: queries.fetchShowById(id)?.let { TvShowResponse(it, seasons = emptyList()) }
            media?.let { id to it }
        }
        return PlaybackSessions(
            sessions = activeSessions,
            users = users.map(User::toPublic).associateBy(UserPublic::id),
            mediaLookups = mediaLookups.toMap(),
        )
    }

    // The collection changes while it is copied, which toList() can't handle.
    private fun activeSessions(): List<PlayerSession> = ArrayList(sessions.values)

    /** Everything that a player has open, also a cast. */
    fun findPlayedFiles(): Set<MediaLinkId> = activeSessions().map { it.state.mediaLinkId }.toSet()

    /** Counts what a player got of a converted stream. */
    fun addSent(
        token: String,
        bytes: Long,
    ) {
        sessions[token]?.activity?.addSent(bytes)
    }

    /** Null when it has ended. */
    fun findSession(id: PlaybackSessionId): PlayerSession? = activeSessions().find { it.id == id }

    /** The movies and episodes that all users watch, also on channels, without extras, music and audiobooks. */
    fun findTitleSessions(): List<PlayerSession> = activeSessions().filter { it.isVideo && !it.mediaFile.isExtra }

    /** What the user watches on demand. Not music and audiobooks, whose players don't tell other devices about it. */
    fun findSessions(userId: UserId): List<PlayerSession> = activeSessions().filter { it.state.userId == userId && it.isRemembered }

    /** The movies, episodes and extras that all users watch. */
    internal fun findVideoSessions(): List<PlayerSession> = activeSessions().filter { it.isVideo }

    /** Null when there is none, or when the user can't see the file. */
    suspend fun getPlaybackState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
    ): PlaybackState? = queries.fetchPlaybackState(mediaLinkId, userId)?.takeIf { canPlay(it, permissions) }

    private suspend fun canPlay(
        state: PlaybackState,
        permissions: Set<Permission>,
    ): Boolean = queries.fetchMediaLink(state.mediaLinkId, queries.fetchAccess(state.userId, permissions)) != null

    /** End what the user, or anyone, plays but can no longer see, after their access or a title was changed. */
    suspend fun endForbiddenSessions(userId: UserId? = null) {
        var failure: Exception? = null
        activeSessions().filter { userId == null || it.state.userId == userId }.forEach { session ->
            try {
                if (!canPlay(session.state, session.permissions)) finishSession(session, deleteOutput = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The others still have to end.
                failure = failure ?: e
            }
        }
        failure?.let { throw it }
    }

    /**
     * Start streaming [mediaLinkId] for one player. The session has to be ended with [closeSession].
     *
     * @param isAtHome whether the player is in the home network, others can have less bandwidth.
     * @param startAt where to start converting for a player that never tells its position, which isn't continued then.
     * @throws StreamStartException when the stream can't be started or exceeds the limits of the user.
     */
    suspend fun startPlayback(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
        request: PlaybackRequest,
        isAtHome: Boolean,
        startAt: Duration? = null,
    ): PlayerSession =
        fileUse.usingFiles {
            startPlayback(mediaLinkId, userId, permissions, request, isAtHome, startAt, failed = null)
        }

    /** @param failed the session that couldn't start, which [request] replaces. */
    private suspend fun startPlayback(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
        request: PlaybackRequest,
        isAtHome: Boolean,
        startAt: Duration?,
        failed: PlayerSession?,
    ): PlayerSession {
        val startNumber = failed?.startNumber ?: startCount.incrementAndGet()
        val startedAt = TimeSource.Monotonic.markNow()
        val access = queries.fetchAccess(userId, permissions)
        val mediaLink = queries.fetchMediaLink(mediaLinkId, access)
        val file = mediaLink?.filePath?.run(fs::getPath)
        val isExtra = mediaLink?.extraType != null
        val metadataId = if (isExtra) mediaLink.rootMetadataId else mediaLink?.metadataId
        if (file == null || metadataId == null) throw StreamStartException("This title isn't available")

        val titleId = mediaLink.rootMetadataId ?: metadataId
        val isAudiobook = mediaLink.mediaKind == MediaKind.AUDIOBOOK
        val isMusic = mediaLink.mediaKind == MediaKind.MUSIC
        val isVideo = mediaLink.mediaKind !in AUDIO_KINDS
        val isRemembered = isVideo && request.channelId == null
        val preferences = queries.fetchTrackPreferences(userId)
        val wishes = TrackWishes(
            mediaLinkId = mediaLinkId,
            choice = request.tracks ?: TrackChoice(),
            remembered = queries.fetchTitleTracks(userId, titleId),
            preferences = preferences,
            originalLanguage = queries.fetchOriginalLanguage(titleId, preferences),
        )
        val info = try {
            mediaFileProbe.probeFile(file, wishes::chooseAudio)
        } catch (e: DiscException) {
            throw StreamStartException(e.message.orEmpty())
        } ?: throw StreamStartException("The file is missing or can't be read")
        val analysisTime = startedAt.elapsedNow()
        val limits = queries.fetchLimits(userId, isAtHome)
        if (isVideo) limits.viewingMessage?.let { throw StreamStartException(it, isRefused = true) }
        val qualities = SessionQualities(info, request.quality, limits.maxBitrate, limits.allowsEncoding)
        val canBurnSubtitles = request.burnsSubtitles && info.canBurnSubtitles && limits.allowsEncoding
        val subtitleFiles = findSubtitleFiles(mediaLink, file, access)
        val subtitles = info.subtitleTracks + subtitleFiles.keys
        // Older clients don't tell when they can't play something after all.
        val encoders = if (request.capabilities == null) emptyList() else transcodeSessionManager.findEfficientEncoders()

        fun chooseSubtitle(isVideoEncoded: Boolean) =
            wishes.chooseSubtitle(
                tracks = subtitles.filter { !it.isImage || canBurnSubtitles },
                audio = info.audioTracks.find { it.index == info.audio?.position },
                isVideoEncoded = isVideoEncoded,
            )
        // A choice of sizes is as good in HLS, and more players know it.
        val sizeFormat = request.findStreamFormat(info) ?: StreamFormat.HLS
        val sizes = if (limits.allowsEncoding) {
            chooseSizes(info, request.toCapabilities(), request.quality, qualities.limit, sizeFormat)
        } else {
            emptyList()
        }
        val adaptsQuality = request.adaptsQuality && sizes.isNotEmpty()
        var subtitle = chooseSubtitle(isVideoEncoded = adaptsQuality)
        val sizePlans = if (adaptsQuality) {
            createSizePlans(file, info, request, sizes, qualities.limit, subtitle, sizeFormat)
        } else {
            emptyList()
        }
        var plan = if (adaptsQuality) {
            sizePlans.findStart(request.bandwidth)
        } else {
            createPlan(file, info, request, qualities, subtitle, encoders)
        }
        val prepared = plan
            ?.takeIf { !adaptsQuality && it.encodesVideo && it.subtitle == null }
            ?.let { findPrepared(mediaLinkId, file, info, request, qualities, limits, it, subtitle?.takeUnless(SubtitleTrack::isImage)) }
        if (prepared != null) plan = prepared.plan
        if (!adaptsQuality && plan?.copyVideo == false && subtitle?.isImage != true) {
            subtitle = chooseSubtitle(isVideoEncoded = true)
            if (subtitle?.isImage == true) plan = createPlan(file, info, request, qualities, subtitle, encoders)
        }
        if (plan?.encodesVideo == true &&
            !limits.allowsEncoding
        ) {
            throw StreamStartException(limits.encodingMessage(qualities.isOriginalTooLarge))
        }
        val playedFile = prepared?.file ?: file
        val playedInfo = prepared?.info ?: info
        val original = if (plan == null) openOriginal(playedFile, checkNotNull(playedInfo.container)) else null
        val tracks = SessionTracks(
            audio = info.audioTracks,
            subtitles = subtitles,
            subtitle = subtitle,
            subtitleFiles = subtitleFiles.mapKeys { (track) -> track.id },
        )
        val detectedMarkers = findDetectedMarkers(mediaLinkId, file)
        val method = plan?.method ?: PlaybackMethod.DIRECT
        val reasons = prepared?.reasons ?: plan?.reasons.orEmpty()
        logger.debug("Playing {} as {}, reasons: {}", playedFile, method, reasons)
        val planTime = startedAt.elapsedNow() - analysisTime
        if (limits.maxStreams != null) awaitFreeStream(userId, request, limits, isMusic)
        val previousSessions: List<PlayerSession>
        val conversionStart: Duration
        val session = stateLock.withLock {
            previousSessions = findPreviousSessions(userId, request)
            // It can have been stopped or replaced until now, which counts for this one too.
            if (failed != null && failed !in previousSessions) throw StreamStartException("The stream was stopped", isRefused = true)
            // Preparing this one can have taken longer than a later request of the same player.
            if (previousSessions.any { it.startNumber > startNumber }) {
                throw StreamStartException("Playback was restarted", isRefused = true)
            }
            // Another device can have started in the meantime.
            val followed = if (isMusic) findFollowedSession(userId, request) else null
            if (!hasFreeStream(limits, previousSessions, followed)) throw StreamStartException(limits.streamsMessage, isRefused = true)
            // Every session of a user and file has the same state id, so only one row is stored.
            val replaced = previousSessions.firstOrNull { it.state.mediaLinkId == mediaLinkId && it.channelId == request.channelId }
            val stored = when {
                request.channelId != null -> null
                replaced != null -> replaced.state
                isRemembered -> queries.fetchPlaybackState(mediaLinkId, userId) ?: findActiveState(mediaLinkId, userId)
                else -> null
            }
            val latest = if (replaced == null && isRemembered && !isExtra) {
                queries.fetchLatestPosition(mediaLinkId, userId, info.runtime)
            } else {
                null
            }
            // The file can have been matched to another title since.
            val own = stored?.copy(metadataId = metadataId)
                ?: PlaybackState(
                    id = PlaybackStateId(ObjectId.next()),
                    mediaLinkId = mediaLinkId,
                    position = ZERO,
                    userId = userId,
                    metadataId = metadataId,
                    runtime = info.runtime,
                    createdAt = Clock.System.now(),
                    updatedAt = Clock.System.now(),
                )
            // Another version was watched last.
            val state = if (latest != null && (stored == null || latest.updatedAt > stored.updatedAt)) {
                own.copy(position = latest.position, updatedAt = latest.updatedAt)
            } else {
                own
            }
            val initialState = when {
                request.channelId != null -> state.copy(position = (request.startPosition ?: ZERO).coerceIn(ZERO, info.runtime))

                startAt != null -> state.copy(position = ZERO)

                // The player goes on where it is, also at the end.
                replaced != null -> state

                isAudiobook -> state.copy(position = findAudiobookPosition(mediaLinkId, userId, info.runtime) ?: ZERO)

                // What was watched to the end starts over.
                state.isComplete -> state.copy(position = ZERO)

                else -> state
            }
            val requestedStart = startAt ?: request.startPosition?.coerceAtMost(info.runtime)?.coerceAtLeast(ZERO)
            conversionStart = when {
                requestedStart != null -> requestedStart

                // Like the players do, which would otherwise ask for what comes before it.
                replaced == null && isRemembered -> rewindAfterBreak(initialState.position, initialState.updatedAt, Clock.System.now())

                else -> initialState.position
            }
            PlayerSession(
                id = PlaybackSessionId(ObjectId.next()),
                initialState = initialState,
                permissions = permissions,
                method = method,
                reasons = reasons,
                hasVideo = info.video != null,
                frameRate = if (plan == null) playedInfo.video?.frameRate else plan.frameRate,
                hasAudio = info.audio != null,
                audioTrack = info.audio?.position,
                audioMode = request.audioMode.takeIf { info.audio != null },
                tracks = tracks,
                qualities = qualities,
                canAdaptQuality = sizes.isNotEmpty(),
                adaptsQuality = adaptsQuality,
                limits = limits,
                // The player never heard of the failed one.
                replaces = failed?.replaces ?: request.replaces,
                follows = followed?.token,
                startNumber = startNumber,
                mediaFile = MediaFile(file, info, titleId, detectedMarkers, isExtra),
                channelId = request.channelId,
                recording = recorder.start(
                    state = initialState,
                    replaced = replaced?.recording,
                    inUse = (activeSessions() - previousSessions.toSet()).map(PlayerSession::recording),
                    isLive = request.channelId != null,
                ),
                original = original,
                isVideo = isVideo,
                preparedFile = prepared?.file,
                preparedInfo = prepared?.info,
                isAudiobook = isAudiobook,
                listening = if (isMusic) replaced?.listening ?: listenRecorder.start(initialState.position) else null,
                bookListening = if (isAudiobook) {
                    bookRecorder.start(
                        state = initialState,
                        replaced = replaced?.bookListening,
                        inUse = (activeSessions() - previousSessions.toSet()).mapNotNull(PlayerSession::bookListening),
                    )
                } else {
                    null
                },
                isRemote = !isAtHome,
                replaced = replaced,
                // The player never heard of the failed one.
                replacedId = if (failed != null) failed.replacedId else replaced?.id,
                tellsPosition = startAt == null,
            ).also {
                it.watchedChange = replaced?.watchedChange
                // Together with the start of the new one, so that they never count as two streams.
                previousSessions.forEach(::removeSession)
                sessions[it.token] = it
            }
        }
        try {
            previousSessions.forEach { endSession(it) }
            if (plan != null) {
                // It has often played until now, and only the subtitles are in the way.
                val canPlayOriginal = PlaybackReason.STREAMED_SUBTITLES in plan.reasons &&
                    choosePlayback(
                        info = info,
                        capabilities = request.toCapabilities(),
                        failedMethod = request.failedMethod,
                        quality = qualities.chosen,
                        limit = qualities.limit,
                        audioMode = request.audioMode,
                    ).isDirect
                try {
                    withTimeoutOrNull(if (canPlayOriginal) subtitlesStartTimeout else Duration.INFINITE) {
                        startConversion(session, plan, sizePlans.ifEmpty { listOf(plan) }, conversionStart) {
                            createPlan(file, info, request, qualities, subtitle, encoders = emptyList())
                        }
                    } ?: throw StreamStartException("The stream took too long to start. Try again.")
                } catch (e: StreamStartException) {
                    if (!canPlayOriginal || !isSessionActive(session)) throw e
                    logger.debug("Playing {} without streamed subtitles: {}", playedFile, e.message)
                    val withoutSubtitles = request.copy(streamsSubtitles = false, replaces = session.token)
                    return startPlayback(mediaLinkId, userId, permissions, withoutSubtitles, isAtHome, startAt, failed = session)
                }
            }
            // A change of the access only ends the sessions that it finds.
            if (!canPlay(session.state, permissions)) throw StreamStartException("This title isn't available")
            if (!isSessionActive(session)) throw StreamStartException("The stream was stopped", isRefused = true)
            request.tracks?.let { rememberTracks(session, it) }
        } catch (e: Throwable) {
            endSession(session)
            throw e
        }
        val startTime = startedAt.elapsedNow()
        if (startTime >= SLOW_START) {
            logger.warn(
                "Starting {} as {} took {}: {} to analyze the file, {} to plan the stream, {} until it was ready",
                playedFile.fileName,
                session.method,
                startTime.inWholeMilliseconds.milliseconds,
                analysisTime.inWholeMilliseconds.milliseconds,
                planTime.inWholeMilliseconds.milliseconds,
                (startTime - analysisTime - planTime).inWholeMilliseconds.milliseconds,
            )
        }
        return session
    }

    /**
     * @param sizes all that the player can choose from, including [plan].
     * @param createH264Plan for when the hardware is busy or refuses the video after all.
     */
    private suspend fun startConversion(
        session: PlayerSession,
        plan: StreamPlan,
        sizes: List<StreamPlan>,
        startAt: Duration,
        createH264Plan: suspend () -> StreamPlan?,
    ) {
        suspend fun start(
            chosenPlan: StreamPlan,
            chosenSizes: List<StreamPlan>,
        ) = transcodeSessionManager.startSession(
            id = session.id,
            mediaLinkId = session.state.mediaLinkId,
            mediaFile = session.preparedFile ?: session.mediaPath,
            outputDir = transcodePath.resolve(session.state.id.value),
            plan = chosenPlan,
            startAt = startAt,
            maxVideoEncodings = queries.fetchMaxVideoEncodings(),
            sizes = chosenSizes,
            activity = session.activity,
        )
        try {
            start(plan, sizes)
        } catch (e: StreamStartException) {
            val h264Plan = if (plan.usesEfficientCodec && isSessionActive(session)) createH264Plan() else null
            if (h264Plan == null) throw e
            logger.warn("Converting {} to H.264, as {} failed: {}", session.mediaPath, plan.videoTarget, e.message)
            session.method = h264Plan.method
            session.frameRate = h264Plan.frameRate
            start(h264Plan, listOf(h264Plan))
        }
    }

    /**
     * The sessions of the same player, the one that [request] knows first. When the user changes something
     * twice in a row, another one can have replaced it that the player hasn't heard of.
     */
    private fun findPreviousSessions(
        userId: UserId,
        request: PlaybackRequest,
    ): List<PlayerSession> {
        val token = request.replaces ?: return emptyList()
        return activeSessions()
            .filter { it.state.userId == userId && (it.token == token || it.replaces == token) }
            .sortedByDescending { it.token == token }
    }

    /** Going on with a stream is always possible, also after the limit was lowered. */
    private fun hasFreeStream(
        limits: StreamLimits,
        previousSessions: List<PlayerSession>,
        followed: PlayerSession?,
    ): Boolean {
        if (limits.maxStreams == null || previousSessions.isNotEmpty() || followed != null) return true
        val active = activeSessions()
        return active.count { it.limits.accountId == limits.accountId && !it.isPrepared(active) } < limits.maxStreams
    }

    /** Whether it only waits for the end of another one, which it counts together with. */
    private fun PlayerSession.isPrepared(active: List<PlayerSession>): Boolean = follows != null && active.any { it.token == follows }

    /** The music after which [request] plays the next track. There can only be one, so that it isn't a way to have more streams. */
    private fun findFollowedSession(
        userId: UserId,
        request: PlaybackRequest,
    ): PlayerSession? {
        val token = request.follows ?: return null
        val active = activeSessions()
        return active
            .find { it.token == token && it.state.userId == userId && it.isMusic && !it.isPrepared(active) }
            ?.takeIf { active.none { other -> other.follows == token } }
    }

    /** A player that was just closed can need a moment until its session ends. */
    private suspend fun awaitFreeStream(
        userId: UserId,
        request: PlaybackRequest,
        limits: StreamLimits,
        isMusic: Boolean,
    ) {
        withTimeoutOrNull(freeStreamTimeout) {
            while (
                !hasFreeStream(
                    limits = limits,
                    previousSessions = findPreviousSessions(userId, request),
                    followed = if (isMusic) findFollowedSession(userId, request) else null,
                )
            ) {
                delay(FREE_STREAM_INTERVAL)
            }
        }
    }

    private suspend fun createSizePlans(
        file: Path,
        info: MediaInfo,
        request: PlaybackRequest,
        sizes: List<VideoQuality>,
        limit: VideoQuality?,
        subtitle: SubtitleTrack?,
        format: StreamFormat,
    ): List<StreamPlan> =
        createSizePlans(
            info = info,
            capabilities = request.toCapabilities(),
            sizes = sizes,
            limit = limit,
            segmentDuration = SEGMENT_DURATION,
            failedMethod = request.failedMethod,
            subtitle = subtitle?.takeIf { it.isImage }?.let { mediaFileProbe.findImageSubtitle(file, info, it) },
            audioMode = request.audioMode,
            format = format,
        )

    /** Null when the original file can be played. */
    private suspend fun createPlan(
        file: Path,
        info: MediaInfo,
        request: PlaybackRequest,
        qualities: SessionQualities,
        subtitle: SubtitleTrack?,
        encoders: List<EfficientEncoder>,
        quality: VideoQuality? = qualities.chosen,
    ): StreamPlan? {
        val capabilities = request.toCapabilities()
        val burned = subtitle?.takeIf { it.isImage }?.let { mediaFileProbe.findImageSubtitle(file, info, it) }
        val streamsSubtitle = request.streamsSubtitles && subtitle?.isImage == false && info.video?.canBeDescribed != false

        fun choose(format: StreamFormat) =
            choosePlayback(
                info = info,
                capabilities = capabilities,
                failedMethod = request.failedMethod,
                quality = quality,
                limit = qualities.limit,
                burnsSubtitle = burned != null,
                audioMode = request.audioMode,
                streamsSubtitle = streamsSubtitle,
                format = format,
            )

        suspend fun create(format: StreamFormat) =
            createStreamPlan(
                info = info,
                capabilities = capabilities,
                segmentDuration = SEGMENT_DURATION,
                failedMethod = request.failedMethod,
                quality = quality,
                ceiling = request.quality?.bitrate,
                limit = qualities.limit,
                subtitle = burned,
                audioMode = request.audioMode,
                streamsSubtitle = streamsSubtitle,
                encoders = encoders,
                format = format,
            ) {
                mediaFileProbe.findKeyframes(file, info, SEGMENT_DURATION, mustFind = !qualities.allowsEncoding)
            }

        val inHls = choose(StreamFormat.HLS)
        if (inHls.isDirect) return null
        val wanted = request.findStreamFormat(info)
        if (wanted != null) return create(wanted)
        // The video can still have to be encoded because of its keyframes, which needs no DASH.
        val inDash = if (choose(StreamFormat.DASH).keepsMoreThan(inHls)) create(StreamFormat.DASH) else null
        return inDash?.takeIf { it.copyVideo } ?: create(StreamFormat.HLS)
    }

    /** A file that was converted in advance and plays without converting the video again, null when there is none like [live]. */
    private suspend fun findPrepared(
        mediaLinkId: MediaLinkId,
        file: Path,
        info: MediaInfo,
        request: PlaybackRequest,
        qualities: SessionQualities,
        limits: StreamLimits,
        live: StreamPlan,
        subtitle: SubtitleTrack?,
    ): PreparedPlayback? {
        val version = readVersion(file) ?: return null
        val candidates = queries.fetchPreparedFiles(mediaLinkId, version).mapNotNull { (path, quality) ->
            // All audio tracks are in the same order.
            val preparedInfo = mediaFileProbe.probeFile(path) { tracks -> tracks.find { it.index == info.audio?.position } }
            preparedInfo?.let { PreparedCandidate(path, it, quality) }
        }
        // What isn't as good is still better than nothing.
        val best = findBestPrepared(candidates, live, request.quality, acceptsLess = !limits.allowsEncoding)
        return best.firstNotNullOfOrNull { candidate ->
            // With several audio tracks it can be larger than what was chosen, only one of them is sent then.
            val quality = request.quality?.takeUnless { candidate.info.fits(it) }
            val plan = createPlan(candidate.path, candidate.info, request, qualities, subtitle, encoders = emptyList(), quality)
            PreparedPlayback(candidate.path, candidate.info, plan, live.reasons).takeUnless { plan?.encodesVideo == true }
        }
    }

    /** Whether a file that was converted in advance is still needed by a player. */
    fun isPlayingPrepared(file: Path): Boolean = activeSessions().any { it.preparedFile == file }

    internal suspend fun findDetectedMarkers(
        mediaLinkId: MediaLinkId,
        file: Path,
    ): List<MediaMarker> {
        val version = readVersion(file) ?: return emptyList()
        return queries.fetchDetectedMarkers(mediaLinkId, version)
    }

    private suspend fun readVersion(file: Path): String? =
        try {
            withContext(IO) { file.fileVersion() }
        } catch (_: IOException) {
            null
        }

    /** The subtitles next to the video and those from online providers. */
    internal suspend fun findSubtitleFiles(
        mediaLink: MediaLink,
        file: Path,
        access: ContentAccess,
    ): Map<SubtitleTrack, Path> {
        val links = queries.fetchRelatedFiles(mediaLink, access)
        val otherVideos = links
            .filter { it.descriptor == Descriptor.VIDEO && it.id != mediaLink.id }
            .mapNotNull { it.filePath?.run(fs::getPath) }
        val name = if (mediaLink.isDisc) mediaLink.filename else file.nameWithoutExtension
        val files = withContext(IO) {
            links
                .filter { it.descriptor == Descriptor.SUBTITLE }
                .mapNotNull { link ->
                    val path = link.filePath?.run(fs::getPath)?.takeIf { belongsTo(it, file, otherVideos) }
                    path?.let { describeSubtitleFile("$EXTERNAL_PREFIX${link.id}", it, name) }?.to(path)
                }.toMap()
        }
        return files + queries.fetchDownloadedSubtitles(mediaLink.id)
    }

    /** Whether the file of [mediaLink] or one that belongs to it contains full subtitles in a [language], null when it can't be read. */
    suspend fun hasSubtitles(
        mediaLink: MediaLink,
        language: String,
    ): Boolean? {
        val file = mediaLink.filePath?.run(fs::getPath) ?: return null
        val info = mediaFileProbe.probeOrNull(file) ?: return null
        val subtitles = info.subtitleTracks + findSubtitleFiles(mediaLink, file, ContentAccess.All).keys
        return subtitles.any { !it.isForced && !it.isCommentary && isSameLanguage(it.language, language) }
    }

    /** Let the players of [mediaLinkId] show a subtitle that was stored after they started. */
    fun addSubtitle(
        mediaLinkId: MediaLinkId,
        track: SubtitleTrack,
        file: Path,
    ) {
        activeSessions().filter { it.state.mediaLinkId == mediaLinkId }.forEach { session ->
            synchronized(session) { session.tracks = session.tracks.plus(track, file) }
        }
    }

    /** Look for the same tracks when the user plays another file of the title. */
    suspend fun rememberTracks(
        session: PlayerSession,
        choice: TrackChoice,
    ) {
        if (session.mediaFile.isExtra) return
        rememberTracks(session.state.userId, session.mediaFile.titleId, session.state.mediaLinkId, session.tracks, choice)
    }

    internal suspend fun rememberTracks(
        userId: UserId,
        titleId: MetadataId,
        mediaLinkId: MediaLinkId,
        tracks: SessionTracks,
        choice: TrackChoice,
    ) = titleTracksLock.withLock {
        val remembered = queries.fetchTitleTracks(userId, titleId)
        val changed = tracks.remember(choice, remembered, mediaLinkId)
        if (changed != remembered) queries.saveTitleTracks(userId, titleId, changed)
    }

    /**
     * The text of a subtitle, null when there is no such session or text.
     *
     * @param position of the player, only the ones around it are returned while reading all takes long.
     */
    suspend fun getSubtitles(
        mediaLinkId: MediaLinkId,
        token: String,
        trackId: String,
        position: Duration,
    ): SubtitleCues? {
        val session = findSession(mediaLinkId, token) ?: return null
        val track = session.tracks.findText(trackId) ?: return null
        return readSubtitles(session, track, position)
    }

    /** All of a subtitle in the WebVTT format, null when there is no such session or text. */
    suspend fun getWebVtt(
        mediaLinkId: MediaLinkId,
        token: String,
        trackId: String,
    ): String? {
        val session = findSession(mediaLinkId, token) ?: return null
        val track = session.tracks.findText(trackId) ?: return null
        return writeWebVtt(readSubtitles(session, track, Duration.ZERO, WHOLE_SUBTITLE_TIMEOUT).cues)
    }

    private suspend fun readSubtitles(
        session: PlayerSession,
        track: SubtitleTrack,
        position: Duration,
        timeout: Duration = SUBTITLE_TIMEOUT,
    ): SubtitleCues {
        val (file, info) = session.mediaFile.run { path to info }
        session.tracks.subtitleFiles[track.id]?.let {
            return SubtitleCues(subtitleExtractor.readExternal(it, track.language, info.video?.frameRate))
        }
        return if (subtitleExtractor.extract(file, info.subtitleTracks, timeout)) {
            SubtitleCues(subtitleExtractor.readEmbedded(file, track, info.subtitleTracks, info.start))
        } else {
            SubtitleCues(subtitleExtractor.readWindow(file, track, position, info.start), isComplete = false)
        }
    }

    /**
     * The best text subtitle in a file next to [mediaLinkId], for players that can't choose one. Null without any.
     *
     * @param languages the first is preferred most.
     */
    suspend fun getSubtitleFile(
        mediaLinkId: MediaLinkId,
        access: ContentAccess,
        languages: List<String>,
    ): List<SubtitleCue>? {
        val mediaLink = queries.fetchMediaLink(mediaLinkId, access) ?: return null
        val video = mediaLink.filePath?.run(fs::getPath) ?: return null
        val (track, file) = findSubtitleFiles(mediaLink, video, access)
            .toList()
            .filter { (track) -> track.codec != "sub" }
            .minWithOrNull(
                compareBy<Pair<SubtitleTrack, Path>>(
                    { (track) -> languages.indexOfFirst { isSameLanguage(it, track.language) }.takeIf { it >= 0 } ?: languages.size },
                    { (track) -> track.isForced },
                    { (track) -> track.isCommentary },
                    { (track) -> track.isHearingImpaired },
                ),
            ) ?: return null
        return subtitleExtractor.readExternal(file, track.language, frameRate = null)
    }

    private suspend fun openOriginal(
        file: Path,
        container: String,
    ): OriginalFile =
        try {
            withContext(IO) { OriginalFile(file, container) }
        } catch (_: IOException) {
            throw StreamStartException("The file is missing or can't be read")
        }

    /** Null when the user has to start the file from its beginning. */
    private suspend fun findAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        runtime: Duration,
    ): Duration? = queries.fetchAudiobookPosition(mediaLinkId, userId)?.takeIf { it < runtime }

    /** Positions that are not stored yet are only known by the active sessions. */
    private fun findActiveState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): PlaybackState? =
        activeSessions()
            .filter { it.channelId == null && it.plays(mediaLinkId, userId) }
            .maxByOrNull { it.state.updatedAt }
            // A forgotten position is not continued.
            ?.run { if (watchedChange == null) state else state.copy(position = ZERO) }

    private fun PlayerSession.plays(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): Boolean = state.mediaLinkId == mediaLinkId && state.userId == userId

    /** The player of [userId] that last played the file, also on a channel. */
    fun findSession(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): PlayerSession? =
        activeSessions()
            .filter { it.plays(mediaLinkId, userId) }
            .maxByOrNull { it.state.updatedAt }

    /**
     * Add what the user played without a connection. It never replaces what is newer, and sending it again changes nothing.
     * Files that are gone or hidden are ignored.
     *
     * @param clockOffset what has to be added to the times of the device.
     */
    suspend fun addOfflineProgress(
        userId: UserId,
        permissions: Set<Permission>,
        entries: List<PlaybackProgress>,
        clockOffset: Duration = ZERO,
    ) {
        val access = queries.fetchAccess(userId, permissions)
        entries.filter { it.isValid }.sortedBy(PlaybackProgress::updatedAt).forEach { progress ->
            stateLock.withLock {
                val mediaLink = queries.fetchMediaLink(progress.mediaLinkId, access)?.takeIf { it.mediaKind != MediaKind.MUSIC }
                val metadataId = mediaLink?.metadataId ?: return@withLock
                // Nothing can have been played in the future.
                val updatedAt = minOf(progress.updatedAt + clockOffset, Clock.System.now())
                if (mediaLink.mediaKind == MediaKind.AUDIOBOOK) {
                    val position = progress.position.coerceIn(ZERO, progress.runtime)
                    val startsBook = startsBook(position, progress.runtime)
                    return@withLock queries.saveOfflineAudiobookPosition(mediaLink.id, userId, position, startsBook, updatedAt)
                }
                if (recorder.isKnown(userId, progress)) return@withLock
                val state = PlaybackState(
                    id = PlaybackStateId(ObjectId.next()),
                    mediaLinkId = progress.mediaLinkId,
                    metadataId = metadataId,
                    userId = userId,
                    position = progress.position.coerceIn(ZERO, progress.runtime),
                    runtime = progress.runtime,
                    createdAt = updatedAt - (progress.updatedAt - progress.startedAt),
                    updatedAt = updatedAt,
                )
                val decidedAt = queries.fetchLastDecision(userId, queries.fetchTitleIds(progress.mediaLinkId))
                if (decidedAt == null || decidedAt < updatedAt) storeOffline(state)
                recorder.saveOffline(state, progress)
            }
        }
    }

    /** The files of a book can be shorter than the threshold. */
    private fun startsBook(
        position: Duration,
        runtime: Duration,
    ) = position.isPastThreshold() || position >= runtime / 2

    private suspend fun storeOffline(state: PlaybackState) {
        if (state.isComplete) {
            // The device sends it again then.
            check(queries.completePlayback(state)) { "Failed to mark '${state.metadataId}' as watched" }
            return
        }
        val stored = queries.fetchPlaybackState(state.mediaLinkId, state.userId)
        if (!state.position.isPastThreshold() || (stored != null && stored.updatedAt >= state.updatedAt)) return
        // A player that is open keeps the id that it has started with.
        val id = (stored ?: findActiveState(state.mediaLinkId, state.userId))?.id ?: state.id
        if (!queries.updatePlaybackState(id, state.position, state.updatedAt)) queries.insertPlaybackState(state.copy(id = id))
    }

    /** Ignored once [session] has ended, so it can't bring back a position that was removed. */
    suspend fun updatePosition(
        session: PlayerSession,
        position: Duration,
    ) {
        stateLock.withLock {
            // Players repeat their position when they are closed, that is no new activity.
            if (!isSessionActive(session) || position == session.state.position) return
            session.state = session.state.copy(position = position, updatedAt = Clock.System.now())
            if (session.isAudiobook && !isForgotten(session)) {
                val state = session.state
                val startsBook = startsBook(position, session.mediaFile.info.runtime)
                queries.saveAudiobookPosition(state.mediaLinkId, state.userId, position, startsBook)
            }
            session.bookListening?.let { bookRecorder.update(it, session.state, session.device, session.client) }
            session.listening?.let { listenRecorder.update(it, session.state, session.device, session.client) }
            if (!session.isVideo || session.mediaFile.isExtra) return
            if (session.isRemembered && !isForgotten(session)) storePosition(session.state, position)
            recorder.update(session.recording, session.state, describe(session))
        }
    }

    /** For the history. */
    private fun describe(session: PlayerSession): PlaybackDetails {
        val sent =
            transcodeSessionManager.getPlan(session.id)?.describeOutput() ?: (session.preparedInfo ?: session.mediaFile.info).describe()
        return PlaybackDetails(session.device, session.client, session.isRemote, session.method, session.reasons, sent.height)
    }

    /** Whether the position of [session] isn't stored because the user changed what is stored about it. */
    private fun isForgotten(session: PlayerSession): Boolean {
        val change = session.watchedChange ?: return false
        val isAtEnd = change.isAtEnd && session.isComplete
        val hasMovedOn = (session.state.position - change.position).absoluteValue.isPastThreshold()
        session.watchedChange = change.copy(isAtEnd = isAtEnd).takeIf { isAtEnd || change.isWatched || !hasMovedOn }
        return session.watchedChange != null
    }

    /**
     * Mark movies, episodes and audiobooks with [store], or remove their marks. Players that are open for them neither
     * bring back their positions nor decide about it again when they are closed.
     */
    suspend fun changeWatched(
        userId: UserId,
        metadataIds: Collection<MetadataId>,
        isWatched: Boolean,
        store: suspend () -> Unit,
    ) = change(userId, metadataIds, store) { WatchedChange(it.state.position, isWatched, it.isComplete) }

    /**
     * Forget positions with [store]. Players that are open for them still mark what is watched to the end,
     * unless the user has already decided about that.
     */
    suspend fun removePositions(
        userId: UserId,
        metadataIds: Collection<MetadataId>,
        store: suspend () -> Unit,
    ) = change(userId, metadataIds, store) { session ->
        val previous = session.watchedChange
        WatchedChange(
            position = session.state.position,
            isWatched = previous?.isWatched == true,
            isAtEnd = previous?.isAtEnd == true && session.isComplete,
        )
    }

    private suspend fun change(
        userId: UserId,
        metadataIds: Collection<MetadataId>,
        store: suspend () -> Unit,
        createChange: (PlayerSession) -> WatchedChange,
    ) {
        val ids = metadataIds.toSet()
        stateLock.withLock {
            val open = activeSessions().filter { it.state.userId == userId }.filter { session ->
                val titleIds = queries.fetchTitleIds(session.state.mediaLinkId).ifEmpty { listOf(session.state.metadataId) }
                titleIds.any(ids::contains)
            }
            store()
            open.forEach { it.watchedChange = createChange(it) }
        }
    }

    /** The file can be matched to another title while it is played, null when it became an extra. */
    private suspend fun PlaybackState.withCurrentTitle(): PlaybackState? {
        val link = queries.fetchMediaLink(mediaLinkId, ContentAccess.All)
        if (link?.extraType != null) return null
        return link?.metadataId?.let { copy(metadataId = it) } ?: this
    }

    private suspend fun storePosition(
        state: PlaybackState,
        position: Duration,
    ): Boolean {
        if (!position.isPastThreshold()) return false
        return try {
            if (queries.updatePlaybackState(state.id, position)) return true
            val current = state.withCurrentTitle() ?: return false
            queries.insertPlaybackState(current.copy(position = position, updatedAt = Clock.System.now()))
        } catch (e: DataAccessException) {
            // The next position tries it again.
            logger.error("Failed to store the position in file '${state.mediaLinkId}'", e)
            false
        }
    }

    /** End [session] when its player is gone. */
    suspend fun closeSession(session: PlayerSession) {
        finishSession(session, deleteOutput = true)
    }

    /** End [session] and let its player show [message]. */
    internal suspend fun closeSession(
        session: PlayerSession,
        message: String,
    ) {
        session.endMessage = message
        finishSession(session, deleteOutput = true)
    }

    /**
     * Stops the session if it belongs to [userId], or any session when null.
     *
     * @param message shown to the user, null for none.
     */
    suspend fun stopSession(
        tokenOrId: String,
        userId: UserId?,
        deleteOutput: Boolean,
        message: String? = null,
    ): Boolean {
        val session = sessions[tokenOrId] ?: activeSessions().firstOrNull { it.id.value == tokenOrId }
        if (session == null || (userId != null && session.state.userId != userId)) return false
        if (message != null) session.endMessage = message
        return finishSession(session, deleteOutput)
    }

    /** End [session] and mark the media as watched when it is at its end. */
    private suspend fun finishSession(
        session: PlayerSession,
        deleteOutput: Boolean,
    ): Boolean {
        if (!removeSession(session)) return false
        withContext(NonCancellable) {
            try {
                completeIfWatched(session)
            } finally {
                // Nobody else would stop converting.
                endSession(session, deleteOutput)
            }
        }
        return true
    }

    /** Mark what was at its end when the server died, before anything is played. */
    suspend fun completeInterrupted() {
        queries
            .fetchPlaybackStates()
            .filter(PlaybackState::isComplete)
            .sortedBy(PlaybackState::updatedAt)
            .forEach { queries.completePlayback(it) }
    }

    private suspend fun completeIfWatched(session: PlayerSession) {
        if (!session.isRemembered || !session.isComplete || session.mediaFile.isExtra) return
        stateLock.withLock {
            if (session.watchedChange?.isAtEnd != true) {
                session.isWatched = session.state.withCurrentTitle()?.let { queries.completePlayback(it) } == true
            }
        }
    }

    /** Returns false when it had already ended. */
    private suspend fun endSession(
        session: PlayerSession,
        deleteOutput: Boolean = true,
    ): Boolean {
        val isRemoved = removeSession(session)
        withContext(NonCancellable) { transcodeSessionManager.stopSession(session.id, deleteOutput) }
        return isRemoved
    }

    private fun removeSession(session: PlayerSession): Boolean {
        val isRemoved = sessions.remove(session.token, session)
        session.end()
        return isRemoved
    }

    /** Null unless the session plays the original file, and when that was replaced since. */
    suspend fun getOriginalSession(
        mediaLinkId: MediaLinkId,
        token: String,
    ): PlayerSession? {
        val session = findSession(mediaLinkId, token) ?: return null
        val original = session.original ?: return null
        return session.takeIf { withContext(IO) { original.isUnchanged() } }
    }

    fun getSession(
        mediaLinkId: MediaLinkId,
        token: String,
        userId: UserId,
    ): PlayerSession? = findSession(mediaLinkId, token)?.takeIf { it.state.userId == userId }

    /**
     * @param size the position of one of the sizes in the master playlist. Null for the address that players get when
     * there is only one, where the codecs can come first.
     */
    fun getPlaylist(
        mediaLinkId: MediaLinkId,
        token: String,
        size: Int? = null,
    ): String? {
        val session = findSession(mediaLinkId, token) ?: return null
        if (session.adaptsQuality && size == null) return null
        val plan = transcodeSessionManager.getSizes(session.id).getOrNull(size ?: 0) ?: return null
        val codecPlaylist = if (size == null) createCodecPlaylist(token, plan) else null
        return codecPlaylist ?: createHlsPlaylist(segmentName(mediaLinkId, size.takeIf { session.adaptsQuality }), token, plan)
    }

    /**
     * All sizes that the player can change between and, if wanted, the text subtitles. Null when there is nothing to
     * list besides the stream itself, or when the original is played.
     */
    fun getMasterPlaylist(
        mediaLinkId: MediaLinkId,
        token: String,
        withSubtitles: Boolean,
    ): String? {
        val session = findSession(mediaLinkId, token) ?: return null
        val plan = transcodeSessionManager.getPlan(session.id) ?: return null
        val subtitles = if (withSubtitles) session.tracks.text.ifEmpty { return null } else emptyList()
        return if (session.adaptsQuality) {
            createMasterPlaylist(token, transcodeSessionManager.getSizes(session.id), plan, subtitles)
        } else {
            createMasterPlaylist(token, plan, subtitles)
        }
    }

    /**
     * The DASH manifest with the same segments as the HLS playlists, null unless they are mp4.
     *
     * @param withSubtitles whether to list the text subtitles, which players could show by themselves then.
     */
    suspend fun getManifest(
        mediaLinkId: MediaLinkId,
        token: String,
        withSubtitles: Boolean,
    ): String? {
        val session = findSession(mediaLinkId, token) ?: return null
        val plan = transcodeSessionManager.getPlan(session.id)?.takeIf { it.isFmp4 } ?: return null
        val sizes = transcodeSessionManager.getSizes(session.id)
        return createDashManifest(
            token = token,
            sizes = sizes,
            start = plan,
            header = readHeader(session, sizes.indexOf(plan)),
            audio = session.tracks.audio.find { it.index == session.audioTrack },
            subtitles = if (withSubtitles) session.tracks.text else emptyList(),
        )
    }

    private suspend fun readHeader(
        session: PlayerSession,
        size: Int,
    ): Mp4Header? {
        val file = transcodeSessionManager.getHeader(session.id, size) ?: return null
        return withContext(IO) { readMp4Header(file) }
    }

    /** What the segments of a [representation] in the DASH manifest start with. */
    suspend fun getDashHeader(
        mediaLinkId: MediaLinkId,
        token: String,
        representation: String,
    ): ByteArray? {
        val session = findSession(mediaLinkId, token) ?: return null
        val size = findSize(session, representation) ?: return null
        val kind = if (representation == AUDIO_REPRESENTATION) TrackKind.AUDIO else TrackKind.VIDEO
        return readHeader(session, size)?.keepTrack(kind)
    }

    /** The segment [index] of a [representation] in the DASH manifest. */
    suspend fun getDashSegment(
        mediaLinkId: MediaLinkId,
        token: String,
        representation: String,
        index: Int,
    ): SegmentTrack? {
        val session = findSession(mediaLinkId, token) ?: return null
        val size = findSize(session, representation) ?: return null
        val isAudio = representation == AUDIO_REPRESENTATION
        val file = if (isAudio) {
            transcodeSessionManager.getSegmentOfAnySize(session.id, index)
        } else {
            transcodeSessionManager.getSegment(session.id, size, index)
        } ?: return null
        // The tracks have the same ids in all sizes.
        val trackId = readHeader(session, size)?.findTrackId(if (isAudio) TrackKind.AUDIO else TrackKind.VIDEO) ?: return null
        return withContext(IO) { readSegmentTrack(file, trackId) }
    }

    /** The one that is played for audio, which is the same in all of them. */
    private fun findSize(
        session: PlayerSession,
        representation: String,
    ): Int? =
        if (representation == AUDIO_REPRESENTATION) {
            transcodeSessionManager.getSizes(session.id).indexOf(transcodeSessionManager.getPlan(session.id)).takeIf { it >= 0 }
        } else {
            findVideoSize(representation)
        }

    fun getSubtitlePlaylist(
        mediaLinkId: MediaLinkId,
        token: String,
        trackId: String,
    ): String? {
        val session = findSession(mediaLinkId, token) ?: return null
        val plan = transcodeSessionManager.getPlan(session.id) ?: return null
        return session.tracks.findText(trackId)?.let { createSubtitlePlaylist(token, plan) }
    }

    /** What a subtitle shows during the segment [index] of the video, in the WebVTT format. */
    suspend fun getSubtitleSegment(
        mediaLinkId: MediaLinkId,
        token: String,
        trackId: String,
        index: Int,
    ): String? {
        val session = findSession(mediaLinkId, token) ?: return null
        val plan = transcodeSessionManager.getPlan(session.id) ?: return null
        val track = session.tracks.findText(trackId) ?: return null
        val start = plan.segmentStarts.getOrNull(index) ?: return null
        val cues = try {
            session.streamedSubtitles.getSegment(trackId, start, start + plan.segmentDuration(index)) {
                readSubtitles(session, track, start)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Players would stop the video without a segment.
            logger.warn("Failed to read subtitle {} of {}", trackId, session.mediaPath, e)
            emptyList()
        }
        return writeWebVtt(cues, plan.timestampOffset)
    }

    /** How [session] is converted, null when it plays the original file or has ended. */
    fun getPlan(session: PlayerSession): StreamPlan? = transcodeSessionManager.getPlan(session.id)

    suspend fun getFilePathForSegment(
        mediaLinkId: MediaLinkId,
        token: String,
        segmentFile: String,
    ): Path? {
        val session = findSession(mediaLinkId, token) ?: return null
        return transcodeSessionManager.getFilePathForSegment(session.id, segmentFile)
    }

    private fun findSession(
        mediaLinkId: MediaLinkId,
        token: String,
    ): PlayerSession? = sessions[token]?.takeIf { it.state.mediaLinkId == mediaLinkId }

    fun isSessionActive(session: PlayerSession): Boolean = sessions.containsKey(session.token)

    /** Stop all sessions and delete their files. */
    suspend fun stopAll() {
        val stopped = activeSessions()
        stopped.forEach { removeSession(it) }
        transcodeSessionManager.stopAll()
        subtitleExtractor.close()
        stopped.forEach { completeIfWatched(it) }
    }

    /** Why an active session can't continue. */
    fun getSessionFailure(session: PlayerSession): String? = transcodeSessionManager.getFailure(session.id)
}

private val PlaybackProgress.isValid: Boolean
    get() = runtime.isPositive() && runtime.isFinite() && position.isFinite() && watched.isFinite() && startedAt <= updatedAt

private class PreparedPlayback(
    val file: Path,
    val info: MediaInfo,
    /** Null when the file is played as it is. */
    val plan: StreamPlan?,
    /** Why the original isn't played. */
    val reasons: Set<PlaybackReason>,
)

private fun Duration.isPastThreshold(): Boolean {
    return this > REMEMBER_STATE_THRESHOLD
}
