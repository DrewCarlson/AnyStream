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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.search.ReleaseSearches
import anystream.data.UserSession
import anystream.db.ACQUISITION_TIME
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindPooledTestDatabase
import anystream.json
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.ReleaseSearchId
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.MediaRequest
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.RequestError
import anystream.models.api.RequestReview
import anystream.models.api.RequestTarget
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestsCount
import anystream.models.api.RequestsResponse
import anystream.models.api.RequestsResult
import anystream.models.api.RequestsToReviewResponse
import anystream.models.api.SeenRequestsBody
import anystream.models.api.StopRequestsBody
import anystream.service.requests.RequestFixture
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import kotlin.time.Duration.Companion.hours

private const val MANAGER = "manager"
private const val VIEWER = "viewer"
private const val OTHER = "other-viewer"

/** Signed in, but may not watch anything. */
private const val NOBODY = "nobody"

class RequestRoutesTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val fs by bindFileSystem()
        val fixture by bindForTest({ RequestFixture(db, fs, ACQUISITION_TIME) }, { it.close() })
        val searches by bindForTest({ mockk<ReleaseSearches>() })

        beforeTest {
            listOf(MANAGER, VIEWER, OTHER, NOBODY).forEach { fixture.addUser(it) }
            fixture.setUp()
        }

        class Client(
            val http: HttpClient,
        ) {
            suspend fun send(
                method: HttpMethod,
                path: String,
                body: Any? = null,
                user: String? = VIEWER,
            ): HttpResponse =
                http.request(path) {
                    this.method = method
                    user?.let(::bearerAuth)
                    if (body != null) {
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }
                }

            suspend fun ask(
                remoteId: String,
                user: String = VIEWER,
            ): MediaRequest = send(HttpMethod.Post, "/requests", CreateRequestBody(remoteId), user).body()
        }

        fun run(block: suspend Client.() -> Unit) =
            testApplication {
                application {
                    install(io.ktor.server.plugins.contentnegotiation.ContentNegotiation) { json(json) }
                    install(Authentication) {
                        bearer {
                            authenticate {
                                val permissions = when (it.token) {
                                    MANAGER -> setOf(Permission.ManageTorrents, Permission.ViewCollection)
                                    NOBODY -> emptySet()
                                    else -> setOf(Permission.ViewCollection)
                                }
                                UserSession(UserId(it.token), permissions)
                            }
                        }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    routing {
                        RequestRoutes(fixture.requests, fixture.reviews, fixture.userAccess).init(this)
                        ReleaseRoutes(searches, fixture.requests, fixture.userAccess).init(this)
                    }
                }
                val client = createClient {
                    install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) { json(json) }
                }
                Client(client).block()
            }

        test("everything of approvers is only for them, and nothing is for others") {
            with(fixture) {
                val id = ask(UserId(OTHER), offerMovie(1)).request.id
                val seen = SeenRequestsBody(setOf(id), now)
                val ofViewers = listOf(
                    Triple(HttpMethod.Get, "/requests", null),
                    Triple(HttpMethod.Post, "/requests", CreateRequestBody("tmdb:movie:1")),
                    Triple(HttpMethod.Get, "/requests/$id", null),
                    Triple(HttpMethod.Delete, "/requests/$id", null),
                    Triple(HttpMethod.Put, "/requests/seen", seen),
                )
                val ofApprovers = listOf(
                    Triple(HttpMethod.Get, "/requests/all", null),
                    Triple(HttpMethod.Get, "/requests/count", null),
                    Triple(HttpMethod.Get, "/requests/$id/review", null),
                    Triple(HttpMethod.Post, "/requests/approve", ApproveRequestsBody(setOf(id))),
                    Triple(HttpMethod.Post, "/requests/target", RequestTargetBody(setOf(id))),
                    Triple(HttpMethod.Post, "/requests/deny", DenyRequestsBody(setOf(id))),
                    Triple(HttpMethod.Post, "/requests/stop", StopRequestsBody(setOf(id))),
                    Triple(HttpMethod.Post, "/releases/searches/id/download", DownloadReleaseBody("release", requestIds = setOf(id))),
                )
                run {
                    (ofViewers + ofApprovers).forEach { (method, path, body) ->
                        withClue("$method $path") {
                            send(method, path, body, user = null).status shouldBe HttpStatusCode.Unauthorized
                            send(method, path, body, user = NOBODY).status shouldBe HttpStatusCode.Forbidden
                        }
                    }
                    ofApprovers.forEach { (method, path, body) ->
                        withClue("$method $path") { send(method, path, body).status shouldBe HttpStatusCode.Forbidden }
                    }
                    send(HttpMethod.Get, "/requests/$id").status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Delete, "/requests/$id").status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Get, "/requests").body<RequestsResponse>().requests.shouldBeEmpty()
                }
                stored(id).run {
                    state shouldBe RequestState.OPEN
                    versionId shouldBe null
                }
            }
        }

        test("asking, once more, and withdrawing") {
            with(fixture) {
                val movie = offerMovie(1)
                run {
                    val created = send(HttpMethod.Post, "/requests", CreateRequestBody(movie))
                    created.status shouldBe HttpStatusCode.Created
                    val id = created.body<MediaRequest>().id
                    val again = send(HttpMethod.Post, "/requests", CreateRequestBody(movie))
                    again.status shouldBe HttpStatusCode.OK
                    again.body<MediaRequest>().id shouldBe id
                    send(HttpMethod.Get, "/requests/$id").body<MediaRequest>().id shouldBe id
                    send(HttpMethod.Get, "/requests/unknown").status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Get, "/requests?cursor=x").status shouldBe HttpStatusCode.UnprocessableEntity
                    send(HttpMethod.Put, "/requests/seen", SeenRequestsBody(setOf(id), now)).status shouldBe HttpStatusCode.NoContent
                    send(HttpMethod.Delete, "/requests/$id").status shouldBe HttpStatusCode.NoContent
                    send(HttpMethod.Get, "/requests").body<RequestsResponse>().requests.shouldBeEmpty()
                }
            }
        }

        test("why something can't be requested") {
            with(fixture) {
                addMovie("movie")
                addFile("movie")
                run {
                    suspend fun check(
                        id: String,
                        status: HttpStatusCode,
                        problem: RequestProblem,
                    ) {
                        val answer = send(HttpMethod.Post, "/requests", CreateRequestBody(id))
                        answer.status shouldBe status
                        answer.body<RequestError>().problem shouldBe problem
                    }
                    check("tmdb:movie:movie", HttpStatusCode.Conflict, RequestProblem.ALREADY_HERE)
                    check("tmdb:movie:404", HttpStatusCode.NotFound, RequestProblem.TITLE_NOT_FOUND)
                    repeat(20) { ask(offerMovie(it)) }
                    check(offerMovie(20), HttpStatusCode.TooManyRequests, RequestProblem.TOO_MANY)
                    hasClient = false
                    check(offerMovie(21), HttpStatusCode.Conflict, RequestProblem.NOT_REQUESTABLE)
                }
            }
        }

        test("an approver decides") {
            with(fixture) {
                val first = ask(UserId(VIEWER), offerMovie(1)).request.id
                val second = ask(UserId(VIEWER), offerMovie(2)).request.id
                run {
                    suspend fun manage(
                        path: String,
                        body: Any? = null,
                    ) = send(if (body == null) HttpMethod.Get else HttpMethod.Post, "/requests/$path", body, MANAGER)
                    manage("count").body<RequestsCount>().waiting shouldBe 2
                    manage("all").body<RequestsToReviewResponse>().requests.map { it.ids } shouldBe listOf(setOf(first), setOf(second))
                    manage("all?state=UNKNOWN").status shouldBe HttpStatusCode.UnprocessableEntity
                    manage("$first/review").body<RequestReview>().missingCount shouldBe 1
                    manage("999/review").status shouldBe HttpStatusCode.NotFound
                    manage("target", RequestTargetBody(setOf(first))).body<RequestTarget>().target.libraryId shouldBe movies()
                    manage("deny", DenyRequestsBody(setOf(first), "x".repeat(501))).status shouldBe HttpStatusCode.UnprocessableEntity
                    stored(first).state shouldBe RequestState.OPEN
                    val text = "<b>Not now</b>" + "x".repeat(486)
                    manage("deny", DenyRequestsBody(setOf(first), text)).body<RequestsResult>().failures shouldBe emptyMap()
                    send(HttpMethod.Get, "/requests/$first").body<MediaRequest>().answer shouldBe text
                    val approved = manage("approve", ApproveRequestsBody(setOf(first, second)))
                    approved.status shouldBe HttpStatusCode.Accepted
                    approved.body<RequestsResult>().failures shouldBe mapOf(first to RequestProblem.ALREADY_DECIDED)
                    manage("stop", StopRequestsBody(setOf(second))).body<RequestsResult>().failures shouldBe
                        mapOf(second to RequestProblem.ALREADY_DECIDED)
                }
            }
        }

        test("no answer to a viewer names where it comes from, where it goes to or who else has asked") {
            with(fixture) {
                val hidden = library.addDirectory(MediaKind.MOVIE)
                db.execute("UPDATE library SET name = 'Secret shelf'")
                limit(UserId(VIEWER), setOf(movies(), shows()))
                val id = ask(UserId(VIEWER), offerMovie(1)).request.id
                ask(UserId(OTHER), "tmdb:movie:1")
                requests.approve(ApproveRequestsBody(setOf(id)), requester(UserId(MANAGER)))
                locks.withLocks(listOf(id)) { }
                follower.look(id)
                val granted = stored(id)
                load(granted, listOf(granted.metadataId!!.value), AcquisitionState.NEEDS_ATTENTION, name = "Secret.Release")
                follower.look(id)
                addMovie("hidden")
                addFile("hidden", directory = hidden)
                now += 1.hours
                run {
                    val own = ask("tmdb:movie:hidden")
                    val texts = listOf("", "/$id", "/${own.id}").map { send(HttpMethod.Get, "/requests$it").bodyAsText() } +
                        send(HttpMethod.Delete, "/requests/$id").bodyAsText()
                    val secrets = listOf(
                        "Secret",
                        "/media",
                        OTHER,
                        MANAGER,
                        "NEEDS_ATTENTION",
                        granted.versionId!!.value,
                        movies().value,
                        checkNotNull(hidden.libraryId).value,
                        "issue",
                        "decidedBy",
                    )
                    texts.forEach { text -> secrets.forEach { text shouldNotContain it } }
                }
            }
        }

        test("a release that is chosen for requests is downloaded for their version, if they still wait") {
            with(fixture) {
                val id = ask(UserId(VIEWER), offerMovie(1)).request.id
                val target = requests.findTarget(RequestTargetBody(setOf(id)), requester(UserId(MANAGER))).target
                val search = ReleaseSearchInfo(ReleaseSearchId("search"), target, isRunning = false, startedAt = now, expiresAt = now)
                val sent = mutableListOf<AcquisitionTarget?>()
                val files = mutableListOf<String?>()
                coEvery { searches.find(any(), any()) } returns search
                coEvery { searches.download(any(), any(), any()) } coAnswers {
                    val body = secondArg<DownloadReleaseBody>()
                    sent += body.target
                    files += body.fileId
                    body.requestIds.forEach { take(it, UserId(MANAGER)) }
                    AcquisitionInfo(
                        AcquisitionId("download"),
                        DownloadProtocol.TORRENT,
                        state = AcquisitionState.SENDING,
                        releaseTitle = "Release",
                        createdAt = now,
                    )
                }
                run {
                    suspend fun download(body: DownloadReleaseBody) =
                        send(HttpMethod.Post, "/releases/searches/search/download", body, MANAGER)
                    // Of another library.
                    val other = AcquisitionTarget(target.metadataId, libraryId = LibraryId("other"))
                    download(DownloadReleaseBody("release", other, requestIds = setOf(id))).run {
                        status shouldBe HttpStatusCode.Conflict
                        body<RequestError>().problem shouldBe RequestProblem.ALREADY_DECIDED
                    }
                    coVerify(exactly = 0) { searches.download(any(), any(), any()) }

                    download(DownloadReleaseBody("release", requestIds = setOf(id), fileId = "site:7")).status shouldBe HttpStatusCode.OK
                    files.single() shouldBe "site:7"
                    sent.single()?.versionId shouldBe target.versionId
                    stored(id).decidedBy shouldBe UserId(MANAGER)

                    val late = ask(UserId(VIEWER), offerMovie(2)).request.id
                    requests.deny(DenyRequestsBody(setOf(late)), requester(UserId(MANAGER)))
                    download(DownloadReleaseBody("release", requestIds = setOf(late))).status shouldBe HttpStatusCode.Conflict
                    stored(late).state shouldBe RequestState.DENIED

                    // Without requests, nothing is different.
                    download(DownloadReleaseBody("release")).status shouldBe HttpStatusCode.OK
                    sent.last() shouldBe null
                }
            }
        }
    })
