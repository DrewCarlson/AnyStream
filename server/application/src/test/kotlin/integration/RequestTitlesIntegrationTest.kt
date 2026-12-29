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

import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.createMediaRequest
import anystream.json
import anystream.models.ContentAccess
import anystream.models.DownloadClientType
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RequestProblem
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.RequestError
import anystream.models.api.RequestOptions
import anystream.models.api.RequestTitle
import anystream.models.api.TvShowResponse
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private const val MEMENTO = "wire:movie:77"
private const val THE_PITT = "wire:tv:250307"
private val ROUTES = listOf(
    "requests/search?query=Memento",
    "requests/titles/$MEMENTO",
    "requests/titles/$MEMENTO/options",
    "requests/titles/$THE_PITT",
    "requests/titles/$THE_PITT/options",
)
private const val LIBRARIES = """
/media
├── [Movies]
└── [TV]
"""

private suspend fun IntegrationTestScope.ask(
    session: String?,
    path: String,
): HttpResponse = client.get("/api/$path") { if (session != null) withSession(session) }

private suspend inline fun <reified T : Any> IntegrationTestScope.read(
    session: String,
    path: String,
): T {
    val response = ask(session, path)
    withClue(path) { response.status shouldBe HttpStatusCode.OK }
    return response.body()
}

private suspend fun HttpResponse.shouldFailWith(
    expected: HttpStatusCode,
    problem: RequestProblem,
) {
    status shouldBe expected
    body<RequestError>().problem shouldBe problem
}

/** Requests are only possible with both. No site is asked. */
private suspend fun IntegrationTestScope.setUpDownloads(admin: String) {
    val settings = DownloadClientSettings(
        type = DownloadClientType.QBITTORRENT,
        name = "Secret client",
        url = "http://client.test:8080",
        username = "admin",
    )
    client
        .post("/api/download-clients") {
            withSession(admin)
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(DownloadClientBody(settings, secret = "password")))
        }.status shouldBe HttpStatusCode.OK
    client
        .put("/api/release-providers/piratebay") {
            withSession(admin)
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ReleaseProviderBody(ReleaseProviderSettings(isEnabled = true), null)))
        }.status shouldBe HttpStatusCode.OK
}

class RequestTitlesIntegrationTest :
    FunSpec({
        test("a user finds new titles and sees what can be requested") {
            integrationTest(LIBRARIES) {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                // Nothing could be downloaded yet.
                read<List<RequestTitle>>(viewer, ROUTES.first()).shouldBeEmpty()
                read<RequestOptions>(viewer, "requests/titles/$MEMENTO/options").canRequest shouldBe false

                setUpDownloads(admin)
                val found = read<List<RequestTitle>>(viewer, ROUTES.first())
                found.take(2).map { it.mediaKind } shouldBe listOf(MediaKind.MOVIE, MediaKind.TV)
                found.first().run {
                    remoteId shouldBe MEMENTO
                    title shouldBe "Memento"
                    metadataId.shouldBeNull()
                    posterUrl.shouldNotBeNull()
                }
                found.groupBy { it.mediaKind }.values.all { it.size <= 20 } shouldBe true
                (read<MediaLookupResponse>(viewer, "requests/titles/$MEMENTO") as MovieResponse).run {
                    movie.id shouldBe MetadataId(MEMENTO)
                    extras.genreNames shouldBe listOf("Mystery", "Thriller")
                }
                (read<MediaLookupResponse>(viewer, "requests/titles/$THE_PITT") as TvShowResponse).seasons.shouldNotBeEmpty()
                read<RequestOptions>(viewer, "requests/titles/$MEMENTO/options") shouldBe
                    RequestOptions(canRequest = true, needsApproval = true)
                read<RequestOptions>(viewer, "requests/titles/$THE_PITT/options").run {
                    canRequest shouldBe true
                    latestSeason.shouldNotBeNull().episodeCount shouldBe 15
                    allEpisodes.shouldNotBeNull().isHere shouldBe false
                }
                read<RequestOptions>(admin, "requests/titles/$MEMENTO/options").needsApproval shouldBe false
                // Looking at them adds nothing.
                MetadataDao(db).count() shouldBe 0

                ask(viewer, "requests/search").status shouldBe HttpStatusCode.UnprocessableEntity
                ask(viewer, "requests/search?query=%20").status shouldBe HttpStatusCode.UnprocessableEntity
                listOf("requests/titles/unknown", "requests/titles/$THE_PITT-1", "requests/titles/other:movie:1").forEach { path ->
                    listOf(path, "$path/options").forEach {
                        withClue(it) { ask(viewer, it).shouldFailWith(HttpStatusCode.NotFound, RequestProblem.TITLE_NOT_FOUND) }
                    }
                }
            }
        }

        test("only those who can watch find titles") {
            integrationTest(LIBRARIES) {
                val admin = signupAdmin()
                setUpDownloads(admin)
                val downloader = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                val key = client
                    .post("/api/api-keys") {
                        withSession(signupInvited(admin, "viewer", ContentAccess.All))
                        contentType(ContentType.Application.Json)
                        setBody(json.encodeToString(CreateApiKeyBody("Dashboard", isReadOnly = true)))
                    }.body<CreateApiKeyResponse>()
                    .key
                ROUTES.forEach { path ->
                    withClue(path) {
                        ask(null, path).status shouldBe HttpStatusCode.Unauthorized
                        ask(downloader, path).status shouldBe HttpStatusCode.Forbidden
                        client.get("/api/$path") { header(API_KEY_HEADER, key) }.status shouldBe HttpStatusCode.OK
                    }
                }
            }
        }

        test("a title above the age limit is answered like one that doesn't exist") {
            integrationTest(
                LIBRARIES,
                wireHandler = { request -> if (request.url.encodedPath == "/movie/404") respondError(HttpStatusCode.NotFound) else null },
            ) {
                val admin = signupAdmin()
                setUpDownloads(admin)
                val child = signupInvited(admin, "child", ContentAccess(maxAge = 12))
                val missing = ask(child, "requests/titles/wire:movie:404")
                missing.shouldFailWith(HttpStatusCode.NotFound, RequestProblem.TITLE_NOT_FOUND)

                suspend fun shouldKnowNothing() {
                    read<List<RequestTitle>>(child, ROUTES.first()).shouldBeEmpty()
                    ROUTES.drop(1).forEach { path ->
                        withClue(path) {
                            val hidden = ask(child, path)
                            hidden.status shouldBe missing.status
                            hidden.bodyAsText() shouldBe missing.bodyAsText()
                            hidden.headers.names() shouldBe missing.headers.names()
                        }
                    }
                }
                shouldKnowNothing()
                // Nothing else is said when the server has it.
                val movie = TestLibrary(db).addMovie("hidden", minAge = 17)
                db.execute("UPDATE metadata SET remote_id = ? WHERE id = ?", MEMENTO, movie.value)
                shouldKnowNothing()
                ask(child, "requests/titles/hidden/options").shouldFailWith(HttpStatusCode.NotFound, RequestProblem.TITLE_NOT_FOUND)

                val adult = signupInvited(admin, "adult", ContentAccess(maxAge = 18))
                read<List<RequestTitle>>(adult, ROUTES.first()).map { it.remoteId } shouldContainAll listOf(MEMENTO, THE_PITT)
            }
        }

        test("a title in a hidden library is answered like one that isn't here") {
            integrationTest(LIBRARIES) {
                val admin = signupAdmin()
                setUpDownloads(admin)
                val library = TestLibrary(db)
                val folder = library.addDirectory(MediaKind.MOVIE)
                val viewer = signupInvited(admin, "viewer", ContentAccess(setOf(folder.libraryId)))
                val routes = listOf("requests/search?query=Memento", "requests/titles/$MEMENTO", "requests/titles/$MEMENTO/options")

                suspend fun answers() = routes.map { ask(viewer, it).bodyAsText() }
                val before = answers()
                val movie = library.addMovie("hidden", minAge = 17)
                db.execute("UPDATE metadata SET remote_id = ? WHERE id = ?", MEMENTO, movie.value)
                MediaRequestDao(db).create(createMediaRequest(currentUserId(admin), MEMENTO), dailyLimit = null)
                answers() shouldBe before

                // Those who can see it get its page, but never its files here.
                val page = ask(signupInvited(admin, "other", ContentAccess.All), "requests/titles/$MEMENTO").bodyAsText()
                (json.decodeFromString<MediaLookupResponse>(page) as MovieResponse).run {
                    this.movie.id shouldBe movie
                    mediaLinks.shouldBeEmpty()
                }
                val file = db.fetchValue("SELECT file_path FROM media_link WHERE metadata_id = 'hidden'").toString()
                page shouldNotContain file
            }
        }

        test("a provider that can't be reached is an error for everybody") {
            integrationTest(LIBRARIES, wireHandler = { respondError(HttpStatusCode.ServiceUnavailable) }) {
                val admin = signupAdmin()
                setUpDownloads(admin)
                listOf(ContentAccess.All, ContentAccess(maxAge = 12)).forEachIndexed { index, access ->
                    val viewer = signupInvited(admin, "viewer$index", access)
                    ROUTES.forEach { path ->
                        withClue(path) { ask(viewer, path).shouldFailWith(HttpStatusCode.BadGateway, RequestProblem.PROVIDER_UNREACHABLE) }
                    }
                }
            }
        }
    })
