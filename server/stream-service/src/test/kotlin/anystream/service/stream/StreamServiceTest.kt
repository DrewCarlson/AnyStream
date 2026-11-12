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

import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.FileSystems
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Stores positions, slow enough to overlap when they are not guarded. */
private class FakeQueries(
    private val mediaLink: MediaLink,
) : StreamServiceQueries by mockk(relaxed = true) {
    val rows = CopyOnWriteArrayList<PlaybackState>()

    override suspend fun fetchMediaLink(mediaLinkId: MediaLinkId) = mediaLink

    override suspend fun fetchPlaybackState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): PlaybackState? {
        delay(5.milliseconds)
        return rows.firstOrNull { it.mediaLinkId == mediaLinkId && it.userId == userId }
    }

    override suspend fun insertPlaybackState(playbackState: PlaybackState) = rows.add(playbackState)

    override suspend fun updatePlaybackState(
        stateId: PlaybackStateId,
        position: Duration,
    ): Boolean {
        val index = rows.indexOfFirst { it.id == stateId }
        delay(5.milliseconds)
        if (index != -1) rows[index] = rows[index].copy(position = position)
        return index != -1
    }

    override suspend fun deletePlaybackState(playbackStateId: PlaybackStateId) = rows.removeIf { it.id == playbackStateId }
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

        val queries = FakeQueries(
            mockk<MediaLink> {
                every { filePath } returns "/movie.mkv"
                every { metadataId } returns savedState.metadataId
            },
        )
        val rows = queries.rows
        val probe = mockk<MediaFileProbe> {
            coEvery { probeFile(any()) } returns
                MediaInfo(setOf("matroska"), 100.minutes, video = null, audio = MediaInfo.AudioTrack(0, "aac"), container = "mkv")
        }

        beforeTest {
            rows.clear()
            rows += savedState
        }

        fun serviceFor(encoder: FakeEncoder = FakeEncoder()) =
            StreamService(queries, probe, TranscodeSessionManager(encoder), tempdir().toPath(), FileSystems.getDefault())

        suspend fun StreamService.start(
            request: PlaybackRequest = client,
            user: UserId = userId,
        ) = startPlayback(linkId, user, request)

        suspend fun StreamService.firstSegment(session: PlayerSession) = getFilePathForSegment(linkId, session.token, "link-50.ts")

        fun FakeEncoder.running() = runs.count { !it.isKilled }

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

        test("original files are not used yet") {
            val service = serviceFor()
            val formats = listOf(PlayableFormat(setOf("mkv", "ts"), audio = listOf(AudioFormat("aac"))))
            val session = service.start(PlaybackRequest(capabilities = ClientCapabilities(direct = formats, hls = formats)))
            session.method shouldBe PlaybackMethod.HLS_COPY
            session.reasons shouldBe emptySet()
            service.stopAll()
        }

        test("a player can't replace the stream of another user") {
            val service = serviceFor()
            val session = service.start()
            service.start(PlaybackRequest(replaces = session.token), UserId("other"))
            service.isSessionActive(session) shouldBe true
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
    })
