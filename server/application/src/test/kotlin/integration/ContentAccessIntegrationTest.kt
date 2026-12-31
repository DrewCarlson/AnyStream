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

import anystream.config.getPath
import anystream.db.AudiobookDao
import anystream.db.CollectionDao
import anystream.db.MediaLinkDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.MusicListenDao
import anystream.db.MusicPlaylistDao
import anystream.db.PlaylistDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.db.WatchlistDao
import anystream.db.createMediaRequest
import anystream.jobs.PreviewStore
import anystream.json
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.models.CollectionId
import anystream.models.ContentAccess
import anystream.models.CreditType
import anystream.models.ImageType
import anystream.models.InviteCode
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataCredit
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlaybackRequest
import anystream.models.TagId
import anystream.models.TagType
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.CollectionFilter
import anystream.models.api.CreateInviteBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateUserBody
import anystream.models.api.ManagedUser
import anystream.models.api.RequestsResponse
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.http.isSuccess
import io.ktor.server.application.Application
import io.ktor.server.application.plugin
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.RoutingRoot
import io.ktor.websocket.send
import kotlinx.coroutines.withTimeout
import org.jooq.DSLContext
import kotlin.io.path.writeBytes
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val HIDDEN = "hidden"
private const val PERSON_IMAGE = "https://image.invalid/person.jpg"

class ContentAccessIntegrationTest :
    FunSpec({
        test("no GET route shows a hidden id to a restricted user").config(timeout = 4.minutes) {
            // It sends thousands of requests.
            integrationTest(
                timeout = 4.minutes,
                httpHandler = { request ->
                    respond("image", headers = headersOf(HttpHeaders.ContentType, "image/jpeg")).takeIf {
                        PERSON_IMAGE ==
                            request.url.toString()
                    }
                },
            ) {
                val admin = signupAdmin()
                val content = addContent()
                val routes = server.findGetRoutes()
                routes.shouldContainAll(
                    listOf(
                        "/api/home",
                        "/api/home/random",
                        "/api/media/{metadataId}",
                        "/api/media/{metadataId}/files",
                        "/api/image/{imageKey}/{imageType}.jpg",
                        "/api/library/{libraryId}/filters",
                        "/api/history",
                        "/api/history/stats",
                        "/api/new-episodes",
                        "/api/new-episodes/upcoming",
                        "/api/calendar",
                        "/api/problems",
                        "/api/requests",
                        "/api/requests/{id}",
                        "/api/requests/all",
                        "/api/playlists",
                        "/api/collections",
                        "/api/collections/{collectionId}",
                        "/api/playlists/{playlistId}",
                        "/api/music/albums/{albumId}",
                        "/api/music/artists/{artistId}",
                        "/api/music/tracks/{mediaLinkId}/lyrics",
                        "/api/music/library/{libraryId}/albums",
                        "/api/music/library/{libraryId}/artists",
                        "/api/music/library/{libraryId}/listens",
                        "/api/music/mix",
                        "/api/music/playlists",
                        "/api/music/playlists/{playlistId}",
                        "/api/audiobooks/library/{libraryId}",
                        "/api/audiobooks/{bookId}",
                        "/api/books/{bookId}",
                        "/api/books/library/{libraryId}",
                        "/api/books/library/{libraryId}/series",
                        "/api/admin/backups/{name}",
                        "/api/admin/logs",
                        "/api/admin/playback-stats",
                        "/api/statistics/overview",
                        "/api/statistics/titles/{metadataId}",
                        "/api/statistics/plays",
                        "/api/admin/statistics/overview",
                    ),
                )

                val libraryIds = setOf(content.visibleLibrary, content.showLibrary, content.musicLibrary) +
                    setOf(content.audiobookLibrary, content.bookLibrary)
                val restricted = signupInvited(admin, "restricted", ContentAccess(libraryIds, maxAge = 12))
                val unlimited = signupInvited(admin, "unlimited", ContentAccess.All)
                val (restrictedPlaylists, unlimitedPlaylists) = listOf(restricted, unlimited).map { content.addHistory(currentUserId(it)) }

                val otherRequest = client
                    .get("/api/requests") { withSession(unlimited) }
                    .body<RequestsResponse>()
                    .requests
                    .first()
                    .id
                client
                    .get("/api/requests") { withSession(restricted) }
                    .body<RequestsResponse>()
                    .requests
                    .forEach { request ->
                        val body = client.get("/api/requests/${request.id}") { withSession(restricted) }.bodyAsText()
                        content.hiddenIds.filter { it in body }.shouldBeEmpty()
                    }

                val shown = crawl(routes, content, restricted, restrictedPlaylists)
                shown.filter { (_, body) -> body.contains(HIDDEN) || content.hiddenIds.any { it in body } }.map { it.first }.shouldBeEmpty()
                // An empty answer is as good as none.
                shown
                    .filter { (path, body) ->
                        content.hiddenIds.any { it in path } &&
                            body !in setOf("[]", "{}", "null", """{"videos":[]}""")
                    }.map { it.first }
                    .shouldBeEmpty()
                shown.map { it.first }.filter { it.startsWith("/api/admin/") }.shouldBeEmpty()
                shown.flatMap { (path, body) -> content.visibleIds.filter { it in body || it in path } }.toSet() shouldBe content.visibleIds

                // The same requests would have found them.
                val everything = crawl(routes, content, unlimited, unlimitedPlaylists)
                withClue("ids that no route shows") {
                    content.hiddenIds.filter { id -> everything.none { (_, body) -> id in body } }.shouldBeEmpty()
                }
                everything.map { it.first }.shouldContainAll(
                    listOf(
                        "/api/media/hidden-by-age",
                        "/api/playlists/${unlimitedPlaylists.first()}",
                        "/api/music/playlists/${unlimitedPlaylists.last()}",
                        "/api/collections/${content.hiddenCollection}",
                        "/api/playlists/${content.hiddenCollection}",
                        "/api/image/hidden-by-age/poster.jpg",
                        "/api/image/${content.hiddenPerson}/people.jpg",
                        "/api/image/previews/${content.hiddenFile}",
                    ),
                )

                // Playing is refused before the file is opened, which doesn't exist.
                startPlayback(restricted, content.hiddenFile) shouldBe "This title isn't available"
                startPlayback(unlimited, content.hiddenFile) shouldBe "The file is missing or can't be read"
                startPlayback(restricted, content.visibleFile) shouldBe "The file is missing or can't be read"

                listOf(
                    "media/hidden-by-age/watched" to HttpMethod.Put,
                    "media/hidden-by-age/watched" to HttpMethod.Delete,
                    "media/hidden-by-age/progress" to HttpMethod.Delete,
                    "media/hidden-by-age/progress" to HttpMethod.Put,
                    "media/hidden-show/shuffle" to HttpMethod.Get,
                    "statistics/titles/hidden-by-age" to HttpMethod.Get,
                    "statistics/titles/hidden-by-library" to HttpMethod.Get,
                    "home/rows/collection:${content.hiddenCollection}" to HttpMethod.Put,
                    "home/rows/playlist:${unlimitedPlaylists.first()}" to HttpMethod.Put,
                    "requests/$otherRequest" to HttpMethod.Get,
                    "requests/$otherRequest" to HttpMethod.Delete,
                    "watchlist/hidden-by-age" to HttpMethod.Put,
                    "watchlist/hidden-by-age" to HttpMethod.Delete,
                    "new-episodes/shows/hidden-show" to HttpMethod.Put,
                    "new-episodes/shows/hidden-show" to HttpMethod.Delete,
                ).forEach { (path, method) ->
                    client
                        .get("/api/$path") {
                            this.method = method
                            withSession(restricted)
                        }.status shouldBe HttpStatusCode.NotFound
                }
                client
                    .put("/api/media/hidden-by-age/rating") {
                        withSession(restricted)
                        contentType(ContentType.Application.Json)
                        setBody("""{"value":5}""")
                    }.status shouldBe HttpStatusCode.NotFound
            }
        }

        test("without a session there are the pictures that every user can see") {
            integrationTest {
                val admin = signupAdmin()
                val content = addContent()
                val visible = "/api/image/visible/poster.jpg"
                val hidden = listOf("/api/image/hidden-by-age/poster.jpg", "/api/image/previews/${content.hiddenFile}")

                suspend fun statuses(paths: List<String>) = paths.map { client.get(it).status }.distinct().single()
                statuses(hidden + visible) shouldBe HttpStatusCode.OK

                val limits = ContentAccess(setOf(content.visibleLibrary), maxAge = 12)
                // The limits of administrators don't apply.
                signup("manager", createInvite(admin, limits, Permission.Global))
                statuses(hidden + visible) shouldBe HttpStatusCode.OK

                val restricted = signupInvited(admin, "restricted", limits)
                statuses(listOf(visible)) shouldBe HttpStatusCode.OK
                statuses(hidden) shouldBe HttpStatusCode.NotFound
                client.get(hidden.first()) { withSession(restricted) }.run {
                    status shouldBe HttpStatusCode.NotFound
                    // It can be there a moment later.
                    headers[HttpHeaders.CacheControl] shouldBe "no-store"
                }
                client.get(hidden.first()) { withSession(admin) }.status shouldBe HttpStatusCode.OK
            }
        }

        test("browsers send the session of pictures as a cookie, next to those of other servers on the host") {
            integrationTest {
                val admin = signupAdmin()
                addContent()
                val restricted = signupInvited(admin, "restricted", ContentAccess(maxAge = 12))
                val hidden = "/api/image/hidden-by-age/poster.jpg"

                suspend fun getWithCookies(
                    path: String,
                    vararg tokens: String,
                ) = client.get(path) {
                    val cookies = tokens.mapIndexed { index, token -> "${IntegrationTestScope.SESSION_HEADER}-888$index=$token" }
                    header(HttpHeaders.Cookie, cookies.joinToString("; "))
                }
                listOf(
                    arrayOf(admin),
                    arrayOf("foreign", admin),
                    arrayOf(admin, "foreign"),
                    arrayOf(restricted, admin),
                    arrayOf(admin, restricted),
                ).forEach { tokens ->
                    getWithCookies(hidden, *tokens).run {
                        status shouldBe HttpStatusCode.OK
                        headers[HttpHeaders.CacheControl]!! shouldStartWith "private,"
                    }
                }
                listOf("foreign", restricted).forEach { getWithCookies(hidden, it).status shouldBe HttpStatusCode.NotFound }
                // Other sites could make a browser send it.
                getWithCookies("/api/home", admin).status shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("titles are only shown with the permission to watch") {
            integrationTest {
                val admin = signupAdmin()
                addContent()
                val session = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                listOf(
                    "home",
                    "home/watching",
                    "home/popular",
                    "history",
                    "history/stats",
                    "statistics/overview",
                    "new-episodes",
                    "new-episodes/upcoming",
                    "new-episodes/calendar",
                    "calendar",
                    "problems",
                    "playlists",
                    "music/playlists",
                    "collections",
                    "library",
                    "media/visible",
                    "media/visible/theme",
                ).forEach { path ->
                    withClue(path) { client.get("/api/$path") { withSession(session) }.status shouldBe HttpStatusCode.Forbidden }
                }
            }
        }

        test("administrators change what a user can see, which applies at once") {
            integrationTest {
                val admin = signupAdmin()
                val content = addContent()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val viewerId = currentUserId(viewer)
                val path = "/api/users/$viewerId/access"

                suspend fun change(
                    session: String,
                    body: String,
                    path: String = "/api/users/$viewerId/access",
                ) = client
                    .put(path) {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }.status

                suspend fun canSee(id: String) = client.get("/api/media/$id") { withSession(viewer) }.status == HttpStatusCode.OK

                change(viewer, "{}") shouldBe HttpStatusCode.Forbidden
                client.get(path) { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                change(admin, """{"maxAge":-1}""") shouldBe HttpStatusCode.UnprocessableEntity
                change(admin, """{"maxAge":99}""") shouldBe HttpStatusCode.UnprocessableEntity
                change(admin, "[]") shouldBe HttpStatusCode.UnprocessableEntity
                change(admin, "{}", "/api/users/unknown/access") shouldBe HttpStatusCode.NotFound
                canSee("hidden-by-age") shouldBe true

                val access = ContentAccess(setOf(content.visibleLibrary), maxAge = 12, allowsUnrated = true)
                change(admin, json.encodeToString(access)) shouldBe HttpStatusCode.OK
                client.get(path) { withSession(admin) }.body<ContentAccess>() shouldBe access
                client
                    .get("/api/users/admin") { withSession(admin) }
                    .body<List<ManagedUser>>()
                    .single { it.user.id == viewerId }
                    .access shouldBe access
                canSee("hidden-by-age") shouldBe false
                canSee("hidden-unrated") shouldBe true
                canSee("visible") shouldBe true

                change(admin, "{}") shouldBe HttpStatusCode.OK
                canSee("hidden-by-age") shouldBe true
            }
        }

        test("an invite has the limits of its user") {
            integrationTest {
                val admin = signupAdmin()
                val access = ContentAccess(setOf(addContent().visibleLibrary), maxAge = 12)
                val invite = createInvite(admin, access)

                client
                    .get("/api/users/invite") { withSession(admin) }
                    .body<List<InviteCode>>()
                    .single()
                    .access shouldBe access
                val viewer = currentUserId(signup("viewer", invite))
                client.get("/api/users/$viewer/access") { withSession(admin) }.body<ContentAccess>() shouldBe access

                client
                    .post("/api/users/invite") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(CreateInviteBody(setOf(Permission.ViewCollection), ContentAccess(maxAge = 99)))
                    }.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }
    })

private class Content(
    private val library: TestLibrary,
    private val watched: WatchedMediaDao,
    private val db: DSLContext,
    private val watchlist: WatchlistDao,
    private val playlists: PlaylistDao,
    val visibleLibrary: LibraryId,
    val showLibrary: LibraryId,
    val musicLibrary: LibraryId,
    val audiobookLibrary: LibraryId,
    val bookLibrary: LibraryId,
    val visibleFile: MediaLinkId,
    val hiddenFile: MediaLinkId,
    val hiddenPerson: TagId,
    val hiddenCollection: CollectionId,
    val hiddenIds: Set<String>,
    val visibleIds: Set<String>,
) {
    /** The user has started, watched and listed something of every title. Returns their playlists of videos and of music. */
    suspend fun addHistory(user: UserId): List<UserListId> {
        listOf("visible", "visible-show-s1e2", "hidden-by-age", "hidden-by-library", "hidden-unrated", "hidden-show-s1e2").forEach {
            library.addPosition(user, MetadataId(it), 20.minutes)
        }
        listOf("visible-show-s1e1", "hidden-show-s1e1", "hidden-by-age").forEach { watched.markWatched(user, MetadataId(it)) }
        // Watching follows the shows, whose other episodes arrived just now.
        db.execute("UPDATE show_follow SET since_at = 0")
        db.execute("UPDATE media_link SET first_ready_at = ?", System.currentTimeMillis())
        (visibleIds + hiddenIds).filter { it.startsWith("visible") || it.startsWith(HIDDEN) }.forEach { id ->
            db.execute(
                "INSERT INTO playback_history (user_id, media_link_id, metadata_id, title, started_at, watched_ms, is_complete) " +
                    "VALUES (?, '', ?, ?, '2026-01-01T00:00:00Z', 60000, 0)",
                user.value,
                id,
                id,
            )
            db.execute(
                "INSERT INTO problem_report (user_id, type, message, metadata_id, title, created_at) " +
                    "VALUES (?, 'OTHER', 'Text', ?, ?, '2026-01-01T00:00:00Z')",
                user.value,
                id,
                id,
            )
        }
        // Asked for by themselves, so they know its name, but not that the server has it.
        listOf("hidden-by-library", "hidden-by-age", "visible").forEachIndexed { index, id ->
            val request = createMediaRequest(user, "wire:movie:${900 + index}")
            MediaRequestDao(db).create(request.copy(title = "Requested", metadataId = MetadataId(id)), dailyLimit = null)
        }
        listOf("visible", "visible-show", "hidden-by-age", "hidden-by-library", "hidden-unrated", "hidden-show").forEach {
            watchlist.add(user, MetadataId(it), ContentAccess.All)
        }
        val files = MediaLinkDao(db)
        listOf("visible-audiobook", "hidden-audiobook", "hidden-other-audiobook").forEach { id ->
            val file = files.findByMetadataId(MetadataId(id), ContentAccess.All).first().id
            AudiobookDao(db, TagsDao(db), files).savePosition(user, file, 20.minutes, startsBook = true)
        }
        val playlist = playlists.create(user, "Playlist").id
        listOf("visible", "visible-show", "hidden-by-age", "hidden-by-library", "hidden-unrated", "hidden-show").forEach {
            playlists.add(user, playlist, MetadataId(it), ContentAccess.All)
        }
        val music = MusicDao(db, MetadataDao(db), TagsDao(db), files)
        listOf("visible-album-1", "hidden-album-1", "hidden-other-album-1").forEach { id ->
            val file = files.findByMetadataId(MetadataId(id), ContentAccess.All).single().id
            MusicListenDao(db, music).insert(user, file, Clock.System.now(), 2.minutes)
        }
        val musicPlaylists = MusicPlaylistDao(db, music)
        val musicPlaylist = musicPlaylists.create(user, "Music").id
        listOf("visible-album", "hidden-album", "hidden-other-album").forEach {
            musicPlaylists.add(user, musicPlaylist, MetadataId(it), ContentAccess.All)
        }
        return listOf(playlist, musicPlaylist)
    }
}

/** Movies and shows that a user up to 12 years can and can't see, connected in every way that the server knows. */
private suspend fun IntegrationTestScope.addContent(): Content {
    val library = TestLibrary(db)
    val files = MediaLinkDao(db)
    val tags = TagsDao(db)
    val images = MetadataImageStore(getPath("/anystream"), db)
    val previews = PreviewStore(getPath("/anystream"))

    suspend fun files(vararg ids: String) = ids.flatMap { files.findByMetadataId(MetadataId(it), ContentAccess.All) }.map { it.id }

    val visible = library.addMovie("visible", minAge = 12)
    library.addShow("visible-show", mapOf(1 to 3), minAge = 6)
    val byAge = library.addMovie("hidden-by-age", minAge = 18)
    library.addMovie("hidden-unrated")
    val hiddenShow = library.addShow("hidden-show", mapOf(1 to 3), minAge = 18)
    library.addAlbum("visible-album", minAge = 6)
    library.addAlbum("hidden-album", minAge = 18)
    library.addAlbum("hidden-other-album", artist = "visible-album-artist", minAge = 6, directory = library.addDirectory(MediaKind.MUSIC))
    library.addAudiobook("visible-audiobook", minAge = 6)
    library.addAudiobook("hidden-audiobook", minAge = 18)
    library.addAudiobook("hidden-other-audiobook", minAge = 6, directory = library.addDirectory(MediaKind.AUDIOBOOK))
    library.addBook("visible-book", series = "visible-series", minAge = 6)
    library.addBook("hidden-book", series = "hidden-series", minAge = 18)
    val otherLibrary = library.addDirectory(MediaKind.MOVIE)
    // Everything comes out today.
    db.execute("UPDATE metadata SET first_available_at = strftime('%Y-%m-%dT00:00:00Z', 'now')")
    listOf("visible", "hidden-by-age", "hidden-unrated").forEach {
        db.execute("INSERT INTO title_release_date (metadata_id, type, country, date) VALUES (?, 'DIGITAL', '', date('now', '+1 day'))", it)
    }
    val visibleFiles = files("visible", "visible-show-s1e1", "visible-show-s1e2", "visible-show-s1e3") +
        files("visible-album-1", "visible-audiobook", "visible-book")
    val byLibrary = library.addMovie("hidden-by-library", hasFile = false, minAge = 0)
    val hiddenCopies = listOf(byLibrary, visible).map { library.addFile(it, directory = otherLibrary) }
    val double = library.addFile(listOf(MetadataId("hidden-show-s1e1"), MetadataId("hidden-show-s1e2")), hiddenShow)
    val visibleExtras = listOf("visible", "visible-show").map { library.addExtra(MetadataId(it)) }
    val hiddenExtras = listOf(byAge, hiddenShow).map { library.addExtra(it) }
    val hiddenFiles = hiddenCopies + double + hiddenExtras +
        files("hidden-by-age", "hidden-unrated", "hidden-show-s1e2", "hidden-show-s1e3", "hidden-album-1", "hidden-other-album-1") +
        files("hidden-audiobook", "hidden-other-audiobook", "hidden-book")

    listOf("visible", "hidden-by-age", "hidden-by-library", "visible-show", "hidden-show", "visible-album", "hidden-album").forEach { id ->
        images.save(MetadataId(id), ImageType.POSTER, ProviderImageBytes(byteArrayOf(1), "image/jpeg"), ProviderId("wire"), null)
        db.execute("UPDATE metadata SET remote_id = ?, content_rating = ? WHERE id = ?", "wire:movie:$id", "$id-rating", id)
    }
    listOf(visibleFiles.first(), hiddenFiles.first()).forEach { previews.prepare(it).writeBytes(byteArrayOf(1)) }
    listOf("hidden-by-age", "hidden-by-library").forEachIndexed { index, id ->
        db.execute(
            "INSERT INTO metadata_recommendation (metadata_id, remote_id, position) VALUES ('visible', ?, ?)",
            "wire:movie:$id",
            index,
        )
    }

    suspend fun addPerson(
        name: String,
        tmdbId: Int,
        titles: List<MetadataId>,
    ): TagId {
        val id = tags.insertTag(name, TagType.PERSON, tmdbId)
        db.execute("UPDATE tag SET profile_image_url = ? WHERE id = ?", PERSON_IMAGE, id.value)
        tags.insertCredits(titles.map { MetadataCredit(id, it, CreditType.CAST, "", 0, null) })
        return id
    }
    val person = addPerson("visible person", 1, listOf(visible, byAge, byLibrary, hiddenShow))
    val hiddenPerson = addPerson("hidden person", 2, listOf(byAge, byLibrary, hiddenShow))
    val hiddenGenre = tags.insertTag("hidden genre", TagType.GENRE, 3)
    tags.insertMetadataGenreLink(byAge, hiddenGenre)

    val collections = CollectionDao(db)

    suspend fun addCollection(
        name: String,
        vararg titles: String,
    ): CollectionId {
        val id = collections.create(name, description = "About $name", filter = null)
        titles.forEach { collections.add(id, MetadataId(it)) }
        return id
    }

    fun addSeries(
        name: String,
        vararg movies: String,
    ): CollectionId {
        db.execute("INSERT INTO metadata_collection (id, remote_id, name) VALUES (?, ?, ?)", name, name, name)
        movies.forEach {
            db.execute("INSERT INTO metadata_collection_item (collection_id, remote_id) VALUES (?, ?)", name, "wire:movie:$it")
        }
        return CollectionId(name)
    }

    addSeries("series", "visible", "hidden-by-age", "hidden-by-library")
    val visibleLibrary = library.libraryId(MediaKind.MOVIE)
    val hiddenCollection = addCollection("hidden collection", "hidden-by-age", "hidden-show")
    val hiddenCollections = listOf(
        hiddenCollection,
        addSeries("hidden-series", "hidden-by-age", "hidden-by-library"),
        collections.create("hidden filter", null, CollectionFilter(otherLibrary.libraryId, LibraryQuery())),
        collections.create("hidden age", null, CollectionFilter(visibleLibrary, LibraryQuery(contentRating = "hidden-by-age-rating"))),
    )
    val visibleCollections = listOf(
        addCollection("visible collection", "visible", "visible-show", "hidden-by-age", "hidden-by-library", "hidden-show"),
        collections.create("visible filter", null, CollectionFilter(visibleLibrary, LibraryQuery())),
    )
    val showLibrary = library.libraryId(MediaKind.TV)
    val musicLibrary = library.libraryId(MediaKind.MUSIC)
    val audiobookLibrary = library.libraryId(MediaKind.AUDIOBOOK)
    val bookLibrary = library.libraryId(MediaKind.BOOK)
    val hiddenTitles = listOf("hidden-by-age", "hidden-unrated", "hidden-by-library", "hidden-show", "hidden-show-s1") +
        (1..3).map { "hidden-show-s1e$it" } +
        listOf("hidden-album", "hidden-album-1", "hidden-album-artist", "hidden-other-album", "hidden-other-album-1") +
        listOf("hidden-audiobook", "hidden-other-audiobook", "hidden-book") +
        // Only the history knows it.
        "hidden-gone"
    return Content(
        library = library,
        watched = WatchedMediaDao(db),
        db = db,
        watchlist = WatchlistDao(db),
        playlists = PlaylistDao(db),
        visibleLibrary = visibleLibrary,
        showLibrary = showLibrary,
        musicLibrary = musicLibrary,
        audiobookLibrary = audiobookLibrary,
        bookLibrary = bookLibrary,
        visibleFile = visibleFiles.first(),
        hiddenFile = hiddenFiles.first(),
        hiddenPerson = hiddenPerson,
        hiddenCollection = hiddenCollection,
        hiddenIds = hiddenTitles.toSet() + hiddenFiles.map { it.value } + hiddenCollections.map { it.value } +
            listOf(checkNotNull(otherLibrary.libraryId).value, otherLibrary.id.value, hiddenPerson.value, hiddenGenre.value),
        visibleIds =
            setOf(
                "visible",
                "visible-show",
                "visible-show-s1",
                "visible-show-s1e3",
                "visible-album",
                "visible-album-1",
                "visible-album-artist",
                visibleLibrary.value,
                showLibrary.value,
                musicLibrary.value,
                audiobookLibrary.value,
                bookLibrary.value,
                "visible-audiobook",
                "visible-book",
                person.value,
            ) +
                (visibleFiles + visibleExtras).map { it.value } +
                visibleCollections.map { it.value },
    )
}

/** The paths of all GET routes, those of websockets as well. */
private fun Application.findGetRoutes(): List<String> {
    fun RoutingNode.find(path: String): List<String> {
        val ownPath = when (val selector = selector) {
            is PathSegmentConstantRouteSelector -> "$path/${selector.value}"
            is PathSegmentParameterRouteSelector -> "$path/${selector.prefix.orEmpty()}{${selector.name}}${selector.suffix.orEmpty()}"
            else -> path
        }
        val isGet = (selector as? HttpMethodRouteSelector)?.method == HttpMethod.Get
        return listOf(ownPath).filter { isGet } + children.flatMap { it.find(ownPath) }
    }
    return plugin(RoutingRoot).find("").distinct().filter { it.startsWith("/api/") }
}

private val PARAMETER = Regex("\\{[^}]+}")

/** Returns the paths and bodies of all answers. The first parameter of a path is every id, others are also words that routes know. */
private suspend fun IntegrationTestScope.crawl(
    routes: List<String>,
    content: Content,
    session: String,
    playlists: List<UserListId>,
): List<Pair<String, String>> {
    val ids = content.visibleIds + content.hiddenIds + playlists.map { it.value }
    val words = ImageType.entries.map { it.name.lowercase() } + listOf("people", "video.mkv", "0") + content.hiddenIds.take(1)
    val queries = listOf("visible", HIDDEN).map { "query=$it&includeLinks=true&includeMetadata=true&limit=50" }
    val client = app.createClient { followRedirects = false }
    return routes
        .flatMap { route ->
            val hasParameter = PARAMETER in route
            var paths = if (hasParameter) ids.map { route.replaceFirst(PARAMETER, it) } else listOf(route)
            while (paths.any { PARAMETER in it }) {
                paths = paths.flatMap { path -> words.map { path.replaceFirst(PARAMETER, it) } }
            }
            paths.flatMap { path -> (if (hasParameter) queries.take(1) else queries).map { path to it } }
        }.mapNotNull { (path, query) ->
            val response = client.get("$path?$query") { withSession(session) }
            if (response.status.isSuccess()) path to response.bodyAsText() else null
        }
}

/** Returns why it didn't start. */
private suspend fun IntegrationTestScope.startPlayback(
    session: String,
    file: MediaLinkId,
): String {
    val socket = app.createClient { install(WebSockets) }.webSocketSession("/api/ws/stream/$file/state")
    socket.send(session)
    socket.send(json.encodeToString(PlaybackRequest()))
    return withTimeout(5.seconds) { socket.closeReason.await() }.shouldNotBeNull().message
}

internal suspend fun IntegrationTestScope.createInvite(
    admin: String,
    access: ContentAccess,
    permission: Permission = Permission.ViewCollection,
): InviteCode =
    client
        .post("/api/users/invite") {
            withSession(admin)
            contentType(ContentType.Application.Json)
            setBody(CreateInviteBody(setOf(permission), access))
        }.body()

internal suspend fun IntegrationTestScope.signup(
    username: String,
    invite: InviteCode,
): String {
    val response: HttpResponse = client.post("/api/users") {
        contentType(ContentType.Application.Json)
        setBody(CreateUserBody(username, "supersecret", invite.secret))
    }
    return checkNotNull(response.headers[IntegrationTestScope.SESSION_HEADER])
}

internal suspend fun IntegrationTestScope.signupInvited(
    admin: String,
    username: String,
    access: ContentAccess,
): String = signup(username, createInvite(admin, access))

internal suspend fun IntegrationTestScope.currentUserId(session: String): UserId =
    client
        .get("/api/users/session") { withSession(session) }
        .body<CreateSessionResponse.Success>()
        .user.id
