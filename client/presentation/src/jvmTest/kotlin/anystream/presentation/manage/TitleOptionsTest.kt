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
package anystream.presentation.manage

import anystream.client.json
import anystream.models.Descriptor
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.api.MediaFilesResponse
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.AlbumScreenPresenter
import anystream.presentation.music.MusicDetailsProps
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import kotlin.time.Duration.Companion.seconds

class TitleOptionsTest :
    FunSpec({
        fun file(
            id: String,
            path: String,
            descriptor: Descriptor,
            size: Long,
        ) = link(episode(1, 1), id, descriptor).copy(filePath = path, sizeBytes = size)

        fun stream(
            file: String,
            type: StreamEncodingType,
            codec: String,
        ) = StreamEncoding(
            id = StreamEncodingId("$file-$codec"),
            codecName = codec,
            type = type,
            channels = 2,
            sampleRate = 44_100,
            duration = 100.seconds,
            mediaLinkId = MediaLinkId(file),
            default = false,
        )

        test("the files of an album are loaded when they are opened, also after a failure") {
            val server = FakeServer()
            val client = server.client()
            present({ produceTitleFiles(client) }) { models ->
                val files = models.awaitModel<TitleFiles>()
                files.shown.shouldBeNull()
                files.onShow(ManagedTitle(MetadataId("a"), MediaType.MUSIC_ALBUM, "Album"))
                val failed = models.awaitModel<TitleFiles> { it.shown?.onRetry != null }
                val response = MediaFilesResponse(
                    files = listOf(
                        file("one", "/music/01 One.flac", Descriptor.AUDIO, 10_000_000),
                        file("two", "/music/02 Two.mp3", Descriptor.AUDIO, 2_000_000),
                        file("text", "/books/A Book.epub", Descriptor.BOOK, 500_000),
                    ),
                    streamEncodings = mapOf(
                        // The second one is the cover.
                        MediaLinkId("one") to listOf(
                            stream("one", StreamEncodingType.AUDIO, "flac"),
                            stream("one", StreamEncodingType.VIDEO, "mjpeg"),
                        ),
                    ),
                )
                server.bodies["/api/media/a/files"] = { json.encodeToString(response) }
                failed.shown!!.onRetry!!()
                val shown = models.awaitModel<TitleFiles> { it.shown?.files != null }.shown!!
                shown.title shouldBe "Album"
                val (one, two, text) = shown.files!!
                one.summary shouldBe "FLAC · 1:40 · 10 MB"
                one.video.shouldBeEmpty()
                one.audio.map { it.name to it.details } shouldBe listOf("FLAC Stereo" to "800 kbps · 44.1 kHz")
                one.path shouldBe "/music/01 One.flac"
                listOf(two.summary, two.isAnalyzed) shouldBe listOf("MP3 · 2 MB", false)
                listOf(text.summary, text.isAnalyzed) shouldBe listOf("EPUB · 500 KB", true)
                shown.onClose()
                models.awaitModel<TitleFiles> { it.shown == null }
            }
        }

        test("an album can be shared, rated and reported") {
            val server = FakeServer()
            val album = MusicAlbum(MetadataId("a"), "Album", MetadataId("artist"), "Artist")
            server.bodies["/api/music/albums/a"] = {
                json.encodeToString(MusicAlbumResponse(album, emptyList(), personalRating = PersonalRating(8)))
            }
            val presenter = AlbumScreenPresenter(server.client())
            present({ presenter.model(MusicDetailsProps(MetadataId("a"))) }) { models ->
                val options = models.awaitModel<AlbumScreenModel> { it.options.rating != null }.options
                options.rating shouldBe PersonalRating(8)
                options.shareUrl.orEmpty() shouldEndWith "/album/a"
                options.onReportProblem(MetadataId("track"))
                models.awaitModel<AlbumScreenModel> { it.options.problemForm != null }
            }
        }
    })
