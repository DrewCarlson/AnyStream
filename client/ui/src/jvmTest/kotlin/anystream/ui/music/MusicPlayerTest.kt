/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.ui.music

import anystream.client.AnyStreamClient
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.api.PlaybackFailure
import anystream.client.downloads.AudioDownload
import anystream.client.downloads.AudioDownloadItem
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadRecord
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadTitle
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.TrackLoudness
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookChapter
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import anystream.models.api.DownloadInfo
import anystream.models.api.MusicTrack
import anystream.presentation.music.RepeatMode
import anystream.presentation.player.SleepTime
import anystream.ui.video.PlayerHandle
import anystream.ui.video.StubPlayerHandle
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.ContentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private fun track(id: String) =
    MusicTrack(
        id = MetadataId(id),
        title = id,
        artist = "Artist",
        albumId = MetadataId("album"),
        album = "Album",
        mediaLinkId = MediaLinkId(id),
    )

private val tracks = listOf("a", "b", "c").map(::track)

private val book = AudiobookResponse(
    book = Audiobook(MetadataId("book"), "Book", duration = 120.minutes, addedAt = Instant.fromEpochSeconds(0)),
    parts = listOf(
        AudiobookPart(MediaLinkId("one"), ZERO, 60.minutes),
        AudiobookPart(MediaLinkId("two"), 60.minutes, 60.minutes),
    ),
    chapters = listOf(
        AudiobookChapter("First", ZERO, 30.minutes),
        AudiobookChapter("Second", 30.minutes, 30.minutes),
        AudiobookChapter("Third", 60.minutes, 60.minutes),
    ),
    speed = 1.5f,
)

internal object NoStorage : SessionDataStore {
    override fun read(key: String): String? = null

    override fun write(
        key: String,
        value: String,
    ) = Unit

    override fun remove(key: String) = Unit
}

private class MemoryStorage : SessionDataStore {
    /** A device that knows that there is no PIN. */
    private val values = mutableMapOf("KNOWN_HOUSEHOLD" to """{"userId":"a"}""")

    override fun read(key: String): String? = values[key]

    override fun write(
        key: String,
        value: String,
    ) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }
}

private class Fixture(
    data: SessionDataStore = NoStorage,
    val session: SessionManager = SessionManager(data),
    dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    serverUrl: String = "http://localhost",
    loadedState: PlayerHandle.State = PlayerHandle.State.READY,
) {
    val handles = mutableListOf<StubPlayerHandle>()
    val handle get() = handles.last()
    val player = MusicPlayer(
        client = AnyStreamClient(
            serverUrl = serverUrl,
            httpClient = HttpClient { install(WebSockets) },
            sessionManager = session,
            dataStore = data,
        ),
        dispatcher = dispatcher,
        createPlayer = { StubPlayerHandle().also { it.loadedState = loadedState }.also(handles::add) },
    )
    val state get() = player.state.value

    fun fail(failure: PlaybackFailure = PlaybackFailure.MEDIA) {
        handle.failure = failure
        handle.errorMessageFlow.value = "Broken"
        handle.stateFlow.value = PlayerHandle.State.ERROR
    }

    fun end() {
        handle.stateFlow.value = PlayerHandle.State.ENDED
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MusicPlayerTest :
    FunSpec({
        test("tracks follow each other until the end, where playing starts over") {
            Fixture().run {
                player.play(tracks, startIndex = 1)
                handle.nowPlaying?.title shouldBe "b"
                handle.nowPlaying?.onNext shouldNotBe null
                end()
                handle.calls shouldContainExactly listOf("load b", "load c")
                handle.nowPlaying?.onNext shouldBe null
                state?.isPlaying shouldBe true
                end()
                handle.calls.size shouldBe 2
                state?.isPlaying shouldBe false
                player.togglePlaying()
                state?.queue?.current?.title shouldBe "a"
                handles.size shouldBe 1
            }
        }

        test("a download plays the tracks that are on the device") {
            Fixture().run {
                val source = PlaybackSource("/file", "audio/mpeg", PlaybackMethod.DIRECT)
                val files = tracks.drop(1).map { track ->
                    val record = DownloadRecord(
                        mediaLinkId = track.mediaLinkId,
                        title = DownloadTitle(track.id, track.title),
                        info = DownloadInfo("1", 1_000, 3.minutes, source),
                        createdAt = Instant.fromEpochSeconds(0),
                    )
                    DownloadItem(record, DownloadStatus.Complete, progress = 1f, position = null)
                }
                val download = AudioDownload(AudioDownload.Key(AudioDownload.Kind.ALBUM, "album"), "Album", tracks = tracks)
                player.playDownload(AudioDownloadItem(download, DownloadStatus.Running, progress = .6f, files))
                state?.queue?.playOrder?.map { it.title } shouldBe listOf("b", "c")
            }
        }

        test("a repeated track plays again without loading it") {
            Fixture().run {
                player.play(tracks)
                player.setRepeat(RepeatMode.ONE)
                repeat(2) {
                    end()
                    handle.seeks.last() shouldBe ZERO
                    handle.stateFlow.value = PlayerHandle.State.READY
                }
                handle.seeks.size shouldBe 2
                handle.calls shouldContainExactly listOf("load a")
                // Chosen for the player and not only for these tracks.
                player.play(tracks, startIndex = 2)
                state?.queue?.repeat shouldBe RepeatMode.ONE
            }
        }

        test("the player can go on with the next track by itself") {
            Fixture().run {
                player.play(tracks)
                handle.next?.mediaLinkId shouldBe MediaLinkId("b")
                handle.mediaLinkIdFlow.value = MediaLinkId("b")
                state?.queue?.current?.title shouldBe "b"
                handle.nowPlaying?.title shouldBe "b"
                handle.next?.mediaLinkId shouldBe MediaLinkId("c")
                handle.calls shouldContainExactly listOf("load a")

                // It starts again without loading it.
                player.setRepeat(RepeatMode.ONE)
                handle.next shouldBe null
                player.setRepeat(RepeatMode.ALL)
                player.next()
                handle.next?.mediaLinkId shouldBe MediaLinkId("a")
                player.setRepeat(RepeatMode.OFF)
                handle.next shouldBe null
            }
        }

        test("a track that is still to come can be played at once") {
            Fixture().run {
                player.play(tracks)
                player.jumpTo(2)
                state?.queue?.current?.title shouldBe "c"
                state?.queue?.upcoming shouldBe emptyList()
                player.previous()
                state?.queue?.current?.title shouldBe "b"
            }
        }

        test("loud tracks are played quieter") {
            Fixture().run {
                player.play(listOf(tracks[0].copy(loudness = TrackLoudness(trackGain = -6.0)), tracks[1]))
                handle.loudness shouldBe (0.501f plusOrMinus 0.001f)
                handle.next?.loudness shouldBe 1f
                player.next()
                handle.loudness shouldBe 1f
            }
        }

        test("going back starts the track again, or the one before at its start") {
            Fixture().run {
                player.play(tracks, startIndex = 1)
                handle.seekTo(1.minutes)
                handle.nowPlaying?.onPrevious?.invoke()
                state?.queue?.current?.title shouldBe "b"
                handle.seeks shouldContainExactly listOf(ZERO)
                handle.seekTo(1.seconds)
                player.previous()
                state?.queue?.current?.title shouldBe "a"
            }
        }

        test("another player gets the sound, and the music continues where it was") {
            Fixture().run {
                player.play(tracks)
                handle.seekTo(2.minutes)
                player.release()
                state?.isPlaying shouldBe false
                state?.queue?.current?.title shouldBe "a"
                player.progress.value.position shouldBe 2.minutes
                player.togglePlaying()
                handles.size shouldBe 2
                handle.progressFlow.value shouldBe 2.minutes
                state?.isPlaying shouldBe true
            }
        }

        test("the music ends with the session of its user") {
            Fixture().run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
                session.writeUser(UserPublic(UserId("a"), "a", "New name"))
                state?.queue?.current?.title shouldBe "a"
                session.writeUser(UserPublic(UserId("b"), "b", "Other"))
                state shouldBe null
                player.play(tracks)
                session.clear()
                state shouldBe null
            }
        }

        test("a book continues in its file, and skipping leads into the others") {
            Fixture().run {
                player.playBook(book, 70.minutes)
                handle.calls shouldContainExactly listOf("load two")
                handle.progressFlow.value shouldBe 10.minutes
                handle.speedFlow.value shouldBe 1.5f
                player.progress.value.run { position to duration } shouldBe (70.minutes to 120.minutes)

                handle.nowPlaying?.onNext?.invoke()
                handle.seeks shouldContainExactly listOf(10.minutes + 30.seconds)
                player.skip(-11.minutes)
                handle.calls.last() shouldBe "load one"
                player.progress.value.position shouldBe 59.minutes + 30.seconds
                // The sleep timer can stop it at the end of the file.
                handle.next shouldBe null

                end()
                handle.calls.last() shouldBe "load two"
                player.progress.value.position shouldBe 60.minutes
                player.previousChapter()
                player.progress.value.position shouldBe 30.minutes
                player.nextChapter()
                player.progress.value.position shouldBe 60.minutes
                end()
                state?.isPlaying shouldBe false
                handles.size shouldBe 1
            }
        }

        test("a paused book stays paused when the user skips into another file") {
            Fixture().run {
                player.playBook(book, 50.minutes)
                player.togglePlaying()
                player.seekTo(70.minutes)
                state?.isPlaying shouldBe false
                state?.queue?.current?.mediaLinkId shouldBe MediaLinkId("two")
                player.progress.value.position shouldBe 70.minutes
                handles.flatMap { it.calls } shouldContainExactly listOf("load one")

                player.togglePlaying()
                handle.calls shouldContainExactly listOf("load two")
                handle.progressFlow.value shouldBe 10.minutes
                state?.isPlaying shouldBe true
            }
        }

        test("music after a book plays at the usual speed in another player") {
            Fixture().run {
                player.playBook(book)
                player.setSpeed(2f)
                state?.book?.speed shouldBe 2f
                handle.speedFlow.value shouldBe 2f
                // Loaded before the speed was changed.
                player.playBook(book, 5.minutes)
                handle.speedFlow.value shouldBe 2f
                player.play(tracks)
                handles.size shouldBe 2
                handle.speedFlow.value shouldBe 1f
                state?.book shouldBe null
                handle.nowPlaying?.title shouldBe "a"
            }
        }

        test("a book pauses at the end of the chapter") {
            Fixture().run {
                player.playBook(book, 10.minutes)
                player.sleepTimer.choose(SleepTime.END)
                handle.seekTo(29.minutes)
                state?.isPlaying shouldBe true
                handle.seekTo(30.minutes)
                state?.isPlaying shouldBe false
                player.sleepTimer.state.value shouldBe null

                // The end of a file as well.
                player.togglePlaying()
                player.sleepTimer.choose(SleepTime.END)
                end()
                handle.calls shouldContainExactly listOf("load one")
                state?.isPlaying shouldBe false
                player.togglePlaying()
                handle.calls.last() shouldBe "load two"

                // The buttons of the system do the same.
                player.playBook(book)
                player.sleepTimer.choose(SleepTime.END)
                end()
                handle.calls.last() shouldBe "load one"
                handle.nowPlaying?.onPlayAtEnd?.invoke()
                handle.calls.last() shouldBe "load two"
            }
        }

        test("a book pauses at the end of the chapter between two reports of the position") {
            Fixture().run {
                player.playBook(book.copy(speed = 2f), 10.minutes)
                player.sleepTimer.choose(SleepTime.END)
                handle.seekTo(30.minutes - 600.milliseconds)
                state?.isPlaying shouldBe true
                eventually(2.seconds) { state?.isPlaying shouldBe false }
                player.sleepTimer.state.value shouldBe null

                // Not when the user pauses before.
                handle.seekTo(20.minutes)
                player.togglePlaying()
                player.sleepTimer.choose(SleepTime.END)
                handle.seekTo(30.minutes - 600.milliseconds)
                player.togglePlaying()
                delay(500.milliseconds)
                player.sleepTimer.state.value shouldNotBe null
            }
        }

        test("the system shows the album, the place in the queue and the chapter") {
            Fixture().run {
                player.play(tracks, startIndex = 1)
                handle.nowPlaying?.run { listOf(title, subtitle, album, queueIndex, queueSize) } shouldBe
                    listOf("b", "Artist", "Album", 1, 3)
                handle.nowPlaying?.onSpeed shouldBe null

                player.playBook(book, 10.minutes)
                handle.nowPlaying?.run { listOf(title, album, queueIndex) } shouldBe listOf("First", "Book", null)
                handle.seekTo(31.minutes)
                handle.nowPlaying?.title shouldBe "Second"
                handle.nowPlaying?.onSpeed?.invoke(2f)
                handle.speedFlow.value shouldBe 2f
            }
        }

        test("a track that can't be played is skipped") {
            Fixture().run {
                player.play(tracks)
                fail()
                handle.calls.last() shouldBe "load b"
                state?.isPlaying shouldBe true
                state?.notice shouldBe "Couldn't play a"
                end()
                handle.calls.last() shouldBe "load c"
                state?.notice shouldBe null
                // The last one
                fail()
                handle.calls.last() shouldBe "load c"
                state?.isPlaying shouldBe false
            }
        }

        test("tracks are not skipped forever, and not for another reason") {
            Fixture().run {
                player.play(listOf("a", "b", "c", "d", "e").map(::track))
                repeat(3) { fail() }
                handle.calls shouldContainExactly listOf("load a", "load b", "load c")
                player.next()
                fail()
                handle.calls.last() shouldBe "load e"
            }
            listOf(PlaybackFailure.CONNECTION, PlaybackFailure.REFUSED).forEach { failure ->
                Fixture().run {
                    player.play(tracks)
                    fail(failure)
                    handle.calls shouldContainExactly listOf("load a")
                }
            }
            Fixture().run {
                player.play(tracks)
                player.setRepeat(RepeatMode.ONE)
                fail()
                handle.calls shouldContainExactly listOf("load a")
                player.playBook(book)
                fail()
                handle.calls shouldContainExactly listOf("load one")
            }
        }

        test("an error is shown and playing tries again") {
            Fixture().run {
                player.play(tracks)
                handle.failure = PlaybackFailure.CONNECTION
                handle.errorMessageFlow.value = "Broken"
                handle.stateFlow.value = PlayerHandle.State.ERROR
                state?.errorMessage shouldBe "Broken"
                state?.isPlaying shouldBe false
                player.togglePlaying()
                handle.calls.last() shouldBe "retry"
                player.next()
                handle.calls.last() shouldBe "load b"
                player.stop()
                state shouldBe null
            }
        }

        test("tracks are added without interrupting the current one, and the next one is prepared again") {
            Fixture().run {
                player.addToQueue(tracks.take(2))
                handle.calls shouldContainExactly listOf("load a")
                handle.next?.mediaLinkId shouldBe MediaLinkId("b")
                player.playNext(listOf(tracks[2]))
                handle.next?.mediaLinkId shouldBe MediaLinkId("c")
                player.addToQueue(listOf(tracks[2]))
                state?.queue?.upcoming?.map { it.value.title } shouldBe listOf("c", "b", "c")

                player.moveTo(2, 1)
                handle.next?.mediaLinkId shouldBe MediaLinkId("b")
                player.removeAt(1)
                handle.next?.mediaLinkId shouldBe MediaLinkId("c")
                handle.calls shouldContainExactly listOf("load a")
                player.jumpTo(2)
                handle.calls shouldContainExactly listOf("load a", "load c")
                handle.next shouldBe null
            }
        }

        test("the same track can follow itself") {
            Fixture().run {
                player.play(tracks.take(1))
                player.playNext(tracks.take(1))
                handle.next shouldBe null
                end()
                state?.queue?.position shouldBe 1
                handle.calls shouldContainExactly listOf("load a")
                handle.seeks shouldContainExactly listOf(ZERO)
            }
        }

        test("what is added after the end plays at once, and also ends a book") {
            Fixture().run {
                player.play(tracks.take(1))
                end()
                state?.isPlaying shouldBe false
                player.addToQueue(tracks.drop(1))
                handle.calls shouldContainExactly listOf("load a", "load b")
                state?.isPlaying shouldBe true

                player.playBook(book)
                player.playNext(listOf(tracks[2]))
                state?.book shouldBe null
                state?.queue?.tracks shouldBe listOf(tracks[2])
            }
        }

        test("the music is restored paused, only for its user") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
                player.setRepeat(RepeatMode.ALL)
                player.next()
                handle.seekTo(2.minutes)
            }
            Fixture(data).run {
                state?.queue?.current?.title shouldBe "b"
                state?.queue?.repeat shouldBe RepeatMode.ALL
                state?.isPlaying shouldBe false
                state?.isRestored shouldBe true
                player.progress.value.position shouldBe 2.minutes
                handles.size shouldBe 0
                // Nothing is loaded before the user continues.
                player.addToQueue(tracks.take(1))
                handles.size shouldBe 0

                player.togglePlaying()
                handle.calls shouldContainExactly listOf("load b")
                handle.progressFlow.value shouldBe 2.minutes
                state?.isRestored shouldBe false
            }
            Fixture(data).run {
                state?.queue?.tracks?.size shouldBe 4
                session.writeUser(UserPublic(UserId("b"), "b", "Other"))
                state shouldBe null
            }
            Fixture(data).state shouldBe null
        }

        test("nothing is shown or started before the PIN was entered") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
            }
            val profile = """{"user":{"id":"a","username":"a","displayName":"Name"},"hasPin":true}"""
            data.write("KNOWN_HOUSEHOLD", """{"userId":"a","profiles":[$profile]}""")
            Fixture(data).run {
                state shouldBe null
                player.findLast() shouldBe null
                player.continueLast { false } shouldBe false
                player.play(tracks)
                player.togglePlaying()
                handles.size shouldBe 0

                // Like after the right PIN.
                session.replace("token", session.fetchUser()!!, emptySet())
                state?.queue?.current?.title shouldBe "a"
                player.continueLast { false } shouldBe true
                handles.size shouldBe 1
            }
        }

        test("music that was paused is restored exactly there") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
                handle.seekTo(50.seconds)
                handle.seekTo(59.seconds)
                player.togglePlaying()
            }
            Fixture(data).run { player.progress.value.position shouldBe 59.seconds }
        }

        test("a book is not restored, and replaces the music") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
                player.playBook(book)
            }
            Fixture(data).state shouldBe null
        }

        test("closing the app keeps what plays, and the user can pause it for a while") {
            val scheduler = TestCoroutineScheduler()
            Fixture(dispatcher = UnconfinedTestDispatcher(scheduler)).run {
                player.play(tracks)
                state?.closeHint shouldBe "Your music will keep playing."
                player.onAppClosed()
                scheduler.advanceTimeBy(1.hours)
                state?.isPlaying shouldBe true
                end()
                handle.calls shouldContainExactly listOf("load a", "load b")

                handle.seekTo(2.minutes)
                handle.pause()
                scheduler.advanceTimeBy(8.minutes)
                handle.play()
                scheduler.advanceTimeBy(1.hours)
                state?.isPlaying shouldBe true
                handle.isDisposed shouldBe false

                handle.pause()
                scheduler.advanceTimeBy(10.minutes)
                handle.isDisposed shouldBe true
                state?.queue?.current?.title shouldBe "b"
                player.progress.value.position shouldBe 2.minutes
            }
        }

        test("closing the app ends what doesn't play, but keeps its place") {
            Fixture().run {
                player.onAppClosed()
                state shouldBe null
                player.playBook(book, 70.minutes)
                state?.closeHint shouldBe "Your audiobook will keep playing."
                player.togglePlaying()
                state?.closeHint shouldBe null
                player.onAppClosed()
                handle.isDisposed shouldBe true
                player.onAppOpened()
                player.progress.value.position shouldBe 70.minutes
                player.togglePlaying()
                handles.size shouldBe 2
                handle.progressFlow.value shouldBe 10.minutes
            }
        }

        test("an open app keeps a paused player") {
            val scheduler = TestCoroutineScheduler()
            Fixture(dispatcher = UnconfinedTestDispatcher(scheduler)).run {
                player.play(tracks)
                player.onAppClosed()
                handle.pause()
                player.onAppOpened()
                scheduler.advanceTimeBy(1.hours)
                handle.isDisposed shouldBe false
                player.togglePlaying()
                state?.isPlaying shouldBe true
            }
        }

        test("nothing stays after the end while the app is closed, and playing starts over later") {
            Fixture().run {
                player.play(tracks.take(2))
                player.onAppClosed()
                end()
                handle.isDisposed shouldBe false
                end()
                handle.isDisposed shouldBe true
                state?.queue?.current?.title shouldBe "a"
                state?.isPlaying shouldBe false
                player.progress.value.position shouldBe ZERO
                player.togglePlaying()
                handle.calls shouldContainExactly listOf("load a")

                player.playBook(book, 70.minutes)
                player.onAppClosed()
                end()
                handle.isDisposed shouldBe true
                player.progress.value.position shouldBe ZERO
                player.togglePlaying()
                handle.calls shouldContainExactly listOf("load one")
            }
        }

        test("the sleep timer ends a book while the app is closed") {
            val scheduler = TestCoroutineScheduler()
            Fixture(dispatcher = UnconfinedTestDispatcher(scheduler)).run {
                player.playBook(book, 10.minutes)
                player.sleepTimer.choose(SleepTime.MINUTES_15)
                player.onAppClosed()
                scheduler.advanceTimeBy(14.minutes)
                state?.isPlaying shouldBe true
                scheduler.advanceTimeBy(2.minutes)
                handle.isDisposed shouldBe true
                state?.isPlaying shouldBe false

                player.onAppOpened()
                player.playBook(book, 50.minutes)
                player.sleepTimer.choose(SleepTime.END)
                player.onAppClosed()
                handle.seekTo(60.minutes)
                end()
                handle.isDisposed shouldBe true
                player.togglePlaying()
                handle.calls shouldContainExactly listOf("load two")
            }
        }

        test("an error ends what plays while the app is closed, but not a track that can be skipped") {
            Fixture().run {
                player.play(tracks)
                player.onAppClosed()
                fail()
                handle.calls.last() shouldBe "load b"
                handle.isDisposed shouldBe false
                handle.seekTo(1.minutes)
                fail(PlaybackFailure.REFUSED)
                handle.isDisposed shouldBe true
                player.onAppOpened()
                player.togglePlaying()
                handle.calls shouldContainExactly listOf("load b")
                handle.progressFlow.value shouldBe 1.minutes
            }
        }

        test("signing out ends what plays while the app is closed") {
            Fixture(MemoryStorage()).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
                player.onAppClosed()
                session.clear()
                handle.isDisposed shouldBe true
                state shouldBe null
            }
        }

        test("the system continues the music of an app that has ended, as it was") {
            val data = MemoryStorage()
            Fixture(data).run {
                player.continueLast { true } shouldBe false
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.continueLast { true } shouldBe false
                player.play(tracks)
                player.setShuffled(true)
                player.setRepeat(RepeatMode.ALL)
                handle.seekTo(2.minutes)
                handle.pause()
            }
            Fixture(data).run {
                val (last, progress) = player.findLast()!!
                last.queue.current.title shouldBe "a"
                progress.position shouldBe 2.minutes
                handles.size shouldBe 0
                player.continueLast { true } shouldBe true
                handle.calls shouldContainExactly listOf("load a")
                handle.progressFlow.value shouldBe 2.minutes
                state?.queue?.run { isShuffled to repeat } shouldBe (true to RepeatMode.ALL)

                // It is there already.
                handle.pause()
                player.continueLast { true } shouldBe true
                state?.isPlaying shouldBe true
                player.continueLast { true }
                state?.isPlaying shouldBe true
                handles.size shouldBe 1
            }
        }

        test("the system continues the last book without the server, at its place and speed") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
                player.playBook(book, 60.minutes)
                player.setSpeed(2f)
                handle.seekTo(10.minutes)
                handle.pause()
            }
            Fixture(data).run {
                state shouldBe null
                player
                    .findLast()
                    ?.first
                    ?.book
                    ?.book
                    ?.title shouldBe "Book"
                player.continueLast { true } shouldBe true
                handle.calls shouldContainExactly listOf("load two")
                handle.progressFlow.value shouldBe 10.minutes
                handle.speedFlow.value shouldBe 2f
                state?.book?.chapters shouldBe book.chapters
            }
        }

        test("the last book continues where another device has stopped") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.playBook(book, 10.minutes)
            }
            val progress = AudiobookProgress(20.minutes, updatedAt = Clock.System.now())
            val answer = Json.encodeToString(book.copy(book = book.book.copy(progress = progress), speed = 1f))
            val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                routing { get("/api/audiobooks/book") { call.respondText(answer, ContentType.Application.Json) } }
            }.start()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .first()
                    .port
                Fixture(data, serverUrl = "http://127.0.0.1:$port").run {
                    player.continueLast { true } shouldBe true
                    player.progress.value.position shouldBe 20.minutes
                    handle.speedFlow.value shouldBe 1f
                }
            } finally {
                server.stop(0, 0)
            }
        }

        test("music that was closed only continues when the system asks for it") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks, startIndex = 1)
                player.stop()
                state shouldBe null
                player
                    .findLast()
                    ?.first
                    ?.queue
                    ?.current
                    ?.title shouldBe "b"
            }
            Fixture(data).run {
                state shouldBe null
                player.continueLast { true } shouldBe true
                handle.calls shouldContainExactly listOf("load b")
            }
        }

        test("nobody else can continue it") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.playBook(book)
                session.clear()
                player.findLast() shouldBe null
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.findLast() shouldBe null
                player.play(tracks)
                player.stop()
                session.writeUser(UserPublic(UserId("b"), "b", "Other"))
                player.continueLast { true } shouldBe false
                handles.last().isDisposed shouldBe true
            }
        }

        test("what the system continues ends when nothing is heard, or after a pause") {
            val data = MemoryStorage()
            Fixture(data).run {
                session.writeUser(UserPublic(UserId("a"), "a", "Name"))
                player.play(tracks)
                handle.seekTo(2.minutes)
                handle.pause()
            }
            listOf(true, false).forEach { isAppClosed ->
                val scheduler = TestCoroutineScheduler()
                Fixture(data, dispatcher = UnconfinedTestDispatcher(scheduler), loadedState = PlayerHandle.State.BUFFERING).run {
                    player.continueLast { isAppClosed } shouldBe true
                    scheduler.advanceTimeBy(50.seconds)
                    handle.isDisposed shouldBe false
                    scheduler.advanceTimeBy(20.seconds)
                    handle.isDisposed shouldBe isAppClosed
                    state?.queue?.current?.title shouldBe "a"
                    player.progress.value.position shouldBe 2.minutes
                }
            }
            val scheduler = TestCoroutineScheduler()
            Fixture(data, dispatcher = UnconfinedTestDispatcher(scheduler)).run {
                player.continueLast { true }
                scheduler.advanceTimeBy(1.hours)
                state?.isPlaying shouldBe true
                handle.pause()
                scheduler.advanceTimeBy(8.minutes)
                handle.isDisposed shouldBe false
                scheduler.advanceTimeBy(2.minutes)
                handle.isDisposed shouldBe true
            }
        }
    })
