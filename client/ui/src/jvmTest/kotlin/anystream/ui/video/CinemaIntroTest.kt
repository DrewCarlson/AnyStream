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
package anystream.ui.video

import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadRecord
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadTitle
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSource
import anystream.models.api.CinemaVideo
import anystream.models.api.DownloadInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class CinemaIntroTest :
    FunSpec({
        val movie = MediaLinkId("movie")
        val videos = listOf("a", "b", "c").map { CinemaVideo(MediaLinkId(it), it) }

        suspend fun withIntro(
            findVideos: (suspend (MediaLinkId) -> List<CinemaVideo>)? = { videos },
            block: suspend (CinemaIntro, StubPlayerHandle) -> Unit,
        ) {
            val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1))
            val player = StubPlayerHandle()
            try {
                val intro = CinemaIntro(scope, player, findVideos)
                intro.start(movie)
                block(intro, player)
            } finally {
                scope.cancel()
            }
        }

        suspend fun StubPlayerHandle.awaitCalls(vararg ids: String) {
            val expected = ids.map { "load $it" }
            withTimeout(5.seconds) { while (calls.toList() != expected) delay(10.milliseconds) }
            delay(50.milliseconds)
            calls shouldBe expected
        }

        test("the movie follows the videos, also when one can't be played") {
            withIntro { intro, player ->
                player.awaitCalls("a")
                intro.current shouldBe videos.first()
                player.stateFlow.value = PlayerHandle.State.ENDED
                player.awaitCalls("a", "b")
                player.stateFlow.value = PlayerHandle.State.ERROR
                player.awaitCalls("a", "b", "c")
                intro.hasMore shouldBe false
                player.stateFlow.value = PlayerHandle.State.ENDED
                player.awaitCalls("a", "b", "c", "movie")
                intro.current shouldBe null
                player.stateFlow.value = PlayerHandle.State.ENDED
                player.awaitCalls("a", "b", "c", "movie")
            }
        }

        test("the user skips one or all") {
            withIntro { intro, player ->
                player.awaitCalls("a")
                intro.skip()
                player.awaitCalls("a", "b")
                intro.skipAll()
                player.awaitCalls("a", "b", "movie")
                intro.skipAll()
                player.awaitCalls("a", "b", "movie")
            }
        }

        test("what is loaded for something else is ignored") {
            val found = CompletableDeferred<List<CinemaVideo>>()
            withIntro(findVideos = { if (it == movie) found.await() else emptyList() }) { intro, player ->
                intro.start(MediaLinkId("other"))
                player.awaitCalls("other")
                found.complete(videos)
                player.awaitCalls("other")
            }
        }

        test("only a complete download plays without the server") {
            val record = DownloadRecord(
                mediaLinkId = movie,
                title = DownloadTitle(MetadataId("movie"), "Movie"),
                info = DownloadInfo("1", 1, 1.hours, PlaybackSource("/media", "video/mp4")),
                createdAt = Instant.fromEpochSeconds(0),
            )

            fun canPlay(
                status: DownloadStatus,
                previous: DownloadRecord? = null,
                id: MediaLinkId = movie,
            ) = listOf(DownloadItem(record.copy(previous = previous), status, progress = 0f, position = null)).canPlay(id)
            canPlay(DownloadStatus.Complete) shouldBe true
            canPlay(DownloadStatus.Running) shouldBe false
            canPlay(DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER)) shouldBe false
            // The former file is played until the newer one is complete.
            canPlay(DownloadStatus.Running, previous = record) shouldBe true
            canPlay(DownloadStatus.Complete, id = MediaLinkId("other")) shouldBe false
        }

        test("everything starts at once without it") {
            withIntro(findVideos = null) { _, player -> player.calls shouldBe listOf("load movie") }
        }
    })
