/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui.video

import anystream.client.AnyStreamClient
import anystream.client.AutomaticQuality
import anystream.client.MobileQuality
import anystream.client.PlaybackPreferences
import anystream.client.PlayerTracks.SubtitleStatus
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.api.PlaybackFailure
import anystream.client.downloads.DownloadFiles
import anystream.client.downloads.DownloadKey
import anystream.client.downloads.DownloadRecord
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadTitle
import anystream.client.downloads.DownloadTransfers
import anystream.client.downloads.Downloads
import anystream.client.downloads.TransferState
import anystream.client.json
import anystream.models.AudioMode
import anystream.models.AudioTrack
import anystream.models.ClientCapabilities
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MetadataId
import anystream.models.PlaybackLimits
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.SubtitleCue
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.VideoQuality
import anystream.models.api.DownloadInfo
import anystream.ui.util.MobileData
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.io.writeIntLe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets

private val SAVED_POSITION = 5.minutes

private val AUDIO_TRACKS = listOf(AudioTrack(0, "aac"), AudioTrack(1, "aac"))

private val SUBTITLES = listOf(
    SubtitleTrack("text", "subrip", url = "/subtitles"),
    SubtitleTrack("image", "hdmv_pgs_subtitle", isImage = true),
)

private val ORIGINAL_QUALITY = VideoQuality(1080, 10_000_000)

private val QUALITIES = listOf(VideoQuality(1080, 8_000_000), VideoQuality(720, 4_000_000))

private val MARKERS = listOf(MediaMarker(MediaMarkerType.INTRO, 1.minutes, 2.minutes))

/** With a single picture, which is only [text]. */
private fun createBif(text: String): ByteArray =
    Buffer()
        .apply {
            write(byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A))
            listOf(0, 1, 10_000).forEach(::writeIntLe)
            write(ByteArray(44))
            listOf(0, 80, -1, 80 + text.length).forEach(::writeIntLe)
            write(text.encodeToByteArray())
        }.readByteArray()

/** With one complete file, which is played from "local". */
private class FakeDownloadPlatform :
    DownloadFiles,
    DownloadTransfers {
    private val userId = UserId("user")
    private val source = PlaybackSource(
        url = "/media",
        mimeType = "video/mp4",
        method = PlaybackMethod.DIRECT,
        audioTrack = 0,
        audioTracks = AUDIO_TRACKS,
        subtitleTracks = SUBTITLES.filterNot(SubtitleTrack::isImage),
    )
    private val record = DownloadRecord(
        mediaLinkId = MediaLinkId("link"),
        title = DownloadTitle(MetadataId("movie"), "Movie"),
        info = DownloadInfo("1", 1, 1.hours, source),
        createdAt = Clock.System.now(),
    )
    private val content = ConcurrentHashMap(
        mapOf(
            "user/link/record.json" to json.encodeToString(record),
            "user/link/subtitles-0.json" to json.encodeToString(SubtitleCues(listOf(SubtitleCue(ZERO, 1.hours, "text")))),
            "user/link/previews.bif" to "",
        ),
    )

    override fun list(directory: String) = content.keys.map { it.removePrefix("$directory/").substringBefore('/') }.distinct()

    override fun read(path: String) = content[path]

    override fun readBytes(path: String) = if (path.endsWith("previews.bif")) createBif("local") else content[path]?.encodeToByteArray()

    override fun write(
        path: String,
        bytes: ByteArray,
    ) {
        content[path] = bytes.decodeToString()
    }

    override fun urlOf(path: String) = "file:///$path"

    override fun delete(path: String) = Unit

    override val capabilities: suspend () -> ClientCapabilities = { ClientCapabilities() }
    override val states =
        MutableStateFlow(mapOf(DownloadKey(userId, record.mediaLinkId, "1") to TransferState(DownloadStatus.Complete, 1f)))
    override val allowsMobileData = MutableStateFlow(false)

    override fun setAllowsMobileData(isAllowed: Boolean) = Unit

    override fun start(key: DownloadKey) = Unit

    override fun remove(key: DownloadKey) = Unit

    override fun freeSpace() = 0L

    override fun setCurrentUser(userId: UserId?) = Unit

    override fun requestSync() = Unit

    override fun urlOf(key: DownloadKey) = "local"
}

private class FakePlayerHandle(
    client: AnyStreamClient,
    downloads: Downloads?,
    mobileData: MobileData,
    override val recovers: Boolean = false,
    override val playsWithoutConnection: Boolean = false,
) : BasePlayerHandle(client, Dispatchers.Default.limitedParallelism(1), downloads, mobileData) {
    /** The method and position of everything that was opened. */
    val opened = Channel<Pair<PlaybackMethod?, Duration>>(Channel.UNLIMITED)

    override suspend fun capabilities() = ClientCapabilities()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        opened.send(source.method to startPosition)
    }

    val appliedSpeeds = Channel<Float>(Channel.UNLIMITED)

    override fun applySpeed(speed: Float) {
        appliedSpeeds.trySend(speed)
    }

    override fun stopMedia() = Unit

    override val canPrepareNext = true

    /** The crossfade of everything that was prepared. */
    val prepared = Channel<Duration>(Channel.UNLIMITED)
    val appliedLoudness = Channel<Float>(Channel.UNLIMITED)

    override suspend fun prepareNextMedia(
        source: PlaybackSource,
        crossfade: Duration,
    ): Boolean {
        prepared.send(crossfade)
        return true
    }

    override fun startNextMedia(crossfade: Duration) = advanceToNext()

    override fun applyLoudness(loudness: Float) {
        appliedLoudness.trySend(loudness)
    }

    /** Like a player that reached the end of the current media. */
    fun advance() = scope.launch { advanceToNext() }

    override fun play() = emitPlayWhenReady(true)

    override fun pause() = emitPlayWhenReady(false)

    override fun seekTo(position: Duration) = emitProgress(position)

    override fun skipTime(time: Duration) = Unit

    fun reportDuration(duration: Duration) = emitDuration(duration)

    fun confirm() = confirmPlayback()

    fun showPicture(
        width: Int,
        height: Int,
    ) = emitVideoSize(width, height)

    public override val isSeen = MutableStateFlow(true)

    suspend fun awaitUpdate() = awaitNextUpdate()

    fun replace() = reload()

    fun failWith(isUnplayable: Boolean) = fail(isUnplayable = isUnplayable)

    fun interrupt() = emitInterrupted(true)

    fun end() = emitState(PlayerHandle.State.ENDED)

    fun start() = emitState(PlayerHandle.State.READY)

    fun buffer() = emitState(PlayerHandle.State.BUFFERING)

    fun moveToOtherDevice(isAway: Boolean = true) {
        isOnOtherDevice.value = isAway
    }

    fun showSubtitles(areShown: Boolean) {
        showsSubtitles.value = areShown
    }

    fun checkAgain() = checkPlaybackAgain()

    suspend fun awaitError() = stateFlow.first { it == PlayerHandle.State.ERROR }
}

/** The server prefers the original file, then encodes everything. It always encodes for a lower quality or an image subtitle. */
class BasePlayerHandleTest :
    FunSpec({
        class TestPlayer(
            val player: FakePlayerHandle,
            val requests: Channel<PlaybackRequest>,
            /** The last position of every media link, once its session has ended. */
            val ended: Channel<Pair<String, Duration?>>,
            val preferences: PlaybackPreferences,
            val isOnMobileData: MutableStateFlow<Boolean>,
            /** Whether the server still delivers the stream. */
            val onReachableCheck: (suspend () -> Boolean) -> Unit,
        )

        fun withPlayer(
            qualities: List<VideoQuality> = QUALITIES,
            maxQuality: VideoQuality? = null,
            limits: PlaybackLimits? = null,
            /** Older servers can't put them into a stream. */
            streamsSubtitles: Boolean = true,
            previewRequests: Channel<String> = Channel(Channel.UNLIMITED),
            previews: suspend (id: String) -> ByteArray? = { null },
            isDownloaded: Boolean = false,
            updatedAt: Instant = Clock.System.now(),
            startPosition: Duration = SAVED_POSITION,
            recovers: Boolean = false,
            playsWithoutConnection: Boolean = false,
            /** Ends the connection of the first session. */
            drop: CompletableDeferred<Unit> = CompletableDeferred(),
            /** Holds back the answer to a session. */
            beforeAnswer: suspend (id: String) -> Unit = {},
            block: suspend TestPlayer.() -> Unit,
        ) = testApplication {
            val requests = Channel<PlaybackRequest>(Channel.UNLIMITED)
            val ended = Channel<Pair<String, Duration?>>(Channel.UNLIMITED)
            var isReachable: suspend () -> Boolean = { true }
            application {
                install(WebSockets)
                routing {
                    get("/media") { call.respond(if (isReachable()) HttpStatusCode.OK else HttpStatusCode.NotFound) }
                    get("/previews/{id}") {
                        val id = checkNotNull(call.parameters["id"])
                        previewRequests.send(id)
                        when (val bytes = previews(id)) {
                            null -> call.respond(HttpStatusCode.NotFound)
                            else -> call.respondBytes(bytes)
                        }
                    }
                    get("/subtitles") {
                        val cues = SubtitleCues(listOf(SubtitleCue(ZERO, 1.hours, "text")))
                        call.respondText(json.encodeToString(cues), ContentType.Application.Json)
                    }
                    webSocket("/api/ws/stream/{id}/state") {
                        val id = checkNotNull(call.parameters["id"])
                        incoming.receive() // token
                        val request = json.decodeFromString<PlaybackRequest>((incoming.receive() as Frame.Text).readText())
                        requests.send(request)
                        beforeAnswer(id)
                        val quality = request.quality.takeIf { it in qualities } ?: qualities.firstOrNull().takeIf { limits != null }
                        val subtitle = request.tracks?.subtitleTrack.takeIf { id -> SUBTITLES.any { it.id == id } }
                        val burnedSubtitle = subtitle.takeIf { it == "image" && request.burnsSubtitles }
                        val streamedSubtitle = subtitle.takeIf { it == "text" && request.streamsSubtitles && streamsSubtitles }
                        val method = if (request.failedMethod == null && streamedSubtitle == null && !request.adaptsQuality &&
                            quality == null && burnedSubtitle == null && request.audioMode == null
                        ) {
                            PlaybackMethod.DIRECT
                        } else {
                            PlaybackMethod.HLS_FULL
                        }
                        val state = PlaybackState(
                            id = PlaybackStateId("token-$method"),
                            mediaLinkId = MediaLinkId(id),
                            metadataId = MetadataId("movie"),
                            userId = UserId("user"),
                            position = SAVED_POSITION,
                            runtime = 1.hours,
                            createdAt = updatedAt,
                            updatedAt = updatedAt,
                        )
                        val source = json.encodeToJsonElement(
                            PlaybackSource(
                                url = "/media",
                                mimeType = "video/mp4",
                                method = method,
                                audioTrack = request.tracks?.audioTrack ?: 0,
                                audioTracks = AUDIO_TRACKS,
                                subtitleTracks = SUBTITLES,
                                subtitleTrack = subtitle,
                                canBurnSubtitles = true,
                                burnedSubtitle = burnedSubtitle,
                                qualities = qualities,
                                quality = quality,
                                limits = limits,
                                originalQuality = ORIGINAL_QUALITY.takeIf { qualities.isNotEmpty() },
                                canAdaptQuality = qualities.isNotEmpty(),
                                adaptsQuality = request.adaptsQuality,
                                audioModes = setOf(AudioMode.NIGHT),
                                audioMode = request.audioMode,
                                previewsUrl = "/previews/$id",
                                markers = MARKERS.takeIf { id == "link" }.orEmpty(),
                            ),
                        )
                        send(JsonObject(json.encodeToJsonElement(state).jsonObject + ("source" to source)).toString())
                        var position: Duration? = null
                        val dropping = launch {
                            drop.await()
                            if (request.replaces == null) close(CloseReason(CloseReason.Codes.GOING_AWAY, ""))
                        }
                        for (frame in incoming) {
                            position = json.decodeFromString<PlaybackState>((frame as Frame.Text).readText()).position
                        }
                        dropping.cancel()
                        ended.send(id to position)
                    }
                }
            }
            val storage = object : SessionDataStore {
                private val map = ConcurrentHashMap<String, String>()

                override fun read(key: String) = map[key]

                override fun write(
                    key: String,
                    value: String,
                ) {
                    map[key] = value
                }

                override fun remove(key: String) {
                    map.remove(key)
                }
            }
            val sessionManager = SessionManager(storage).apply {
                writeToken("token")
                writeUser(UserPublic(UserId("user"), "user", "User"))
            }
            val http = createClient { install(ClientWebSockets) }
            val client = AnyStreamClient("http://localhost", http, sessionManager, storage)
            client.playbackPreferences.maxQuality = maxQuality
            val downloads = if (isDownloaded) FakeDownloadPlatform().let { Downloads(client, it, it) } else null
            downloads?.items?.first { !it.isNullOrEmpty() }
            val isOnMobileData = MutableStateFlow(false)
            val player = FakePlayerHandle(client, downloads, { isOnMobileData.value }, recovers, playsWithoutConnection)
            try {
                withTimeout(30.seconds) {
                    player.loadMediaLink(MediaLinkId("link"))
                    if (isDownloaded) {
                        player.opened.receive() shouldBe (PlaybackMethod.DIRECT to ZERO)
                    } else {
                        requests.receive().run {
                            failedMethod shouldBe null
                            quality shouldBe maxQuality
                            this.startPosition shouldBe null
                        }
                        val method = if (limits == null) PlaybackMethod.DIRECT else PlaybackMethod.HLS_FULL
                        player.opened.receive() shouldBe (method to startPosition)
                    }
                    TestPlayer(player, requests, ended, client.playbackPreferences, isOnMobileData) { isReachable = it }.block()
                }
            } finally {
                player.dispose()
            }
        }

        test("a format that can't be played falls back, then fails, and a retry starts over") {
            withPlayer {
                player.pause()
                // Reported by a player that shows nothing.
                player.seekTo(6.minutes)
                player.failWith(isUnplayable = true)
                requests.receive().run {
                    failedMethod shouldBe PlaybackMethod.DIRECT
                    replaces shouldBe "token-DIRECT"
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to SAVED_POSITION)
                player.errorMessageFlow.value shouldBe null
                player.playWhenReadyFlow.value shouldBe false

                player.failWith(isUnplayable = true)
                player.awaitError()
                player.errorMessageFlow.value shouldBe PLAYBACK_FAILED

                player.retry()
                requests.receive().failedMethod shouldBe null
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
                player.playWhenReadyFlow.value shouldBe true
            }
        }

        test("a channel plays its programs from their position in its own sessions, also the same file again") {
            withPlayer {
                val first = tvPlayback(1, file = "program", position = 3.minutes)
                player.loadChannel(first)
                requests.receive().run {
                    channelId shouldBe first.channel.id
                    airingStart shouldBe first.airing.start
                    startPosition shouldBe 3.minutes
                }
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 3.minutes)
                player.channelFlow.first { it == first }
                player.setSpeed(1.5f)
                player.end()

                val second = tvPlayback(2, file = "program")
                player.loadChannel(second)
                requests.receive().airingStart shouldBe second.airing.start
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to ZERO)
                player.channelFlow.first { it == second }
                player.stateFlow.value shouldBe PlayerHandle.State.BUFFERING
                player.speedFlow.value shouldBe 1.5f

                player.loadMediaLink(MediaLinkId("link"))
                requests.receive().channelId shouldBe null
                player.channelFlow.first { it == null }
            }
        }

        test("a download isn't played on a channel, its session belongs to the channel") {
            withPlayer(isDownloaded = true) {
                player.loadChannel(tvPlayback(1, file = "link"))
                requests.receive().channelId shouldBe TV_CHANNEL
            }
        }

        test("it goes back a little after a break, but not again for another quality") {
            val startPosition = SAVED_POSITION - 5.seconds
            withPlayer(updatedAt = Clock.System.now() - 1.hours, startPosition = startPosition) {
                player.selectQuality(QUALITIES[1])
                requests.receive().quality shouldBe QUALITIES[1]
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to startPosition)
            }
        }

        test("a download is played without a session, and converted by the server when that isn't possible") {
            withPlayer(isDownloaded = true) {
                requests.tryReceive().isSuccess shouldBe false
                player.start()
                player.previewsFlow
                    .filterNotNull()
                    .first()
                    .frameAt(ZERO)
                    ?.decodeToString() shouldBe "local"
                player.seekToPercent(.5f)
                player.failWith(isUnplayable = true)
                requests.receive().failedMethod shouldBe PlaybackMethod.DIRECT
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 30.minutes)
            }
        }

        test("the next media is only prepared near the end, and replaces the current one without opening it") {
            withPlayer {
                player.confirm()
                player.prepareNext(PlayerHandle.Next(MediaLinkId("next"), loudness = 0.5f))
                player.start()
                player.seekTo(50.minutes)
                delay(200.milliseconds)
                requests.tryReceive().isSuccess shouldBe false

                player.seekTo(59.minutes + 40.seconds)
                requests.receive().run {
                    follows shouldBe "token-DIRECT"
                    replaces shouldBe null
                    tracks shouldBe null
                }
                player.prepared.receive() shouldBe ZERO
                player.mediaLinkIdFlow.value shouldBe MediaLinkId("link")

                player.advance()
                ended.receive().first shouldBe "link"
                player.mediaLinkIdFlow.first { it == MediaLinkId("next") }
                player.durationFlow.value shouldBe 1.hours
                player.appliedLoudness.receive() shouldBe 0.5f
                player.opened.tryReceive().isSuccess shouldBe false
                player.errorMessageFlow.value shouldBe null
            }
        }

        test("a crossfade starts the next media before the end") {
            withPlayer {
                player.confirm()
                player.prepareNext(PlayerHandle.Next(MediaLinkId("next"), crossfade = 4.seconds))
                player.start()
                player.seekTo(59.minutes + 50.seconds)
                player.prepared.receive() shouldBe 4.seconds
                delay(200.milliseconds)
                player.mediaLinkIdFlow.value shouldBe MediaLinkId("link")
                player.seekTo(59.minutes + 57.seconds)
                player.mediaLinkIdFlow.first { it == MediaLinkId("next") }
            }
        }

        test("what was prepared is dropped when something else comes next") {
            withPlayer {
                player.confirm()
                player.prepareNext(PlayerHandle.Next(MediaLinkId("next")))
                player.start()
                player.seekTo(59.minutes + 50.seconds)
                player.prepared.receive()
                player.prepareNext(null)
                ended.receive().first shouldBe "next"
                player.advance().join()
                player.mediaLinkIdFlow.value shouldBe MediaLinkId("link")
            }
        }

        test("a file that played before is opened again where it failed") {
            withPlayer {
                player.confirm()
                player.seekTo(20.minutes)
                player.failWith(isUnplayable = true)
                // Players often report the same problem more than once.
                player.failWith(isUnplayable = true)
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 20.minutes)
                player.failWith(isUnplayable = true)
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 20.minutes)
            }
        }

        test("a fallback continues where the user wanted to be") {
            withPlayer {
                player.reportDuration(1.hours)
                player.seekToPercent(.5f)
                player.failWith(isUnplayable = true)
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 30.minutes)
            }
        }

        test("a fallback continues where the system controls moved to") {
            withPlayer {
                player.seekByUser(40.minutes)
                player.progressFlow.value shouldBe 40.minutes
                player.failWith(isUnplayable = true)
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 40.minutes)
            }
        }

        test("a file that can't start during a call isn't given up") {
            withPlayer {
                player.interrupt()
                var isChecked = false
                onReachableCheck {
                    isChecked = true
                    true
                }
                // Longer than the timeout
                delay(22.seconds)
                isChecked shouldBe false
                player.opened.tryReceive().isFailure shouldBe true
                player.playWhenReadyFlow.value shouldBe true
            }
        }

        fun TestPlayer.endInBackground() {
            player.reportDuration(1.hours)
            player.confirm()
            player.seekTo(1.hours)
            player.end()
            player.checkAgain()
        }

        test("a file that ended in the background stays at its end") {
            withPlayer {
                endInBackground()
                // Longer than the timeout
                delay(22.seconds)
                player.opened.tryReceive().isFailure shouldBe true
                player.stateFlow.value shouldBe PlayerHandle.State.ENDED
            }
        }

        test("the picture of a file that ended in the background is checked when it is played again") {
            withPlayer {
                endInBackground()
                player.playOrReplay()
                player.start()
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to ZERO)
            }
        }

        test("a file that starts just after the timeout keeps playing") {
            withPlayer {
                val isChecked = CompletableDeferred<Unit>()
                onReachableCheck {
                    player.confirm()
                    isChecked.complete(Unit)
                }
                isChecked.await()
                delay(1.seconds)
                player.opened.tryReceive().isFailure shouldBe true
                player.stateFlow.value shouldNotBe PlayerHandle.State.ERROR
            }
        }

        test("another audio track continues at the same position") {
            withPlayer {
                player.tracksFlow.value.audio shouldBe AUDIO_TRACKS
                player.pause()
                player.seekTo(6.minutes)
                player.selectAudioTrack(1)
                requests.receive().run {
                    tracks shouldBe TrackChoice(audioTrack = 1)
                    failedMethod shouldBe null
                    replaces shouldBe "token-DIRECT"
                    startPosition shouldBe 6.minutes
                }
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 6.minutes)
                player.playWhenReadyFlow.value shouldBe false
                player.tracksFlow.value.audioTrack shouldBe 1

                // It isn't forgotten when another method is needed.
                player.failWith(isUnplayable = true)
                requests.receive().tracks shouldBe TrackChoice(audioTrack = 1)
            }
        }

        test("another audio track doesn't bring back the saved position") {
            withPlayer {
                player.seekTo(ZERO)
                player.selectAudioTrack(1)
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to ZERO)
            }
        }

        test("the next episode ends the finished one and starts at its own position") {
            withPlayer {
                player.seekTo(1.hours)
                player.pause()
                player.loadMediaLink(MediaLinkId("next"))
                ended.receive() shouldBe ("link" to 1.hours)
                requests.receive().replaces shouldBe null
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
                player.playWhenReadyFlow.value shouldBe true
            }
        }

        test("the server knows where a chosen start position is") {
            withPlayer {
                player.loadMediaLink(MediaLinkId("next"), startAt = 12.minutes)
                requests.receive().startPosition shouldBe 12.minutes
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 12.minutes)
            }
        }

        test("a group changes how fast it plays, but not the chosen speed") {
            withPlayer {
                player.setSpeed(1.5f)
                player.appliedSpeeds.receive() shouldBe 1.5f
                player.adjustSpeed(2f)
                player.appliedSpeeds.receive() shouldBe 3f
                player.speedFlow.value shouldBe 1.5f
                player.adjustSpeed(1f)
                player.appliedSpeeds.receive() shouldBe 1.5f
            }
        }

        test("a group only hears where the user goes to") {
            withPlayer {
                coroutineScope {
                    val seek = async(start = CoroutineStart.UNDISPATCHED) { player.userSeeks.first() }
                    player.seekTo(1.minutes)
                    player.seekExactlyTo(2.minutes)
                    player.seekByUser(3.minutes)
                    seek.await() shouldBe 3.minutes

                    // This player doesn't tell where it is after skipping.
                    val skip = async(start = CoroutineStart.UNDISPATCHED) { player.userSeeks.first() }
                    player.canSkipBackward.first { it }
                    player.skipBackward()
                    skip.await() shouldBe 170.seconds
                }
            }
        }

        test("a group waits for a player that loads or is interrupted") {
            withPlayer {
                player.isReady shouldBe false
                player.start()
                player.isReady shouldBe true
                player.interrupt()
                player.isReady shouldBe false
            }
        }

        test("the speed is kept for the next episode") {
            withPlayer {
                player.speedFlow.value shouldBe 1f
                player.setSpeed(1.5f)
                player.appliedSpeeds.receive() shouldBe 1.5f
                player.failWith(isUnplayable = true)
                player.opened.receive()
                player.speedFlow.value shouldBe 1.5f
                player.loadMediaLink(MediaLinkId("next"))
                player.opened.receive()
                player.speedFlow.value shouldBe 1.5f
            }
        }

        test("the markers belong to what is played") {
            withPlayer {
                player.markersFlow.value shouldBe MARKERS
                player.selectAudioTrack(1)
                player.opened.receive()
                player.markersFlow.value shouldBe MARKERS
                player.loadMediaLink(MediaLinkId("next"))
                player.opened.receive()
                player.markersFlow.value shouldBe emptyList()
            }
        }

        test("the end of a video isn't reported for the next one") {
            val answer = CompletableDeferred<Unit>()
            withPlayer(beforeAnswer = { if (it == "next") answer.await() }) {
                player.mediaLinkIdFlow.value shouldBe MediaLinkId("link")
                player.end()
                player.loadMediaLink(MediaLinkId("next"))
                player.mediaLinkIdFlow.first { it == MediaLinkId("next") }
                player.stateFlow.value shouldBe PlayerHandle.State.BUFFERING
                player.progressFlow.value shouldBe ZERO

                answer.complete(Unit)
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
            }
        }

        test("the pictures for seeking are loaded once for everything that is played") {
            val previewRequests = Channel<String>(Channel.UNLIMITED)
            withPlayer(previewRequests = previewRequests, previews = { createBif(it) }) {
                player.start()
                val previews = player.previewsFlow.filterNotNull().first()
                previews.frameAt(ZERO)?.decodeToString() shouldBe "link"
                player.selectAudioTrack(1)
                player.opened.receive()
                player.previewsFlow.value shouldBe previews
                player.loadMediaLink(MediaLinkId("next"))
                player.opened.receive()
                player.start()
                player.previewsFlow.first { it?.frameAt(ZERO)?.decodeToString() == "next" }
                previewRequests.receive() shouldBe "link"
                previewRequests.receive() shouldBe "next"
                previewRequests.tryReceive().isFailure shouldBe true
            }
        }

        test("the pictures for seeking wait until the video is ready or the user seeks") {
            listOf<FakePlayerHandle.() -> Unit>({ start() }, { seekByUser(10.minutes) }).forEach { begin ->
                val previewRequests = Channel<String>(Channel.UNLIMITED)
                withPlayer(previewRequests = previewRequests, previews = { createBif(it) }) {
                    delay(300.milliseconds)
                    previewRequests.tryReceive().isFailure shouldBe true
                    player.begin()
                    player.previewsFlow.filterNotNull().first()
                    previewRequests.receive() shouldBe "link"
                }
            }
        }

        test("late pictures of another video are not shown, and playback works without any") {
            val requests = Channel<String>(Channel.UNLIMITED)
            val canContinue = CompletableDeferred<Unit>()
            val previews: suspend (String) -> ByteArray? = { id ->
                if (id == "link") {
                    canContinue.await()
                    createBif(id)
                } else {
                    null
                }
            }
            withPlayer(previewRequests = requests, previews = previews) {
                player.start()
                requests.receive() shouldBe "link"
                player.loadMediaLink(MediaLinkId("next"))
                player.opened.receive()
                player.start()
                requests.receive() shouldBe "next"
                canContinue.complete(Unit)
                delay(500.milliseconds)
                player.previewsFlow.value shouldBe null
                player.errorMessageFlow.value shouldBe null
            }
        }

        test("another quality continues at the same position and is remembered") {
            withPlayer {
                player.qualitiesFlow.value shouldBe
                    PlayerHandle.Qualities(QUALITIES, selected = null, ORIGINAL_QUALITY, automatic = AutomaticQuality(isOn = false))
                player.selectAudioTrack(1)
                requests.receive()
                player.opened.receive()
                player.pause()
                player.seekTo(6.minutes)

                player.selectQuality(QUALITIES[1])
                requests.receive().run {
                    quality shouldBe QUALITIES[1]
                    tracks shouldBe TrackChoice(audioTrack = 1)
                    failedMethod shouldBe null
                    replaces shouldBe "token-DIRECT"
                }
                // The menu stays while the session loads.
                val automatic = AutomaticQuality(isOn = false, ceiling = QUALITIES[1])
                player.qualitiesFlow.value shouldBe PlayerHandle.Qualities(QUALITIES, QUALITIES[1], ORIGINAL_QUALITY, automatic = automatic)
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)
                player.qualitiesFlow.value.selected shouldBe QUALITIES[1]
                player.playWhenReadyFlow.value shouldBe false
                preferences.maxQuality shouldBe QUALITIES[1]

                player.selectQuality(null)
                requests.receive().quality shouldBe null
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 6.minutes)
                player.qualitiesFlow.value.selected shouldBe null
                preferences.maxQuality shouldBe null
            }
        }

        test("another network keeps the session, a retry and a choice use the quality for it") {
            withPlayer {
                preferences.maxQuality = QUALITIES[0]
                preferences.mobileQuality = MobileQuality(QUALITIES[1])
                isOnMobileData.value = true
                requests.tryReceive().isFailure shouldBe true

                player.retry()
                requests.receive().quality shouldBe QUALITIES[1]
                player.opened.receive()
                player.selectQuality(null)
                requests.receive().quality shouldBe null
                player.opened.receive()
                preferences.maxQuality shouldBe QUALITIES[0]
                preferences.mobileQuality shouldBe MobileQuality(null)

                isOnMobileData.value = false
                player.retry()
                requests.receive().quality shouldBe QUALITIES[0]
            }
        }

        test("the best allowed quality is chosen again without remembering the limit") {
            val limits = PlaybackLimits(maxBitrate = 8_000_000)
            withPlayer(limits = limits) {
                val automatic = AutomaticQuality(isOn = false, ceiling = QUALITIES[0])
                player.qualitiesFlow.value shouldBe
                    PlayerHandle.Qualities(QUALITIES, QUALITIES[0], ORIGINAL_QUALITY, limits, automatic)
                player.selectQuality(QUALITIES[1])
                requests.receive().run {
                    quality shouldBe QUALITIES[1]
                    // Otherwise it would count as a second stream.
                    replaces shouldBe "token-HLS_FULL"
                }
                player.opened.receive()
                player.selectQuality(QUALITIES[0])
                requests.receive().quality shouldBe null
                player.opened.receive()
                player.qualitiesFlow.value.selected shouldBe QUALITIES[0]
                preferences.maxQuality shouldBe null
            }
        }

        test("automatic quality keeps the maximum, shows what is played and ends with another choice") {
            withPlayer {
                player.selectQuality(QUALITIES[1])
                requests.receive().adaptsQuality shouldBe false
                player.opened.receive()
                player.seekTo(6.minutes)

                player.selectAutomaticQuality()
                requests.receive().run {
                    adaptsQuality shouldBe true
                    quality shouldBe QUALITIES[1]
                    failedMethod shouldBe null
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)
                preferences.run { isQualityAutomatic to maxQuality } shouldBe (true to QUALITIES[1])
                player.showPicture(1280, 536)
                player.qualitiesFlow.value.automatic shouldBe AutomaticQuality(isOn = true, ceiling = QUALITIES[1], height = 720)

                // Neither is started again.
                player.selectAutomaticQuality()
                player.selectQuality(QUALITIES[1])
                requests.receive().adaptsQuality shouldBe false
                player.opened.receive()
                preferences.run { isQualityAutomatic to maxQuality } shouldBe (false to QUALITIES[1])
                player.qualitiesFlow.value.automatic shouldBe AutomaticQuality(isOn = false, ceiling = QUALITIES[1])
            }
        }

        test("the selected quality isn't loaded again") {
            val unused = VideoQuality(2160, 40_000_000)
            withPlayer(maxQuality = unused) {
                // The file is within the stored quality, so it is played as it is.
                player.qualitiesFlow.value.selected shouldBe null
                player.selectQuality(null)
                player.selectAudioTrack(1)
                requests.receive().run {
                    tracks shouldBe TrackChoice(audioTrack = 1)
                    quality shouldBe unused
                }
                preferences.maxQuality shouldBe unused
            }
        }

        test("a lower quality can be chosen after an error") {
            withPlayer {
                player.failWith(isUnplayable = true)
                requests.receive()
                player.opened.receive()
                player.failWith(isUnplayable = true)
                player.awaitError()

                player.selectQuality(QUALITIES[1])
                requests.receive().run {
                    quality shouldBe QUALITIES[1]
                    failedMethod shouldBe PlaybackMethod.DIRECT
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to SAVED_POSITION)
                player.errorMessageFlow.value shouldBe null
            }
        }

        test("night mode continues at the same position and is remembered") {
            withPlayer {
                player.nightModeFlow.value shouldBe false
                player.pause()
                player.seekTo(6.minutes)
                player.setNightMode(false)
                player.setNightMode(true)
                requests.receive().run {
                    audioMode shouldBe AudioMode.NIGHT
                    failedMethod shouldBe null
                    replaces shouldBe "token-DIRECT"
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)
                player.nightModeFlow.value shouldBe true
                player.playWhenReadyFlow.value shouldBe false
                preferences.isNightModeOn shouldBe true

                player.loadMediaLink(MediaLinkId("other"))
                requests.receive().audioMode shouldBe AudioMode.NIGHT
                player.opened.receive()
                // The original was never tried, so it isn't blamed.
                player.failWith(isUnplayable = true)
                player.awaitError()
                player.setNightMode(false)
                requests.receive().run {
                    audioMode shouldBe null
                    failedMethod shouldBe null
                }
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
                preferences.isNightModeOn shouldBe false
            }
        }

        test("image subtitles are part of the picture of a new session") {
            withPlayer {
                player.pause()
                player.seekTo(6.minutes)
                player.selectSubtitleTrack("image")
                requests.receive().run {
                    tracks shouldBe TrackChoice(subtitleTrack = "image")
                    failedMethod shouldBe null
                    replaces shouldBe "token-DIRECT"
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)
                player.playWhenReadyFlow.value shouldBe false
                player.tracksFlow.value.subtitleTrack shouldBe "image"
                player.cuesFlow.value shouldBe emptyList()

                // They stay when something else is changed.
                player.selectAudioTrack(1)
                requests.receive().tracks shouldBe TrackChoice(1, "image")
                player.opened.receive()
                player.selectQuality(QUALITIES[1])
                requests.receive().tracks shouldBe TrackChoice(1, "image")
                player.opened.receive()
                player.selectQuality(null)
                requests.receive()
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)

                player.selectSubtitleTrack("text")
                requests.receive().tracks shouldBe TrackChoice(1, "text")
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 6.minutes)
                player.cuesFlow
                    .first { it.isNotEmpty() }
                    .single()
                    .text shouldBe "text"
                player.selectSubtitleTrack(null)
                player.cuesFlow.first { it.isEmpty() }
                requests.tryReceive().isFailure shouldBe true
            }
        }

        test("text subtitles on another device need another stream") {
            withPlayer {
                player.seekTo(6.minutes)
                // Nothing has to be shown yet.
                player.moveToOtherDevice()
                player.selectSubtitleTrack("text")
                requests.receive().run {
                    streamsSubtitles shouldBe true
                    tracks shouldBe TrackChoice(subtitleTrack = "text")
                    failedMethod shouldBe null
                    replaces shouldBe "token-DIRECT"
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)
                player.cuesFlow.first { it.isNotEmpty() }
                player.showSubtitles(true)
                player.cuesFlow.first { it.isEmpty() }
                player.showSubtitles(false)
                player.cuesFlow.first { it.isNotEmpty() }

                // It goes on like that, but the next stream doesn't need them.
                player.moveToOtherDevice(false)
                player.selectSubtitleTrack(null)
                player.selectAudioTrack(1)
                requests.receive().streamsSubtitles shouldBe false
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 6.minutes)

                player.selectSubtitleTrack("text")
                player.cuesFlow.first { it.isNotEmpty() }
                requests.tryReceive().isFailure shouldBe true
                player.moveToOtherDevice()
                requests.receive().streamsSubtitles shouldBe true
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)
                requests.tryReceive().isFailure shouldBe true
            }
        }

        test("subtitles that are added on another device need another stream") {
            withPlayer {
                player.moveToOtherDevice()
                player.selectSubtitleTrack("text")
                requests.receive().streamsSubtitles shouldBe true
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to SAVED_POSITION)
                player.addSubtitleTrack(SubtitleTrack("added", "subrip", url = "http://localhost/subtitles"), player.sessionToken)
                requests.receive().run {
                    streamsSubtitles shouldBe true
                    tracks?.subtitleTrack shouldBe "added"
                }
            }
        }

        test("an older server is only asked once for subtitles on another device") {
            withPlayer(streamsSubtitles = false) {
                player.selectSubtitleTrack("text")
                player.moveToOtherDevice()
                requests.receive().streamsSubtitles shouldBe true
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
                delay(300.milliseconds)
                requests.tryReceive().isFailure shouldBe true
                player.cuesFlow.first { it.isNotEmpty() }
            }
        }

        test("a download with text subtitles is streamed by the server for another device") {
            withPlayer(isDownloaded = true) {
                player.seekTo(6.minutes)
                player.selectSubtitleTrack("text")
                player.cuesFlow.first { it.isNotEmpty() }
                requests.tryReceive().isFailure shouldBe true
                player.moveToOtherDevice()
                requests.receive().run {
                    streamsSubtitles shouldBe true
                    tracks shouldBe TrackChoice(subtitleTrack = "text")
                    failedMethod shouldBe null
                }
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)

                // The download is tried first again, now with the subtitles from the start.
                player.retry()
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 6.minutes)
                requests.receive().streamsSubtitles shouldBe true
                player.opened.receive() shouldBe (PlaybackMethod.HLS_FULL to 6.minutes)
            }
        }

        test("a download goes on when the server can't stream its subtitles for another device") {
            withPlayer(isDownloaded = true) {
                val isChecked = CompletableDeferred<Unit>()
                onReachableCheck {
                    isChecked.complete(Unit)
                    false
                }
                player.selectSubtitleTrack("text")
                player.moveToOtherDevice()
                isChecked.await()
                delay(300.milliseconds)
                requests.tryReceive().isFailure shouldBe true
                player.opened.tryReceive().isFailure shouldBe true
                player.cuesFlow.first { it.isNotEmpty() }
            }
        }

        test("the timing of subtitles is remembered for the file") {
            withPlayer {
                player.delaySubtitles(300.milliseconds)
                player.tracksFlow.first { it.subtitleDelay == 300.milliseconds }
                preferences.subtitles.delays[MediaLinkId("link")] shouldBe 300.milliseconds
                player.audioDelayFlow.value shouldBe null

                player.loadMediaLink(MediaLinkId("other"))
                requests.receive()
                player.opened.receive()
                player.tracksFlow.value.subtitleDelay shouldBe ZERO
                player.loadMediaLink(MediaLinkId("link"))
                requests.receive()
                player.opened.receive()
                player.tracksFlow.value.subtitleDelay shouldBe 300.milliseconds
            }
        }

        test("image subtitles can be removed after an error") {
            withPlayer {
                player.selectSubtitleTrack("image")
                requests.receive()
                player.opened.receive()
                player.failWith(isUnplayable = true)
                player.awaitError()
                player.tracksFlow.first { it.subtitleStatus == SubtitleStatus.FAILED }

                player.selectSubtitleTrack(null)
                requests.receive().tracks shouldBe TrackChoice(subtitleTrack = TrackChoice.NO_SUBTITLES)
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
                player.errorMessageFlow.value shouldBe null
                player.tracksFlow.value.subtitleTrack shouldBe null
            }
        }

        test("there is nothing to choose from an older server") {
            withPlayer(qualities = emptyList()) {
                player.qualitiesFlow.value shouldBe PlayerHandle.Qualities()
            }
        }

        test("connection problems don't fall back") {
            withPlayer {
                player.failWith(isUnplayable = false)
                player.awaitError()
                requests.tryReceive().isFailure shouldBe true
            }
            withPlayer {
                onReachableCheck { false }
                player.failWith(isUnplayable = true)
                player.awaitError()
                requests.tryReceive().isFailure shouldBe true
            }
        }

        test("sound tries the same place again once, and later places too") {
            withPlayer(recovers = true) {
                player.start()
                player.seekTo(20.minutes)
                player.failWith(isUnplayable = false)
                requests.receive().failedMethod shouldBe null
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 20.minutes)
                player.playWhenReadyFlow.value shouldBe true
                player.errorMessageFlow.value shouldBe null

                player.seekTo(21.minutes)
                player.failWith(isUnplayable = false)
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 21.minutes)

                player.failWith(isUnplayable = false)
                player.awaitError()
                player.failure shouldBe PlaybackFailure.MEDIA
            }
        }

        test("what is loaded is played without a connection, a book tries again at once") {
            val drop = CompletableDeferred<Unit>()
            withPlayer(recovers = true, playsWithoutConnection = true, drop = drop) {
                player.start()
                player.seekTo(20.minutes)
                drop.complete(Unit)
                ended.receive()
                delay(300.milliseconds)
                player.stateFlow.value shouldBe PlayerHandle.State.READY
                player.buffer()
                player.errorMessageFlow.first { it != null } shouldBe WAITING_FOR_CONNECTION
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 20.minutes)
                player.errorMessageFlow.value shouldBe null
            }
            withPlayer(recovers = true, drop = CompletableDeferred(Unit)) {
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to SAVED_POSITION)
            }
        }

        test("a connection that is lost ends a video") {
            withPlayer(drop = CompletableDeferred(Unit)) {
                player.awaitError()
                player.failure shouldBe PlaybackFailure.CONNECTION
            }
        }

        test("paused sound isn't tried again") {
            withPlayer(recovers = true) {
                player.pause()
                player.failWith(isUnplayable = false)
                player.awaitError()
                requests.tryReceive().isFailure shouldBe true
            }
        }

        test("media that was lost by the system is opened again and stays paused") {
            withPlayer {
                player.start()
                player.pause()
                player.seekTo(20.minutes)
                player.replace()
                player.opened.receive() shouldBe (PlaybackMethod.DIRECT to 20.minutes)
                player.playWhenReadyFlow.value shouldBe false
            }
        }

        test("positions are only asked for while somebody sees them or something plays") {
            withPlayer {
                player.pause()
                player.isSeen.value = false
                player.awaitUpdate()
                withTimeoutOrNull(2.seconds) { player.awaitUpdate() } shouldBe null
                val update = async { player.awaitUpdate() }
                delay(100.milliseconds)
                update.isCompleted shouldBe false
                player.play()
                withTimeout(500.milliseconds) { update.await() }
                delay(100.milliseconds)
                withTimeoutOrNull(600.milliseconds) { player.awaitUpdate() } shouldBe null
                player.isSeen.value = true
                delay(100.milliseconds)
                withTimeout(700.milliseconds) { player.awaitUpdate() }
            }
        }
    })
