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
package anystream.client

import anystream.client.api.StreamApiClient
import anystream.client.api.fakeCore
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import kotlinx.io.writeIntLe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SeekPreviewsTest :
    FunSpec({
        fun createBif(
            frames: List<String>,
            interval: Int,
        ): ByteArray =
            Buffer()
                .apply {
                    write(byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A))
                    listOf(0, frames.size, interval).forEach(::writeIntLe)
                    write(ByteArray(44))
                    var offset = 64 + 8 * (frames.size + 1)
                    frames.forEachIndexed { index, frame ->
                        writeIntLe(index)
                        writeIntLe(offset)
                        offset += frame.length
                    }
                    writeIntLe(-1)
                    writeIntLe(offset)
                    frames.forEach { write(it.encodeToByteArray()) }
                }.readByteArray()

        fun SeekPreviews.textAt(position: Duration) = frameAt(position)?.decodeToString()

        test("the picture of a position, or the nearest one") {
            val previews = SeekPreviews.parse(createBif(listOf("first", "2nd", "last one"), interval = 10_000))
            mapOf(
                ZERO to "first",
                9_999.milliseconds to "first",
                10.seconds to "2nd",
                25.seconds to "last one",
                30.seconds to "last one",
                99.hours to "last one",
                Duration.INFINITE to "last one",
                (-5).seconds to "first",
            ).forEach { (position, frame) -> previews.textAt(position) shouldBe frame }
        }

        test("the picture of a scene is never from before its start") {
            val previews = SeekPreviews.parse(createBif(listOf("first", "2nd", "last one"), interval = 10_000))
            mapOf(ZERO to "first", 1.milliseconds to "2nd", 10.seconds to "2nd", 11.seconds to "last one", 99.hours to "last one")
                .forEach { (start, frame) -> previews.sceneAt(start)?.decodeToString() shouldBe frame }
        }

        test("the interval comes from the file") {
            SeekPreviews.parse(createBif(listOf("a", "b", "c"), interval = 5_000)).textAt(5.seconds) shouldBe "b"
            SeekPreviews.parse(createBif(listOf("a", "b", "c"), interval = 0)).textAt(2.seconds) shouldBe "c"
            SeekPreviews.parse(createBif(emptyList(), interval = 5_000)).frameAt(ZERO).shouldBeNull()
        }

        test("previews that can't be loaded are ignored") {
            val file = createBif(listOf("a", "b"), interval = 10_000)

            suspend fun load(
                bytes: ByteArray,
                status: HttpStatusCode = HttpStatusCode.OK,
            ): SeekPreviews? {
                val (core, engine) = fakeCore { respond(bytes, status) }
                val url = "https://test.local/api/image/previews/link"
                return StreamApiClient(core).getPreviews(url).also {
                    engine.requestHistory
                        .single()
                        .url
                        .toString() shouldBe url
                }
            }
            load(file).shouldNotBeNull().textAt(10.seconds) shouldBe "b"
            load(file, HttpStatusCode.NotFound).shouldBeNull()
            load(file.copyOf(70)).shouldBeNull()
            load(file.copyOf(file.size - 1)).shouldBeNull()
            load("<html>".encodeToByteArray()).shouldBeNull()
            load(ByteArray(0)).shouldBeNull()
            val (core) = fakeCore { throw IOException("offline") }
            StreamApiClient(core).getPreviews("https://test.local/previews").shouldBeNull()
        }

        test("loading can be cancelled") {
            val isLoading = CompletableDeferred<Unit>()
            val (core) = fakeCore {
                isLoading.complete(Unit)
                awaitCancellation()
            }
            var isContinued = false
            val job = launch {
                StreamApiClient(core).getPreviews("https://test.local/previews")
                isContinued = true
            }
            isLoading.await()
            job.cancelAndJoin()
            isContinued shouldBe false
        }
    })
