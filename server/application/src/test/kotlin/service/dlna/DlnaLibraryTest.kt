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
package anystream.service.dlna

import anystream.db.DownloadedSubtitleDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlayableTitlesDao
import anystream.db.PreparedVersionDao
import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.VideoQuality
import anystream.models.api.DownloadedSubtitle
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

class DlnaLibraryTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val titles by bindForTest({ TestLibrary(db) })
        val prepared by bindForTest({ PreparedVersionDao(db) })
        val downloaded by bindForTest({ DownloadedSubtitleDao(db) })
        val library by bindForTest({
            DlnaLibrary(LibraryDao(db), MetadataDao(db), MediaLinkDao(db), PlayableTitlesDao(db), prepared, downloaded)
        })

        fun viewer(access: ContentAccess = ContentAccess.All) =
            DlnaViewer(UserId("viewer"), setOf(Permission.ViewCollection), access, UserStreamLimits(), emptyList())

        suspend fun children(
            id: String,
            viewer: DlnaViewer = viewer(),
            offset: Int = 0,
            limit: Int = 0,
        ) = library.findChildren(id, viewer, offset, limit)?.objects?.map { it.title }

        suspend fun search(
            criteria: String,
            viewer: DlnaViewer = viewer(),
            folderId: String = "0",
        ) = library.search(folderId, parseSearchCriteria(criteria), viewer, 0, 0)?.objects?.map { it.id }

        suspend fun addTitles() {
            titles.addMovie("alien")
            titles.addMovie("Brazil", minAge = 16)
            titles.addMovie("missing", hasFile = false)
            titles.addShow("show", mapOf(0 to 1, 1 to 2, 2 to 1), hasFile = { season, _ -> season != 2 }, minAge = 6)
        }

        test("libraries are folders with movies, shows, seasons and episodes") {
            addTitles()
            val movies = "library-${titles.libraryId(MediaKind.MOVIE).value}"
            val shows = "library-${titles.libraryId(MediaKind.TV).value}"
            library
                .findChildren("0", viewer(), 0, 0)
                ?.objects
                .orEmpty()
                .map { it.id } shouldContainExactly listOf(movies, shows)
            children(movies) shouldBe listOf("alien", "Brazil")
            children(shows) shouldBe listOf("show")
            // The specials are last, and a season without files isn't there.
            children("title-show") shouldBe listOf("show-s1", "show-s0")
            children("title-show-s1") shouldBe listOf("1. show-s1e1", "2. show-s1e2")

            library.find("title-show-s1e2", viewer())?.parentId shouldBe "title-show-s1"
            library.find("title-show", viewer())?.parentId shouldBe shows
            library.find("title-alien", viewer())?.parentId shouldBe movies
            library.find("0", viewer())?.parentId shouldBe "-1"

            // Searches only work in these.
            listOf("0", movies, shows, "title-show", "title-show-s1").map { id ->
                val didl = createDidl(listOf(library.find(id, viewer()).shouldNotBeNull()), "http://10.0.0.2", UserStreamLimits())
                "searchable=\"1\"" in didl
            } shouldBe listOf(true, true, true, false, false)
        }

        test("seasons have their number and name") {
            titles.addShow("show", mapOf(0 to 1, 1 to 1, 2 to 1, 3 to 1))
            mapOf("show-s0" to "", "show-s1" to "Season 1", "show-s2" to "Blood War", "show-s3" to "").forEach { (id, title) ->
                db
                    .update(METADATA)
                    .set(METADATA.TITLE, title)
                    .where(METADATA.ID.eq(MetadataId(id)))
                    .execute()
            }
            children("title-show") shouldBe listOf("Season 1", "Season 2 · Blood War", "Season 3", "Specials")
        }

        test("what doesn't exist is no folder") {
            addTitles()
            listOf("1", "", "library-other", "title-other", "title-alien", "alien").forEach { children(it).shouldBeNull() }
            library.find("title-missing", viewer()).shouldBeNull()
        }

        test("music isn't offered") {
            titles.addMovie("alien")
            titles.addAlbum("album")
            val movies = titles.libraryId(MediaKind.MOVIE)
            library.findChildren("0", viewer(), 0, 0)?.objects?.map { it.id } shouldBe listOf("library-${movies.value}")
            listOf("album-artist", "album", "album-1").forEach {
                library.find("title-$it", viewer()).shouldBeNull()
                children("title-$it").shouldBeNull()
            }
            search("*") shouldBe listOf("title-alien")
        }

        test("lists are sent in pages") {
            repeat(5) { titles.addMovie("movie$it") }
            val id = "library-${titles.libraryId(MediaKind.MOVIE).value}"
            children(id, offset = 1, limit = 2) shouldBe listOf("movie1", "movie2")
            children(id, offset = 4, limit = 2) shouldBe listOf("movie4")
            children(id, offset = 9, limit = 2).shouldNotBeNull().shouldBeEmpty()
            library.findChildren(id, viewer(), 1, 2)?.total shouldBe 5
            library.search("0", parseSearchCriteria("*"), viewer(), 1, 2).shouldNotBeNull().run {
                objects.map { it.title } shouldBe listOf("movie1", "movie2")
                total shouldBe 5
            }
        }

        test("the limits of the user apply to everything") {
            addTitles()
            val movies = titles.libraryId(MediaKind.MOVIE)
            val shows = titles.libraryId(MediaKind.TV)
            val child = viewer(ContentAccess(maxAge = 12))
            children("library-${movies.value}", child).orEmpty().shouldBeEmpty()
            library.find("title-Brazil", child).shouldBeNull()
            search("*", child) shouldBe listOf("title-show", "title-show-s1e1", "title-show-s1e2", "title-show-s0e1")
                .sortedBy { it.removePrefix("title-") }

            val onlyShows = viewer(ContentAccess(libraryIds = setOf(shows)))
            library.findChildren("0", onlyShows, 0, 0)?.objects?.map { it.id } shouldBe listOf("library-${shows.value}")
            children("library-${movies.value}", onlyShows).shouldBeNull()
            children("title-alien", onlyShows).shouldBeNull()
            search("dc:title contains \"a\"", onlyShows).orEmpty().shouldBeEmpty()
            search("*", onlyShows, folderId = "library-${movies.value}").shouldBeNull()
        }

        test("TVs search by title and kind") {
            addTitles()
            search("dc:title contains \"ALI\"") shouldBe listOf("title-alien")
            search("(upnp:class derivedfrom \"object.item.videoItem\") and (dc:title contains \"show-s1\")") shouldBe
                listOf("title-show-s1e1", "title-show-s1e2")
            search("upnp:class = \"object.item.videoItem.movie\" and dc:title != \"alien\"") shouldBe listOf("title-Brazil")
            search("upnp:class derivedfrom \"object.container\" and @refID exists false") shouldBe listOf("title-show")
            search("upnp:class derivedfrom \"object.item.audioItem\"").orEmpty().shouldBeEmpty()
            search("dc:title = \"alien\" or dc:title = \"brazil\" and upnp:class = \"other\"") shouldBe listOf("title-alien")
            search("dc:title contains \"%\"").orEmpty().shouldBeEmpty()
            search("upnp:class exists true", folderId = "library-${titles.libraryId(MediaKind.MOVIE).value}") shouldBe
                listOf("title-alien", "title-Brazil")
        }

        test("a search in a library only finds episodes with a file there") {
            val show = titles.addShow("show", mapOf(1 to 4), hasFile = { _, _ -> false })
            val other = titles.addDirectory(MediaKind.TV)
            titles.addFile(MetadataId("show-s1e1"), show)
            titles.addFile(MetadataId("show-s1e2"), show, directory = other)
            titles.addFile(listOf(MetadataId("show-s1e3"), MetadataId("show-s1e4")), show)

            fun found(vararg episodes: Int) = listOf("title-show") + episodes.map { "title-show-s1e$it" }
            search("*", folderId = "library-${titles.libraryId(MediaKind.TV).value}") shouldBe found(1, 3, 4)
            search("*", folderId = "library-${other.libraryId.value}") shouldBe found(2)
            search("*") shouldBe found(1, 2, 3, 4)
        }

        test("searches that can't be read are refused") {
            listOf(
                "dc:title",
                "dc:title contains",
                "dc:title contains alien",
                "dc:title near \"alien\"",
                "(dc:title = \"a\"",
                "dc:title = \"a\" dc:title = \"b\"",
                "dc:title = \"a",
                "(".repeat(5000),
            ).forEach { shouldThrow<UpnpException> { parseSearchCriteria(it) }.code shouldBe 708 }
        }

        suspend fun describe(
            fileName: String,
            videoCodec: String,
            limits: UserStreamLimits = UserStreamLimits(),
            width: Int = 1920,
            height: Int = 800,
            pixFmt: String = "yuv420p",
            level: Int? = null,
        ): String {
            val id = MediaLinkId(checkNotNull(db.fetchValue("SELECT id FROM media_link WHERE metadata_id = 'alien'")).toString())
            db.execute("UPDATE media_link SET file_path = ?, size_bytes = 3600000 WHERE id = ?", fileName, id.value)
            db.execute("DELETE FROM stream_encoding")

            fun createStream(
                type: StreamEncodingType,
                codec: String,
            ) = StreamEncoding(
                id = StreamEncodingId("$type"),
                index = type.ordinal,
                codecName = codec,
                duration = 1.hours,
                mediaLinkId = id,
                type = type,
                default = true,
                width = width,
                height = height,
                pixFmt = pixFmt,
                level = level,
            )
            MediaLinkDao(db).insertStreamDetails(
                listOf(createStream(StreamEncodingType.VIDEO, videoCodec), createStream(StreamEncodingType.AUDIO, "ac3")),
            )
            val video = library.find("title-alien", viewer()).shouldNotBeNull()
            return createDidl(listOf(video), "http://10.0.0.2:8888/api/dlna", limits)
        }

        test("the original comes first when most TVs can play it") {
            titles.addMovie("alien")
            val didl = describe("/movies/a&b.mkv", "h264")
            didl shouldContain "size=\"3600000\" duration=\"1:00:00.000\" resolution=\"1920x800\""
            didl shouldContain "http-get:*:video/x-matroska:DLNA.ORG_OP=01;DLNA.ORG_CI=0"
            (didl.indexOf("/files/") in 0..<didl.indexOf("/converted/")) shouldBe true
            describe("/movies/a.mkv", "hevc").run { (indexOf("/converted/") in 0..<indexOf("/files/")) shouldBe true }
            describe("/movies/a.wmv", "wmv3") shouldNotContain "/files/"
        }

        test("only what the limits of the user allow is offered") {
            titles.addMovie("alien")
            // The file needs 8 kbit per second.
            describe("/movies/a.mkv", "h264", UserStreamLimits(maxBitrate = 7_999)) shouldNotContain "/files/"
            describe("/movies/a.mkv", "h264", UserStreamLimits(maxBitrate = 8_000)) shouldContain "/files/"
            val noEncoding = UserStreamLimits(allowsEncoding = false)
            describe("/movies/a.mkv", "h264", noEncoding) shouldContain "/converted/"
            describe("/movies/a.mkv", "hevc", noEncoding) shouldNotContain "/converted/"

            // H.264 that can't be copied for TVs has to be encoded as well.
            suspend fun checkLarge(limits: UserStreamLimits) =
                listOf(
                    describe("/movies/a.mkv", "h264", limits, width = 3840, height = 2160),
                    describe("/movies/a.mkv", "h264", limits, pixFmt = "yuv420p10le"),
                    describe("/movies/a.mkv", "h264", limits, level = 51),
                ).map { didl -> ("/converted/" in didl) to ("/files/" in didl) }
            checkLarge(noEncoding) shouldBe List(3) { false to true }
            checkLarge(UserStreamLimits()) shouldBe List(3) { true to true }
            describe("/movies/a.mkv", "h264", noEncoding, width = 1080, height = 1920, level = 41) shouldContain "/converted/"

            val file = MediaLinkDao(db).all().single().id
            prepared.order(listOf(file), VideoQuality(1080, 8_000_000))
            describe("/movies/a.mkv", "hevc", noEncoding) shouldNotContain "/converted/"
            prepared.markReady(checkNotNull(prepared.findNext(0)).id, "1-1", 10)
            describe("/movies/a.mkv", "hevc", noEncoding) shouldContain "/converted/"
        }

        test("discs are only offered converted") {
            titles.addMovie("alien")
            // The folder around it can have any name.
            describe("/movies/a.mkv/BDMV", "h264").run {
                this shouldContain "/converted/"
                this shouldNotContain "/files/"
            }
            describe("/movies/a.mkv/BDMV", "h264", UserStreamLimits(allowsEncoding = false)) shouldNotContain "/converted/"
        }

        test("subtitles from online providers are offered") {
            titles.addMovie("alien")
            val file = MediaLinkDao(db).all().single()
            library.hasSubtitles(file, viewer()) shouldBe false
            downloaded.insert(file.id, DownloadedSubtitle("one", "test", "1", "eng", createdAt = Clock.System.now()))
            library.hasSubtitles(file, viewer()) shouldBe true
            describe("/movies/a.mkv", "h264") shouldContain "/subtitles/${file.id.value}.srt"
        }

        test("subtitles next to the video are offered") {
            val movie = titles.addMovie("alien")
            val subtitle = titles.addFile(movie, descriptor = Descriptor.SUBTITLE)

            suspend fun describe(path: String): String {
                db.execute("UPDATE media_link SET file_path = ? WHERE id = ?", path, subtitle.value)
                return createDidl(listOf(library.find("title-alien", viewer()).shouldNotBeNull()), "http://10.0.0.2", UserStreamLimits())
            }
            describe("/movies/a.idx") shouldNotContain "/subtitles/"
            describe("/movies/a.en.srt") shouldContain "/subtitles/"
        }
    })
