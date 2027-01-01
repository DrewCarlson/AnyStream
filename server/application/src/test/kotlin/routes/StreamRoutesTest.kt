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
package anystream.routes

import anystream.data.UserSession
import anystream.db.TitleTracks
import anystream.jobs.PreviewStore
import anystream.json
import anystream.models.AudioFormat
import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.DASH_MIME_TYPE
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
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.StreamFormat
import anystream.models.SubtitleCue
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.VideoFormat
import anystream.models.VideoQuality
import anystream.models.api.DEVICE_HEADER
import anystream.models.api.PlaybackSessions
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.MusicListenRecorder
import anystream.service.stream.PlaybackRecorder
import anystream.service.stream.SegmentEncoder
import anystream.service.stream.SegmentProcess
import anystream.service.stream.StreamLimits
import anystream.service.stream.StreamService
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.TranscodeSessionManager
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.fileVersion
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.util.WebsocketAuthorization
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.net.Socket
import java.nio.file.FileSystem
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

private val SUBTITLES = listOf(
    SubtitleTrack("embedded-1", "subrip", isForced = true),
    SubtitleTrack("embedded-2", "hdmv_pgs_subtitle", isImage = true),
)

/** Of a stream with H.264 and AAC, only with the boxes that are needed to separate them. */
private const val MP4_HEADER =
    "AAABnm1vb3YAAAAMbXZoZAAAAAAAAAC+dHJhawAAABh0a2hkAAAAAAAAAAAAAAAAAAAAAQAAAJ5tZGlhAAAAFGhkbHIAAAAAAAAAAHZpZGUAAACCbWluZgAA" +
        "AHpzdGJsAAAAcnN0c2QAAAAAAAAAAQAAAGJhdmMxAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAADGF2Y0MBZAAoAAAApHRyYWsAAAAYdGtoZAAAAAAAAAAAAAAAAAAAAAIAAACEbWRpYQAAABRoZGxyAAAAAAAAAABzb3Vu" +
        "AAAAaG1pbmYAAABgc3RibAAAAFhzdHNkAAAAAAAAAAEAAABIbXA0YQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAkZXNkcwAAAAADFgAAAAQRAAAA" +
        "AAAAAAAAAAAAAAUCEhAAAAAobXZleAAAABB0cmV4AAAAAAAAAAEAAAAQdHJleAAAAAAAAAAC"

/** The media is `VIDEOAUDIO`. */
private const val MP4_SEGMENT =
    "AAAAeG1vb2YAAAA4dHJhZgAAABx0ZmhkAAIAOAAAAAEAAAQAAAAAAQAAAAAAAAAUdHJ1bgAAAAEAAAAFAAAAgAAAADh0cmFmAAAAHHRmaGQAAgA4AAAAAgAA" +
        "BAAAAAABAAAAAAAAABR0cnVuAAAAAQAAAAUAAACFAAAAEm1kYXRWSURFT0FVRElP"

class StreamRoutesTest :
    FunSpec({
        val link = MediaLinkId("link")
        val savedTracks = CopyOnWriteArrayList<TitleTracks>()
        val deletedStates = AtomicInteger()
        var userLimits = UserStreamLimits()
        var remoteBitrate: Int? = null
        var isAtHome = true
        val state = PlaybackState(
            id = PlaybackStateId("state"),
            mediaLinkId = link,
            metadataId = MetadataId("movie"),
            userId = UserId("owner"),
            position = 0.seconds,
            runtime = 12.seconds,
            createdAt = Clock.System.now(),
            updatedAt = Clock.System.now(),
        )
        val request = json.encodeToString(PlaybackRequest())
        var signedOut = CompletableDeferred<Unit>()
        val sessions = listOf("owner", "other").associateWith { UserSession(UserId(it), setOf(Permission.ViewCollection)) } +
            ("admin" to UserSession(UserId("admin"), setOf(Permission.ConfigureSystem)))

        class Player(
            val token: String,
            val get: suspend (path: String) -> Pair<HttpStatusCode, String>,
            val sessions: suspend () -> PlaybackSessions,
            val stop: suspend (id: String, user: String?) -> HttpStatusCode,
            val disconnect: suspend () -> Unit,
        ) {
            suspend fun playlist(
                token: String = this.token,
                mediaLinkId: String = "link",
            ) = get("/stream/$mediaLinkId/hls/playlist.m3u8?token=$token")
        }

        fun finishedProcess(error: Exception? = null) =
            mockk<SegmentProcess>(relaxed = true) {
                every { isDone } returns true
                every { checkResult() } answers { error?.let { throw it } }
            }

        /** A service that uses [encode] in place of ffmpeg. */
        fun createService(
            writeSegments: Boolean = true,
            video: MediaInfo.VideoTrack? = null,
            fs: FileSystem = Jimfs.newFileSystem(Configuration.unix()),
            encode: () -> SegmentProcess = ::finishedProcess,
        ): StreamService {
            fs
                .getPath("/app/storage")
                .createDirectories()
                .resolve("anystream.db")
                .writeText("SECRET")
            val mediaLink = mockk<MediaLink> {
                every { id } returns MediaLinkId("link")
                every { filePath } returns "/movie.mkv"
                every { metadataId } returns MetadataId("movie")
                every { rootMetadataId } returns null
                every { mediaKind } returns MediaKind.MOVIE
                every { extraType } returns null
            }
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { completePlayback(any()) } answers { deletedStates.incrementAndGet() > 0 }
                coEvery { fetchPlaybackState(any(), any()) } returns state
                coEvery { fetchMediaLink(any(), any()) } returns mediaLink
                coEvery { fetchMovieById(any()) } returns null
                coEvery { fetchRelatedFiles(any(), any()) } returns emptyList()
                coEvery { fetchLatestPosition(any(), any(), any()) } returns null
                coEvery { fetchTrackPreferences(any()) } returns TrackPreferences()
                coEvery { fetchTitleTracks(any(), any()) } returns TitleTracks()
                coEvery { fetchLimits(any(), any()) } answers {
                    StreamLimits(UserId("user"), userLimits, remoteBitrate.takeUnless { secondArg() })
                }
                coEvery { saveTitleTracks(any(), any(), any()) } answers { savedTracks += thirdArg<TitleTracks>() }
                coEvery { fetchEpisodeById(any()) } returns null
                coEvery { fetchShowById(any()) } returns null
            }
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns MediaInfo(
                    formats = setOf("matroska"),
                    runtime = 12.seconds,
                    video = video,
                    audio = MediaInfo.AudioTrack(0, "aac", position = 1),
                    subtitleTracks = SUBTITLES,
                    bitrate = 9_000_000,
                    chapters = listOf(MediaInfo.Chapter(8.seconds, 12.seconds, "Credits")),
                )
                coEvery { findKeyframes(any(), any(), any(), any()) } returns listOf(0.seconds, 6.seconds)
                coEvery { findImageSubtitle(any(), any(), SUBTITLES[1]) } returns ImageSubtitle(2, FrameSize(1920, 1080))
            }
            val encoder = SegmentEncoder { job ->
                if (writeSegments && job.plan.isFmp4) {
                    job.outputDir.resolve("${job.name}-init.mp4").writeBytes(Base64.decode(MP4_HEADER))
                    repeat(2) { job.outputDir.resolve("${job.name}-$it.mp4").writeBytes(Base64.decode(MP4_SEGMENT)) }
                } else if (writeSegments) {
                    repeat(2) { job.outputDir.resolve("${job.name}-$it.ts").writeText("segment $it") }
                }
                job.outputDir.parent
                    .resolve("notes.txt")
                    .writeText("SECRET")
                encode()
            }
            val manager = TranscodeSessionManager(encoder)
            val extractor = mockk<SubtitleExtractor> {
                coEvery { extract(any(), SUBTITLES, any()) } returns true
                coEvery { close() } just Runs
                coEvery { readEmbedded(any(), SUBTITLES[0], SUBTITLES, any()) } returns listOf(SubtitleCue(1.seconds, 2.seconds, "Hi"))
            }
            return StreamService(
                queries,
                probe,
                manager,
                extractor,
                PlaybackRecorder(mockk(relaxed = true)),
                MusicListenRecorder(mockk(relaxed = true)),
                fs.getPath("/transcode"),
                fs,
            )
        }

        fun Application.streamModule(
            service: StreamService,
            pingPeriod: Duration? = null,
            previewStore: PreviewStore = PreviewStore(Jimfs.newFileSystem(Configuration.unix()).getPath("/data")),
        ) {
            install(ServerWebSockets) {
                contentConverter = KotlinxWebsocketSerializationConverter(json)
                this.pingPeriod = pingPeriod
                timeout = 200.milliseconds
            }
            install(ContentNegotiation) { json(json) }
            install(Authentication) { bearer { authenticate { sessions[it.token] } } }
            install(WebsocketAuthorization) {
                extractUserSession { sessions[it] }
                awaitSessionEnd { signedOut.await() }
            }
            install(PermissionAuthorization) {
                global(Permission.Global)
                extract { (it as UserSession).permissions }
            }
            routing {
                StreamRoutes(
                    service,
                    previewStore,
                    mockk { coEvery { isAtHome(any<ApplicationCall>()) } answers { isAtHome } },
                    mockk(relaxed = true),
                    mockk(relaxed = true),
                ).init(this)
            }
        }

        /** Runs [block] with a connected socket. */
        fun withSocket(
            encode: () -> SegmentProcess = ::finishedProcess,
            startMessage: String = request,
            writeSegments: Boolean = true,
            video: MediaInfo.VideoTrack? = null,
            fs: FileSystem = Jimfs.newFileSystem(Configuration.unix()),
            block: suspend ApplicationTestBuilder.(HttpClient, DefaultClientWebSocketSession) -> Unit,
        ) {
            val service = createService(writeSegments, video, fs, encode)
            testApplication {
                application { streamModule(service, previewStore = PreviewStore(fs.getPath("/data"))) }
                val client = createClient { install(ClientWebSockets) }

                withTimeout(20.seconds) {
                    val socket = client.webSocketSession("/ws/stream/link/state") { header(DEVICE_HEADER, "Living room") }
                    socket.send("owner")
                    socket.send(startMessage)
                    block(client, socket)
                    socket.close()
                }
            }
        }

        /** Runs [block] with a connected player. */
        fun withPlayer(block: suspend Player.() -> Unit) =
            withSocket { client, socket ->
                fun HttpRequestBuilder.auth(user: String?) = user?.let { bearerAuth(it) }
                val received = json.decodeFromString<PlaybackState>((socket.incoming.receive() as Frame.Text).readText())
                Player(
                    token = received.id.value,
                    get = { path -> client.get(path).let { it.status to it.bodyAsText() } },
                    sessions = { json.decodeFromString(client.get("/stream") { auth("admin") }.bodyAsText()) },
                    stop = { id, user -> client.delete("/stream/stop/$id") { auth(user) }.status },
                    disconnect = { socket.close() },
                ).block()
            }

        test("the socket is closed with a reason when the stream can't start") {
            withSocket(encode = { finishedProcess(IllegalStateException("boom")) }) { _, socket ->
                socket.incoming
                    .receiveCatching()
                    .getOrNull()
                    .shouldBeNull()
                val reason = socket.closeReason.await().shouldNotBeNull()
                reason.knownReason shouldBe CloseReason.Codes.INTERNAL_ERROR
                reason.message shouldBe "Couldn't transcode this file"
            }
        }

        test("a player that leaves during the start stops the encoder") {
            val isKilled = AtomicBoolean()
            val encode = {
                mockk<SegmentProcess>(relaxed = true) {
                    every { isDone } answers { isKilled.get() }
                    every { kill() } answers { isKilled.set(true) }
                }
            }
            val isStarted = CompletableDeferred<Unit>()
            withSocket(encode = { encode().also { isStarted.complete(Unit) } }, writeSegments = false) { client, socket ->
                isStarted.await()
                socket.close()
                eventually(5.seconds) { isKilled.get() shouldBe true }
                val sessions = client.get("/stream") { bearerAuth("admin") }.bodyAsText()
                json.decodeFromString<PlaybackSessions>(sessions).sessions.shouldBeEmpty()
            }
        }

        test("a player that is signed out during the start stops the encoder") {
            signedOut = CompletableDeferred()
            val isKilled = AtomicBoolean()
            val isStarted = CompletableDeferred<Unit>()
            val encode = {
                mockk<SegmentProcess>(relaxed = true) {
                    every { isDone } answers { isKilled.get() }
                    every { kill() } answers { isKilled.set(true) }
                }.also { isStarted.complete(Unit) }
            }
            withSocket(encode = encode, writeSegments = false) { client, socket ->
                isStarted.await()
                signedOut.complete(Unit)
                socket.closeReason
                    .await()
                    .shouldNotBeNull()
                    .message shouldBe "You were signed out"
                isKilled.get() shouldBe true
                val sessions = client.get("/stream") { bearerAuth("admin") }.bodyAsText()
                json.decodeFromString<PlaybackSessions>(sessions).sessions.shouldBeEmpty()
            }
            signedOut = CompletableDeferred()
        }

        test("the saved position is removed once the media is watched") {
            mapOf(0.5 to 0, 0.95 to 1).forEach { (progress, expected) ->
                deletedStates.set(0)
                withSocket { client, socket ->
                    val received = json.decodeFromString<PlaybackState>((socket.incoming.receive() as Frame.Text).readText())
                    socket.send(json.encodeToString(received.copy(position = received.runtime * progress)))
                    socket.close()
                    val playlist = "/stream/link/hls/playlist.m3u8?token=${received.id}"
                    eventually(5.seconds) { client.get(playlist).status shouldBe HttpStatusCode.NotFound }
                    eventually(5.seconds) { deletedStates.get() shouldBe expected }
                }
            }
        }

        test("a player can stream with the token it was given") {
            withPlayer {
                token shouldNotBe state.id.value
                val (status, playlist) = playlist()
                status shouldBe HttpStatusCode.OK
                playlist shouldContain "$token-link-0.ts"
                get("/stream/link/hls/$token-link-1.ts") shouldBe (HttpStatusCode.OK to "segment 1")
            }
        }

        test("a player gets the url and format of its stream") {
            withSocket { client, socket ->
                val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                val source = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source"))
                source.copy(url = "", masterUrl = null) shouldBe
                    PlaybackSource(
                        url = "",
                        mimeType = "application/vnd.apple.mpegURL",
                        method = PlaybackMethod.HLS_FULL,
                        hasVideo = false,
                        hasAudio = true,
                        audioTrack = 1,
                        subtitleTracks = listOf(
                            SUBTITLES[0].copy(
                                url = "/api/stream/link/subtitles/embedded-1?token=${reply.getValue("id").jsonPrimitive.content}",
                            ),
                            SUBTITLES[1],
                        ),
                        subtitleTrack = "embedded-1",
                        audioModes = setOf(AudioMode.NIGHT),
                        markers = listOf(MediaMarker(MediaMarkerType.CREDITS, 8.seconds, 12.seconds, "Credits")),
                    )
                source.url shouldBe "/api/stream/link/hls/playlist.m3u8?token=${reply.getValue("id").jsonPrimitive.content}"
                client.get(source.url.removePrefix("/api")).status shouldBe HttpStatusCode.OK
            }
        }

        test("administrators see the device and pictures of what is played") {
            val fs = Jimfs.newFileSystem(Configuration.unix())
            withSocket(fs = fs) { client, socket ->
                (socket.incoming.receive() as Frame.Text).readText()

                suspend fun session() =
                    json
                        .decodeFromString<PlaybackSessions>(client.get("/stream") { bearerAuth("admin") }.bodyAsText())
                        .sessions
                        .single()
                session().run {
                    device shouldBe "Living room"
                    previewsUrl.shouldBeNull()
                }
                PreviewStore(fs.getPath("/data")).prepare(link).writeText("pictures")
                session().previewsUrl shouldBe "/api/image/previews/link"
            }
        }

        test("a player only gets previews of the current file") {
            val fs = Jimfs.newFileSystem(Configuration.unix())
            val movie = fs.getPath("/movie.mkv").apply { writeText("movie") }
            val store = PreviewStore(fs.getPath("/data"))

            fun previewsUrl(): String? {
                var url: String? = null
                withSocket(fs = fs) { _, socket ->
                    val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                    url = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source")).previewsUrl
                }
                return url
            }
            previewsUrl().shouldBeNull()
            store.prepare(link).writeText("pictures")
            // Created by an older version.
            previewsUrl().shouldBeNull()
            store.finish(link, movie.fileVersion(), isSuccessful = true)
            previewsUrl() shouldBe "/api/image/previews/link"
            movie.writeText("another movie")
            previewsUrl().shouldBeNull()
            store.finish(link, movie.fileVersion(), isSuccessful = false)
            previewsUrl().shouldBeNull()
        }

        test("a player gets the qualities of a video") {
            val video = MediaInfo.VideoTrack(1, "h264", width = 1920, height = 800, hasBFrames = true, frameRate = 23.976)
            val offered = listOf(1080, 1080, 720, 480, 360)
            listOf(
                Triple(VideoQuality(720, 3_000_000), VideoQuality(720, 3_000_000), offered),
                // Added, as it is the best the user allows.
                Triple(VideoQuality(720, 4_000_000), VideoQuality(720, 4_000_000), listOf(1080, 1080, 720, 720, 480, 360)),
                Triple(VideoQuality(1080, 12_000_000), null, offered),
                Triple(null, null, offered),
            ).forEach { (wanted, chosen, heights) ->
                withSocket(startMessage = json.encodeToString(PlaybackRequest(quality = wanted)), video = video) { _, socket ->
                    val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                    val source = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source"))
                    source.qualities.map { it.height } shouldBe heights
                    source.quality shouldBe chosen
                    source.originalQuality shouldBe VideoQuality(1080, 9_000_000)
                    source.frameRate shouldBe 23.976
                }
            }
        }

        test("a player knows why it can't have the original") {
            val video = MediaInfo.VideoTrack(1, "h264", width = 1920, height = 800, hasBFrames = true)

            fun source(
                limits: UserStreamLimits,
                atHome: Boolean = true,
            ): PlaybackSource {
                userLimits = limits
                isAtHome = atHome
                remoteBitrate = 4_000_000
                var source: PlaybackSource? = null
                withSocket(video = video) { _, socket ->
                    val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                    source = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source"))
                }
                return source.shouldNotBeNull()
            }
            try {
                source(UserStreamLimits()).limits.shouldBeNull()
                source(UserStreamLimits(maxBitrate = 20_000_000)).limits.shouldBeNull()
                source(UserStreamLimits(maxBitrate = 6_000_000)).run {
                    limits shouldBe PlaybackLimits(6_000_000)
                    quality shouldBe VideoQuality(1080, 6_000_000)
                    qualities.first() shouldBe quality
                }
                source(UserStreamLimits(maxBitrate = 6_000_000), atHome = false).run {
                    limits shouldBe PlaybackLimits(4_000_000, isRemote = true)
                    quality shouldBe VideoQuality(720, 4_000_000)
                }
                source(UserStreamLimits(maxBitrate = 3_000_000), atHome = false).limits shouldBe PlaybackLimits(3_000_000)
            } finally {
                userLimits = UserStreamLimits()
                isAtHome = true
                remoteBitrate = null
            }
        }

        test("a second player is refused with a reason that fits into the frame") {
            userLimits = UserStreamLimits(maxStreams = 1)
            try {
                withSocket { client, socket ->
                    val token = json.decodeFromString<PlaybackState>((socket.incoming.receive() as Frame.Text).readText()).id.value
                    val second = client.webSocketSession("/ws/stream/link/state")
                    second.send("owner")
                    second.send(request)
                    val reason = second.closeReason.await().shouldNotBeNull()
                    reason.message shouldBe "You can only play one video at a time. Stop the other one first."
                    // Players don't try the next track then.
                    reason.knownReason shouldBe CloseReason.Codes.TRY_AGAIN_LATER

                    // Another quality or track is the same stream.
                    val changed = client.webSocketSession("/ws/stream/link/state")
                    changed.send("owner")
                    changed.send(json.encodeToString(PlaybackRequest(replaces = token)))
                    (changed.incoming.receive() as Frame.Text).readText() shouldContain "source"
                    changed.close()
                }
            } finally {
                userLimits = UserStreamLimits()
            }
        }

        test("a player that adapts the quality gets a playlist of every size") {
            val video = MediaInfo.VideoTrack(1, "h264", width = 1920, height = 1080, hasBFrames = true)
            withSocket(startMessage = json.encodeToString(PlaybackRequest(adaptsQuality = true)), video = video) { client, socket ->
                val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                val source = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source"))
                source.run { canAdaptQuality to adaptsQuality } shouldBe (true to true)
                val token = reply.getValue("id").jsonPrimitive.content
                source.url shouldBe "/api/stream/link/hls/master.m3u8?token=$token"

                // Players resolve the addresses in a playlist against its own.
                val master = client.get(source.url.removePrefix("/api")).bodyAsText()
                val playlists = master.lines().filter { it.startsWith("playlist") }
                playlists.size shouldBe 5
                master shouldNotContain "SUBTITLES"
                val withSubtitles = client.get(source.masterUrl.shouldNotBeNull().removePrefix("/api")).bodyAsText()
                withSubtitles.lines().filter { it.startsWith("playlist") } shouldBe playlists
                withSubtitles shouldContain "subtitles/embedded-1/"
                playlists.forEach { client.get("/stream/link/hls/$it").status shouldBe HttpStatusCode.OK }
                val first = client.get("/stream/link/hls/${playlists.first()}").bodyAsText()
                val segment = first.lines().first { "link-s2-" in it }
                client.get("/stream/link/hls/$segment").bodyAsText() shouldBe "segment 0"

                client.get("/stream/link/hls/master.m3u8").status shouldBe HttpStatusCode.Unauthorized
                client.get("/stream/other/hls/master.m3u8?token=$token").status shouldBe HttpStatusCode.NotFound
                client.get("/stream/link/hls/playlist.m3u8?token=$token&size=9").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a player that asks for DASH gets separate tracks of the same segments") {
            val video = MediaInfo.VideoTrack(1, "h264", width = 1920, height = 1080, hasBFrames = true, frameRate = 24.0)
            val formats = listOf(PlayableFormat(setOf("fmp4"), listOf(VideoFormat("h264")), listOf(AudioFormat("aac"))))
            listOf(false to "video-0", true to "video-2").forEach { (adaptsQuality, representation) ->
                val dashRequest = PlaybackRequest(
                    capabilities = ClientCapabilities(dash = formats),
                    adaptsQuality = adaptsQuality,
                    streamFormat = StreamFormat.DASH,
                )
                withSocket(startMessage = json.encodeToString(dashRequest), video = video) { client, socket ->
                    val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                    val source = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source"))
                    val token = reply.getValue("id").jsonPrimitive.content
                    source.isDash shouldBe true
                    source.url shouldBe "/api/stream/link/dash/manifest.mpd?token=$token"
                    val manifest = client.get(source.url.removePrefix("/api"))
                    manifest.contentType()?.withoutParameters().toString() shouldBe DASH_MIME_TYPE
                    manifest.bodyAsText() shouldContain "<Representation id=\"$representation\""
                    manifest.bodyAsText() shouldNotContain "text/vtt"
                    client.get("/stream/link/dash/manifest.mpd?token=$token&subtitles=true").bodyAsText() shouldContain
                        "subtitles/embedded-1/\$Number\$.vtt"

                    val root = "/stream/link/dash"
                    client.get("$root/$representation/0.mp4?token=$token").run {
                        contentType() shouldBe ContentType.Video.MP4
                        bodyAsText() shouldEndWith "mdatVIDEO"
                        contentLength() shouldBe bodyAsBytes().size.toLong()
                    }
                    client.get("$root/audio/1.mp4?token=$token").run {
                        contentType() shouldBe ContentType.Audio.MP4
                        bodyAsText() shouldEndWith "mdatAUDIO"
                    }
                    client.get("$root/audio/init.mp4?token=$token").bodyAsText() shouldNotContain "avc1"
                    client.get("$root/subtitles/embedded-1/0.vtt?token=$token").bodyAsText() shouldContain "Hi"

                    listOf("manifest.mpd", "$representation/init.mp4", "$representation/0.mp4", "audio/0.mp4").forEach { path ->
                        client.get("$root/$path").status shouldBe HttpStatusCode.Unauthorized
                        client.get("$root/$path?token=unknown").status shouldBe HttpStatusCode.NotFound
                        client.get("/stream/other/dash/$path?token=$token").status shouldBe HttpStatusCode.NotFound
                    }
                    listOf("video-9/0.mp4", "video-9/init.mp4", "other/0.mp4", "audio/99.mp4", "audio/..%2Fnotes.mp4").forEach { path ->
                        client.get("$root/$path?token=$token").status shouldBe HttpStatusCode.NotFound
                    }
                }
            }
        }

        test("MPEG-TS streams have no DASH manifest") {
            withPlayer {
                get("/stream/link/dash/manifest.mpd?token=$token").first shouldBe HttpStatusCode.NotFound
                get("/stream/link/dash/audio/init.mp4?token=$token").first shouldBe HttpStatusCode.NotFound
                get("/stream/link/dash/audio/0.mp4?token=$token").first shouldBe HttpStatusCode.NotFound
            }
        }

        test("a player knows how the sound is changed") {
            mapOf("NIGHT" to AudioMode.NIGHT, "KARAOKE" to null).forEach { (name, expected) ->
                withSocket(startMessage = """{"audioMode":"$name"}""") { _, socket ->
                    val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                    json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source")).audioMode shouldBe expected
                }
            }
        }

        test("a player knows which subtitle is part of the picture") {
            val video = MediaInfo.VideoTrack(1, "h264", width = 1920, height = 800, hasBFrames = true)
            val choice = TrackChoice(subtitleTrack = "embedded-2")
            mapOf(true to "embedded-2", false to null).forEach { (burnsSubtitles, burned) ->
                val message = json.encodeToString(PlaybackRequest(tracks = choice, burnsSubtitles = burnsSubtitles))
                withSocket(startMessage = message, video = video) { _, socket ->
                    val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                    json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source")).run {
                        canBurnSubtitles shouldBe true
                        burnedSubtitle shouldBe burned
                        subtitleTrack shouldBe (burned ?: "embedded-1")
                        subtitleTracks[1].url shouldBe null
                    }
                }
            }
        }

        test("a player loads subtitles, and only its user can choose others") {
            withSocket { client, socket ->
                val token = json.decodeFromString<PlaybackState>((socket.incoming.receive() as Frame.Text).readText()).id.value

                suspend fun load(
                    id: String,
                    token: String,
                ) = client.get("/stream/link/subtitles/$id?token=$token&position=1000")

                json.decodeFromString<SubtitleCues>(load("embedded-1", token).bodyAsText()) shouldBe
                    SubtitleCues(listOf(SubtitleCue(1.seconds, 2.seconds, "Hi")))
                load("embedded-2", token).status shouldBe HttpStatusCode.NotFound
                load("embedded-1", "other").status shouldBe HttpStatusCode.NotFound

                client.get("/stream/link/subtitles/embedded-1?token=$token&format=vtt").run {
                    contentType()?.withoutParameters() shouldBe ContentType("text", "vtt")
                    bodyAsText() shouldBe "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi\n"
                }
                client.get("/stream/link/subtitles/embedded-1?token=other&format=vtt").status shouldBe HttpStatusCode.NotFound

                suspend fun choose(
                    user: String?,
                    body: String = """{"subtitleTrack":"off"}""",
                ) = client
                    .put("/stream/link/tracks?token=$token") {
                        user?.let { bearerAuth(it) }
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }.status

                savedTracks.clear()
                choose(null) shouldBe HttpStatusCode.Unauthorized
                choose("admin") shouldBe HttpStatusCode.NotFound
                choose("owner", "nonsense") shouldBe HttpStatusCode.UnprocessableEntity
                savedTracks.shouldBeEmpty()
                choose("owner") shouldBe HttpStatusCode.OK
                savedTracks.single() shouldBe TitleTracks(hidesSubtitles = true)
            }
        }

        test("the subtitles of a stream are found from its master playlist") {
            withSocket { client, socket ->
                val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                val source = json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source"))
                val token = reply.getValue("id").jsonPrimitive.content
                val master = client.get(source.masterUrl.shouldNotBeNull().removePrefix("/api"))
                master.contentType()?.withoutParameters() shouldBe ContentType("application", "vnd.apple.mpegURL")
                val hls = "/stream/link/hls"
                val lines = master.bodyAsText().trim().lines()
                client.get("$hls/${lines.last()}").bodyAsText() shouldContain "$token-link-0.ts"

                val subtitleUrl = lines.single { it.startsWith("#EXT-X-MEDIA") }.substringAfter("URI=\"").substringBefore('"')
                val playlist = client
                    .get("$hls/$subtitleUrl")
                    .bodyAsText()
                    .trim()
                    .lines()
                val segments = playlist.filterNot { it.startsWith("#") }.map { "$hls/${subtitleUrl.substringBeforeLast('/')}/$it" }
                client.get(segments[0]).run {
                    contentType()?.withoutParameters() shouldBe ContentType("text", "vtt")
                    bodyAsText() shouldContain "00:00:01.000 --> 00:00:02.000\nHi\n"
                }
                client.get(segments[1]).bodyAsText() shouldNotContain "Hi"

                val subtitles = "$hls/subtitles/embedded-1"
                listOf(
                    "$hls/master.m3u8?token=other&subtitles=true",
                    "$hls/master.m3u8?token=$token",
                    "/stream/other/hls/master.m3u8?token=$token&subtitles=true",
                    "$subtitles/playlist.m3u8?token=other",
                    "$subtitles/0.vtt?token=other",
                    "$subtitles/${segments.size}.vtt?token=$token",
                    "$subtitles/other.vtt?token=$token",
                    // Pictures
                    "$hls/subtitles/embedded-2/playlist.m3u8?token=$token",
                    "$hls/subtitles/embedded-2/0.vtt?token=$token",
                ).forEach { client.get(it).status shouldBe HttpStatusCode.NotFound }
                client.get("$subtitles/0.vtt").status shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("codec names of older clients and capabilities are understood") {
            val format = PlayableFormat(setOf("ts"), audio = listOf(AudioFormat("aac")))
            listOf(
                """{"supportedVideoCodecs":["h264"],"supportedAudioCodecs":["aac"],"supportedContainers":["mp4"]}""",
                json.encodeToString(PlaybackRequest(capabilities = ClientCapabilities(hls = listOf(format)))),
            ).forEach { message ->
                withSocket(startMessage = message) { _, socket ->
                    val reply = json.parseToJsonElement((socket.incoming.receive() as Frame.Text).readText()).jsonObject
                    json.decodeFromJsonElement<PlaybackSource>(reply.getValue("source")).method shouldBe PlaybackMethod.HLS_COPY
                }
            }
        }

        test("unknown tokens and tokens for another file are rejected") {
            withPlayer {
                playlist(token = "unknown").first shouldBe HttpStatusCode.NotFound
                playlist(token = state.id.value).first shouldBe HttpStatusCode.NotFound
                playlist(token = "..%2F..%2Fapp").first shouldBe HttpStatusCode.NotFound
                playlist(mediaLinkId = "other").first shouldBe HttpStatusCode.NotFound
                get("/stream/link/hls/${state.id.value}-link-0.ts").first shouldBe HttpStatusCode.NotFound
                get("/stream/other/hls/$token-link-0.ts").first shouldBe HttpStatusCode.NotFound
            }
        }

        test("segments cannot be used to read other files") {
            withPlayer {
                listOf(
                    "$token-%2Fapp%2Fstorage%2Fanystream.db",
                    "$token-..%2F..%2F..%2Fapp%2Fstorage%2Fanystream.db",
                    "$token-link-0.ts%2F..%2Fnotes.txt",
                    "$token-notes.txt",
                    "$token-",
                    token,
                ).forEach { get("/stream/link/hls/$it").first shouldBe HttpStatusCode.NotFound }
            }
        }

        test("only the owner can stop a session") {
            withPlayer {
                val id = sessions()
                    .sessions
                    .single()
                    .id.value
                stop(id, null) shouldBe HttpStatusCode.Unauthorized
                stop(id, "other") shouldBe HttpStatusCode.NotFound
                playlist().first shouldBe HttpStatusCode.OK
                stop(token, "owner") shouldBe HttpStatusCode.OK
                playlist().first shouldBe HttpStatusCode.NotFound
            }
        }

        test("an admin can see and stop a session") {
            withPlayer {
                val session = sessions().sessions.single()
                session.state.id shouldBe state.id
                session.method shouldBe PlaybackMethod.HLS_FULL
                session.reasons shouldBe setOf(PlaybackReason.AUDIO_CODEC)
                session.transcode?.sessionId shouldBe session.id
                stop(session.id.value, "admin") shouldBe HttpStatusCode.OK
                sessions().sessions.shouldBeEmpty()
                playlist().first shouldBe HttpStatusCode.NotFound
            }
        }

        test("the token stops working when the player disconnects") {
            withPlayer {
                playlist().first shouldBe HttpStatusCode.OK
                disconnect()
                while (playlist().first != HttpStatusCode.NotFound) delay(20.milliseconds)
            }
        }

        /** Runs [block] while a player is connected that never answers the server. */
        fun withSilentPlayer(
            service: StreamService,
            pingPeriod: Duration?,
            block: suspend () -> Unit,
        ) {
            val server = embeddedServer(
                Netty,
                port = 0,
                host = "127.0.0.1",
            ) { streamModule(service, pingPeriod) }.start()
            try {
                runBlocking {
                    val port = server.engine
                        .resolvedConnectors()
                        .single()
                        .port
                    Socket("127.0.0.1", port).use { socket ->
                        val output = socket.getOutputStream()
                        output.write(
                            "GET /ws/stream/link/state HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                                .plus("Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n")
                                .toByteArray(),
                        )
                        socket.getInputStream().bufferedReader().readLine() shouldContain "101"
                        listOf("owner", "{}").forEach { text ->
                            // Masked with zeros, longer texts need another header.
                            output.write(byteArrayOf(0x81.toByte(), (0x80 or text.length).toByte(), 0, 0, 0, 0) + text.toByteArray())
                        }
                        eventually(5.seconds) { service.getPlaybackSessions().sessions.size shouldBe 1 }
                        block()
                    }
                }
            } finally {
                server.stop()
            }
        }

        test("a player that vanishes without closing the socket loses its session") {
            val service = createService()
            withSilentPlayer(service, pingPeriod = 200.milliseconds) {
                // The connection stays open, but pings are not answered.
                eventually(5.seconds) { service.getPlaybackSessions().sessions.shouldBeEmpty() }
            }
        }

        test("a player that is signed out loses its stream, also when it ignores the closed socket") {
            signedOut = CompletableDeferred()
            val service = createService()
            withSilentPlayer(service, pingPeriod = null) {
                delay(500.milliseconds)
                service.getPlaybackSessions().sessions.size shouldBe 1
                signedOut.complete(Unit)
                eventually(1.seconds) { service.getPlaybackSessions().sessions.shouldBeEmpty() }
            }
            signedOut = CompletableDeferred()
        }
    })
