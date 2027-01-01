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
import anystream.client.SessionManager
import anystream.client.api.InMemoryDataStore
import anystream.client.json
import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.UserPublic
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadChecksRequest
import anystream.models.api.DownloadInfo
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.models.api.PlaybackProgress
import anystream.models.api.PlaybackProgressRequest
import anystream.models.api.Playlist
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private fun track(id: String) =
    MusicTrack(MetadataId("t-$id"), "Track $id", "Artist", MetadataId("album"), "Album", mediaLinkId = MediaLinkId(id))

private fun album(vararg tracks: String) =
    MusicAlbumResponse(MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist"), tracks.map(::track))

private fun playlist(vararg tracks: String) = MusicPlaylistResponse(Playlist(UserListId("list"), "List", tracks.size), tracks.map(::track))

private val book = AudiobookResponse(
    book = Audiobook(
        id = MetadataId("book"),
        title = "Book",
        authors = listOf("Author"),
        duration = 120.minutes,
        addedAt = Instant.fromEpochSeconds(0),
        progress = AudiobookProgress(10.minutes, Instant.fromEpochSeconds(1)),
    ),
    parts = listOf(AudiobookPart(MediaLinkId("one"), ZERO, 60.minutes), AudiobookPart(MediaLinkId("two"), 60.minutes, 60.minutes)),
)

class AudioDownloadsTest :
    FunSpec({
        val user = UserPublic(UserId("user"), "user", "User")

        class Fixture {
            val transfers = FakeTransfers()
            val files = MemoryFiles()
            val sessions = SessionManager(InMemoryDataStore()).apply {
                writeToken("token")
                writeUser(user)
            }
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            val received = CopyOnWriteArrayList<PlaybackProgress>()

            @Volatile
            var isOnline = true

            @Volatile
            var album: MusicAlbumResponse = album("a", "b")

            @Volatile
            var playlist: MusicPlaylistResponse = playlist("b", "c")

            @Volatile
            var book: AudiobookResponse = anystream.client.downloads.book

            @Volatile
            var lyrics: Lyrics? = null

            @Volatile
            var version = "1"

            /** Files that this device can't play. */
            val refused = ConcurrentHashMap.newKeySet<String>()
            val checks = ConcurrentHashMap<String, DownloadCheck>()

            private val engine = MockEngine { request ->
                if (!isOnline) throw IOException("offline")
                val body = request.body.toByteArray().decodeToString()
                val path = request.url.encodedPath
                val file = path.substringAfterLast('/')
                val answer = when {
                    path == "/api/music/albums/album" -> {
                        json.encodeToString(album)
                    }

                    path == "/api/music/playlists/list" -> {
                        json.encodeToString(playlist)
                    }

                    path == "/api/audiobooks/book" -> {
                        json.encodeToString(book)
                    }

                    path == "/api/stream/progress" -> {
                        received += json.decodeFromString<PlaybackProgressRequest>(body).entries
                        ""
                    }

                    path == "/api/downloads/check" -> {
                        val ids = json.decodeFromString<DownloadChecksRequest>(body).mediaLinkIds
                        json.encodeToString(ids.map { checks[it.value] ?: DownloadCheck(it, isAllowed = true, version) })
                    }

                    path.startsWith("/api/image/") -> {
                        "cover"
                    }

                    path.endsWith("/lyrics") -> {
                        lyrics?.let { json.encodeToString(it) }
                    }

                    file in refused -> {
                        null
                    }

                    else -> {
                        val source = PlaybackSource("$path/file", "audio/mpeg", PlaybackMethod.DIRECT)
                        json.encodeToString(DownloadInfo(version, 1_000_000, 60.minutes, source))
                    }
                }
                val status = if (answer == null) HttpStatusCode.UnprocessableEntity else HttpStatusCode.OK
                respond(answer.orEmpty(), status, headersOf("Content-Type", "application/json"))
            }
            val client = AnyStreamClient("https://test.local", HttpClient(engine), sessions, InMemoryDataStore())
            var downloads = open()

            fun open() = Downloads(client, files, transfers, scope)

            fun complete() =
                transfers.states.update { states -> states.orEmpty().mapValues { TransferState(DownloadStatus.Complete, 1f, 1_000_000) } }

            fun storedFiles() =
                transfers.states.value
                    .orEmpty()
                    .keys
                    .map { it.mediaLinkId.value }
                    .toSet()

            suspend fun awaitAudio(matches: (List<AudioDownloadItem>) -> Boolean) =
                eventually(5.seconds) {
                    downloads.audio.value
                        .shouldNotBeNull()
                        .also { matches(it) shouldBe true }
                }

            suspend fun play(
                file: String,
                position: Int,
            ) {
                val handle = downloads.playbackSession(scope, MediaLinkId(file), null).shouldNotBeNull()
                handle.initialPlaybackState.await()
                handle.updatePosition(position.minutes)
                handle.close()
            }
        }

        fun audioTest(
            name: String,
            block: suspend Fixture.() -> Unit,
        ) = test(name) {
            with(Fixture()) {
                try {
                    awaitAudio { it.isEmpty() }
                    block()
                } finally {
                    scope.cancel()
                    client.core.scope.cancel()
                }
            }
        }

        audioTest("an album and a playlist share their files until the last one is removed") {
            downloads.startAudio(album.toAudioDownload())
            awaitAudio { it.single().status == DownloadStatus.Running }.single().fileCount shouldBe 2
            complete()
            awaitAudio { it.single().run { status == DownloadStatus.Complete && size == 2_000_000L } }
            downloads.startAudio(playlist.toAudioDownload())
            awaitAudio { it.size == 2 }.first().run { key.kind to completeCount } shouldBe (AudioDownload.Kind.PLAYLIST to 1)
            transfers.started.map { it.mediaLinkId.value } shouldBe listOf("a", "b", "c")
            // The list of videos doesn't have them.
            downloads.items.value
                .shouldNotBeNull()
                .shouldBeEmpty()
            downloads.count.first() shouldBe 2

            downloads.removeAudio(album.toAudioDownload().key)
            storedFiles() shouldBe setOf("b", "c")
            downloads.removeAudio(playlist.toAudioDownload().key)
            storedFiles().shouldBeEmpty()
            awaitAudio { it.isEmpty() }
        }

        audioTest("lyrics and the cover are stored, and count for the size") {
            val cover = MetadataId("cover")
            lyrics = Lyrics(listOf(LyricsLine("One", 1.seconds)))
            album = album("a", "b").run { MusicAlbumResponse(album.copy(coverId = cover), tracks.map { it.copy(coverId = cover) }) }
            downloads.startAudio(album.toAudioDownload())
            complete()
            val size = 2_000_000L + 2 * json.encodeToString(lyrics).length + "cover".length
            awaitAudio { it.single().size == size }
            isOnline = false
            downloads.findLyrics(MediaLinkId("a")) shouldBe lyrics
            downloads.findLyrics(MediaLinkId("c")).shouldBeNull()
            downloads.findArtworkUrl("poster", cover) shouldBe "file:///user/.artwork/cover-poster"

            downloads.removeAudio(album.toAudioDownload().key)
            files.list("user/.artwork").shouldBeEmpty()
            downloads.findLyrics(MediaLinkId("a")).shouldBeNull()
        }

        audioTest("one file that doesn't work stops nothing, and is tried again") {
            refused += "a"
            shouldThrow<DownloadException> { downloads.startAudio(album.toAudioDownload()) }.stopsOthers shouldBe false
            complete()
            val failed = awaitAudio { it.single().status is DownloadStatus.Failed }.single()
            failed.playableTracks.map { it.mediaLinkId.value } shouldBe listOf("b")
            refused.clear()
            downloads.retryAudio(failed.key)
            complete()
            awaitAudio { it.single().status == DownloadStatus.Complete }

            transfers.free = 0
            shouldThrow<DownloadException> { downloads.startAudio(playlist.toAudioDownload()) }.stopsOthers shouldBe true
        }

        audioTest("an album is still played while the server sends its new files") {
            lyrics = Lyrics(listOf(LyricsLine("One", 1.seconds)))
            downloads.startAudio(album.toAudioDownload())
            complete()
            eventually(5.seconds) { downloads.findLyrics(MediaLinkId("a")) shouldBe lyrics }
            version = "2"
            downloads.sync() shouldBe true
            val outdated = awaitAudio { it.single().run { status == DownloadStatus.Complete && isOutdated } }.single()
            downloads.retryAudio(outdated.key)
            val item = awaitAudio { it.single().run { status == DownloadStatus.Running && completeCount == 0 } }.single()
            item.playableTracks.map { it.mediaLinkId.value } shouldBe listOf("a", "b")
            isOnline = false
            downloads.findLyrics(MediaLinkId("a")) shouldBe lyrics

            complete()
            eventually(5.seconds) {
                transfers.states.value!!
                    .keys
                    .map { it.version } shouldBe listOf("2", "2")
            }
            awaitAudio { it.single().run { status == DownloadStatus.Complete && !isOutdated } }
        }

        audioTest("a playlist follows the one of the server, unless a file is only missing for now") {
            downloads.startAudio(playlist.toAudioDownload())
            complete()
            playlist = playlist("d", "c")
            checks["b"] = DownloadCheck(MediaLinkId("b"), isAllowed = true)
            downloads.sync() shouldBe true
            storedFiles() shouldBe setOf("b", "c", "d")
            awaitAudio { items ->
                items
                    .single()
                    .download.tracks
                    .map { it.mediaLinkId.value } == listOf("d", "c", "b")
            }

            checks.clear()
            downloads.sync() shouldBe true
            storedFiles() shouldBe setOf("c", "d")
        }

        audioTest("a file that is no longer allowed leaves the playlist, a book is gone without it") {
            downloads.startAudio(playlist.toAudioDownload())
            downloads.startAudio(book.toAudioDownload())
            playlist = playlist("c")
            listOf("b", "two").forEach { checks[it] = DownloadCheck(MediaLinkId(it), isAllowed = false) }
            downloads.sync() shouldBe true
            storedFiles() shouldBe setOf("c")
            awaitAudio { items -> items.map { it.key.kind } == listOf(AudioDownload.Kind.PLAYLIST) }
        }

        audioTest("the position in a book is known offline and sent later") {
            downloads.startAudio(book.toAudioDownload())
            complete()
            awaitAudio { it.single().status == DownloadStatus.Complete }
            downloads
                .openBook(book.book.id)
                ?.book
                ?.progress
                ?.position shouldBe 10.minutes
            isOnline = false
            play("two", 5)
            awaitAudio {
                it
                    .single()
                    .download.book
                    ?.book
                    ?.progress
                    ?.position == 65.minutes
            }
            downloads
                .openBook(book.book.id)
                ?.book
                ?.progress
                ?.position shouldBe 65.minutes

            // Also after the app was closed.
            downloads = open()
            awaitAudio {
                it
                    .single()
                    .download.book
                    ?.book
                    ?.progress
                    ?.position == 65.minutes
            }

            isOnline = true
            book = book.copy(book = book.book.copy(progress = AudiobookProgress(70.minutes, Instant.fromEpochSeconds(2))))
            downloads
                .openBook(book.book.id)
                ?.book
                ?.progress
                ?.position shouldBe 70.minutes
            received.map { it.mediaLinkId.value to it.position }.distinct() shouldBe listOf("two" to 5.minutes)
            downloads.openBook(MetadataId("other")).shouldBeNull()
        }

        audioTest("music has no position") {
            downloads.startAudio(album.toAudioDownload())
            complete()
            play("a", 2)
            val handle = downloads.playbackSession(scope, MediaLinkId("a"), null).shouldNotBeNull()
            handle.initialPlaybackState.await().position shouldBe ZERO
            handle.close()
            downloads.sync() shouldBe true
            received.shouldBeEmpty()
        }

        test("a book is finished shortly before its end") {
            fun progressAt(
                file: String,
                minutes: Int,
            ) = book.progressAfter(
                PlaybackProgress(
                    mediaLinkId = MediaLinkId(file),
                    startedAt = Instant.fromEpochSeconds(0),
                    updatedAt = Instant.fromEpochSeconds(9),
                    position = minutes.minutes,
                    runtime = 60.minutes,
                    watched = ZERO,
                ),
            )
            progressAt("one", 60)?.isFinished shouldBe false
            progressAt("two", 58)?.run { position to isFinished } shouldBe (118.minutes to false)
            progressAt("two", 59)?.isFinished shouldBe true
            progressAt("other", 1).shouldBeNull()
        }
    })
