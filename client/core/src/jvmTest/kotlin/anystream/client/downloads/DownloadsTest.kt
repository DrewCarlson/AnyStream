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
package anystream.client.downloads

import anystream.client.AnyStreamClient
import anystream.client.PlayerTracks
import anystream.client.SessionManager
import anystream.client.api.InMemoryDataStore
import anystream.client.json
import anystream.models.AudioTrack
import anystream.models.ClientCapabilities
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.SubtitleCue
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.VideoQuality
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadChecksRequest
import anystream.models.api.DownloadConversion
import anystream.models.api.DownloadConversion.State
import anystream.models.api.DownloadExtras
import anystream.models.api.DownloadInfo
import anystream.models.api.DownloadInfoRequest
import anystream.models.api.DownloadTracksRequest
import anystream.models.api.NextDownloads
import anystream.models.api.PlaybackProgress
import anystream.models.api.PlaybackProgressRequest
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.io.writeIntLe
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val GIB = 1024L * 1024 * 1024

/** Pictures for seeking, with a single one that is only [text]. */
private fun createBif(text: String): ByteArray =
    Buffer()
        .apply {
            write(byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A))
            listOf(0, 1, 10_000).forEach(::writeIntLe)
            write(ByteArray(44))
            listOf(0, 80, -1, 80 + text.length).forEach(::writeIntLe)
            write(text.encodeToByteArray())
        }.readByteArray()

internal class MemoryFiles : DownloadFiles {
    val content = ConcurrentHashMap<String, String>()

    /** Not everything is text. */
    private val binary = ConcurrentHashMap<String, ByteArray>()

    override fun list(directory: String) =
        content.keys
            .filter { it.startsWith("$directory/") }
            .map { it.removePrefix("$directory/").substringBefore('/') }
            .distinct()

    override fun read(path: String) = content[path]

    override fun readBytes(path: String) = binary[path] ?: content[path]?.encodeToByteArray()

    override fun write(
        path: String,
        bytes: ByteArray,
    ) {
        binary[path] = bytes
        content[path] = bytes.decodeToString()
    }

    override fun urlOf(path: String) = "file:///$path"

    override fun delete(path: String) {
        listOf(content, binary).forEach { files -> files.keys.removeAll { it == path || it.startsWith("$path/") } }
    }
}

internal class FakeTransfers : DownloadTransfers {
    override val capabilities: suspend () -> ClientCapabilities = { ClientCapabilities() }
    override val states = MutableStateFlow<Map<DownloadKey, TransferState>?>(emptyMap())
    override val allowsMobileData = MutableStateFlow(false)
    val started = CopyOnWriteArrayList<DownloadKey>()
    var signedIn: UserId? = null
    var free = 100 * GIB
    var syncRequests = 0
    var isKeepingEpisodes = false
    var hasWifi = true

    override fun setAllowsMobileData(isAllowed: Boolean) {
        allowsMobileData.value = isAllowed
    }

    override fun start(key: DownloadKey) {
        started += key
        set(key, TransferState(DownloadStatus.Running))
    }

    fun set(
        key: DownloadKey,
        state: TransferState,
    ) = states.update { it.orEmpty() + (key to state) }

    override fun remove(key: DownloadKey) = states.update { it.orEmpty() - key }

    override fun freeSpace() = free

    override fun canLoadPictures() = hasWifi

    override fun setCurrentUser(userId: UserId?) {
        signedIn = userId
    }

    override fun requestSync() {
        syncRequests += 1
    }

    override fun setKeepsEpisodes(isKeeping: Boolean) {
        isKeepingEpisodes = isKeeping
    }

    override fun urlOf(key: DownloadKey) = "local:$key"
}

class DownloadsTest :
    FunSpec({
        val file = MediaLinkId("link")
        val title = DownloadTitle(MetadataId("movie"), "Movie")
        val adult = UserPublic(UserId("adult"), "adult", "Adult")
        val child = UserPublic(UserId("child"), "child", "Child")
        val english = SubtitleTrack("embedded:1", codec = "subrip", language = "eng", url = "/subtitles/1")
        val image = SubtitleTrack("embedded:2", codec = "hdmv_pgs_subtitle", isImage = true)

        val german = AudioTrack(0, "aac", language = "deu")
        val spoken = AudioTrack(1, "aac", language = "eng")

        val show = TvShow(MetadataId("show"), "Show", tmdbId = 1, overview = "", firstAirDate = null, createdAt = Clock.System.now())

        fun episode(number: Int) =
            DownloadTitle(MetadataId("e$number"), "Show", DownloadTitle.Episode(MetadataId("show"), 1, number, number, "Episode"))

        fun episodeFile(number: Int): NextDownloads.File {
            val episode = Episode(
                id = MetadataId("e$number"),
                showId = MetadataId("show"),
                seasonId = MetadataId("season"),
                name = "Episode $number",
                tmdbId = number,
                overview = "",
                airDate = null,
                number = number,
                seasonNumber = 1,
                tmdbRating = null,
            )
            return NextDownloads.File(MediaLinkId("e$number"), listOf(episode))
        }

        class Fixture {
            val transfers = FakeTransfers()
            val files = MemoryFiles()
            val sessions = SessionManager(InMemoryDataStore())
            val received = CopyOnWriteArrayList<PlaybackProgressRequest>()
            val receivedTracks = CopyOnWriteArrayList<Pair<String, DownloadTracksRequest>>()

            /** Then nothing is ever answered. */
            var hangs = false

            /** By path. */
            val audioTracks = ConcurrentHashMap<String, List<AudioTrack>>()

            /** Null for originals. */
            var conversion: DownloadConversion? = null
            val requests = CopyOnWriteArrayList<DownloadInfoRequest>()

            /** By their id. */
            val orders = ConcurrentHashMap<String, Int>()
            var orderCount = 0
            var next = NextDownloads(show, emptyList())

            var version = "1"
            var isOnline = true

            /** Of the answer to positions, null when they are received. */
            var progressStatus: HttpStatusCode? = null
            var subtitleStatus = HttpStatusCode.OK
            var checks: Map<MediaLinkId, DownloadCheck> = emptyMap()

            /** What the server has found since the download, null for older servers. */
            var extras: DownloadExtras? = null
            var pictureStatus = HttpStatusCode.OK

            /** The paths of everything that was loaded besides the information. */
            val loaded = CopyOnWriteArrayList<String>()
            val positions = ConcurrentHashMap<MediaLinkId, PlaybackState>()
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

            private val engine = MockEngine { request ->
                if (!isOnline) throw IOException("offline")
                if (hangs) awaitCancellation()
                val body = request.body.toByteArray().decodeToString()
                val jsonType = headersOf("Content-Type", "application/json")
                val user = sessions.fetchUser()?.id
                val path = request.url.encodedPath
                when {
                    path == "/api/stream/progress" && progressStatus != null -> {
                        respond("", checkNotNull(progressStatus))
                    }

                    path == "/api/stream/progress" -> {
                        val progress = json.decodeFromString<PlaybackProgressRequest>(body)
                        if (progress.userId == user) received += progress
                        respond("", if (progress.userId == user) HttpStatusCode.NoContent else HttpStatusCode.Conflict)
                    }

                    path == "/api/downloads/check" -> {
                        val ids = json.decodeFromString<DownloadChecksRequest>(body).mediaLinkIds
                        val answer = ids.map { checks[it] ?: DownloadCheck(it, isAllowed = true, version, positions[it], extras?.revision) }
                        respond(json.encodeToString(answer), headers = jsonType)
                    }

                    path.endsWith("/tracks") -> {
                        receivedTracks += path to json.decodeFromString<DownloadTracksRequest>(body)
                        respond("", HttpStatusCode.NoContent)
                    }

                    "/orders/" in path -> {
                        val order = path.substringAfterLast('/')
                        when {
                            !orders.containsKey(order) -> respond("", HttpStatusCode.NotFound)
                            request.method == HttpMethod.Delete -> respond("", HttpStatusCode.NoContent).also { orders -= order }
                            else -> respond(json.encodeToString(conversion), headers = jsonType)
                        }
                    }

                    path.startsWith("/api/downloads/shows/") -> {
                        respond(json.encodeToString(next), headers = jsonType)
                    }

                    path.startsWith("/api/image/") -> {
                        loaded += path
                        val picture = if ("/previews/" in path) createBif("picture") else "picture".encodeToByteArray()
                        val status = if (path.endsWith("/logo.jpg")) HttpStatusCode.NotFound else pictureStatus
                        respond(if (status == HttpStatusCode.OK) picture else ByteArray(0), status)
                    }

                    path.startsWith("/api/medialink/") -> {
                        respond("", HttpStatusCode.NotFound)
                    }

                    path.endsWith("/extras") -> {
                        val status = if (extras == null) HttpStatusCode.NotFound else HttpStatusCode.OK
                        respond(extras?.let { json.encodeToString(it) }.orEmpty(), status, jsonType)
                    }

                    path.startsWith("/subtitles") -> {
                        loaded += path
                        val cues = SubtitleCues(listOf(SubtitleCue(1.seconds, 2.seconds, "Hello")))
                        respond(if (subtitleStatus == HttpStatusCode.OK) json.encodeToString(cues) else "", subtitleStatus, jsonType)
                    }

                    else -> {
                        val source = PlaybackSource(
                            url = "$path/file",
                            mimeType = "video/mp4",
                            method = PlaybackMethod.DIRECT,
                            audioTrack = 0,
                            audioTracks = audioTracks[path] ?: listOf(german, spoken),
                            subtitleTracks = listOf(image, english),
                            subtitleTrack = english.id,
                        )
                        val wanted = json.decodeFromString<DownloadInfoRequest>(body)
                        check(wanted.userId == user)
                        requests += wanted
                        val info = if (conversion == null) {
                            DownloadInfo(version, GIB, 100.minutes, source)
                        } else {
                            val id = orders.getOrPut(wanted.order!!) { ++orderCount }
                            DownloadInfo("converted-$id", GIB, 100.minutes, source, convertedFrom = version, conversion = conversion)
                        }
                        respond(json.encodeToString(info), headers = jsonType)
                    }
                }
            }
            val client = AnyStreamClient("https://test.local", HttpClient(engine), sessions, InMemoryDataStore())
            lateinit var downloads: Downloads

            fun signIn(user: UserPublic) {
                sessions.writeToken("token-${user.id}")
                sessions.writeUser(user)
            }

            fun open() {
                downloads = Downloads(client, files, transfers, scope)
            }

            fun key(
                user: UserPublic = adult,
                version: String = "1",
            ) = DownloadKey(user.id, file, version)

            suspend fun download(user: UserPublic = adult) {
                downloads.start(file, title)
                transfers.set(key(user, version), TransferState(DownloadStatus.Complete, 1f, GIB))
            }

            /** The server gets version 2 of a file that is complete here, and the user saves it again. */
            suspend fun replace() {
                version = "2"
                downloads.sync()
                awaitItems { it!!.single().run { status == DownloadStatus.Complete && record.isOutdated } }
                downloads.retry(file)
            }

            /** Asks the server again until everything is stored. */
            suspend fun awaitExtras(revision: String? = null) =
                eventually(5.seconds) {
                    downloads.sync()
                    downloads.items.value!!.forEach { it.record.hasExtras(revision) shouldBe true }
                }

            suspend fun awaitItems(matches: (List<DownloadItem>?) -> Boolean) =
                eventually(5.seconds) {
                    matches(downloads.items.value) shouldBe
                        true
                }

            fun kept() =
                downloads.items.value!!
                    .map { it.mediaLinkId.value }
                    .sorted()

            /** Plays for a moment, as the time has to pass. */
            suspend fun play(vararg positions: Int) {
                val handle = downloads.playbackSession(scope, file, null).shouldNotBeNull()
                handle.initialPlaybackState.await()
                positions.forEach {
                    handle.updatePosition(it.minutes)
                    delay(30.milliseconds)
                }
                handle.close()
            }
        }

        fun downloadsTest(
            name: String,
            block: suspend Fixture.() -> Unit,
        ) = test(name) {
            with(Fixture()) {
                try {
                    signIn(adult)
                    open()
                    awaitItems { it != null }
                    block()
                } finally {
                    scope.cancel()
                    client.core.scope.cancel()
                }
            }
        }

        downloadsTest("a file is played with everything that belongs to it, without a connection") {
            downloads.playbackSession(scope, file, null).shouldBeNull()
            downloads.start(file, title)
            transfers.started shouldBe listOf(key())
            downloads.playbackSession(scope, file, null).shouldBeNull()
            transfers.set(key(), TransferState(DownloadStatus.Complete, 1f, GIB))
            eventually(5.seconds) { files.content.keys shouldContain "adult/link/subtitles-1.json" }
            files.content.values.none { "token" in it } shouldBe true
            isOnline = false

            val handle = downloads.playbackSession(scope, file, null).shouldNotBeNull()
            handle.initialPlaybackState.await().run { position to runtime } shouldBe (0.minutes to 100.minutes)
            val source = handle.source.await()
            source.url shouldBe "local:adult/link/1"
            // Nothing could draw the image.
            source.subtitleTracks.map { it.id } shouldBe listOf(english.id)
            source.subtitleTrack shouldBe english.id
            handle.origin
                .getSubtitles(source.subtitleTracks.single(), 0.minutes)
                .cues
                .single()
                .text shouldBe "Hello"
            handle.origin.isReachable(source) shouldBe false
            handle.origin.rememberTracks(file, "", TrackChoice(audioTrack = 2, subtitleTrack = TrackChoice.NO_SUBTITLES))
            handle.close()

            val next = downloads
                .playbackSession(scope, file, null)
                .shouldNotBeNull()
                .source
                .await()
            next.run { audioTrack to subtitleTrack } shouldBe (2 to null)
        }

        downloadsTest("what the server finds after the download is added to it") {
            download()
            awaitExtras()
            downloads.items.value!!
                .single()
                .record.info.source.markers
                .shouldBeEmpty()

            val intro = MediaMarker(MediaMarkerType.INTRO, 1.minutes, 2.minutes)
            val added = SubtitleTrack("downloaded:9", codec = "subrip", language = "fra", url = "/subtitles/9")
            // It is also the first one of the server now, but the files that are stored keep their names.
            extras = DownloadExtras("1", "new", listOf(intro), listOf(image, added, english), "/api/image/previews/link")
            awaitExtras("new")
            loaded.count { it == "/subtitles/1" } shouldBe 1
            isOnline = false

            val handle = downloads.playbackSession(scope, file, null).shouldNotBeNull()
            val source = handle.source.await()
            source.markers shouldBe listOf(intro)
            source.subtitleTracks.map { it.id } shouldBe listOf(english.id, added.id)
            handle.origin
                .getPreviews(source.previewsUrl.shouldNotBeNull())
                ?.frameAt(0.minutes)
                ?.decodeToString() shouldBe "picture"
            handle.close()
        }

        downloadsTest("a download of an earlier version of the app gets what it lacks, but not again") {
            download()
            awaitExtras()
            val record = downloads.items.value!!
                .single()
                .record
            files.delete("adult")
            files.write("adult/link/record.json", json.encodeToString(record.copy(extras = StoredExtras())))
            files.write("adult/link/subtitles-1.json", json.encodeToString(SubtitleCues(emptyList())))
            loaded.clear()
            open()
            awaitItems { it?.size == 1 }
            awaitExtras()
            loaded.sorted() shouldBe listOf("backdrop", "logo", "poster").map { "/api/image/movie/$it.jpg" }
            downloads.sync()
            loaded.size shouldBe 3
            // Also what was there before is counted.
            downloads.items.value!!
                .single()
                .record.extras.files.keys shouldBe setOf("subtitles-1.json")
        }

        downloadsTest("a download works without the pictures, which are tried again") {
            transfers.hasWifi = false
            pictureStatus = HttpStatusCode.InternalServerError
            download()
            awaitItems { it!!.single().run { status == DownloadStatus.Complete && record.extras.files.isNotEmpty() } }
            delay(100.milliseconds)
            loaded shouldBe listOf("/subtitles/1")

            transfers.hasWifi = true
            eventually(5.seconds) {
                downloads.sync()
                loaded.size shouldBeGreaterThan 1
            }
            downloads.findArtworkUrl("poster", title.mediaId).shouldBeNull()
            downloads.items.value!!
                .single()
                .status shouldBe DownloadStatus.Complete

            pictureStatus = HttpStatusCode.OK
            awaitExtras()
            downloads.findArtworkUrl("poster", title.mediaId) shouldBe "file:///adult/.artwork/movie-poster"
            downloads.findArtworkUrl("logo", title.mediaId).shouldBeNull()
        }

        downloadsTest("episodes share the pictures of their show until the last one is removed") {
            val second = MediaLinkId("second")
            downloads.start(file, episode(1))
            downloads.start(second, episode(2))
            awaitExtras()
            loaded.count { it == "/api/image/show/poster.jpg" } shouldBe 1
            downloads.items.value!!.forEach { item ->
                item.record.extras.artwork.keys.size shouldBe 3
                item.size shouldBe GIB +
                    item.record.extras.files.values
                        .sum() + 3 * "picture".length
            }

            downloads.remove(file)
            files.list("adult/.artwork").toSet() shouldBe setOf("show-poster", "show-backdrop", "e2-poster")
            files.list("adult/link").shouldBeEmpty()
            downloads.remove(second)
            files.list("adult/.artwork").shouldBeEmpty()
            files.list("adult/second").shouldBeEmpty()
        }

        downloadsTest("chosen audio stays for the title, also on the server") {
            val next = MediaLinkId("next")
            val film = MediaLinkId("film")
            audioTracks["/api/downloads/next"] = listOf(spoken.copy(index = 0), german.copy(index = 1), german.copy(index = 2))
            downloads.start(file, episode(1))
            downloads.start(next, episode(2))
            downloads.start(film, title)
            transfers.states.update { states -> states!!.mapValues { TransferState(DownloadStatus.Complete, 1f, GIB) } }

            suspend fun play(
                id: MediaLinkId,
                choice: TrackChoice? = null,
            ): Int? {
                val handle = downloads.playbackSession(scope, id, choice).shouldNotBeNull()
                return handle.source
                    .await()
                    .audioTrack
                    .also { handle.close() }
            }
            isOnline = false
            play(next) shouldBe 0
            // How the player starts again after a choice, without telling the origin.
            val tracks = PlayerTracks(client.stream, scope, client.playbackPreferences.subtitles.delays)
            val handle = downloads.playbackSession(scope, next, null).shouldNotBeNull()
            tracks.begin(next, "", handle.source.await(), handle.origin) { 0.minutes }
            tracks.chooseAudio(1) shouldBe true
            handle.close()
            play(next, tracks.choice) shouldBe 1
            play(next) shouldBe 1
            play(file) shouldBe german.index
            play(file, TrackChoice(audioTrack = spoken.index)) shouldBe spoken.index
            play(next) shouldBe 0
            play(film) shouldBe 0
            receivedTracks.shouldBeEmpty()

            isOnline = true
            downloads.sync() shouldBe true
            downloads.sync() shouldBe true
            receivedTracks.single().run { first to second.tracks.audioTrack } shouldBe ("/api/downloads/link/tracks" to spoken.index)
        }

        downloadsTest("a position reaches the server while the player is still open") {
            download()
            val handle = downloads.playbackSession(scope, file, null).shouldNotBeNull()
            handle.initialPlaybackState.await()
            handle.updatePosition(40.minutes)
            eventually(15.seconds) {
                received
                    .single()
                    .entries
                    .single()
                    .position shouldBe 40.minutes
            }
            // The user can end the app without closing the player.
            isOnline = false
            handle.updatePosition(41.minutes)
            eventually(15.seconds) { transfers.syncRequests shouldBe 1 }
            isOnline = true
            handle.close()
            eventually(5.seconds) {
                received
                    .last()
                    .entries
                    .single()
                    .position shouldBe 41.minutes
            }
            received
                .flatMap { it.entries }
                .map { it.startedAt }
                .distinct()
                .size shouldBe 1
        }

        downloadsTest("a position that was watched offline is sent once") {
            download()
            isOnline = false
            play(20, 21)
            awaitItems { it!!.single().position == 21.minutes }
            eventually(5.seconds) { transfers.syncRequests shouldBe 1 }
            downloads.sync() shouldBe false

            isOnline = true
            downloads.sync() shouldBe true
            downloads.sync() shouldBe true
            received
                .single()
                .entries
                .single()
                .run { mediaLinkId to position } shouldBe (file to 21.minutes)
        }

        downloadsTest("a position is sent later when the server isn't available for the moment") {
            download()
            progressStatus = HttpStatusCode.ServiceUnavailable
            play(20, 21)
            awaitItems { it!!.single().position == 21.minutes }
            eventually(5.seconds) { transfers.syncRequests shouldBe 1 }
            downloads.sync() shouldBe false

            // It wouldn't be accepted later either.
            progressStatus = HttpStatusCode.UnprocessableEntity
            downloads.sync() shouldBe true
            received.shouldBeEmpty()

            progressStatus = null
            downloads.sync() shouldBe true
            received
                .single()
                .entries
                .single()
                .position shouldBe 21.minutes
        }

        downloadsTest("the position of another device is used, unless this one has a newer one to send") {
            download()
            val now = Clock.System.now()
            positions[file] =
                PlaybackState(PlaybackStateId("state"), file, title.mediaId, adult.id, 60.minutes, 100.minutes, now, now)
            downloads.playbackSession(scope, file, null)!!.run {
                initialPlaybackState.await().run { position to updatedAt } shouldBe (60.minutes to now)
                close()
            }
            isOnline = false
            play(30)
            awaitItems { it!!.single().position == 30.minutes }
            isOnline = true
            positions.clear()
            downloads.sync()
            // It was removed on the server.
            awaitItems { it!!.single().position == null }
        }

        downloadsTest("users never see or send what belongs to others") {
            download()
            isOnline = false
            play(20)
            awaitItems { it!!.single().position == 20.minutes }

            signIn(child)
            isOnline = true
            awaitItems { it?.isEmpty() == true }
            transfers.signedIn shouldBe child.id
            downloads.playbackSession(scope, file, null).shouldBeNull()
            downloads.sync() shouldBe true
            received.shouldBeEmpty()

            download(child)
            awaitItems { it!!.single().position == null }
            transfers.states.value!!.keys shouldBe setOf(key(), key(child))
            downloads.removeAll()
            transfers.states.value!!.keys shouldBe setOf(key())

            signIn(adult)
            awaitItems { it?.size == 1 }
            eventually(5.seconds) { received.single().userId shouldBe adult.id }
            sessions.clear()
            awaitItems { it == null }
            downloads.playbackSession(scope, file, null).shouldBeNull()
        }

        downloadsTest("signing out only leaves what couldn't be sent") {
            download()
            play(20, 21)
            eventually(5.seconds) { received.size shouldBe 1 }
            downloads.sync() shouldBe true
            isOnline = false
            downloads.removeAll()
            files.content.filterValues { "link" in it }.keys shouldBe emptySet()
        }

        downloadsTest("signing out doesn't wait for a server that doesn't answer") {
            download()
            hangs = true
            val sync = scope.launch { downloads.sync() }
            // Fails once nobody is signed in anymore.
            val download = scope.async { downloads.start(MediaLinkId("other"), title) }
            delay(100.milliseconds)
            withTimeout(2.seconds) { downloads.removeAll() }
            files.content.keys.shouldBeEmpty()
            transfers.states.value!!
                .keys
                .shouldBeEmpty()
            awaitItems { it!!.isEmpty() }
            sessions.clear()
            sync.cancel()
            download.cancel()
        }

        downloadsTest("what is played while another user signs in is stored for the one who played it") {
            download()
            isOnline = false
            val handle = downloads.playbackSession(scope, file, null)!!
            handle.initialPlaybackState.await()
            handle.updatePosition(20.minutes)
            signIn(child)
            awaitItems { it?.isEmpty() == true }
            handle.close()
            eventually(5.seconds) { ("PT20M" in files.content["adult/progress.json"].orEmpty()) shouldBe true }
            files.content["child/progress.json"].orEmpty().contains("PT20M") shouldBe false
        }

        downloadsTest("a title that is no longer allowed is deleted, one that is gone stays") {
            download()
            checks = mapOf(file to DownloadCheck(file, isAllowed = true))
            downloads.sync()
            downloads.items.value!!
                .single()
                .status shouldBe DownloadStatus.Complete
            checks = mapOf(file to DownloadCheck(file, isAllowed = false))
            downloads.sync()
            awaitItems { it!!.isEmpty() }
            transfers.states.value!!
                .keys
                .shouldBeEmpty()
            files.list("adult/link").shouldBeEmpty()
        }

        downloadsTest("a file that was replaced can be downloaded again") {
            downloads.start(file, title)
            version = "2"
            downloads.sync()
            awaitItems { it!!.single().status == DownloadStatus.Failed(DownloadStatus.Failed.Reason.REPLACED) }
            transfers.set(key(), TransferState(DownloadStatus.Complete, 1f, GIB))
            awaitItems { it!!.single().run { status == DownloadStatus.Complete && record.isOutdated } }
            downloads.retry(file)
            transfers.states.value!!.keys shouldBe setOf(key(), key(version = "2"))
            awaitItems { it!!.single().run { status == DownloadStatus.Running && canPlay && !record.isOutdated } }

            // The old one stays until the new one is there and nobody plays it.
            downloads.sync()
            val handle = downloads.playbackSession(scope, file, null).shouldNotBeNull()
            handle.source.await().url shouldBe "local:adult/link/1"
            transfers.set(key(version = "2"), TransferState(DownloadStatus.Complete, 1f, GIB))
            awaitItems { it!!.single().status == DownloadStatus.Complete }
            delay(100.milliseconds)
            transfers.states.value!!.keys shouldBe setOf(key(), key(version = "2"))
            handle.close()
            eventually(5.seconds) { transfers.states.value!!.keys shouldBe setOf(key(version = "2")) }
            awaitItems { it!!.single().run { record.info.version == "2" && record.previous == null } }
            downloads
                .playbackSession(scope, file, null)
                .shouldNotBeNull()
                .source
                .await()
                .url shouldBe "local:adult/link/2"
        }

        downloadsTest("a new version is complete with its subtitles, and those of the old one stay as long as it does") {
            download()
            awaitExtras()
            replace()
            awaitExtras()
            files.list("adult/link").toSet() shouldBe setOf("record.json", "subtitles-1.json", "2")
            isOnline = false

            suspend fun playSubtitles(): String? {
                val handle = downloads.playbackSession(scope, file, null).shouldNotBeNull()
                val track = handle.source
                    .await()
                    .subtitleTracks
                    .single()
                handle.origin
                    .getSubtitles(track, 0.minutes)
                    .cues.size shouldBe 1
                handle.close()
                return track.url
            }
            playSubtitles() shouldBe "adult/link/subtitles-1.json"
            transfers.set(key(version = "2"), TransferState(DownloadStatus.Complete, 1f, GIB))
            eventually(5.seconds) { files.list("adult/link").toSet() shouldBe setOf("record.json", "2") }
            playSubtitles() shouldBe "adult/link/2/subtitles-1.json"
            downloads.findArtworkUrl("poster", title.mediaId).shouldNotBeNull()
        }

        downloadsTest("a file that the server can't replace is still played, also after a restart") {
            download()
            conversion = DownloadConversion(State.FAILED, problem = "Broken")
            replace()
            awaitItems {
                it!!.single().run { status == DownloadStatus.Failed(DownloadStatus.Failed.Reason.CONVERSION) && canPlay }
            }
            awaitExtras()
            open()
            awaitItems { it?.singleOrNull()?.canPlay == true }
            downloads.sync()
            val handle = downloads.playbackSession(scope, file, null).shouldNotBeNull()
            handle.source.await().url shouldBe "local:adult/link/1"
            handle.close()

            downloads.remove(file)
            awaitItems { it!!.isEmpty() }
            transfers.states.value!!
                .keys
                .shouldBeEmpty()
            files.list("adult/link").shouldBeEmpty()
        }

        downloadsTest("a file that was complete during a restart takes the place of the old one") {
            download()
            replace()
            awaitExtras()
            transfers.states.value = null
            open()
            awaitItems { it == null }
            transfers.states.value = listOf("1", "2").associate { key(version = it) to TransferState(DownloadStatus.Complete, 1f, GIB) }
            eventually(5.seconds) { transfers.states.value!!.keys shouldBe setOf(key(version = "2")) }
            awaitItems { it!!.single().run { status == DownloadStatus.Complete && record.previous == null } }
        }

        downloadsTest("the old file is only deleted first when there isn't space for both") {
            download()
            replace()
            transfers.states.value!!.keys shouldBe setOf(key(), key(version = "2"))
            // Some systems don't tell how much of it was received.
            transfers.set(key(version = "2"), TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER)))
            transfers.free = GIB * 3 / 5
            downloads.retry(file)
            transfers.states.value!!.keys shouldBe setOf(key(), key(version = "2"))

            transfers.set(key(version = "2"), TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.SPACE)))
            downloads.retry(file)
            transfers.states.value!!.keys shouldBe setOf(key(version = "2"))
            awaitItems { it!!.single().run { status == DownloadStatus.Running && !canPlay } }

            transfers.set(key(version = "2"), TransferState(DownloadStatus.Complete, 1f, GIB))
            version = "3"
            downloads.sync()
            downloads.retry(file)
            transfers.states.value!!.keys shouldBe setOf(key(version = "3"))
        }

        downloadsTest("a conversion that is ordered again by itself never costs the file that can be played") {
            download()
            conversion = DownloadConversion(State.QUEUED)
            replace()
            awaitItems { it!!.single().run { status == DownloadStatus.Preparing(isRunning = false) && canPlay } }
            transfers.free = GIB * 3 / 5
            orders.clear()
            conversion = DownloadConversion(State.READY)
            downloads.sync()
            eventually(5.seconds) { transfers.started.last() shouldBe key(version = "converted-2") }
            transfers.states.value!!.keys shouldBe setOf(key(), key(version = "converted-2"))
            awaitItems { it!!.single().canPlay }
        }

        downloadsTest("the old file is used again when the server has it again") {
            download()
            awaitExtras()
            replace()
            version = "1"
            downloads.sync()
            awaitItems { it!!.single().run { status == DownloadStatus.Failed(DownloadStatus.Failed.Reason.REPLACED) && canPlay } }
            downloads.retry(file)
            transfers.states.value!!.keys shouldBe setOf(key())
            awaitItems { it!!.single().run { status == DownloadStatus.Complete && record.previous == null && !record.isOutdated } }
            transfers.started shouldBe listOf(key(), key(version = "2"))
            files.list("adult/link").toSet() shouldBe setOf("record.json", "subtitles-1.json")
        }

        downloadsTest("both versions are deleted when the title is no longer allowed") {
            download()
            replace()
            checks = mapOf(file to DownloadCheck(file, isAllowed = false))
            downloads.sync()
            awaitItems { it!!.isEmpty() }
            transfers.states.value!!
                .keys
                .shouldBeEmpty()
        }

        downloadsTest("signing out deletes both versions") {
            download()
            replace()
            awaitExtras()
            downloads.removeAll()
            files.content.keys.shouldBeEmpty()
            transfers.states.value!!
                .keys
                .shouldBeEmpty()
        }

        downloadsTest("what failed is tried again with the next connection, unless it can't help") {
            downloads.start(file, title)
            transfers.set(key(), TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.SPACE)))
            downloads.sync()
            transfers.started.size shouldBe 1
            transfers.set(key(), TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER)))
            downloads.sync()
            transfers.started.size shouldBe 2
            // The app ended before it was started.
            transfers.remove(key())
            awaitItems { it!!.single().status == DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER) }
            transfers.set(key(version = "0"), TransferState(DownloadStatus.Running))
            downloads.sync()
            (key(version = "0") in transfers.states.value!!) shouldBe false
        }

        downloadsTest("downloads only start when there is space for all of them") {
            transfers.free = GIB
            shouldThrow<DownloadException> { downloads.start(file, title) }
            downloads.items.value!!.shouldBeEmpty()
            transfers.free = 2 * GIB
            downloads.start(file, title)
            shouldThrow<DownloadException> { downloads.start(MediaLinkId("other"), title) }
            // Starting it again needs nothing more.
            downloads.start(file, title)
            isOnline = false
            shouldThrow<DownloadException> { downloads.start(file, title) }
        }

        downloadsTest("a download that won't continue needs no space") {
            transfers.free = 2 * GIB
            downloads.start(file, title)
            transfers.set(key(), TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER)))
            // It is tried again with the next connection.
            shouldThrow<DownloadException> { downloads.start(MediaLinkId("other"), title) }
            transfers.set(key(), TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.MISSING)))
            downloads.start(MediaLinkId("other"), title)
        }

        downloadsTest("pictures are loaded once the file is there, also when the server was still reading the subtitles") {
            transfers.hasWifi = false
            subtitleStatus = HttpStatusCode.Accepted
            downloads.start(file, title)
            eventually(5.seconds) { loaded shouldBe listOf("/subtitles/1") }
            transfers.hasWifi = true
            transfers.set(key(), TransferState(DownloadStatus.Complete, 1f, GIB))
            awaitItems { it!!.single().status == DownloadStatus.Complete }
            delay(100.milliseconds)
            subtitleStatus = HttpStatusCode.OK
            eventually(15.seconds) {
                val item = downloads.items.value!!.single()
                item.record.hasExtras(revision = null) shouldBe true
            }
            downloads.findArtworkUrl("poster", title.mediaId).shouldNotBeNull()
        }

        downloadsTest("downloads and positions are still there after a restart") {
            download()
            subtitleStatus = HttpStatusCode.Accepted
            isOnline = false
            play(20)
            awaitItems { it!!.single().position == 20.minutes }
            files.content["adult/other/record.json"] = "{broken"
            open()
            awaitItems { it?.singleOrNull()?.position == 20.minutes }
        }

        downloadsTest("a file that the server converts is downloaded once it is ready, and released afterwards") {
            conversion = DownloadConversion(State.RUNNING, progress = 0.5f)
            downloads.setQuality(VideoQuality(480, 1_500_000))
            downloads.start(file, title)
            requests.single().quality shouldBe VideoQuality(480, 1_500_000)
            awaitItems { it!!.single().run { status == DownloadStatus.Preparing(isRunning = true) && progress == 0.5f } }
            transfers.started.shouldBeEmpty()

            conversion = DownloadConversion(State.READY, size = GIB / 2)
            eventually(10.seconds) { transfers.started shouldBe listOf(key(version = "converted-1")) }
            awaitItems {
                it!!
                    .single()
                    .record.info.size == GIB / 2
            }
            transfers.set(key(version = "converted-1"), TransferState(DownloadStatus.Complete, 1f, GIB / 2))
            eventually(10.seconds) { orders.size shouldBe 0 }
            awaitItems { it!!.single().run { status == DownloadStatus.Complete && record.order == null } }

            // It is only outdated when the original was replaced.
            downloads.sync() shouldBe true
            downloads.items.value!!
                .single()
                .record.isOutdated shouldBe false
            version = "2"
            downloads.sync()
            awaitItems { it!!.single().record.isOutdated }
        }

        downloadsTest("a converted file that the server has forgotten is ordered again") {
            conversion = DownloadConversion(State.QUEUED)
            downloads.start(file, title)
            awaitItems { it!!.single().status == DownloadStatus.Preparing(isRunning = false) }
            orders.clear()
            conversion = DownloadConversion(State.READY)
            downloads.sync()
            eventually(5.seconds) { transfers.started shouldBe listOf(key(version = "converted-2")) }

            orders.clear()
            transfers.set(key(version = "converted-2"), TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.REPLACED)))
            eventually(10.seconds) { transfers.started.last() shouldBe key(version = "converted-3") }
            transfers.states.value!!.keys shouldBe setOf(key(version = "converted-3"))
        }

        downloadsTest("a failed conversion can be tried again, and a removed one is cancelled") {
            conversion = DownloadConversion(State.FAILED, problem = "Broken")
            downloads.start(file, title)
            awaitItems { it!!.single().status == DownloadStatus.Failed(DownloadStatus.Failed.Reason.CONVERSION) }
            orders.clear()
            conversion = DownloadConversion(State.QUEUED)
            downloads.retry(file)
            awaitItems { it!!.single().status == DownloadStatus.Preparing(isRunning = false) }
            downloads.remove(file)
            awaitItems { it!!.isEmpty() }
            eventually(5.seconds) { orders.size shouldBe 0 }
        }

        downloadsTest("the next episodes of a show replace those that were watched") {
            downloads.start(MediaLinkId("own"), episode(9))
            next = next.copy(files = listOf(episodeFile(1), episodeFile(2)))
            downloads.keepEpisodes(MetadataId("show"), "Show", 2)
            transfers.isKeepingEpisodes shouldBe true
            eventually(5.seconds) { kept() shouldBe listOf("e1", "e2", "own") }

            // A disk of the server is disconnected.
            next = next.copy(files = emptyList())
            downloads.sync()
            eventually(5.seconds) { kept() shouldBe listOf("e1", "e2", "own") }

            next = next.copy(files = listOf(episodeFile(2), episodeFile(3)), watched = setOf(MediaLinkId("e1"), MediaLinkId("own")))
            downloads.sync()
            eventually(5.seconds) { kept() shouldBe listOf("e2", "e3", "own") }

            // The user doesn't get back what they removed.
            downloads.remove(MediaLinkId("e3"))
            downloads.sync()
            eventually(5.seconds) { kept() shouldBe listOf("e2", "own") }

            downloads.keepEpisodes(MetadataId("show"), "Show", 0)
            transfers.isKeepingEpisodes shouldBe false
            next = next.copy(watched = setOf(MediaLinkId("e2")))
            downloads.sync()
            eventually(5.seconds) { kept() shouldBe listOf("e2", "own") }
        }

        downloadsTest("another number of episodes doesn't bring back what the user removed") {
            val showId = MetadataId("show")
            next = next.copy(files = listOf(episodeFile(1), episodeFile(2)))
            downloads.keepEpisodes(showId, "Show", 2)
            eventually(5.seconds) { kept() shouldBe listOf("e1", "e2") }
            downloads.remove(MediaLinkId("e2"))
            next = next.copy(files = listOf(episodeFile(1), episodeFile(2), episodeFile(3)))
            downloads.keepEpisodes(showId, "Show", 3)
            eventually(5.seconds) { kept() shouldBe listOf("e1", "e3") }

            // Turning it on again starts anew.
            downloads.keepEpisodes(showId, "Show", 0)
            downloads.keepEpisodes(showId, "Show", 3)
            eventually(5.seconds) { kept() shouldBe listOf("e1", "e2", "e3") }
        }

        downloadsTest("a watched episode stays while another session still plays it") {
            val first = MediaLinkId("e1")
            next = next.copy(files = listOf(episodeFile(1), episodeFile(2)))
            downloads.keepEpisodes(MetadataId("show"), "Show", 2)
            eventually(5.seconds) { kept() shouldBe listOf("e1", "e2") }
            transfers.set(DownloadKey(adult.id, first, "1"), TransferState(DownloadStatus.Complete, 1f, GIB))

            val handles = List(2) { downloads.playbackSession(scope, first, null).shouldNotBeNull() }
            handles.forEach { it.source.await() }
            next = next.copy(files = listOf(episodeFile(2), episodeFile(3)), watched = setOf(first))
            handles[0].close()
            eventually(5.seconds) { kept() shouldBe listOf("e1", "e2", "e3") }

            handles[1].close()
            eventually(5.seconds) { kept() shouldBe listOf("e2", "e3") }
        }

        test("the episodes of a show are together and in order, below what was downloaded later") {
            val source = PlaybackSource("/file", "video/mp4", PlaybackMethod.DIRECT)
            val now = Clock.System.now()

            fun record(
                title: DownloadTitle,
                minute: Int,
            ) = DownloadRecord(MediaLinkId(title.mediaId.value), title, DownloadInfo("1", GIB, 100.minutes, source), now + minute.minutes)

            listOf(record(episode(3), 1), record(episode(1), 2), record(title, 4), record(episode(2), 3))
                .inListOrder()
                .map { it.mediaLinkId.value } shouldBe listOf("movie", "e1", "e2", "e3")
        }
    })
