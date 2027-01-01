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
package anystream.routes

import anystream.data.UserSession
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicCatalogDao
import anystream.db.MusicDao
import anystream.db.MusicFileDao
import anystream.db.MusicListenDao
import anystream.db.MusicPlaylistDao
import anystream.db.PlaylistShareDao
import anystream.db.SearchableContentDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.json
import anystream.library.observability.NotificationBus
import anystream.models.ContentAccess
import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.api.PlaylistBody
import anystream.service.PlaylistNotifier
import anystream.service.stream.DownloadProvider
import anystream.service.stream.StreamLimits
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.music.AudioConverter
import anystream.service.stream.music.LyricsReader
import anystream.service.subsonic.SubsonicLibrary
import anystream.service.subsonic.SubsonicLogin
import anystream.service.subsonic.SubsonicPlaylists
import anystream.service.subsonic.SubsonicTitles
import anystream.service.user.ApiKeyLogin
import anystream.service.user.ApiKeys
import anystream.util.HomeNetwork
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.OutputStream
import java.nio.file.FileSystems
import kotlin.time.Duration.Companion.seconds

private const val CONTENT = "0123456789"

class SubsonicRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })

        class TestServer(
            val client: HttpClient,
        ) {
            suspend fun request(
                method: String,
                vararg parameters: Pair<String, String>,
                key: String = "ask_full",
                range: String? = null,
            ): HttpResponse =
                client.get("/rest/$method.view") {
                    parameter("apiKey", key)
                    parameter("f", "json")
                    parameters.forEach { (name, value) -> parameter(name, value) }
                    range?.let { header(HttpHeaders.Range, it) }
                }

            suspend fun read(
                method: String,
                vararg parameters: Pair<String, String>,
                key: String = "ask_full",
            ): JsonObject = request(method, *parameters, key = key).readResponse()

            suspend fun HttpResponse.readResponse(): JsonObject =
                json
                    .parseToJsonElement(bodyAsText())
                    .jsonObject
                    .getValue("subsonic-response")
                    .jsonObject
        }

        fun JsonObject.text(name: String): String? = this[name]?.jsonPrimitive?.content

        fun JsonObject.child(name: String): JsonObject = getValue(name).jsonObject

        fun JsonObject.children(name: String): List<JsonObject> = this[name]?.jsonArray.orEmpty().map { it.jsonObject }

        fun JsonObject.ids(name: String): List<String?> = children(name).map { it.text("id") }

        fun JsonObject.errorCode(): Int? = this["error"]?.jsonObject?.text("code")?.toInt()

        /** The keys are "ask_full" and "ask_read" of the user "user", and "ask_stranger" of one who may not play anything. */
        suspend fun withServer(
            access: ContentAccess = ContentAccess.All,
            limits: UserStreamLimits = UserStreamLimits(),
            lyrics: Lyrics = Lyrics(),
            block: suspend TestServer.() -> Unit,
        ) {
            if (UserDao(db).fetchUser(UserId("user")) == null) library.addUser("user")
            val viewer = UserSession(UserId("user"), setOf(Permission.ViewCollection))
            val apiKeys = mockk<ApiKeys> {
                coEvery { authenticate(any()) } returns null
                coEvery { authenticate("ask_full") } returns ApiKeyLogin(viewer, isReadOnly = false)
                coEvery { authenticate("ask_read") } returns ApiKeyLogin(viewer, isReadOnly = true)
                coEvery { authenticate("ask_stranger") } returns ApiKeyLogin(UserSession(viewer.userId, emptySet()), isReadOnly = false)
            }
            val links = MediaLinkDao(db)
            val link = links.findByMetadataId(MetadataId("album-1"), ContentAccess.All).singleOrNull()
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchAccess(any(), any()) } returns access
                coEvery { fetchMediaLink(any(), any()) } returns link
                coEvery { fetchLimits(any(), any()) } returns StreamLimits(viewer.userId, limits)
            }
            val converter = mockk<AudioConverter> {
                coEvery { convert(any(), any(), any(), any(), any()) } answers {
                    arg<OutputStream>(3).write("${secondArg<Any>()} ${thirdArg<Int>()}".toByteArray())
                }
            }
            val fs = FileSystems.getDefault()
            val metadataDao = MetadataDao(db)
            val musicDao = MusicDao(db, metadataDao, TagsDao(db), links)
            val titles = SubsonicTitles(musicDao, metadataDao, links)
            val routes = SubsonicRoutes(
                login = SubsonicLogin(
                    apiKeys = apiKeys,
                    userDao = UserDao(db),
                    userAccessDao = mockk<UserAccessDao> { coEvery { findAccess(any(), any()) } returns access },
                ),
                library = SubsonicLibrary(
                    libraryDao = LibraryDao(db),
                    musicDao = musicDao,
                    catalogDao = MusicCatalogDao(db),
                    metadataDao = metadataDao,
                    mediaLinkDao = links,
                    searchDao = SearchableContentDao(db),
                    listenDao = MusicListenDao(db, musicDao),
                    lyricsReader = mockk<LyricsReader> { coEvery { read(any()) } returns lyrics },
                    titles = titles,
                    fs = fs,
                ),
                playlists = SubsonicPlaylists(
                    MusicPlaylistDao(db, musicDao),
                    titles,
                    PlaylistNotifier(PlaylistShareDao(db), NotificationBus()),
                ),
                musicDao = musicDao,
                mediaLinkDao = links,
                downloads = DownloadProvider(queries, mockk(), mockk(), mockk(), fs),
                streamQueries = queries,
                audioConverter = converter,
                imageStore = mockk { coEvery { get(any(), any(), any()) } returns null },
                imageScaler = mockk(),
                homeNetwork = mockk<HomeNetwork> { coEvery { isAtHome(any<ApplicationCall>()) } returns true },
                fs = fs,
            )
            testApplication {
                application {
                    install(PartialContent)
                    routing { routes.init(this) }
                }
                TestServer(client).block()
            }
        }

        test("an API key is the login, also as the password") {
            withServer {
                suspend fun login(vararg parameters: Pair<String, String>): JsonObject =
                    client
                        .get("/rest/ping") {
                            parameter("f", "json")
                            parameters.forEach { (name, value) -> parameter(name, value) }
                        }.readResponse()

                login("apiKey" to "ask_full").text("status") shouldBe "ok"
                login("u" to "User", "p" to "ask_full").text("status") shouldBe "ok"
                login("u" to "user", "p" to "enc:61736b5f66756c6c").text("status") shouldBe "ok"
                login("u" to "other", "p" to "ask_full").errorCode() shouldBe 40
                login("u" to "user", "p" to "supersecret").errorCode() shouldBe 40
                login("u" to "user", "t" to "26719a1196d2a940705a59634eb18eab", "s" to "c19b2d").errorCode() shouldBe 42
                login("u" to "user", "apiKey" to "ask_full").errorCode() shouldBe 43
                login("apiKey" to "ask_wrong").errorCode() shouldBe 44
                login("apiKey" to "ask_stranger").errorCode() shouldBe 50
                login("u" to "user").errorCode() shouldBe 10
                login().errorCode() shouldBe 10

                val form = parameters {
                    append("apiKey", "ask_full")
                    append("f", "json")
                }
                client
                    .submitForm("/rest/tokenInfo", form)
                    .readResponse()
                    .child("tokenInfo")
                    .text("username") shouldBe "user"
            }
        }

        test("answers are XML without a format, and the extensions need no login") {
            withServer {
                val response = client.get("/rest/getOpenSubsonicExtensions.view")
                response.contentType()?.withoutParameters() shouldBe ContentType.Application.Xml
                response.bodyAsText() shouldContain "<openSubsonicExtensions name=\"apiKeyAuthentication\"><versions>1</versions>"
                request("getPodcasts").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("artists, albums and songs are listed like the user can see them") {
            library.addAlbum("album", artist = "Zebra", tracks = 2, minAge = 6, year = 1999)
            library.addAlbum("adult", artist = "Ape", minAge = 18, year = 2005)
            MusicFileDao(db).addGenres(MetadataId("album"), listOf("Rock"))
            db.execute("UPDATE media_link SET file_path = '/media/song.mp3', size_bytes = 4500000 WHERE metadata_id = 'album-1'")
            withServer {
                val index = read("getArtists").child("artists").children("index")
                index.map { it.text("name") } shouldBe listOf("A", "Z")
                index.flatMap { it.ids("artist") } shouldBe listOf("Ape", "Zebra")
                read("getArtist", "id" to "Zebra").child("artist").ids("album") shouldBe listOf("album")
                read("getMusicFolders").child("musicFolders").ids("musicFolder") shouldBe listOf("1")

                val album = read("getAlbum", "id" to "album").child("album")
                listOf("name", "artistId", "songCount", "duration", "year", "genre").map { album.text(it) } shouldBe
                    listOf("album", "Zebra", "2", "360", "1999", "Rock")
                album.ids("song") shouldBe listOf("album-1", "album-2")
                val song = read("getSong", "id" to "album-1").child("song")
                listOf("title", "albumId", "suffix", "contentType", "size", "bitRate", "duration").map { song.text(it) } shouldBe
                    listOf("album-1", "album", "mp3", "audio/mpeg", "4500000", "200", "180")
            }
            withServer(ContentAccess(maxAge = 12)) {
                read("getArtists").child("artists").children("index").flatMap { it.ids("artist") } shouldBe listOf("Zebra")
                listOf("getArtist" to "Ape", "getAlbum" to "adult", "getSong" to "adult-1", "stream" to "adult-1", "download" to "adult-1")
                    .forEach { (method, id) -> read(method, "id" to id).errorCode() shouldBe 70 }
            }
        }

        test("album lists are sorted, filtered and read in pages") {
            val other = library.addDirectory(MediaKind.MUSIC)
            library.addAlbum("b", artist = "x", year = 1999)
            library.addAlbum("a", artist = "z", year = 2005, tracks = 2)
            library.addAlbum("c", artist = "y", year = 2001, directory = other)
            MusicFileDao(db).addGenres(MetadataId("c"), listOf("Rock"))
            withServer {
                suspend fun list(
                    type: String,
                    vararg parameters: Pair<String, String>,
                ) = read("getAlbumList2", "type" to type, *parameters).child("albumList2").ids("album")
                list("alphabeticalByName") shouldBe listOf("a", "b", "c")
                list("alphabeticalByName", "size" to "1", "offset" to "1") shouldBe listOf("b")
                list("alphabeticalByArtist") shouldBe listOf("b", "c", "a")
                list("byYear", "fromYear" to "2000", "toYear" to "2010") shouldBe listOf("c", "a")
                list("byYear", "fromYear" to "2010", "toYear" to "1990") shouldBe listOf("a", "c", "b")
                list("byGenre", "genre" to "rock") shouldBe listOf("c")
                list("random") shouldContainExactlyInAnyOrder listOf("a", "b", "c")
                list("starred").shouldBeEmpty()
                read("getAlbumList2", "type" to "unknown").errorCode() shouldBe 0
                read("getAlbumList2").errorCode() shouldBe 10

                val folders = read("getMusicFolders").child("musicFolders").ids("musicFolder")
                folders.map { list("alphabeticalByName", "musicFolderId" to it!!) } shouldContainExactlyInAnyOrder
                    listOf(listOf("a", "b"), listOf("c"))
                read("getArtists", "musicFolderId" to "9").errorCode() shouldBe 70

                val songs = read("getRandomSongs", "size" to "3", "fromYear" to "2000").child("randomSongs").ids("song")
                songs shouldContainExactlyInAnyOrder listOf("a-1", "a-2", "c-1")
                val genre = read("getGenres").child("genres").children("genre").single()
                listOf("value", "albumCount", "songCount").map { genre.text(it) } shouldBe listOf("Rock", "1", "1")
            }
        }

        test("a search finds titles, and everything without a text") {
            library.addAlbum("road", artist = "band", tracks = 2)
            library.addAlbum("river", artist = "group")
            withServer {
                suspend fun search(vararg parameters: Pair<String, String>) = read("search3", *parameters).child("searchResult3")
                search("query" to "road").ids("album") shouldBe listOf("road")
                search("query" to "ban*").ids("artist") shouldBe listOf("band")
                listOf("", "\"\"").forEach { text ->
                    val all = search("query" to text)
                    all.ids("artist") shouldBe listOf("band", "group")
                    all.ids("album") shouldBe listOf("river", "road")
                    all.ids("song") shouldContainExactlyInAnyOrder listOf("road-1", "road-2", "river-1")
                }
                val page = search("query" to "", "songCount" to "2", "songOffset" to "2", "albumCount" to "0", "artistCount" to "0")
                page.ids("song").size shouldBe 1
                page.ids("album").shouldBeEmpty()
            }
        }

        test("a track is sent as it is, or converted when it needs too much") {
            val file = tempdir().resolve("song.flac").apply { writeText(CONTENT) }
            library.addAlbum("album")
            db.execute("UPDATE media_link SET file_path = ?, size_bytes = 22500000 WHERE metadata_id = 'album-1'", file.path)
            withServer {
                suspend fun stream(vararg parameters: Pair<String, String>) = request("stream", "id" to "album-1", *parameters)
                // It needs 1000 kbit/s.
                listOf(
                    stream(),
                    stream("maxBitRate" to "0"),
                    stream("maxBitRate" to "1000"),
                    stream("format" to "raw", "maxBitRate" to "128"),
                ).forEach {
                    it.bodyAsText() shouldBe CONTENT
                    it.contentType() shouldBe ContentType("audio", "flac")
                }
                val part = request("stream", "id" to "album-1", range = "bytes=2-4")
                part.status shouldBe HttpStatusCode.PartialContent
                part.bodyAsText() shouldBe "234"

                val converted = stream("maxBitRate" to "320")
                converted.bodyAsText() shouldBe "MP3 320000"
                converted.contentType() shouldBe ContentType.Audio.MPEG
                stream("maxBitRate" to "128", "format" to "opus").bodyAsText() shouldBe "OPUS 128000"
                stream("format" to "mp3").bodyAsText() shouldBe "MP3 192000"
                stream("timeOffset" to "30").bodyAsText() shouldBe "MP3 192000"

                val download = request("download", "id" to "album-1", "maxBitRate" to "128")
                download.bodyAsText() shouldBe CONTENT
                download.headers[HttpHeaders.ContentDisposition].orEmpty() shouldContain "song.flac"
                read("getCoverArt", "id" to "album").errorCode() shouldBe 70
            }
            withServer(limits = UserStreamLimits(maxBitrate = 500_000)) {
                request("stream", "id" to "album-1", "format" to "raw").bodyAsText() shouldBe "MP3 500000"
            }
        }

        test("lyrics have their times") {
            library.addAlbum("album")
            withServer(lyrics = Lyrics(listOf(LyricsLine("One", 1.seconds)))) {
                val lyrics = read("getLyricsBySongId", "id" to "album-1").child("lyricsList").children("structuredLyrics").single()
                lyrics.text("synced") shouldBe "true"
                lyrics.children("line").single().run { text("start") to text("value") } shouldBe ("1000" to "One")
            }
            withServer {
                read("getLyricsBySongId", "id" to "album-1").child("lyricsList").children("structuredLyrics").shouldBeEmpty()
            }
        }

        test("what an app has played becomes a listen of the user") {
            library.addAlbum("album", tracks = 2)
            library.addAlbum("other")
            withServer {
                suspend fun recent() = read("getAlbumList2", "type" to "recent").child("albumList2").ids("album")
                read("scrobble", "id" to "album-1", "submission" to "false").text("status") shouldBe "ok"
                read("scrobble", "id" to "album-1", key = "ask_read").errorCode() shouldBe 50
                recent().shouldBeEmpty()
                val times = arrayOf("id" to "other-1", "time" to "1760000000000", "id" to "album-2", "time" to "1770000000000")
                read("scrobble", *times).text("status") shouldBe "ok"
                read("scrobble", "id" to "unknown").text("status") shouldBe "ok"
                recent() shouldBe listOf("album", "other")
                db.fetchCount(db.selectFrom("music_listen")) shouldBe 2
            }
        }

        test("playlists are created, changed and deleted") {
            library.addAlbum("a", tracks = 3)
            library.addAlbum("adult", minAge = 18)
            withServer(ContentAccess(maxAge = 12, allowsUnrated = true)) {
                val created = read("createPlaylist", "name" to "Mix", "songId" to "a-2", "songId" to "a-1", "songId" to "adult-1")
                    .child("playlist")
                val id = created.text("id")!!
                created.ids("entry") shouldBe listOf("a-2", "a-1")

                suspend fun entries() = read("getPlaylist", "id" to id).child("playlist").ids("entry")
                read(
                    "updatePlaylist",
                    "playlistId" to id,
                    "name" to "Later",
                    "songIndexToRemove" to "0",
                    "songIdToAdd" to "a-3",
                ).text("status") shouldBe "ok"
                entries() shouldBe listOf("a-1", "a-3")
                read("createPlaylist", "playlistId" to id, "songId" to "a-3", "songId" to "a-1")
                entries() shouldBe listOf("a-3", "a-1")

                val playlist = read("getPlaylists").child("playlists").children("playlist").single()
                listOf("name", "owner", "songCount", "duration").map { playlist.text(it) } shouldBe listOf("Later", "user", "2", "360")
                read("createPlaylist").errorCode() shouldBe 10

                suspend fun name() = read("getPlaylist", "id" to id).child("playlist").text("name")
                val tooLong = "x".repeat(PlaylistBody.MAX_NAME_LENGTH + 1)
                read("createPlaylist", "playlistId" to id, "name" to tooLong).errorCode() shouldBe 0
                read("createPlaylist", "playlistId" to id, "name" to tooLong, "songId" to "a-2").errorCode() shouldBe 0
                name() shouldBe "Later"
                entries() shouldBe listOf("a-3", "a-1")
                read("createPlaylist", "playlistId" to id, "name" to "Latest", "songId" to "a-2").text("status") shouldBe "ok"
                name() shouldBe "Latest"
                entries() shouldBe listOf("a-2")
                read("deletePlaylist", "id" to id, key = "ask_read").errorCode() shouldBe 50
                read("deletePlaylist", "id" to id).text("status") shouldBe "ok"
                read("getPlaylist", "id" to id).errorCode() shouldBe 70
            }
        }
    })
