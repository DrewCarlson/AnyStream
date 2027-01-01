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
package anystream.service.stream

import anystream.db.MusicListenDao
import anystream.db.PlaybackHistoryDao
import anystream.db.TitleTracks
import anystream.models.AudioFormat
import anystream.models.AudioMode
import anystream.models.AudioTitle
import anystream.models.AudioTrack
import anystream.models.ClientCapabilities
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.DynamicRange
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlayableFormat
import anystream.models.PlaybackLimits
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackRequest
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.StreamDetails
import anystream.models.StreamFormat
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.VideoFormat
import anystream.models.VideoQuality
import anystream.models.api.DownloadedSubtitle
import anystream.models.api.PlaybackProgress
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.service.stream.subtitle.toTrack
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.engine.spec.tempfile
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jooq.exception.DataAccessException
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Stores positions, slow enough to overlap when they are not guarded. */
private class FakeQueries(
    private val mediaLink: MediaLink,
) : StreamServiceQueries by mockk(relaxed = true) {
    val rows = CopyOnWriteArrayList<PlaybackState>()
    val subtitleLinks = mutableListOf<MediaLink>()
    var titleTracks = TitleTracks()
    var maxVideoEncodings = 0

    @Volatile
    var limits = UserStreamLimits()

    @Volatile
    var viewingMessage: String? = null

    /** Who manages a profile. */
    val accounts = mutableMapOf<UserId, UserId>()

    override suspend fun fetchLimits(
        userId: UserId,
        isAtHome: Boolean,
    ) = StreamLimits(accounts[userId] ?: userId, limits, viewingMessage = viewingMessage)

    /** By the version of the file. */
    val detectedMarkers = mutableMapOf<String, List<MediaMarker>>()

    override suspend fun fetchDetectedMarkers(
        mediaLinkId: MediaLinkId,
        fileVersion: String,
    ) = detectedMarkers[fileVersion].orEmpty()

    /** By the version of the file. */
    val preparedFiles = mutableMapOf<String, Map<Path, VideoQuality>>()

    override suspend fun fetchPreparedFiles(
        mediaLinkId: MediaLinkId,
        fileVersion: String,
    ) = preparedFiles[fileVersion].orEmpty()

    override suspend fun fetchMaxVideoEncodings() = maxVideoEncodings

    override suspend fun fetchAudioTitle(id: MetadataId) = AudioTitle("Song", "Artist")

    override suspend fun fetchRelatedFiles(
        mediaLink: MediaLink,
        access: ContentAccess,
    ) = subtitleLinks

    val downloadedSubtitles = mutableMapOf<SubtitleTrack, Path>()

    override suspend fun fetchDownloadedSubtitles(mediaLinkId: MediaLinkId) = downloadedSubtitles.toMap()

    override suspend fun fetchTrackPreferences(userId: UserId) = TrackPreferences()

    override suspend fun fetchTitleTracks(
        userId: UserId,
        titleId: MetadataId,
    ) = titleTracks

    override suspend fun saveTitleTracks(
        userId: UserId,
        titleId: MetadataId,
        tracks: TitleTracks,
    ) {
        titleTracks = tracks
    }

    @Volatile
    var access = ContentAccess.All

    override suspend fun fetchAccess(
        userId: UserId,
        permissions: Set<Permission>,
    ) = access

    override suspend fun fetchMediaLink(
        mediaLinkId: MediaLinkId,
        access: ContentAccess,
    ) = mediaLink.takeUnless { access.isLimited }

    var additionalEpisodes = emptyList<MetadataId>()

    override suspend fun fetchTitleIds(mediaLinkId: MediaLinkId) = listOfNotNull(mediaLink.metadataId) + additionalEpisodes

    var latestPosition: PlaybackState? = null

    override suspend fun fetchLatestPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        runtime: Duration,
    ) = latestPosition

    /** In the file of an audiobook. */
    @Volatile
    var bookPosition: Duration? = null

    override suspend fun fetchAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ) = bookPosition

    override suspend fun saveAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        position: Duration,
        startsBook: Boolean,
    ): Boolean {
        if (bookPosition == null && !startsBook) return false
        bookPosition = position
        return true
    }

    override suspend fun saveOfflineAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        position: Duration,
        startsBook: Boolean,
        playedAt: Instant,
    ) {
        if (startsBook) bookPosition = position
    }

    override suspend fun fetchPlaybackStates() = rows.toList()

    override suspend fun fetchPlaybackState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): PlaybackState? {
        delay(5.milliseconds)
        return rows.firstOrNull { it.mediaLinkId == mediaLinkId && it.userId == userId }
    }

    @Volatile
    var isDatabaseFull = false

    override suspend fun fetchLastDecision(
        userId: UserId,
        titleIds: List<MetadataId>,
    ): Instant? = null

    override suspend fun insertPlaybackState(playbackState: PlaybackState) = rows.add(playbackState)

    override suspend fun updatePlaybackState(
        stateId: PlaybackStateId,
        position: Duration,
        updatedAt: Instant,
    ): Boolean {
        if (isDatabaseFull) throw DataAccessException("The disk is full")
        val index = rows.indexOfFirst { it.id == stateId }
        delay(5.milliseconds)
        if (index != -1) rows[index] = rows[index].copy(position = position, updatedAt = updatedAt)
        return index != -1
    }

    val completed = CopyOnWriteArrayList<PlaybackStateId>()
    val watched = CopyOnWriteArrayList<MetadataId>()

    override suspend fun completePlayback(playbackState: PlaybackState): Boolean {
        if (isDatabaseFull) return false
        completed += playbackState.id
        watched += playbackState.metadataId
        rows.removeIf { it.id == playbackState.id }
        return true
    }
}

class StreamServiceTest :
    FunSpec({
        val linkId = MediaLinkId("link")
        val userId = UserId("user")
        val client = PlaybackRequest()
        val savedState = PlaybackState(
            id = PlaybackStateId("state"),
            mediaLinkId = linkId,
            position = 5.minutes,
            userId = userId,
            metadataId = MetadataId("movie"),
            runtime = 100.minutes,
            createdAt = Clock.System.now(),
            updatedAt = Clock.System.now(),
        )

        var currentTitle = savedState.metadataId
        var extra: String? = null
        var currentKind = MediaKind.MOVIE

        fun createMediaLink(path: String) =
            mockk<MediaLink> {
                every { id } returns linkId
                every { filePath } returns path
                every { metadataId } answers { currentTitle.takeIf { extra == null } }
                every { rootMetadataId } answers { currentTitle.takeIf { extra != null } }
                every { extraType } answers { extra }
                every { mediaKind } answers { currentKind }
            }

        val queries = FakeQueries(createMediaLink("/movie.mkv"))
        val rows = queries.rows
        val probe = mockk<MediaFileProbe> {
            coEvery { probeFile(any(), any()) } returns
                MediaInfo(setOf("matroska"), 100.minutes, video = null, audio = MediaInfo.AudioTrack(0, "aac"), container = "mkv")
        }

        beforeTest {
            rows.clear()
            rows += savedState
            queries.completed.clear()
            queries.watched.clear()
            currentTitle = savedState.metadataId
            extra = null
            queries.latestPosition = null
            currentKind = MediaKind.MOVIE
            queries.additionalEpisodes = emptyList()
            queries.access = ContentAccess.All
            queries.limits = UserStreamLimits()
            queries.viewingMessage = null
            queries.isDatabaseFull = false
        }

        val playsOriginal = PlaybackRequest(
            capabilities = ClientCapabilities(direct = listOf(PlayableFormat(setOf("mkv"), audio = listOf(AudioFormat("aac"))))),
        )

        val extractor = SubtitleExtractor(tempdir().toPath()) { error("Nothing to extract") }

        fun serviceFor(
            encoder: FakeEncoder = FakeEncoder(),
            storage: StreamServiceQueries = queries,
            fileProbe: MediaFileProbe = probe,
            historyDao: PlaybackHistoryDao = mockk(relaxed = true),
            listenRecorder: MusicListenRecorder = MusicListenRecorder(mockk(relaxed = true)),
        ) = StreamService(
            queries = storage,
            mediaFileProbe = fileProbe,
            transcodeSessionManager = TranscodeSessionManager(encoder),
            subtitleExtractor = extractor,
            recorder = PlaybackRecorder(historyDao),
            listenRecorder = listenRecorder,
            transcodePath = tempdir().toPath(),
            fs = FileSystems.getDefault(),
        ).apply { freeStreamTimeout = 500.milliseconds }

        suspend fun StreamService.start(
            request: PlaybackRequest = client,
            user: UserId = userId,
        ) = startPlayback(linkId, user, setOf(Permission.ViewCollection), request, isAtHome = true)

        suspend fun StreamService.firstSegment(session: PlayerSession) = getFilePathForSegment(linkId, session.token, "link-50.ts")

        fun FakeEncoder.running() = runs.count { !it.isKilled && !it.isDone }

        test("closing the previous player does not stop a stream that is starting") {
            val encoder = FakeEncoder(autoFinish = false)
            val service = serviceFor(encoder)
            coroutineScope {
                val first = async { service.start() }
                eventually(5.seconds) { encoder.runs.size shouldBe 1 }
                encoder.runs.last().writeUntil(50)
                val old = first.await()

                encoder.runs.last().fail()
                encoder.failOnStart = true
                service.getFilePathForSegment(linkId, old.token, "link-51.ts") shouldBe null
                service.getSessionFailure(old).shouldNotBeNull()
                encoder.failOnStart = false

                val runs = encoder.runs.size
                val retry = async { service.start() }
                eventually(5.seconds) { encoder.runs.size shouldBe runs + 1 }
                service.closeSession(old)
                encoder.runs.last().writeUntil(50)
                service.firstSegment(retry.await()).shouldNotBeNull()
            }
            service.stopAll()
        }

        test("playing again right after closing starts a new stream") {
            val service = serviceFor()
            repeat(20) {
                coroutineScope {
                    val old = service.start()
                    val release = async { service.closeSession(old) }
                    val new = service.start()
                    release.await()
                    service.firstSegment(new).shouldNotBeNull()
                    service.closeSession(new)
                }
                service.getPlaybackSessions().sessions.shouldBeEmpty()
            }
        }

        test("administrators see what is played and how, but not where the files are") {
            val service = serviceFor()
            val session = service.start()
            session.device = "Living room"
            session.client = "Android"
            service.getPlaybackSessions().sessions.single().run {
                device shouldBe "Living room"
                this.client shouldBe "Android"
                audioTitle.shouldBeNull()
                source.shouldNotBeNull()
                output.shouldNotBeNull().container shouldBe "hls"
                isOptimized shouldBe false
                transcode.shouldNotBeNull().run { mediaPath + outputPath + ffmpegCommand } shouldBe ""
            }
            service.stopAll()
        }

        test("what is delivered is described") {
            val info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 1.minutes,
                video = null,
                audio = MediaInfo.AudioTrack(0, "flac", channels = 6),
                container = "mkv",
                bitrate = 5_000_000,
            )
            info.describe() shouldBe
                StreamDetails(container = "mkv", audioCodec = "flac", audioChannels = 6, bitrate = 5_000_000)
        }

        test("a stream that is stopped while it is starting does not stay active") {
            val encoder = FakeEncoder(autoFinish = false)
            val service = serviceFor(encoder)
            coroutineScope {
                val start = async { runCatching { service.start() } }
                eventually(5.seconds) { encoder.runs.size shouldBe 1 }
                val id = service
                    .getPlaybackSessions()
                    .sessions
                    .single()
                    .id
                service.stopSession(id.value, userId = null, deleteOutput = true) shouldBe true
                start.await().isFailure shouldBe true
            }
            service.getPlaybackSessions().sessions.shouldBeEmpty()
            encoder.running() shouldBe 0
        }

        test("markers that were found in another version of the file are ignored") {
            val file = tempfile(suffix = ".mkv").toPath().apply { writeText("video") }
            val storage = FakeQueries(createMediaLink("$file"))
            val marker = MediaMarker(MediaMarkerType.INTRO, 1.minutes, 2.minutes)
            storage.detectedMarkers[file.fileVersion()] = listOf(marker)
            val service = serviceFor(storage = storage)
            service.start().markers shouldBe listOf(marker)
            file.writeText("another video")
            service.start().markers.shouldBeEmpty()
            service.stopAll()
        }

        test("only what the user can see is started, and it ends when that is taken away") {
            val encoder = FakeEncoder()
            val service = serviceFor(encoder)
            val limited = ContentAccess(libraryIds = emptySet())
            val session = service.start()
            service.endForbiddenSessions(userId)
            service.isSessionActive(session) shouldBe true

            queries.access = limited
            service.endForbiddenSessions(UserId("other"))
            service.isSessionActive(session) shouldBe true
            service.endForbiddenSessions(userId)
            service.getPlaybackSessions().sessions.shouldBeEmpty()
            service.firstSegment(session) shouldBe null
            encoder.running() shouldBe 0

            shouldThrow<StreamStartException> { service.start() }
            service.getPlaybackState(linkId, userId, emptySet()) shouldBe null
            service.getPlaybackSessions().sessions.shouldBeEmpty()
        }

        test("a session that can't be checked doesn't keep the others playing") {
            val failing = object : StreamServiceQueries by queries {
                override suspend fun fetchAccess(
                    userId: UserId,
                    permissions: Set<Permission>,
                ): ContentAccess {
                    if (queries.access != ContentAccess.All && userId == UserId("broken")) throw IOException("locked")
                    return queries.access
                }
            }
            val service = serviceFor(storage = failing)
            val users = listOf(UserId("first"), UserId("broken"), UserId("last"))
            val sessions = users.map { service.start(user = it) }
            queries.access = ContentAccess(libraryIds = emptySet())
            shouldThrow<IOException> { service.endForbiddenSessions() }
            sessions.map { service.isSessionActive(it) } shouldBe listOf(false, true, false)
            service.stopAll()
        }

        test("what is taken away while it starts does not play") {
            val changing = object : StreamServiceQueries by queries {
                override suspend fun fetchMaxVideoEncodings(): Int {
                    queries.access = ContentAccess(libraryIds = emptySet())
                    return 0
                }
            }
            val service = serviceFor(storage = changing)
            shouldThrow<StreamStartException> { service.start() }
            service.getPlaybackSessions().sessions.shouldBeEmpty()
        }

        test("H.264 is used when the hardware fails to start a better codec") {
            val encoder = FakeEncoder().apply {
                hardware = VideoEncoder.NVENC
                efficientEncoders = listOf(EfficientEncoder(VideoTarget.HEVC, VideoEncoder.NVENC, pixelRate = 1e9))
            }
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns MediaInfo(
                    formats = setOf("matroska"),
                    runtime = 100.minutes,
                    video = MediaInfo.VideoTrack(0, "vp9", 1920, 1080, hasBFrames = false, frameRate = 24.0),
                    audio = MediaInfo.AudioTrack(1, "opus"),
                    container = "mkv",
                )
            }
            val service = serviceFor(encoder, fileProbe = videoProbe)
            val formats = listOf(
                PlayableFormat(setOf("ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))),
                PlayableFormat(setOf("fmp4"), listOf(VideoFormat("hevc")), listOf(AudioFormat("aac"))),
            )
            val request = PlaybackRequest(capabilities = ClientCapabilities(hls = formats))
            val efficient = service.start(request)
            efficient.method shouldBe PlaybackMethod.HLS_PARTIAL
            service.getPlaylist(linkId, efficient.token).shouldNotBeNull() shouldContain "CODECS=\"hvc1"
            service.getPlaylist(linkId, efficient.token, size = 0).shouldNotBeNull() shouldContain "-init.mp4"

            service.getPlaylist(linkId, efficient.token, size = 1).shouldBeNull()

            encoder.failEfficientOnStart = true
            val session = service.start(request)
            session.method shouldBe PlaybackMethod.HLS_FULL
            service.getPlaylist(linkId, session.token).shouldNotBeNull() shouldContain "-0.ts"

            // Clients of older versions can't ask for something else when it doesn't play.
            encoder.failEfficientOnStart = false
            encoder.runs.clear()
            service.start(client)
            encoder.runs.none { it.job.plan.usesEfficientCodec } shouldBe true
            service.stopAll()
        }

        test("DASH is chosen when it keeps more, and only then") {
            var codec = "vp9"
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } answers {
                    MediaInfo(
                        formats = setOf("matroska"),
                        runtime = 100.minutes,
                        video = MediaInfo.VideoTrack(0, codec, 1920, 1080, hasBFrames = false, frameRate = 24.0),
                        audio = MediaInfo.AudioTrack(1, "aac"),
                        container = "mkv",
                    )
                }
                coEvery { findKeyframes(any(), any(), any(), any()) } returns List(1000) { (it * 6).seconds }
            }
            val service = serviceFor(FakeEncoder().apply { writesMp4 = true }, fileProbe = videoProbe)
            val aac = listOf(AudioFormat("aac"))
            val capabilities = ClientCapabilities(
                hls = listOf(PlayableFormat(setOf("ts"), listOf(VideoFormat("h264")), aac)),
                dash = listOf(PlayableFormat(setOf("fmp4"), listOf(VideoFormat("h264"), VideoFormat("vp9")), aac)),
            )

            suspend fun startWith(request: PlaybackRequest) = service.start(request).let { it to service.getPlan(it)?.format }
            val (session, format) = startWith(PlaybackRequest(capabilities = capabilities))
            format shouldBe StreamFormat.DASH
            session.method shouldBe PlaybackMethod.HLS_COPY
            service.getManifest(linkId, session.token, withSubtitles = false).shouldNotBeNull() shouldContain "avc1.640028"
            service.getDashHeader(linkId, session.token, "audio").shouldNotBeNull()
            service.getDashSegment(linkId, session.token, "video-0", 50).shouldNotBeNull()
            service.getDashSegment(linkId, session.token, "video-1", 50).shouldBeNull()
            // The same segments are still available to players of HLS.
            service.getPlaylist(linkId, session.token).shouldNotBeNull() shouldContain "link-50.mp4"

            val (fallback, fallbackFormat) = startWith(PlaybackRequest(capabilities = capabilities, streamFormat = StreamFormat.HLS))
            fallbackFormat shouldBe StreamFormat.HLS
            fallback.method shouldBe PlaybackMethod.HLS_PARTIAL
            service.getManifest(linkId, fallback.token, withSubtitles = false).shouldBeNull()
            service.getDashSegment(linkId, fallback.token, "video-0", 50).shouldBeNull()

            // Without keyframes the video is encoded, which HLS is good enough for.
            coEvery { videoProbe.findKeyframes(any(), any(), any(), any()) } returns null
            startWith(PlaybackRequest(capabilities = capabilities)).second shouldBe StreamFormat.HLS
            codec = "h264"
            startWith(PlaybackRequest(capabilities = capabilities)).second shouldBe StreamFormat.HLS
            startWith(PlaybackRequest(capabilities = capabilities, streamFormat = StreamFormat.DASH)).second shouldBe StreamFormat.DASH
            service.stopAll()
        }

        test("a failed start leaves nothing behind") {
            val encoder = FakeEncoder(autoFinish = false).apply { failOnStart = true }
            val service = serviceFor(encoder)
            shouldThrow<StreamStartException> { service.start() }.message shouldNotBe null
            service.getPlaybackSessions().sessions.shouldBeEmpty()
            rows.single() shouldBe savedState
        }

        test("two players of a user get their own stream but share the position") {
            val encoder = FakeEncoder()
            val service = serviceFor(encoder)
            val first = service.start()
            val second = service.start(PlaybackRequest(supportedAudioCodecs = listOf("aac")))
            first.method shouldBe PlaybackMethod.HLS_FULL
            second.method shouldBe PlaybackMethod.HLS_COPY
            first.token shouldNotBe second.token
            second.state.id shouldBe first.state.id
            encoder.runs.map { it.job.plan.copyAudio } shouldBe listOf(false, true)

            service.closeSession(first)
            service.firstSegment(first).shouldBeNull()
            service.firstSegment(second).shouldNotBeNull()
            service.stopAll()
        }

        test("channel viewers start together without replacing on-demand progress") {
            rows.clear()
            val service = serviceFor()
            val ordinary = service.start()
            service.updatePosition(ordinary, 10.seconds)
            val request = PlaybackRequest(channelId = "channel", startPosition = 30.seconds)
            val first = service.start(request)
            val second = service.start(request)
            first.state.position shouldBe 30.seconds
            second.state.position shouldBe first.state.position
            first.state.id shouldNotBe ordinary.state.id
            service.findTitleSessions() shouldContainExactlyInAnyOrder listOf(ordinary, first, second)
            service.findSessions(userId) shouldBe listOf(ordinary)
            service.updatePosition(first, first.state.runtime)
            // A problem that is reported now is about the channel.
            service.findSession(linkId, userId) shouldBe first
            service.closeSession(first)
            first.isWatched shouldBe false
            queries.watched.shouldBeEmpty()
            service.closeSession(second)
            rows.shouldBeEmpty()
            service.start().state.position shouldBe 10.seconds
            service.stopAll()
        }

        test("players share a position before it is stored") {
            rows.clear()
            val service = serviceFor()
            val sessions = withContext(Dispatchers.Default) { List(5) { async { service.start() } }.awaitAll() }
            sessions.map { it.state.id }.distinct().size shouldBe 1
            service.updatePosition(sessions[0], 10.seconds)
            service.updatePosition(sessions[1], 40.seconds)
            rows.shouldBeEmpty()
            service.start().state.position shouldBe 40.seconds

            // One row, also when the first position is stored by several players at once.
            withContext(Dispatchers.Default) {
                sessions.forEach { launch { service.updatePosition(it, 2.minutes) } }
            }
            rows.single().position shouldBe 2.minutes
            service.stopAll()
        }

        test("playing goes on when a position can't be stored, and the next one is") {
            val service = serviceFor()
            val session = service.start()
            queries.isDatabaseFull = true
            service.updatePosition(session, 6.minutes)
            service.isSessionActive(session) shouldBe true
            queries.isDatabaseFull = false
            service.updatePosition(session, 7.minutes)
            rows.single().position shouldBe 7.minutes
            service.stopAll()
        }

        test("a device sends what was watched offline again when it couldn't be marked") {
            val historyDao = mockk<PlaybackHistoryDao>(relaxed = true) {
                coEvery { findOfflineUpdate(any(), any(), any()) } returns null
            }
            val service = serviceFor(historyDao = historyDao)
            val now = Clock.System.now()
            val progress = PlaybackProgress(linkId, now - 90.minutes, now, 99.minutes, 100.minutes, watched = 90.minutes)
            queries.isDatabaseFull = true
            shouldThrow<IllegalStateException> { service.addOfflineProgress(userId, emptySet(), listOf(progress)) }
            queries.watched.shouldBeEmpty()
            queries.isDatabaseFull = false
            service.addOfflineProgress(userId, emptySet(), listOf(progress))
            queries.watched shouldBe listOf(savedState.metadataId)
        }

        test("a new player continues at the stored position, not that of a paused player") {
            rows.clear()
            val service = serviceFor()
            val paused = service.start()
            service.updatePosition(paused, 20.minutes)
            val other = service.start()
            service.updatePosition(other, 80.minutes)
            service.closeSession(other)
            service.start().state.run {
                position shouldBe 80.minutes
                id shouldBe paused.state.id
            }
            service.stopAll()
        }

        test("another version continues where the last one stopped") {
            val service = serviceFor()
            val other = savedState.copy(id = PlaybackStateId("other"), mediaLinkId = MediaLinkId("other"), position = 40.minutes)
            queries.latestPosition = other.copy(updatedAt = savedState.updatedAt - 1.minutes)
            service.start().state.position shouldBe 5.minutes

            queries.latestPosition = other.copy(updatedAt = savedState.updatedAt + 1.minutes)
            val session = service.start()
            // Both files keep their own row.
            session.state shouldBe savedState.copy(position = 40.minutes, updatedAt = savedState.updatedAt + 1.minutes)
            // A retry doesn't go back to the stored position of the file, nor to a player of the other one.
            queries.latestPosition = other.copy(position = 50.minutes, updatedAt = savedState.updatedAt + 2.minutes)
            service.start(PlaybackRequest(replaces = session.token)).state.position shouldBe 40.minutes
            service.stopAll()

            rows.clear()
            queries.latestPosition = other
            serviceFor().run {
                start().state.run {
                    position shouldBe 40.minutes
                    updatedAt shouldBe other.updatedAt
                    mediaLinkId shouldBe linkId
                }
                stopAll()
                queries.latestPosition = other.copy(position = 95.minutes)
                start().state.position shouldBe Duration.ZERO
                stopAll()
            }
        }

        test("nothing is stored about extras") {
            val service = serviceFor()
            rows.clear()
            extra = "TRAILER"
            queries.latestPosition = savedState
            val session = service.start(PlaybackRequest(tracks = TrackChoice(audioTrack = 0)))
            session.state.position shouldBe Duration.ZERO
            session.state.metadataId shouldBe currentTitle
            service.findTitleSessions().shouldBeEmpty()
            queries.titleTracks shouldBe TitleTracks()
            service.updatePosition(session, 40.minutes)
            session.state.position shouldBe 40.minutes
            // Another quality continues.
            val next = service.start(PlaybackRequest(replaces = session.token))
            next.state.position shouldBe 40.minutes
            service.updatePosition(next, 100.minutes)
            service.closeSession(next)
            rows.shouldBeEmpty()
            queries.watched.shouldBeEmpty()

            // A movie that becomes an extra while it is played.
            extra = null
            queries.latestPosition = null
            val movie = service.start()
            service.findTitleSessions() shouldBe listOf(movie)
            extra = "OTHER"
            service.updatePosition(movie, 95.minutes)
            service.closeSession(movie)
            rows.shouldBeEmpty()
            queries.watched.shouldBeEmpty()
        }

        test("a repeated position is no new activity") {
            val service = serviceFor()
            val session = service.start()
            service.updatePosition(session, 7.minutes)
            val updatedAt = session.state.updatedAt
            service.updatePosition(session, 7.minutes)
            session.state.updatedAt shouldBe updatedAt
            service.stopAll()
        }

        suspend fun StreamService.mark(isWatched: Boolean) =
            changeWatched(userId, listOf(savedState.metadataId), isWatched) { rows.clear() }

        suspend fun StreamService.remove() = removePositions(userId, listOf(savedState.metadataId)) { rows.clear() }

        test("marking as watched is not undone by a running player") {
            val service = serviceFor()
            val session = service.start()
            service.mark(isWatched = true)
            service.updatePosition(session, 6.minutes)
            service.updatePosition(session, 60.minutes)
            rows.shouldBeEmpty()

            // Another player starts over, but this one continues when it changes its quality.
            val other = service.start()
            other.state.position shouldBe Duration.ZERO
            service.updatePosition(other, 2.minutes)
            rows.single().position shouldBe 2.minutes
            rows.clear()
            val replaced = service.start(PlaybackRequest(replaces = session.token))
            replaced.state.position shouldBe 60.minutes
            service.updatePosition(replaced, 70.minutes)
            rows.shouldBeEmpty()

            service.closeSession(replaced)
            queries.completed.shouldBeEmpty()
            service.stopAll()
        }

        test("what is watched to the end after marking it counts once") {
            val service = serviceFor()
            val session = service.start()
            service.mark(isWatched = true)
            service.updatePosition(session, 99.minutes)
            service.closeSession(session)
            queries.completed.size shouldBe 1

            val credits = service.start()
            service.updatePosition(credits, 95.minutes)
            service.mark(isWatched = true)
            service.updatePosition(credits, 98.minutes)
            service.closeSession(credits)
            queries.completed.size shouldBe 1
            rows.shouldBeEmpty()
        }

        test("closing a player at the end does not undo marking as unwatched") {
            val service = serviceFor()
            val session = service.start()
            service.updatePosition(session, 95.minutes)
            service.mark(isWatched = false)
            service.updatePosition(session, 98.minutes)
            rows.shouldBeEmpty()

            // It is watched again from an earlier position.
            service.updatePosition(session, 10.minutes)
            rows.single().position shouldBe 10.minutes
            service.mark(isWatched = false)
            service.updatePosition(session, 98.minutes)
            service.closeSession(session)
            queries.completed.size shouldBe 1

            val credits = service.start()
            service.updatePosition(credits, 95.minutes)
            service.mark(isWatched = false)
            service.closeSession(credits)
            queries.completed.size shouldBe 1
        }

        test("a removed position stays away until the player has moved on") {
            val service = serviceFor()
            val session = service.start()
            service.updatePosition(session, 20.minutes)
            service.remove()
            service.updatePosition(session, 20.minutes + 30.seconds)
            rows.shouldBeEmpty()
            service.updatePosition(session, 22.minutes)
            rows.single().position shouldBe 22.minutes

            service.updatePosition(session, 95.minutes)
            service.remove()
            service.closeSession(session)
            queries.completed.size shouldBe 1
        }

        test("removing a position keeps an earlier decision about the title") {
            val service = serviceFor()
            val credits = service.start()
            service.updatePosition(credits, 95.minutes)
            service.mark(isWatched = false)
            service.remove()
            service.closeSession(credits)
            queries.completed.shouldBeEmpty()

            val session = service.start()
            service.updatePosition(session, 30.minutes)
            service.mark(isWatched = true)
            service.remove()
            service.updatePosition(session, 32.minutes)
            service.updatePosition(session, 40.minutes)
            rows.shouldBeEmpty()

            // The end counts again when the player went back before the removal.
            val again = service.start()
            service.updatePosition(again, 95.minutes)
            service.mark(isWatched = false)
            service.updatePosition(again, 94.minutes)
            service.updatePosition(again, 50.minutes)
            service.remove()
            service.updatePosition(again, 95.minutes)
            service.closeSession(again)
            queries.completed.size shouldBe 1
            service.stopAll()
        }

        test("a file that was matched to another title counts for that one") {
            val service = serviceFor()
            currentTitle = MetadataId("other")
            val stale = service.start()
            stale.state.metadataId shouldBe currentTitle
            service.updatePosition(stale, 95.minutes)
            service.closeSession(stale)
            queries.watched shouldBe listOf(currentTitle)

            // It is matched while a player is open that has no stored position.
            val open = service.start()
            currentTitle = MetadataId("another")
            service.updatePosition(open, 5.minutes)
            rows.single().metadataId shouldBe currentTitle
            service.changeWatched(userId, listOf(currentTitle), isWatched = true) { rows.clear() }
            service.updatePosition(open, 7.minutes)
            rows.shouldBeEmpty()
            service.updatePosition(open, 95.minutes)
            service.closeSession(open)
            queries.watched.last() shouldBe currentTitle
        }

        test("marking any episode of a file is not undone by its player") {
            queries.additionalEpisodes = listOf(MetadataId("second"))
            val service = serviceFor()
            val session = service.start()
            service.changeWatched(userId, listOf(MetadataId("second")), isWatched = true) { rows.clear() }
            service.updatePosition(session, 60.minutes)
            rows.shouldBeEmpty()
            service.stopAll()
        }

        test("what was watched to the end before the server died is completed") {
            fun state(
                id: String,
                position: Duration,
                runtime: Duration = 100.minutes,
                age: Duration = Duration.ZERO,
            ) = savedState.copy(
                id = PlaybackStateId(id),
                position = position,
                runtime = runtime,
                updatedAt = savedState.updatedAt - age,
            )
            rows += listOf(
                state("late", 99.minutes),
                state("early", 95.minutes, age = 1.minutes),
                state("unknown", 95.minutes, runtime = Duration.ZERO),
            )
            serviceFor().completeInterrupted()
            queries.completed.map { it.value } shouldBe listOf("early", "late")
            rows.map { it.id.value } shouldBe listOf("state", "unknown")
        }

        test("marking a title leaves the players of other users and titles alone") {
            val service = serviceFor()
            val session = service.start()
            service.changeWatched(UserId("other"), listOf(savedState.metadataId), isWatched = true) {}
            service.changeWatched(userId, listOf(MetadataId("other")), isWatched = true) {}
            service.updatePosition(session, 30.minutes)
            rows.single().position shouldBe 30.minutes
            service.stopAll()
        }

        test("nothing is stored about music, but another stream for the same player continues") {
            rows.clear()
            currentKind = MediaKind.MUSIC
            val service = serviceFor()
            val session = service.start()
            service.updatePosition(session, 30.minutes)
            session.state.position shouldBe 30.minutes
            service.getPlaybackSessions().run {
                sessions.map { it.id } shouldBe listOf(session.id)
                sessions.single().audioTitle shouldBe AudioTitle("Song", "Artist")
                mediaLookups.keys.shouldBeEmpty()
            }
            service.findSessions(userId).shouldBeEmpty()
            service.findTitleSessions().shouldBeEmpty()
            service.start().state.position shouldBe Duration.ZERO
            service.start(PlaybackRequest(replaces = session.token)).state.position shouldBe 30.minutes

            val finished = service.start()
            service.updatePosition(finished, 99.minutes)
            service.closeSession(finished)
            rows.shouldBeEmpty()
            queries.completed.shouldBeEmpty()
            service.stopAll()
        }

        test("only music is listened to, also when the player gets another stream") {
            var time = Instant.parse("2026-01-01T20:00:00Z")
            val clock = object : Clock {
                override fun now() = time
            }
            val listens = mutableListOf<UserId>()
            val listenDao = mockk<MusicListenDao>(relaxed = true) {
                coEvery { insert(any(), any(), any(), any()) } answers {
                    listens += userId
                    1
                }
            }
            val service = serviceFor(listenRecorder = MusicListenRecorder(listenDao, clock))

            suspend fun play(
                session: PlayerSession,
                updates: Int,
            ) = repeat(updates) {
                time += 15.seconds
                service.updatePosition(session, session.state.position + 15.seconds)
            }
            listOf(MediaKind.MOVIE, MediaKind.AUDIOBOOK).forEach { kind ->
                currentKind = kind
                play(service.start(), updates = 20)
            }
            listens.shouldBeEmpty()

            currentKind = MediaKind.MUSIC
            val session = service.start()
            play(session, updates = 10)
            val next = service.start(PlaybackRequest(replaces = session.token))
            play(next, updates = 5)
            listens.shouldBeEmpty()
            play(next, updates = 5)
            listens.size shouldBe 1
            service.stopAll()
        }

        test("only the position in an audiobook is stored, also at the end of a file") {
            rows.clear()
            queries.bookPosition = null
            currentKind = MediaKind.AUDIOBOOK
            val service = serviceFor()
            val session = service.start()
            service.updatePosition(session, 1.seconds)
            queries.bookPosition shouldBe null
            service.updatePosition(session, 99.minutes)
            queries.bookPosition shouldBe 99.minutes
            service.closeSession(session)
            service.start().state.position shouldBe 99.minutes
            // The next file follows.
            queries.bookPosition = 100.minutes
            service.start().state.position shouldBe Duration.ZERO
            rows.shouldBeEmpty()
            queries.completed.shouldBeEmpty()
            service.stopAll()
        }

        test("marks of an audiobook are not undone by a running player") {
            currentKind = MediaKind.AUDIOBOOK
            queries.bookPosition = 20.minutes
            val service = serviceFor()
            val session = service.start()

            suspend fun mark(
                isFinished: Boolean,
                position: Duration,
            ) = service.changeWatched(userId, listOf(savedState.metadataId), isFinished) { queries.bookPosition = position }
            service.updatePosition(session, 30.minutes)
            mark(isFinished = true, 100.minutes)
            service.updatePosition(session, 31.minutes)
            service.updatePosition(session, 50.minutes)
            queries.bookPosition shouldBe 100.minutes

            mark(isFinished = false, Duration.ZERO)
            service.updatePosition(session, 50.minutes + 5.seconds)
            queries.bookPosition shouldBe Duration.ZERO
            // The user goes on with it.
            service.updatePosition(session, 60.minutes)
            queries.bookPosition shouldBe 60.minutes
            service.stopAll()
        }

        test("a book of short files is started in the middle of a file") {
            queries.bookPosition = null
            currentKind = MediaKind.AUDIOBOOK
            val shortFile = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(setOf("matroska"), 30.seconds, video = null, audio = MediaInfo.AudioTrack(0, "aac"), container = "mkv")
            }
            val service = serviceFor(fileProbe = shortFile)
            val session = service.start()
            service.updatePosition(session, 5.seconds)
            queries.bookPosition shouldBe null
            service.updatePosition(session, 15.seconds)
            queries.bookPosition shouldBe 15.seconds
            service.stopAll()
        }

        test("media that was watched to the end starts over") {
            rows.clear()
            val service = serviceFor()
            service.updatePosition(service.start(), 95.minutes)
            service.start().state.position shouldBe Duration.ZERO
            service.stopAll()
        }

        test("a player at the end continues there when it changes its stream") {
            rows.clear()
            val service = serviceFor()
            val session = service.start()
            service.updatePosition(session, 95.minutes)
            val replaced = service.start(PlaybackRequest(replaces = session.token))
            replaced.state.position shouldBe 95.minutes
            service.closeSession(replaced)
            queries.completed.size shouldBe 1
            service.stopAll()
        }

        test("a stream ends when it can't be marked as watched") {
            var isBroken = false
            val broken = object : StreamServiceQueries by queries {
                override suspend fun fetchMediaLink(
                    mediaLinkId: MediaLinkId,
                    access: ContentAccess,
                ): MediaLink? {
                    if (isBroken) throw IOException("The database is locked")
                    return queries.fetchMediaLink(mediaLinkId, access)
                }
            }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, broken)
            val session = service.start()
            service.updatePosition(session, 95.minutes)
            isBroken = true
            shouldThrow<IOException> { service.closeSession(session) }
            service.getPlan(session) shouldBe null
            service.stopAll()
        }

        test("a title counts as watched when it is left during the credits") {
            val file = tempfile(suffix = ".mkv").toPath().apply { writeText("video") }
            val storage = FakeQueries(createMediaLink("$file"))
            storage.detectedMarkers[file.fileVersion()] = listOf(MediaMarker(MediaMarkerType.CREDITS, 85.minutes, 95.minutes))
            val service = serviceFor(storage = storage)
            listOf(84.minutes to 0, 85.minutes to 1).forEach { (position, completed) ->
                val session = service.start()
                service.updatePosition(session, position)
                service.closeSession(session)
                storage.completed.size shouldBe completed
            }
            service.stopAll()
        }

        test("a player that retries replaces its previous stream") {
            val encoder = FakeEncoder(autoFinish = false)
            val service = serviceFor(encoder)

            suspend fun startWith(request: PlaybackRequest): PlayerSession =
                coroutineScope {
                    val runs = encoder.runs.size
                    val session = async { service.start(request) }
                    eventually(5.seconds) { encoder.runs.size shouldBe runs + 1 }
                    // The previous stream ends before the next one begins.
                    encoder.running() shouldBe 1
                    encoder.runs.last().writeUntil(50)
                    session.await()
                }

            val old = startWith(client)
            val new = startWith(PlaybackRequest(replaces = old.token))
            service.isSessionActive(old) shouldBe false
            service.firstSegment(new).shouldNotBeNull()
            service.stopAll()
        }

        test("a stream that is replaced doesn't count for the limit") {
            val videoProbe = mockk<MediaFileProbe> {
                val video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true)
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(setOf("matroska"), 100.minutes, video, audio = null, container = "mkv")
            }
            val limited = FakeQueries(createMediaLink("/movie.mkv")).apply { maxVideoEncodings = 1 }
            val service = serviceFor(storage = limited, fileProbe = videoProbe)
            var session = service.start()
            repeat(3) { session = service.start(PlaybackRequest(replaces = session.token)) }
            shouldThrow<StreamStartException> { service.start() }
            service.getPlaybackSessions().sessions.map { it.id } shouldBe listOf(session.id)
            service.stopAll()
        }

        test("an original file is played without converting it") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, FakeQueries(createMediaLink(file.path)))
            val direct = service.start(playsOriginal)
            direct.method shouldBe PlaybackMethod.DIRECT
            direct.reasons shouldBe emptySet()
            service.getPlaylist(linkId, direct.token).shouldBeNull()
            encoder.runs.shouldBeEmpty()

            // Another player of the file still gets its own stream.
            val converted = service.start()
            converted.method shouldBe PlaybackMethod.HLS_FULL
            converted.state.id shouldBe direct.state.id
            service.getOriginalSession(linkId, converted.token).shouldBeNull()
            service.closeSession(converted)
            service.getOriginalSession(linkId, direct.token) shouldBe direct

            service
                .getPlaybackSessions()
                .sessions
                .single()
                .transcode
                .shouldBeNull()
            direct.job.isActive shouldBe true
            service.closeSession(direct)
            direct.job.isActive shouldBe false
            service.getOriginalSession(linkId, direct.token).shouldBeNull()
        }

        test("a method that failed is not chosen again") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val service = serviceFor(storage = FakeQueries(createMediaLink(file.path)))
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), audio = listOf(AudioFormat("aac"))))
            var session = service.start(PlaybackRequest(capabilities = ClientCapabilities(formats, formats)))
            val played = mutableListOf(session.method)
            repeat(2) {
                session = service.start(
                    PlaybackRequest(
                        capabilities = ClientCapabilities(formats, formats),
                        replaces = session.token,
                        failedMethod = session.method,
                    ),
                )
                played += session.method
                session.reasons shouldBe setOf(PlaybackReason.PLAYER_FAILED)
            }
            played shouldBe listOf(PlaybackMethod.DIRECT, PlaybackMethod.HLS_COPY, PlaybackMethod.HLS_FULL)
            service.getPlaybackSessions().sessions.map { it.id } shouldBe listOf(session.id)
            service.stopAll()
        }

        test("a lower quality is not the original file") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true, bitrate = 9_000_000)
            val audio = MediaInfo.AudioTrack(1, "aac")
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(setOf("matroska"), 100.minutes, video, audio, container = "mkv", bitrate = 9_500_000)
            }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, FakeQueries(createMediaLink(file.path)), videoProbe)
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))))
            val request = PlaybackRequest(capabilities = ClientCapabilities(formats, formats))
            service.start(request.copy(quality = VideoQuality(1080, 12_000_000))).run {
                method shouldBe PlaybackMethod.DIRECT
                qualities.chosen shouldBe null
            }
            service.start(request.copy(quality = VideoQuality(720, 3_000_000))).run {
                method shouldBe PlaybackMethod.HLS_FULL
                reasons shouldBe setOf(PlaybackReason.QUALITY)
                qualities.chosen shouldBe VideoQuality(720, 3_000_000)
            }
            // The original fits, but this player can't play it.
            service.start(PlaybackRequest(quality = VideoQuality(2160, 40_000_000))).qualities.chosen shouldBe null
            encoder.runs.map { it.job.plan.maxBitrate } shouldBe listOf(3_000_000, 8_000_000)
            service.stopAll()
        }

        test("automatic quality offers several sizes, and counts as one stream") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val forced = SubtitleTrack("embedded-2", "hdmv_pgs_subtitle", "eng", isForced = true, isImage = true)
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns MediaInfo(
                    formats = setOf("matroska"),
                    runtime = 100.minutes,
                    video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true),
                    audio = MediaInfo.AudioTrack(1, "aac"),
                    container = "mkv",
                    audioTracks = listOf(AudioTrack(0, "aac", language = "eng")),
                    subtitleTracks = listOf(forced),
                )
                coEvery { findImageSubtitle(any(), any(), any()) } returns ImageSubtitle(2, FrameSize(1920, 1080))
            }
            val encoder = FakeEncoder()
            val storage = FakeQueries(createMediaLink(file.path)).apply { maxVideoEncodings = 1 }
            val service = serviceFor(encoder, storage, videoProbe)
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))))
            val request = PlaybackRequest(
                capabilities = ClientCapabilities(formats, formats),
                burnsSubtitles = true,
                quality = VideoQuality(720, 3_000_000),
                bandwidth = 2_000_000,
            )
            val session = service.start(request.copy(adaptsQuality = true))
            session.run { canAdaptQuality to adaptsQuality } shouldBe (true to true)
            session.reasons shouldBe setOf(PlaybackReason.QUALITY, PlaybackReason.SUBTITLES)
            session.qualities.chosen shouldBe request.quality

            // The one that fits is already prepared. The ceiling of the user stays one.
            encoder.runs
                .single()
                .job.plan
                .run { maxBitrate to subtitle?.streamIndex } shouldBe (1_500_000 to 2)
            val urls = service
                .getMasterPlaylist(linkId, session.token, withSubtitles = false)
                .shouldNotBeNull()
                .lines()
                .filter { it.startsWith("playlist") }
            urls shouldBe listOf(1, 0, 2).map { "playlist.m3u8?token=${session.token}&size=$it" }
            val playlist = service.getPlaylist(linkId, session.token, size = 2).shouldNotBeNull()
            playlist shouldContain "\n${session.token}-link-s2-0.ts\n"
            listOf(null, -1, 3).forEach { service.getPlaylist(linkId, session.token, it) shouldBe null }

            // Another size is no other stream, another player is.
            service.getFilePathForSegment(linkId, session.token, "link-s2-50.ts").shouldNotBeNull()
            encoder.runs
                .last()
                .job.plan.maxBitrate shouldBe 700_000
            listOf("link-50.ts", "link-s3-50.ts", "link-s-50.ts").forEach {
                service.getFilePathForSegment(linkId, session.token, it) shouldBe null
            }
            shouldThrow<StreamStartException> { service.start(request.copy(adaptsQuality = true)) }

            // Players that don't ask for it still get a single playlist.
            val single = service.start(request.copy(replaces = session.token))
            single.run { canAdaptQuality to adaptsQuality } shouldBe (true to false)
            service.getMasterPlaylist(linkId, single.token, withSubtitles = false) shouldBe null
            service.getPlaylist(linkId, single.token).shouldNotBeNull() shouldContain "\n${single.token}-link-0.ts\n"
            // The only size, which the playlist with the codecs refers to.
            service.getPlaylist(linkId, single.token, size = 0) shouldBe service.getPlaylist(linkId, single.token)
            service.getPlaylist(linkId, single.token, size = 1) shouldBe null
            service.stopAll()
        }

        test("automatic quality stays within the allowed bandwidth") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true, bitrate = 19_000_000)
            val audio = MediaInfo.AudioTrack(1, "aac")
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(setOf("matroska"), 100.minutes, video, audio, container = "mkv", bitrate = 20_000_000)
            }
            val encoder = FakeEncoder()
            val storage = FakeQueries(createMediaLink(file.path)).apply { limits = UserStreamLimits(maxBitrate = 4_000_000) }
            val service = serviceFor(encoder, storage, videoProbe)
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))))
            val session = service.start(
                PlaybackRequest(
                    capabilities = ClientCapabilities(formats, formats),
                    quality = VideoQuality(1080, 12_000_000),
                    adaptsQuality = true,
                    bandwidth = 100_000_000,
                ),
            )
            session.adaptsQuality shouldBe true
            session.qualities.current shouldBe VideoQuality(720, 4_000_000)
            session.shownLimits shouldBe PlaybackLimits(4_000_000)
            // The best size, so all others need less.
            val plan = encoder.runs
                .single()
                .job.plan
            plan.encodeLimit?.height shouldBe 720
            (plan.bandwidth <= 4_000_000) shouldBe true
            service.stopAll()
        }

        test("automatic quality without several sizes plays like before") {
            val service = serviceFor()
            service.start(PlaybackRequest(adaptsQuality = true)).run {
                canAdaptQuality to adaptsQuality shouldBe (false to false)
                service.getPlaylist(linkId, token).shouldNotBeNull()
                service.getMasterPlaylist(linkId, token, withSubtitles = false) shouldBe null
            }
            service.stopAll()
        }

        test("night mode is not the original file") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, FakeQueries(createMediaLink(file.path)))
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), audio = listOf(AudioFormat("aac"))))
            val request = PlaybackRequest(capabilities = ClientCapabilities(formats, formats))
            service.start(request.copy(audioMode = AudioMode.NIGHT)).run {
                method shouldBe PlaybackMethod.HLS_FULL
                reasons shouldBe setOf(PlaybackReason.AUDIO_MODE)
                audioMode shouldBe AudioMode.NIGHT
            }
            encoder.runs
                .single()
                .job.plan.audioOutput.filters.size shouldBe 2
            service.start(request).run {
                method shouldBe PlaybackMethod.DIRECT
                audioMode shouldBe null
            }
            service.stopAll()
        }

        test("an original file that can't be read doesn't start") {
            val service = serviceFor()
            shouldThrow<StreamStartException> { service.start(playsOriginal) }.isRefused shouldBe false
            service.getPlaybackSessions().sessions.shouldBeEmpty()
        }

        test("a player can't replace the stream of another user") {
            val service = serviceFor()
            val session = service.start()
            service.start(PlaybackRequest(replaces = session.token), UserId("other"))
            service.isSessionActive(session) shouldBe true
            service.stopAll()
        }

        test("a user can't have more streams than allowed, also when they start at once") {
            queries.limits = UserStreamLimits(maxStreams = 2)
            val service = serviceFor()
            val started = withContext(Dispatchers.Default) { List(8) { async { runCatching { service.start() } } }.awaitAll() }
            started.count { it.isSuccess } shouldBe 2
            started.mapNotNull { it.exceptionOrNull()?.message }.distinct() shouldBe
                listOf("You can only play 2 videos at a time. Stop another one first.")
            service.getPlaybackSessions().sessions.size shouldBe 2

            service.start(user = UserId("other"))
            service.closeSession(started.firstNotNullOf { it.getOrNull() })
            service.start()
            service.stopAll()
        }

        test("profiles share the streams of the user who manages them") {
            queries.limits = UserStreamLimits(maxStreams = 1)
            queries.accounts[UserId("profile")] = UserId("user")
            val service = serviceFor()
            val session = service.start()
            shouldThrow<StreamStartException> { service.start(user = UserId("profile")) }.isRefused shouldBe true
            service.closeSession(session)
            service.start(user = UserId("profile"))
            shouldThrow<StreamStartException> { service.start() }
            service.stopAll()
        }

        test("changing the quality or a track is no second stream") {
            queries.limits = UserStreamLimits(maxStreams = 1)
            val encoder = FakeEncoder()
            val service = serviceFor(encoder)
            var session = service.start()
            repeat(3) { session = service.start(PlaybackRequest(replaces = session.token)) }

            // The user changes it again before the player has heard of the last change.
            val known = PlaybackRequest(replaces = session.token)
            val unheard = service.start(known)
            val last = service.start(known)
            service.isSessionActive(unheard) shouldBe false
            service
                .getPlaybackSessions()
                .sessions
                .single()
                .id shouldBe last.id
            encoder.running() shouldBe 0

            withContext(Dispatchers.Default) { List(10) { async { runCatching { service.start(known) } } }.awaitAll() }
            service.getPlaybackSessions().sessions.size shouldBe 1
            // The session of somebody else doesn't help.
            shouldThrow<StreamStartException> { service.start(PlaybackRequest(replaces = "unknown")) }
            service.start(user = UserId("other")).let {
                shouldThrow<StreamStartException> { service.start(PlaybackRequest(replaces = it.token)) }
                service.isSessionActive(it) shouldBe true
            }
            service.stopAll()
        }

        test("a start that took longer doesn't end the newer stream of the same player") {
            val info = checkNotNull(probe.probeFile(mockk(), mockk()))
            val slowStart = CompletableDeferred<Unit>()
            val isSlowStarted = CompletableDeferred<Unit>()
            val slowProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns info coAndThen {
                    isSlowStarted.complete(Unit)
                    slowStart.await()
                    info
                } andThen info
            }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, fileProbe = slowProbe)
            val request = PlaybackRequest(replaces = service.start().token)
            coroutineScope {
                // The connection is lost meanwhile, so the player asks again.
                val abandoned = async { runCatching { service.start(request) } }
                isSlowStarted.await()
                val newer = service.start(request)
                slowStart.complete(Unit)
                abandoned.await().exceptionOrNull().shouldBeInstanceOf<StreamStartException>()
                service.isSessionActive(newer) shouldBe true
                service
                    .getPlaybackSessions()
                    .sessions
                    .single()
                    .id shouldBe newer.id
                encoder.running() shouldBe 0
            }
            service.stopAll()
        }

        test("a change while another stream uses the rest of the limit") {
            queries.limits = UserStreamLimits(maxStreams = 2)
            val service = serviceFor()
            val first = service.start()
            val second = service.start()
            shouldThrow<StreamStartException> { service.start() }
            // It was lowered while both play, which continue.
            queries.limits = UserStreamLimits(maxStreams = 1)
            service.start(PlaybackRequest(replaces = first.token))
            service.isSessionActive(second) shouldBe true
            shouldThrow<StreamStartException> { service.start() }
            service.stopAll()
        }

        test("the next track of a player is no second stream while the current one plays") {
            currentKind = MediaKind.MUSIC
            queries.limits = UserStreamLimits(maxStreams = 1)
            val service = serviceFor()
            val current = service.start()
            val next = service.start(PlaybackRequest(follows = current.token))
            service.isSessionActive(current) shouldBe true
            // Neither another one after the same track nor one after the next.
            shouldThrow<StreamStartException> { service.start(PlaybackRequest(follows = current.token)) }
            shouldThrow<StreamStartException> { service.start(PlaybackRequest(follows = next.token)) }

            service.closeSession(current)
            shouldThrow<StreamStartException> { service.start() }
            val last = service.start(PlaybackRequest(follows = next.token))
            service.closeSession(next)
            service.closeSession(last)

            // Videos and books can't do it.
            listOf(MediaKind.MOVIE, MediaKind.AUDIOBOOK).forEach { kind ->
                currentKind = kind
                val other = service.start()
                shouldThrow<StreamStartException> { service.start(PlaybackRequest(follows = other.token)) }
                service.closeSession(other)
            }
            service.stopAll()
        }

        test("a new stream waits for the one that is just closing") {
            queries.limits = UserStreamLimits(maxStreams = 1)
            val service = serviceFor().apply { freeStreamTimeout = 5.seconds }
            val old = service.start()
            coroutineScope {
                val new = async { service.start() }
                delay(200.milliseconds)
                new.isCompleted shouldBe false
                service.closeSession(old)
                service.isSessionActive(new.await()) shouldBe true
            }
            // A player that leaves while it waits gets nothing.
            coroutineScope {
                val waiting = launch { service.start() }
                delay(200.milliseconds)
                waiting.cancelAndJoin()
            }
            service.getPlaybackSessions().sessions.size shouldBe 1
            service.stopAll()
        }

        test("video is only converted for users who may do that") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val storage = FakeQueries(createMediaLink(file.path)).apply { limits = UserStreamLimits(allowsEncoding = false) }
            val image = SubtitleTrack("embedded-2", "hdmv_pgs_subtitle", "eng", isImage = true)
            val info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 100.minutes,
                video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true, bitrate = 7_000_000),
                audio = MediaInfo.AudioTrack(1, "aac", bitrate = 192_000),
                container = "mkv",
                subtitleTracks = listOf(image),
                bitrate = 9_000_000,
            )
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns info
                coEvery { findKeyframes(any(), any(), any(), any()) } returns List(1000) { 6.seconds * it }
            }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, storage, videoProbe)
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))))
            val request = PlaybackRequest(capabilities = ClientCapabilities(formats, formats), burnsSubtitles = true)

            // Neither a stored quality nor an image subtitle keeps it from playing.
            val choice = TrackChoice(subtitleTrack = image.id)
            service.start(request.copy(quality = VideoQuality(720, 3_000_000), tracks = choice)).run {
                method shouldBe PlaybackMethod.DIRECT
                qualities.available.shouldBeEmpty()
                canBurnSubtitles shouldBe false
                shownLimits shouldBe PlaybackLimits(allowsEncoding = false)
            }
            service.start(request.copy(adaptsQuality = true)).run {
                method shouldBe PlaybackMethod.DIRECT
                canAdaptQuality to adaptsQuality shouldBe (false to false)
            }
            service.start(request.copy(audioMode = AudioMode.NIGHT)).method shouldBe PlaybackMethod.HLS_PARTIAL

            val noVideo = ClientCapabilities(hls = listOf(PlayableFormat(setOf("ts"), audio = listOf(AudioFormat("aac")))))
            listOf(request.copy(capabilities = noVideo), request.copy(failedMethod = PlaybackMethod.HLS_PARTIAL)).forEach {
                shouldThrow<StreamStartException> { service.start(it) }.message shouldBe
                    "This device can't play this video directly, and your account doesn't allow transcoding."
            }

            // Without the other tracks it fits.
            storage.limits = storage.limits.copy(maxBitrate = 8_000_000)
            service.start(request).run {
                method shouldBe PlaybackMethod.HLS_COPY
                reasons shouldBe setOf(PlaybackReason.BANDWIDTH_LIMIT)
                qualities.current shouldBe null
                shownLimits shouldBe PlaybackLimits(8_000_000, allowsEncoding = false)
            }
            storage.limits = storage.limits.copy(maxBitrate = 6_000_000)
            shouldThrow<StreamStartException> { service.start(request) }.message shouldBe
                "This video exceeds the 6 Mbps limit for your account, and your account doesn't allow transcoding."
            encoder.runs.none { it.job.plan.encodesVideo } shouldBe true
            service.stopAll()
        }

        test("a version that was prepared is played instead of converting the video") {
            val file = tempfile(suffix = ".mkv").toPath().apply { writeText("video") }
            val prepared = tempfile(suffix = ".mp4").toPath().apply { writeText("prepared") }
            val storage = FakeQueries(createMediaLink("$file"))
            storage.preparedFiles[file.fileVersion()] = mapOf(prepared to VideoQuality(1080, 8_000_000))
            val info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 100.minutes,
                video = MediaInfo.VideoTrack(0, "hevc", 1920, 1080, hasBFrames = true, bitrate = 7_000_000),
                audio = MediaInfo.AudioTrack(1, "aac", bitrate = 192_000),
                container = "mkv",
                bitrate = 7_200_000,
            )
            val preparedInfo = info.copy(
                formats = setOf("mp4"),
                video = info.video?.copy(codec = "h264", bitrate = 4_000_000),
                container = "mp4",
                bitrate = 4_200_000,
            )
            val fileProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(file, any()) } returns info
                coEvery { probeFile(prepared, any()) } returns preparedInfo
                coEvery { findKeyframes(any(), any(), any(), any()) } returns List(1000) { 6.seconds * it }
            }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, storage, fileProbe)
            val formats = listOf(PlayableFormat(setOf("mp4", "ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))))
            val request = PlaybackRequest(capabilities = ClientCapabilities(formats, formats))

            val direct = service.start(request)
            direct.method shouldBe PlaybackMethod.DIRECT
            direct.original?.path shouldBe prepared
            direct.original?.container shouldBe "mp4"
            direct.mediaPath shouldBe file
            direct.reasons shouldBe setOf(PlaybackReason.CONTAINER, PlaybackReason.VIDEO_CODEC)
            service.isPlayingPrepared(prepared) shouldBe true
            service.closeSession(direct)
            service.isPlayingPrepared(prepared) shouldBe false

            // Also for those who can't convert, and in HLS.
            storage.limits = UserStreamLimits(allowsEncoding = false)
            service.start(request).method shouldBe PlaybackMethod.DIRECT
            storage.limits = UserStreamLimits()
            service.start(request.copy(audioMode = AudioMode.NIGHT)).method shouldBe PlaybackMethod.HLS_PARTIAL
            service.start(request.copy(failedMethod = PlaybackMethod.DIRECT)).method shouldBe PlaybackMethod.HLS_COPY
            encoder.runs.map { it.job.mediaFile }.distinct() shouldBe listOf(prepared)
            encoder.runs.none { it.job.plan.encodesVideo } shouldBe true

            // Only one of its audio tracks is sent when all together exceed the chosen quality.
            coEvery { fileProbe.probeFile(prepared, any()) } returns
                preparedInfo.copy(video = preparedInfo.video?.copy(bitrate = 7_500_000), bitrate = 9_500_000)
            service.start(request.copy(quality = VideoQuality(1080, 8_000_000))).method shouldBe PlaybackMethod.HLS_COPY
            encoder.runs
                .last()
                .job.mediaFile shouldBe prepared
            coEvery { fileProbe.probeFile(prepared, any()) } returns preparedInfo

            // It is larger than what the user chose or may use.
            service.start(request.copy(quality = VideoQuality(720, 3_000_000))).method shouldBe PlaybackMethod.HLS_PARTIAL
            encoder.runs
                .last()
                .job
                .run { mediaFile to plan.encodesVideo } shouldBe (file to true)
            storage.limits = UserStreamLimits(maxBitrate = 3_000_000)
            service.start(request)
            encoder.runs
                .last()
                .job.mediaFile shouldBe file
            storage.limits = UserStreamLimits()

            // Subtitles for AirPlay are streamed next to it.
            val text = SubtitleTrack("external-1", "subrip", "eng")
            storage.downloadedSubtitles[text] = file
            service.start(request.copy(streamsSubtitles = true, tracks = TrackChoice(subtitleTrack = text.id))).run {
                method shouldBe PlaybackMethod.HLS_COPY
                tracks.subtitle shouldBe text
            }
            encoder.runs
                .last()
                .job.mediaFile shouldBe prepared
            storage.downloadedSubtitles.clear()

            // Several sizes can only be made from the original.
            service.start(request.copy(adaptsQuality = true)).adaptsQuality shouldBe true
            encoder.runs
                .last()
                .job
                .run { mediaFile to plan.encodesVideo } shouldBe (file to true)

            // Nobody converts what can be played.
            val playsEverything = listOf(PlayableFormat(setOf("mkv"), listOf(VideoFormat("hevc")), listOf(AudioFormat("aac"))))
            service.start(PlaybackRequest(capabilities = ClientCapabilities(playsEverything))).original?.path shouldBe file

            // The original was replaced.
            file.writeText("another video")
            service.start(request).original shouldBe null
            service.stopAll()
        }

        test("only music starts when the viewing time is over") {
            val service = serviceFor()
            queries.viewingMessage = "It's over"
            shouldThrow<StreamStartException> { service.start() }.message shouldBe "It's over"
            service.findVideoSessions().shouldBeEmpty()

            currentKind = MediaKind.MUSIC
            service.closeSession(service.start())
        }

        test("a player tells whether it plays, and why it was ended") {
            val service = serviceFor()
            val session = service.start()
            service.updatePosition(session, 30.minutes)
            session.isPlaying(Clock.System.now()) shouldBe true
            session.isPlaying(Clock.System.now() + 1.minutes) shouldBe false
            session.isPaused = true
            session.isPlaying(Clock.System.now()) shouldBe false

            service.closeSession(session, "It's over")
            session.endMessage shouldBe "It's over"
            service.findVideoSessions().shouldBeEmpty()
        }

        test("reasons fit into the frame that closes a socket") {
            listOf(
                StreamLimits(UserId("user"), UserStreamLimits(maxStreams = Int.MAX_VALUE)).streamsMessage,
                StreamLimits(UserId("user"), UserStreamLimits(maxStreams = 1)).streamsMessage,
                StreamLimits(UserId("user"), UserStreamLimits(), Int.MAX_VALUE).encodingMessage(isOriginalTooLarge = true),
                StreamLimits(UserId("user"), UserStreamLimits(), Int.MAX_VALUE).encodingMessage(isOriginalTooLarge = false),
            ).forEach { (it.encodeToByteArray().size <= 123) shouldBe true }
        }

        test("a player that never tells its position starts where it asks to, and changes nothing that is stored") {
            val encoder = FakeEncoder()
            val service = serviceFor(encoder)
            val session = service.startPlayback(
                mediaLinkId = linkId,
                userId = userId,
                permissions = setOf(Permission.ViewCollection),
                request = client,
                isAtHome = true,
                startAt = 30.minutes,
            )
            session.state.position shouldBe Duration.ZERO
            val plan = service.getPlan(session).shouldNotBeNull()
            encoder.runs
                .single()
                .job.startSegment shouldBe plan.segmentAt(30.minutes)
            service.closeSession(session)
            service.getPlan(session).shouldBeNull()
            rows.single().position shouldBe savedState.position
            queries.completed.shouldBeEmpty()
        }

        test("converting starts where the player does, without changing what is stored") {
            val encoder = FakeEncoder()
            val service = serviceFor(encoder)

            suspend fun startAfter(
                pause: Duration,
                request: PlaybackRequest = client,
            ): Duration {
                rows.clear()
                rows += savedState.copy(updatedAt = Clock.System.now() - pause)
                val session = service.start(request)
                session.state.position shouldBe savedState.position
                val plan = service.getPlan(session).shouldNotBeNull()
                service.closeSession(session)
                rows.single().position shouldBe savedState.position
                return plan.segmentStarts[
                    encoder.runs
                        .last()
                        .job.startSegment,
                ]
            }
            startAfter(1.minutes) shouldBe 5.minutes
            startAfter(1.hours) shouldBe 5.minutes - 6.seconds
            startAfter(2.days) shouldBe 5.minutes - 12.seconds
            startAfter(2.days, PlaybackRequest(startPosition = 30.minutes)) shouldBe 30.minutes
            startAfter(2.days, PlaybackRequest(startPosition = -(1.minutes))) shouldBe Duration.ZERO
            startAfter(1.minutes, PlaybackRequest(startPosition = 200.minutes)) shouldBe 100.minutes - 6.seconds

            // It goes on where the previous stream of the same player was.
            rows.clear()
            rows += savedState.copy(updatedAt = Clock.System.now() - 2.days)
            val previous = service.start()
            val session = service.start(PlaybackRequest(replaces = previous.token))
            encoder.runs
                .last()
                .job.startSegment shouldBe service.getPlan(session)?.segmentAt(5.minutes)
            service.stopAll()
        }

        test("converting an audiobook starts at its position") {
            currentKind = MediaKind.AUDIOBOOK
            queries.bookPosition = 50.minutes
            val encoder = FakeEncoder()
            val service = serviceFor(encoder)
            val session = service.start()
            encoder.runs
                .single()
                .job.startSegment shouldBe service.getPlan(session)?.segmentAt(50.minutes)
            service.stopAll()
            queries.bookPosition = null
        }

        test("players without a choice get the best subtitle file") {
            val dir = tempdir()
            val storage = FakeQueries(createMediaLink("$dir/movie.mkv"))
            val names = listOf("movie.en.srt", "movie.de.forced.srt", "movie.de.srt", "movie.de.sub")
            storage.subtitleLinks += names.mapIndexed { index, name ->
                dir.resolve(name).writeText("1\n00:00:01,000 --> 00:00:02,000\n$name\n")
                mockk<MediaLink> {
                    every { id } returns MediaLinkId("subtitle$index")
                    every { descriptor } returns Descriptor.SUBTITLE
                    every { filePath } returns "$dir/$name"
                }
            }
            val service = serviceFor(storage = storage)

            suspend fun find(vararg languages: String) =
                service.getSubtitleFile(linkId, ContentAccess.All, languages.toList())?.single()?.text
            find("deu", "eng") shouldBe "movie.de.srt"
            find("fra", "eng") shouldBe "movie.en.srt"
            service.getSubtitleFile(linkId, ContentAccess(maxAge = 12), listOf("eng")).shouldBeNull()
            storage.subtitleLinks.clear()
            find("eng").shouldBeNull()
        }

        test("subtitles next to the video are offered, and a choice is remembered") {
            val dir = tempdir()
            val storage = FakeQueries(createMediaLink("$dir/movie.mkv"))
            dir.resolve("movie.en.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nHi\n")
            storage.subtitleLinks += listOf("movie.en.srt", "movie.idx").mapIndexed { index, name ->
                mockk<MediaLink> {
                    every { id } returns MediaLinkId("subtitle$index")
                    every { descriptor } returns Descriptor.SUBTITLE
                    every { filePath } returns "$dir/$name"
                }
            }
            val service = serviceFor(storage = storage)
            val session = service.start()
            val track = session.tracks.subtitles.single()
            track.language shouldBe "eng"
            session.tracks.subtitle shouldBe null
            service
                .getSubtitles(linkId, session.token, track.id, 0.seconds)
                ?.cues
                ?.single()
                ?.text shouldBe "Hi"
            service.getSubtitles(linkId, session.token, "file-other", 0.seconds) shouldBe null
            service.getSubtitles(linkId, "other", track.id, 0.seconds) shouldBe null

            service.rememberTracks(session, TrackChoice(subtitleTrack = track.id))
            service.start().tracks.subtitle shouldBe track
            service.start(PlaybackRequest(tracks = TrackChoice(subtitleTrack = TrackChoice.NO_SUBTITLES))).tracks.subtitle shouldBe null
            service.start().tracks.subtitle shouldBe null
            service.stopAll()
        }

        test("subtitles that can't be read don't stop the video") {
            val dir = tempdir()
            val storage = FakeQueries(createMediaLink("$dir/movie.mkv"))
            val file = dir.resolve("movie.en.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHi\n") }
            storage.subtitleLinks += mockk<MediaLink> {
                every { id } returns MediaLinkId("subtitle")
                every { descriptor } returns Descriptor.SUBTITLE
                every { filePath } returns file.path
            }
            val service = serviceFor(storage = storage)
            val session = service.start()

            suspend fun read(
                index: Int = 0,
                token: String = session.token,
                trackId: String = "file-subtitle",
            ) = service.getSubtitleSegment(linkId, token, trackId, index)

            file.delete()
            read() shouldBe "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:126000,LOCAL:00:00:00.000\n"
            file.writeText("1\n00:00:01,000 --> 00:00:02,000\nHi\n")
            read().shouldNotBeNull() shouldContain "Hi"
            read(-1).shouldBeNull()
            read(token = "other").shouldBeNull()
            read(trackId = "file-other").shouldBeNull()
            service.closeSession(session)
            read().shouldBeNull()
            service.getMasterPlaylist(linkId, session.token, withSubtitles = true).shouldBeNull()
            service.getSubtitlePlaylist(linkId, session.token, "file-subtitle").shouldBeNull()
        }

        test("an original file is only streamed for another device when it shows a text subtitle") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val text = SubtitleTrack("embedded-2", "subrip", "eng")
            val image = SubtitleTrack("embedded-3", "hdmv_pgs_subtitle", "eng", isImage = true)
            val info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 100.minutes,
                video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true),
                audio = MediaInfo.AudioTrack(1, "aac"),
                container = "mkv",
                subtitleTracks = listOf(text, image),
            )
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } answers { info }
                coEvery { findKeyframes(any(), any(), any(), any()) } returns List(3000) { (it * 2).seconds }
                coEvery { findImageSubtitle(any(), any(), any()) } returns ImageSubtitle(3, FrameSize(1920, 1080))
            }
            val service = serviceFor(FakeEncoder(), FakeQueries(createMediaLink(file.path)), videoProbe)
            val video = VideoFormat("h264", dynamicRanges = DynamicRange.entries.toSet())
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), listOf(video), listOf(AudioFormat("aac"))))
            val request = PlaybackRequest(capabilities = ClientCapabilities(formats, formats), burnsSubtitles = true)

            suspend fun play(
                subtitle: String,
                streams: Boolean = true,
            ) = service.start(request.copy(tracks = TrackChoice(subtitleTrack = subtitle), streamsSubtitles = streams))

            play(text.id, streams = false).run {
                method shouldBe PlaybackMethod.DIRECT
                service.getMasterPlaylist(linkId, token, withSubtitles = true).shouldBeNull()
                service.getSubtitlePlaylist(linkId, token, text.id).shouldBeNull()
                service.getSubtitleSegment(linkId, token, text.id, 0).shouldBeNull()
            }
            play(TrackChoice.NO_SUBTITLES).method shouldBe PlaybackMethod.DIRECT
            play(text.id).run {
                method shouldBe PlaybackMethod.HLS_COPY
                reasons shouldBe setOf(PlaybackReason.STREAMED_SUBTITLES)
                tracks.subtitle shouldBe text
                service.getMasterPlaylist(linkId, token, withSubtitles = true).shouldNotBeNull() shouldContain "subtitles/${text.id}/"
                service.getSubtitlePlaylist(linkId, token, image.id).shouldBeNull()
            }
            play(image.id).reasons shouldBe setOf(PlaybackReason.SUBTITLES)

            // It couldn't be shown with subtitles either way.
            val dolbyVision = info.copy(video = info.video!!.copy(dynamicRange = DynamicRange.DOLBY_VISION))
            coEvery { videoProbe.probeFile(any(), any()) } returns dolbyVision
            play(text.id).method shouldBe PlaybackMethod.DIRECT
            service.stopAll()
        }

        test("an original file continues without subtitles when the stream with them can't start") {
            val file = tempfile(suffix = ".mp4").apply { writeText("movie") }
            val text = SubtitleTrack("embedded-2", "mov_text", "eng")
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(
                        formats = setOf("mov"),
                        runtime = 100.minutes,
                        video = MediaInfo.VideoTrack(0, "av1", 1920, 1080, hasBFrames = false),
                        audio = MediaInfo.AudioTrack(1, "aac"),
                        container = "mp4",
                        subtitleTracks = listOf(text),
                    )
            }
            val storage = FakeQueries(createMediaLink(file.path)).apply { maxVideoEncodings = 1 }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, storage, videoProbe)
            val original = PlayableFormat(setOf("mp4"), listOf(VideoFormat("av1")), listOf(AudioFormat("aac")))
            val request = PlaybackRequest(
                capabilities = ClientCapabilities(direct = listOf(original)),
                tracks = TrackChoice(subtitleTrack = text.id),
            )
            val other = service.start(user = UserId("other"))
            other.method shouldBe PlaybackMethod.HLS_FULL
            val direct = service.start(request)
            direct.method shouldBe PlaybackMethod.DIRECT
            // Too early to be stored.
            service.updatePosition(direct, 30.seconds)

            val onTv = request.copy(streamsSubtitles = true)
            val limited = service.start(onTv.copy(replaces = direct.token))
            limited.method shouldBe PlaybackMethod.DIRECT
            limited.reasons.shouldBeEmpty()
            limited.tracks.subtitle shouldBe text
            limited.state.position shouldBe 30.seconds
            service.getOriginalSession(linkId, limited.token) shouldBe limited
            service.getPlaybackSessions().sessions.map { it.id } shouldContainExactlyInAnyOrder listOf(other.id, limited.id)

            // The player can't play the original.
            shouldThrow<StreamStartException> { service.start(onTv.copy(failedMethod = PlaybackMethod.DIRECT)) }
            service.closeSession(other)
            service.start(onTv).run {
                method shouldBe PlaybackMethod.HLS_FULL
                service.closeSession(this)
            }
            encoder.failOnStart = true
            service.start(onTv).method shouldBe PlaybackMethod.DIRECT
            service.stopAll()
        }

        context("a stream of an original file because of its subtitles") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 100.minutes,
                video = null,
                audio = MediaInfo.AudioTrack(0, "aac"),
                container = "mkv",
                subtitleTracks = listOf(SubtitleTrack("embedded-1", "subrip", "eng")),
            )
            val request = playsOriginal.copy(tracks = TrackChoice(subtitleTrack = "embedded-1"), streamsSubtitles = true)
            val storage = FakeQueries(createMediaLink(file.path))

            suspend fun StreamService.stopOnly() =
                stopSession(
                    tokenOrId = getPlaybackSessions()
                        .sessions
                        .single()
                        .id.value,
                    userId = null,
                    deleteOutput = true,
                )

            test("isn't replaced by the original when it is stopped while it is starting") {
                val encoder = FakeEncoder(autoFinish = false)
                val service = serviceFor(encoder, storage, mockk { coEvery { probeFile(any(), any()) } returns info })
                coroutineScope {
                    val start = async { runCatching { service.start(request) } }
                    eventually(5.seconds) { encoder.runs.size shouldBe 1 }
                    service.stopOnly() shouldBe true
                    start.await().isFailure shouldBe true
                }
                service.getPlaybackSessions().sessions.shouldBeEmpty()
            }

            test("isn't replaced by the original when it is stopped while that is starting") {
                val isStartingAgain = CompletableDeferred<Unit>()
                val isStopped = CompletableDeferred<Unit>()
                val slowProbe = mockk<MediaFileProbe> {
                    coEvery { probeFile(any(), any()) } returns info coAndThen {
                        isStartingAgain.complete(Unit)
                        isStopped.await()
                        info
                    }
                }
                val service = serviceFor(FakeEncoder().apply { failOnStart = true }, storage, slowProbe)
                coroutineScope {
                    val start = async { runCatching { service.start(request) } }
                    isStartingAgain.await()
                    service.stopOnly() shouldBe true
                    isStopped.complete(Unit)
                    start.await().isFailure shouldBe true
                }
                service.getPlaybackSessions().sessions.shouldBeEmpty()
            }

            test("is replaced by the original before apps give up") {
                val encoder = FakeEncoder(autoFinish = false)
                val service = serviceFor(encoder, storage, mockk { coEvery { probeFile(any(), any()) } returns info })
                service.subtitlesStartTimeout = 100.milliseconds
                withTimeout(5.seconds) { service.start(request) }.method shouldBe PlaybackMethod.DIRECT
                encoder.running() shouldBe 0
                service.getPlaybackSessions().sessions.size shouldBe 1

                // There is nothing to replace it with.
                coroutineScope {
                    val start = async { service.start(request.copy(failedMethod = PlaybackMethod.DIRECT)) }
                    eventually(5.seconds) { encoder.running() shouldBe 1 }
                    delay(300.milliseconds)
                    encoder.runs.last().writeUntil(50)
                    start.await().method shouldBe PlaybackMethod.HLS_FULL
                }
                service.stopAll()
            }
        }

        test("image subtitles are drawn into the video") {
            val file = tempfile(suffix = ".mkv").apply { writeText("movie") }
            val storage = FakeQueries(createMediaLink(file.path))
            val forced = SubtitleTrack("embedded-2", "hdmv_pgs_subtitle", "eng", isForced = true, isImage = true)
            val full = SubtitleTrack("embedded-3", "hdmv_pgs_subtitle", "eng", isImage = true)
            val info = MediaInfo(
                formats = setOf("matroska"),
                runtime = 100.minutes,
                video = MediaInfo.VideoTrack(0, "h264", 1920, 1080, hasBFrames = true),
                audio = MediaInfo.AudioTrack(1, "aac"),
                container = "mkv",
                audioTracks = listOf(AudioTrack(0, "aac", language = "eng")),
                subtitleTracks = listOf(forced, full),
            )
            val videoProbe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns info
                coEvery { findImageSubtitle(any(), any(), any()) } answers {
                    ImageSubtitle(if (thirdArg<SubtitleTrack>() == forced) 2 else 3, FrameSize(1920, 1080))
                }
            }
            val encoder = FakeEncoder()
            val service = serviceFor(encoder, storage, videoProbe)
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))))
            val request = PlaybackRequest(capabilities = ClientCapabilities(formats, formats), burnsSubtitles = true)
            val chosen = TrackChoice(subtitleTrack = full.id)

            // Foreign parts are not worth encoding a video for, unless that happens anyway.
            service.start(request).run {
                method shouldBe PlaybackMethod.DIRECT
                tracks.subtitle shouldBe null
                canBurnSubtitles shouldBe true
            }
            coVerify(exactly = 0) { videoProbe.findImageSubtitle(any(), any(), any()) }
            service.start(request.copy(quality = VideoQuality(720, 3_000_000))).run {
                tracks.subtitle shouldBe forced
                reasons shouldBe setOf(PlaybackReason.QUALITY, PlaybackReason.SUBTITLES)
            }

            service.start(request.copy(tracks = chosen)).run {
                tracks.subtitle shouldBe full
                method shouldBe PlaybackMethod.HLS_PARTIAL
                reasons shouldBe setOf(PlaybackReason.SUBTITLES)
            }
            encoder.runs.map {
                it.job.plan.subtitle
                    ?.streamIndex
            } shouldBe listOf(2, 3)

            // It is remembered, but not for players that couldn't turn it off.
            service.start(request).tracks.subtitle shouldBe full
            service.start(request.copy(burnsSubtitles = false, tracks = chosen)).run {
                tracks.subtitle shouldBe null
                method shouldBe PlaybackMethod.DIRECT
            }
            service.start(request.copy(tracks = TrackChoice(subtitleTrack = TrackChoice.NO_SUBTITLES))).method shouldBe
                PlaybackMethod.DIRECT

            // The position of the pictures is unknown without the size.
            coEvery { videoProbe.probeFile(any(), any()) } returns info.copy(video = info.video!!.copy(width = null))
            service.start(request.copy(tracks = chosen)).run {
                tracks.subtitle shouldBe null
                canBurnSubtitles shouldBe false
            }
            service.stopAll()
        }

        test("positions of ended sessions are ignored") {
            val service = serviceFor()
            val watched = service.start()
            service.updatePosition(watched, 95.minutes)
            service.closeSession(watched)
            rows.shouldBeEmpty()
            service.updatePosition(watched, 95.minutes)
            rows.shouldBeEmpty()
        }

        test("a session can be stopped by its id or token, but only by its owner") {
            val service = serviceFor()
            val sessions = List(2) { service.start() }
            val keys = listOf(sessions[0].id.value, sessions[1].token)
            service.getPlaybackSessions().sessions.map { it.id } shouldContainExactlyInAnyOrder sessions.map { it.id }
            keys.forEach { service.stopSession(it, UserId("other"), deleteOutput = true) shouldBe false }
            service.stopSession(savedState.id.value, userId = null, deleteOutput = true) shouldBe false
            service.stopSession(keys[0], userId, deleteOutput = true) shouldBe true
            sessions.map(service::isSessionActive) shouldBe listOf(false, true)
            service.stopSession(keys[1], userId = null, deleteOutput = true) shouldBe true
            service.getPlaybackSessions().sessions.shouldBeEmpty()
        }

        test("subtitles that are downloaded while a file is played can be shown and are remembered") {
            val dir = tempdir().toPath()
            val storage = FakeQueries(createMediaLink("${dir.resolve("movie.mkv")}"))
            val service = serviceFor(storage = storage)
            val session = service.start()
            val file = dir.resolve("downloaded.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHi\n") }
            val track = DownloadedSubtitle("one", "test", "1", "eng", createdAt = Clock.System.now()).toTrack()
            service.getSubtitles(linkId, session.token, track.id, 0.seconds) shouldBe null
            repeat(2) { service.addSubtitle(linkId, track, file) }
            session.tracks.subtitles shouldBe listOf(track)
            service
                .getSubtitles(linkId, session.token, track.id, 0.seconds)
                .shouldNotBeNull()
                .cues.size shouldBe 1
            service.rememberTracks(session, TrackChoice(subtitleTrack = track.id))

            storage.downloadedSubtitles[track] = file
            service.start().tracks.subtitle shouldBe track
            service.hasSubtitles(checkNotNull(storage.fetchMediaLink(linkId, ContentAccess.All)), "en") shouldBe true
            service.hasSubtitles(checkNotNull(storage.fetchMediaLink(linkId, ContentAccess.All)), "de") shouldBe false
            service.stopAll()
        }
    })
