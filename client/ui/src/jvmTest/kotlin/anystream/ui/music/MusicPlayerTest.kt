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
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TrackLoudness
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.MusicTrack
import anystream.presentation.music.RepeatMode
import anystream.ui.video.PlayerHandle
import anystream.ui.video.StubPlayerHandle
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.Dispatchers
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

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

private object NoStorage : SessionDataStore {
    override fun read(key: String): String? = null

    override fun write(
        key: String,
        value: String,
    ) = Unit

    override fun remove(key: String) = Unit
}

private class Fixture {
    val handles = mutableListOf<StubPlayerHandle>()
    val handle get() = handles.last()
    val session = SessionManager(NoStorage)
    val player = MusicPlayer(
        client = AnyStreamClient(
            serverUrl = "http://localhost",
            httpClient = HttpClient { install(WebSockets) },
            sessionManager = session,
            dataStore = NoStorage,
        ),
        dispatcher = Dispatchers.Unconfined,
        createPlayer = { StubPlayerHandle().also(handles::add) },
    )
    val state get() = player.state.value

    fun end() {
        handle.stateFlow.value = PlayerHandle.State.ENDED
    }
}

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

        test("an error is shown and playing tries again") {
            Fixture().run {
                player.play(tracks)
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
    })
