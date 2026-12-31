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

import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.data.UserSession
import anystream.db.LibraryDao
import anystream.db.LibraryFilterCache
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.SettingsDao
import anystream.db.TagsDao
import anystream.db.TitleChanges
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import anystream.json
import anystream.library.LibraryMaintenance
import anystream.library.LibraryReader
import anystream.media.scanner.MediaFileScanner
import anystream.models.CreditType
import anystream.models.Descriptor
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataCredit
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.Person
import anystream.models.TagId
import anystream.models.TagType
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.api.MissingFile
import anystream.models.api.MissingFilesResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.PersonResponse
import anystream.models.api.RemoveMissingFilesResponse
import anystream.models.api.TvShowsResponse
import anystream.util.CHANGES
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.nio.file.FileSystems
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class LibraryBrowsingRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val tagsDao by bindForTest({ TagsDao(db) })
        val watchedMediaDao by bindForTest({ WatchedMediaDao(db) })

        suspend fun addLibrary(
            kind: MediaKind,
            vararg titles: String,
        ): LibraryId {
            val library = libraryDao.insertLibrary(kind).id
            val directory = libraryDao.insertDirectory(null, library, "/${library.value}").id
            titles.forEachIndexed { index, title ->
                val time = Instant.fromEpochSeconds(index.toLong())
                metadataDao.insertMetadata(
                    Metadata(
                        id = MetadataId(title),
                        title = title,
                        firstAvailableAt = Instant.parse("${1985 + index * 10}-06-01T00:00:00Z"),
                        contentRating = "PG",
                        runtime = 90.minutes,
                        createdAt = time,
                        updatedAt = time,
                        mediaKind = kind,
                        mediaType = if (kind == MediaKind.MOVIE) MediaType.MOVIE else MediaType.TV_SHOW,
                    ),
                )
                mediaLinkDao.insertLink(
                    MediaLink(
                        id = MediaLinkId(title),
                        directoryId = directory,
                        filePath = "/$title",
                        descriptor = Descriptor.VIDEO,
                        mediaKind = kind,
                        type = MediaLinkType.LOCAL,
                        createdAt = time,
                        updatedAt = time,
                        metadataId = MetadataId(title),
                        rootMetadataId = MetadataId(title),
                    ),
                )
            }
            return library
        }

        /** The token of a request is the id of its user, "stranger" may not view the collection and only "manager" may manage it. */
        fun withServer(block: suspend HttpClient.() -> Unit) =
            testApplication {
                application {
                    install(ContentNegotiation) { json(json) }
                    install(ConditionalHeaders)
                    install(Authentication) {
                        listOf(null, CHANGES).forEach { name ->
                            bearer(name) {
                                authenticate {
                                    val permissions = when (it.token) {
                                        "stranger" -> emptySet()
                                        "manager" -> setOf(Permission.ViewCollection, Permission.ManageCollection)
                                        else -> setOf(Permission.ViewCollection)
                                    }
                                    UserSession(UserId(it.token), permissions)
                                }
                            }
                        }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    val playbackStatesDao = PlaybackStatesDao(db)
                    val userStates = UserMediaStateQueries(db, metadataDao, playbackStatesDao, watchedMediaDao)
                    val queries =
                        MetadataDbQueries(db, metadataDao, tagsDao, mediaLinkDao, playbackStatesDao, watchedMediaDao, userStates)
                    routing {
                        val reader = LibraryReader(mediaLinkDao, libraryDao, FileSystems.getDefault())
                        val fs = FileSystems.getDefault()
                        val scanner = MediaFileScanner(mediaLinkDao, libraryDao, MetadataDao(db), fs, mockk(relaxed = true))
                        val maintenance =
                            LibraryMaintenance(mediaLinkDao, libraryDao, metadataDao, SettingsDao(db), scanner, mockk(), fs)
                        val filterCache = LibraryFilterCache(metadataDao, TitleChanges())
                        LibraryRoutes(reader, mockk(), queries, maintenance, UserAccessDao(db), filterCache).init(this)
                        PeopleRoutes(queries, UserAccessDao(db)).init(this)
                    }
                }
                client.block()
            }

        test("lists that didn't change are not sent again") {
            val library = addLibrary(MediaKind.MOVIE, "a").value
            withServer {
                listOf("/library", "/library/$library/filters", "/library/$library/letters").forEach { path ->
                    val etag = request(path).headers[HttpHeaders.ETag].shouldNotBeNull()

                    suspend fun requestAgain() =
                        get(path) {
                            bearerAuth("user")
                            header(HttpHeaders.IfNoneMatch, etag)
                        }
                    requestAgain().run {
                        status shouldBe HttpStatusCode.NotModified
                        bodyAsText() shouldBe ""
                    }
                    if (path == "/library") {
                        addLibrary(MediaKind.TV, "show")
                        requestAgain().status shouldBe HttpStatusCode.OK
                    }
                }
            }
        }

        test("movies are sorted, filtered and paged by the parameters") {
            val library = addLibrary(MediaKind.MOVIE, "a", "b", "c").value
            addLibrary(MediaKind.MOVIE, "other")
            val genre = tagsDao.insertTag("Drama", TagType.GENRE, null)
            tagsDao.insertMetadataGenreLink(MetadataId("b"), genre)
            withServer {
                suspend fun movies(query: String) = read<MoviesResponse>("/library/$library?$query").movies.map(Movie::title)

                movies("").shouldContainExactly("a", "b", "c")
                movies("sort=ADDED").shouldContainExactly("c", "b", "a")
                movies("sort=released&descending=false").shouldContainExactly("a", "b", "c")
                movies("genre=${genre.value}").shouldContainExactly("b")
                movies("decade=2000&contentRating=PG").shouldContainExactly("c")
                movies("contentRating=R").shouldBeEmpty()

                val page = read<MoviesResponse>("/library/$library?limit=1&offset=1&includeLinks=true")
                page.movies.map(Movie::title).shouldContainExactly("b")
                page.mediaLinks.keys shouldBe setOf(MetadataId("b"))
                page.total shouldBe 3
                page.nextOffset shouldBe 2
            }
        }

        test("values that can't be read are ignored") {
            val library = addLibrary(MediaKind.MOVIE, "a", "b").value
            withServer {
                val query = "sort=SIZE&descending=maybe&genre=&decade=nineties&contentRating=&watched=2&offset=-5&limit=-1"
                read<MoviesResponse>("/library/$library?$query").movies.map(Movie::title).shouldContainExactly("a", "b")
                read<MoviesResponse>("/library/$library?genre=unknown&decade=99999999").total shouldBe 0
            }
        }

        test("watched titles are those of the user who asks") {
            val library = addLibrary(MediaKind.MOVIE, "a", "b").value
            val (one, two) = listOf(1, 2).map(::createUserObject).onEach { UserDao(db).insertUser(it, emptySet()) }
            watchedMediaDao.markWatched(one.id, MetadataId("a"))
            withServer {
                suspend fun movies(
                    watched: Boolean,
                    user: UserId,
                ) = read<MoviesResponse>("/library/$library?watched=$watched", user.value).movies.map(Movie::title)
                movies(true, one.id).shouldContainExactly("a")
                movies(false, one.id).shouldContainExactly("b")
                movies(true, two.id).shouldBeEmpty()
            }
        }

        test("shows are paged with their total") {
            val library = addLibrary(MediaKind.TV, "a", "b", "c").value
            withServer {
                val page = read<TvShowsResponse>("/library/$library?limit=2&sort=ADDED")
                page.tvShows.map(TvShow::name).shouldContainExactly("c", "b")
                page.total shouldBe 3
                read<TvShowsResponse>("/library/$library").tvShows.size shouldBe 3
            }
        }

        test("the filters of a library lead to its titles") {
            val movies = addLibrary(MediaKind.MOVIE, "a", "b").value
            val music = addLibrary(MediaKind.MUSIC).value
            withServer {
                read<LibraryFilters>("/library/$movies/filters") shouldBe
                    LibraryFilters(
                        decades = listOf(1990, 1980),
                        contentRatings = listOf("PG"),
                        hasCollections = true,
                        hasMoreFilters = true,
                    )
                read<LibraryFilters>("/library/$music/filters") shouldBe LibraryFilters()
                request("/library/$music").status shouldBe HttpStatusCode.NotFound
                request("/library/unknown/filters").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("letters lead to the titles that the same parameters list") {
            val library = addLibrary(MediaKind.MOVIE, "Alien", "The Birds", "Blade", "Cube").value
            db.execute("UPDATE metadata SET sort_title = 'Birds, The' WHERE id = 'The Birds'")
            val genre = tagsDao.insertTag("Horror", TagType.GENRE, null)
            listOf("The Birds", "Cube").forEach { tagsDao.insertMetadataGenreLink(MetadataId(it), genre) }
            val audiobooks = addLibrary(MediaKind.AUDIOBOOK).value
            withServer {
                suspend fun letters(query: String) = read<Map<String, Int>>("/library/$library/letters?$query")

                letters("") shouldBe mapOf("A" to 0, "B" to 1, "C" to 3)
                letters("genre=${genre.value}") shouldBe mapOf("B" to 0, "C" to 1)
                letters("sort=RATING") shouldBe emptyMap()
                request("/library/$audiobooks/letters").status shouldBe HttpStatusCode.NotFound
                request("/library/unknown/letters").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("started titles and audio languages are filtered by the parameters") {
            val library = addLibrary(MediaKind.MOVIE, "a", "b").value
            val user = createUserObject(1).also { UserDao(db).insertUser(it, emptySet()) }.id
            db.execute(
                "INSERT INTO stream_encoding (id, \"index\", codec_name, type, language, media_link_id, \"default\") " +
                    "VALUES ('s', 1, 'aac', 'AUDIO', 'ger', 'b', 1)",
            )
            withServer {
                suspend fun movies(query: String) = read<MoviesResponse>("/library/$library?$query", user.value).movies.map(Movie::title)
                movies("audioLanguage=deu").shouldContainExactly("b")
                movies("isStarted=true").shouldBeEmpty()
                movies("isHdr=true").shouldBeEmpty()
                movies("isStarted=2&isHdr=&audioLanguage=").shouldContainExactly("a", "b")
            }
        }

        test("people are found with their titles") {
            addLibrary(MediaKind.MOVIE, "a", "b")
            val person = tagsDao.insertTag("Some One", TagType.PERSON, 1)
            tagsDao.insertCredits(
                listOf("a", "b").map { MetadataCredit(person, MetadataId(it), CreditType.CAST, "Role $it", order = 0, job = null) },
            )
            withServer {
                val response = read<PersonResponse>("/people/${person.value}")
                response.person.name shouldBe "Some One"
                response.movies.map(Movie::title).shouldContainExactly("b", "a")
                response.characters[MetadataId("a")] shouldBe listOf("Role a")
                request("/people/unknown").status shouldBe HttpStatusCode.NotFound
            }
        }

        test("people that only AniList knows have a page, and the cast has its languages") {
            addLibrary(MediaKind.MOVIE, "a")
            val tagsDao = TagsDao(db)
            val (original, dub) = listOf(TagId("original") to 1, TagId("dub") to 2).map { (id, anilistId) ->
                db.execute("INSERT INTO tag (id, name, type, anilist_id) VALUES (?, ?, 'PERSON', ?)", id.value, "Same Name", anilistId)
                id
            }
            tagsDao.insertCredits(
                listOf(original to "ja", dub to "en").map { (person, language) ->
                    MetadataCredit(person, MetadataId("a"), CreditType.CAST, "Aki", order = 0, language = language, characterIds = "7,8")
                },
            )
            withServer {
                val response = read<PersonResponse>("/people/${dub.value}")
                response.person shouldBe Person(dub, "Same Name", tmdbId = null, hasPicture = false)
                response.movies.map(Movie::title) shouldContainExactly listOf("a")
                response.characters[MetadataId("a")] shouldBe listOf("Aki")
                val cast = tagsDao.findCastAndCrewForMetadata(MetadataId("a")).first
                cast.map { Triple(it.person.id, it.language, it.characterIds) } shouldContainExactly
                    listOf(Triple(original, "ja", listOf("7", "8")), Triple(dub, "en", listOf("7", "8")))
            }
        }

        test("missing files are listed and removed by managers") {
            val library = addLibrary(MediaKind.MOVIE, "a", "b").value
            val folder = createTempDirectory("library").toRealPath()
            folder.resolve("other").writeText("other")
            try {
                db.execute("UPDATE directory SET file_path = ?", folder.toString())
                mediaLinkDao.markMissing(listOf("/a"), 1_000)
                // A file that is still there.
                db.execute("UPDATE media_link SET file_path = ?, missing_since = 2000 WHERE id = 'b'", "$folder/other")
                withServer {
                    val path = "/library/$library/missing"
                    read<MissingFilesResponse>(path, "manager") shouldBe MissingFilesResponse(
                        files = listOf(
                            MissingFile(MediaLinkId("b"), "$folder/other", 2_000, "b"),
                            MissingFile(MediaLinkId("a"), "/a", 1_000, "a"),
                        ),
                        total = 2,
                        keptDays = 30,
                    )
                    request(path).status shouldBe HttpStatusCode.Forbidden
                    delete(path) { bearerAuth("user") }.status shouldBe HttpStatusCode.Forbidden
                    request("/library/unknown/missing", "manager").status shouldBe HttpStatusCode.NotFound

                    val response = delete(path) { bearerAuth("manager") }.bodyAsText()
                    json.decodeFromString<RemoveMissingFilesResponse>(response) shouldBe RemoveMissingFilesResponse(removed = 1, kept = 1)
                    mediaLinkDao.findMissing().map { it.id } shouldBe listOf(MediaLinkId("b"))
                    metadataDao.find(MetadataId("a"))?.title shouldBe "a"
                }
            } finally {
                folder.toFile().deleteRecursively()
            }
        }

        test("only users who may view the collection can browse it") {
            val library = addLibrary(MediaKind.MOVIE, "a").value
            val person = tagsDao.insertTag("Some One", TagType.PERSON, 1).value
            withServer {
                listOf("/library/$library", "/library/$library/filters", "/library/$library/letters", "/people/$person").forEach { path ->
                    get(path).status shouldBe HttpStatusCode.Unauthorized
                    request(path, "stranger").status shouldBe HttpStatusCode.Forbidden
                }
            }
        }
    })

private suspend fun HttpClient.request(
    path: String,
    user: String = "user",
) = get(path) { bearerAuth(user) }

private suspend inline fun <reified T> HttpClient.read(
    path: String,
    user: String = "user",
): T = json.decodeFromString(request(path, user).bodyAsText())
