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
package anystream.integration

import anystream.config.AnyStreamConfig.PathsConfig
import anystream.config.getPath
import anystream.db.PlaybackStatesDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class InterruptedPlaybackIntegrationTest :
    FunSpec({
        test("the files of streams that were interrupted are deleted, and nothing else") {
            lateinit var streams: Path
            lateinit var other: Path
            integrationTest(
                prepare = {
                    streams = PathsConfig(getPath("/anystream"), getPath("/transcode"), getPath("/anystream/ffmpeg")).streams
                    streams
                        .resolve("state/session")
                        .createDirectories()
                        .resolve("link-0.ts")
                        .writeText("segment")
                    other = getPath("/transcode/file").apply { writeText("other") }
                },
            ) {
                streams.exists() shouldBe false
                other.exists() shouldBe true
            }
        }

        test("the server marks what was watched to the end before it died") {
            val user = UserId("user")
            val (finished, started) = listOf("finished", "started").map(::MetadataId)
            val time = Instant.parse("2026-01-01T00:00:00Z")
            integrationTest(
                prepare = { db ->
                    val library = TestLibrary(db)
                    library.addUser(user.value)
                    listOf(finished, started).forEach { library.addMovie(it.value) }
                    library.addPosition(user, finished, 20.minutes, time - 5.minutes)
                    library.addPosition(user, finished, 95.minutes, time)
                    library.addPosition(user, started, 50.minutes, time)
                },
            ) {
                val positions = PlaybackStatesDao(db)
                positions.findByUserIdAndMetadataId(user, finished, ContentAccess.All).shouldBeNull()
                positions.findByUserIdAndMetadataId(user, started, ContentAccess.All).shouldNotBeNull()
                WatchedMediaDao(db).findWatchedAt(user, listOf(finished, started)) shouldBe mapOf(finished to time)
            }
        }
    })
