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
import anystream.acquisition.AcquisitionStates
import anystream.acquisition.automation.AutomationGate
import anystream.acquisition.decision.DiskSpace
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.WantedStatuses
import anystream.data.UserSession
import anystream.db.ACQUISITION_TIME
import anystream.db.AcquisitionDao
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.TestLibrary
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.UserAccessDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.replaceTitleSearch
import anystream.db.tables.references.METADATA
import anystream.json
import anystream.library.files.LibraryFiles
import anystream.library.observability.NotificationBus
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.StartObstacle
import anystream.models.TitleAvailability
import anystream.models.TitleSearchInfoRow
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedState
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddWantedBody
import anystream.models.api.AutomationPreview
import anystream.models.api.ChooseFileBody
import anystream.models.api.MonitoringPreview
import anystream.models.api.MovieResponse
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedKey
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.service.acquisition.TitleAcquisitions
import anystream.service.acquisition.WantedLists
import anystream.service.acquisition.WantedTitles
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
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
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val MANAGER = "manager"
private const val LIMITED = "limited"
private const val VIEWER = "viewer"

class WantedRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        class Fixture {
            val library = TestLibrary(db)
            val wanted = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val metadata = MetadataDao(db)
            val releases = MediaLinkReleaseDao(db)
            val space = mockk<SpaceCheck>()
            val planner = mockk<SearchPlanner> { coEvery { searchNow(any(), any(), any()) } returns SearchNowResponse() }
            val downloads = mockk<WantedDownloads>()
            private val libraries = LibraryDao(db)
            private val profiles = QualityProfileDao(db)
            private val sources = ImportSourceDao(db)
            private val clock = object : Clock {
                override fun now() = ACQUISITION_TIME
            }
            private val gate = mockk<AutomationGate> { coEvery { findObstacle(any(), any()) } returns StartObstacle.SUGGESTS_ONLY }
            val statuses = WantedStatuses(
                items,
                AcquisitionDao(db),
                StoredReleaseDao(db),
                ReleaseSearchDao(db),
                profiles,
                releases,
                mockk { coEvery { findEnabled(any()) } returns emptyList() },
                gate,
                clock,
            )
            val wantedItems = WantedItems(
                wantedDao = wanted,
                itemDao = items,
                dateDao = TitleReleaseDateDao(db),
                searchDao = TitleSearchDao(db),
                metadataDao = metadata,
                profileDao = profiles,
                releaseDao = releases,
                mediaLinkDao = MediaLinkDao(db),
                libraryDao = libraries,
                library = mockk<LibraryFiles> { coEvery { isConnected(any()) } returns true },
                states = AcquisitionStates(AcquisitionDao(db), clock),
                bus = NotificationBus(),
                fs = fs,
                clock = clock,
            )
            val lists = WantedLists(
                wantedDao = wanted,
                itemDao = items,
                metadataDao = metadata,
                libraryDao = libraries,
                profileDao = profiles,
                sourceDao = sources,
                searchDao = TitleSearchDao(db),
                releaseDao = releases,
                wantedItems = wantedItems,
                statuses = statuses,
                space = space,
                planner = planner,
                clock = clock,
            )
            private val titles = WantedTitles(
                metadata = mockk(),
                metadataDao = metadata,
                queries = mockk(),
                wantedDao = wanted,
                profileDao = profiles,
                libraryDao = libraries,
                sourceDao = sources,
                importer = mockk(),
                wantedItems = wantedItems,
                statuses = statuses,
                clock = clock,
            )
            private val access = UserAccessDao(db)

            suspend fun movies(): LibraryId = library.libraryId(MediaKind.MOVIE)

            /** Released long ago, unless there's another date. */
            suspend fun addMovie(
                id: String,
                hasFile: Boolean = false,
                minAge: Int? = null,
                releasedAt: Instant? = ACQUISITION_TIME - 900.days,
            ): MetadataId {
                val movie = library.addMovie(id, hasFile, minAge)
                if (releasedAt != null) {
                    db
                        .update(METADATA)
                        .set(METADATA.FIRST_AVAILABLE_AT, releasedAt)
                        .where(METADATA.ID.eq(movie))
                        .execute()
                }
                return movie
            }

            suspend fun want(
                id: MetadataId,
                libraryId: LibraryId? = null,
                index: Int = 1,
                change: (WantedVersionRow) -> WantedVersionRow = { it },
            ): WantedVersionRow {
                val version = change(createWantedVersion(id, libraryId ?: movies(), index))
                wanted.addVersion(createWantedTitle(id), version)
                wantedItems.refresh(listOf(id))
                return version
            }

            suspend fun limit(access: ContentAccess) {
                val user = library.addUser(LIMITED)
                this.access.save(user, access)
            }

            fun run(block: suspend Client.() -> Unit) =
                testApplication {
                    application {
                        install(io.ktor.server.plugins.contentnegotiation.ContentNegotiation) { json(json) }
                        install(Authentication) {
                            bearer {
                                authenticate {
                                    val permissions =
                                        if (it.token == VIEWER) setOf(Permission.ViewCollection) else setOf(Permission.ManageTorrents)
                                    UserSession(UserId(it.token), permissions)
                                }
                            }
                        }
                        install(PermissionAuthorization) {
                            global(Permission.Global)
                            extract { (it as UserSession).permissions }
                        }
                        routing { WantedRoutes(titles, lists, downloads, access).init(this) }
                    }
                    val client = createClient {
                        install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) { json(json) }
                    }
                    Client(client).block()
                }
        }

        val fixture by bindForTest({ Fixture() })

        test("the list has all wanted movies with their states, sorted by title") {
            with(fixture) {
                want(addMovie("b"))
                want(addMovie("A", hasFile = true))
                want(addMovie("c", releasedAt = ACQUISITION_TIME + 90.days)) { it.copy(isMonitored = false) }
                want(addMovie("d", releasedAt = null))
                run {
                    val all = get<WantedListResponse>("/wanted")
                    all.items.map { it.title to it.version.status?.state } shouldBe listOf(
                        "A" to WantedState.COMPLETE,
                        "b" to WantedState.MISSING,
                        "c" to WantedState.NOT_MONITORED,
                        "d" to WantedState.NO_DATE,
                    )
                    all.counts.associate { it.state to it.count } shouldBe all.items.associate { it.version.status?.state to 1 }
                    all.nextCursor.shouldBeNull()
                    val missing = get<WantedListResponse>("/wanted?state=MISSING")
                    missing.items.map { it.title } shouldBe listOf("b")
                    missing.counts shouldBe all.counts
                    send(HttpMethod.Get, "/wanted?state=UNKNOWN").status shouldBe HttpStatusCode.UnprocessableEntity
                    send(HttpMethod.Get, "/wanted", user = VIEWER).status shouldBe HttpStatusCode.Forbidden
                }
            }
        }

        test("a long list comes in pages, also when a state changes in between") {
            with(fixture) {
                val versions = (100..350).map { want(addMovie("$it")) }
                run {
                    val first = get<WantedListResponse>("/wanted?state=MISSING")
                    first.items.map { it.title } shouldBe (100..199).map { "$it" }
                    val last = versions.single { it.metadataId.value == "199" }
                    wanted.setMonitored(listOf(last.id), false, ACQUISITION_TIME)
                    val second = get<WantedListResponse>("/wanted?state=MISSING&cursor=${first.nextCursor}")
                    second.items.map { it.title } shouldBe (200..299).map { "$it" }
                    val third = get<WantedListResponse>("/wanted?state=MISSING&cursor=${second.nextCursor}")
                    third.items shouldHaveSize 51
                    third.nextCursor.shouldBeNull()
                }
            }
        }

        test("a limited user learns nothing about other movies") {
            with(fixture) {
                val hiddenLibrary = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                val visible = addMovie("visible", minAge = 6)
                want(visible)
                val hidden =
                    listOf(want(addMovie("hidden-by-age", minAge = 18)), want(addMovie("hidden-by-library", minAge = 6), hiddenLibrary))
                val otherVersion = want(visible, hiddenLibrary, index = 2)
                limit(ContentAccess(setOf(movies()), maxAge = 12))
                run {
                    val answer = send(HttpMethod.Get, "/wanted", user = LIMITED)
                    answer.bodyAsText().run {
                        this shouldNotContain "hidden"
                        this shouldNotContain hiddenLibrary.value
                    }
                    answer.body<WantedListResponse>().counts.map { it.count } shouldBe listOf(1)

                    val ids = hidden.map { it.metadataId }
                    val profile = QualityProfileId("000000000000000000000002")
                    val change = UpdateMonitoringBody(ids + visible, false, profile, TitleAvailability.CINEMA)
                    val start = UpdateMonitoringBody(ids, isMonitored = true)
                    send(HttpMethod.Post, "/wanted/monitoring/preview", start, LIMITED).body<MonitoringPreview>() shouldBe
                        MonitoringPreview()
                    send(HttpMethod.Put, "/wanted/monitoring", change, LIMITED).status shouldBe HttpStatusCode.NoContent
                    (hidden + otherVersion).forEach { wanted.findVersion(it.id) shouldBe it }
                    // It would apply to the version that the user can't see as well.
                    wanted
                        .find(visible)
                        ?.title
                        ?.availability
                        .shouldBeNull()

                    hidden.forEach { version ->
                        val search = SearchWantedBody(listOf(WantedKey(version.id, version.metadataId)), downloadsAgain = true)
                        send(HttpMethod.Post, "/wanted/search", search, LIMITED).shouldFailWith(AcquisitionProblem.TITLE_NOT_FOUND)
                        val file = ChooseFileBody(version.id, MediaLinkId("file"))
                        send(HttpMethod.Put, "/wanted/${version.metadataId}/file", file, LIMITED)
                            .shouldFailWith(AcquisitionProblem.TITLE_NOT_FOUND)
                    }
                    coVerify(exactly = 0) { planner.searchNow(any(), any(), any()) }
                }
                lists.preview(ContentAccess(emptySet())) shouldBe AutomationPreview()
            }
        }

        test("many movies get monitored in the library that has their file") {
            with(fixture) {
                val otherDirectory = library.addDirectory(MediaKind.MOVIE)
                val present = addMovie("present")
                library.addFile(present, directory = otherDirectory)
                val missing = addMovie("missing")
                val show = library.addShow("show", mapOf(1 to 1))
                val known = want(addMovie("known")) { it.copy(isMonitored = false, monitoredAt = null) }
                val ids = listOf(present, missing, show, known.metadataId, MetadataId("unknown"))
                run {
                    val body = UpdateMonitoringBody(ids, isMonitored = true, availability = TitleAvailability.CINEMA)
                    send(HttpMethod.Put, "/wanted/monitoring", body).shouldFailWith(AcquisitionProblem.LIBRARY_REQUIRED)
                    wanted.findMovies() shouldHaveSize 1
                    val valid = UpdateMonitoringBody(ids, true, availability = TitleAvailability.CINEMA, libraryId = movies())
                    send(HttpMethod.Post, "/wanted/monitoring/preview", valid).body<MonitoringPreview>().run {
                        missingCount shouldBe 2
                        // 100 minutes each, with 45 MB per minute.
                        missingBytes shouldBe 9_000_000_000
                    }
                    wanted.findMovies() shouldHaveSize 1
                    send(HttpMethod.Put, "/wanted/monitoring", valid).status shouldBe HttpStatusCode.NoContent
                }
                val titles = wanted.findMovies().associateBy { it.title.metadataId }
                titles.keys shouldBe setOf(present, missing, known.metadataId)
                titles.values.all { it.title.availability == TitleAvailability.CINEMA && it.versions.single().isMonitored == true } shouldBe
                    true
                titles
                    .getValue(present)
                    .versions
                    .single()
                    .libraryId shouldBe otherDirectory.libraryId
                titles
                    .getValue(missing)
                    .versions
                    .single()
                    .libraryId shouldBe movies()
                items.findAll().associate { it.metadataId to it.fileState } shouldBe mapOf(
                    present to WantedFileState.UNKNOWN_SOURCE,
                    missing to WantedFileState.NONE,
                    known.metadataId to WantedFileState.NONE,
                )
            }
        }

        test("a movie that a download by hand has added gets monitored when somebody adds it") {
            with(fixture) {
                val movie = addMovie("movie")
                val version = want(movie) { it.copy(isMonitored = false, monitoredAt = null) }
                run {
                    val quiet = AddWantedBody("movie", WantedVersion(libraryId = movies()))
                    send(HttpMethod.Post, "/wanted", quiet)
                        .body<WantedTitleInfo>()
                        .versions
                        .single()
                        .isMonitored shouldBe false
                    val profile = QualityProfileId("000000000000000000000002")
                    val body = AddWantedBody("movie", WantedVersion(null, movies(), qualityProfileId = profile, isMonitored = true))
                    send(HttpMethod.Post, "/wanted", body).body<WantedTitleInfo>().versions.single().run {
                        id shouldBe version.id
                        isMonitored shouldBe true
                        qualityProfileId shouldBe profile
                        status?.state shouldBe WantedState.MISSING
                    }
                    val off = UpdateWantedBody(versions = listOf(WantedVersion(version.id, movies(), isMonitored = false)))
                    send(HttpMethod.Put, "/wanted/movie", off)
                        .body<WantedTitleInfo>()
                        .versions
                        .single()
                        .status
                        ?.state shouldBe
                        WantedState.NOT_MONITORED
                    items.find(version.id, movie)?.nextSearchAt.shouldBeNull()
                }
            }
        }

        test("a deleted file only counts as missing when it's downloaded again") {
            with(fixture) {
                val versions = listOf("a", "b").map { want(addMovie(it)) }
                val keys = versions.map { WantedKey(it.id, it.metadataId) }
                keys.forEach { key -> items.update(key.versionId, key.metadataId) { it.copy(fileState = WantedFileState.GONE) } }

                suspend fun find(index: Int) = items.find(keys[index].versionId, keys[index].metadataId).shouldNotBeNull()
                run {
                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(keys)).status shouldBe HttpStatusCode.Accepted
                    find(0).fileState shouldBe WantedFileState.GONE
                    find(1).fileState shouldBe WantedFileState.GONE
                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(keys.drop(1), downloadsAgain = true))
                    find(1).fileState shouldBe WantedFileState.NONE
                    find(1).releasesResetAt shouldBe ACQUISITION_TIME
                    find(0).fileState shouldBe WantedFileState.GONE
                    find(0).releasesResetAt.shouldBeNull()
                    val tooMany = (0..100).map { WantedKey(versions[0].id, MetadataId("$it")) }
                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(tooMany)).status shouldBe HttpStatusCode.UnprocessableEntity
                    coVerify(exactly = 2) { planner.searchNow(any(), any(), any()) }
                }
            }
        }

        test("a movie that isn't released stays as it is when it's searched") {
            with(fixture) {
                val version = want(addMovie("movie", releasedAt = ACQUISITION_TIME + 90.days))
                val key = WantedKey(version.id, version.metadataId)
                val before = items.find(key.versionId, key.metadataId)
                run {
                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(listOf(key), downloadsAgain = true)).status shouldBe
                        HttpStatusCode.Accepted
                    items.find(key.versionId, key.metadataId) shouldBe before
                    coVerify { planner.searchNow(listOf(key), any(), false) }
                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(listOf(key), ignoresDate = true, downloadsAgain = true))
                    items.find(key.versionId, key.metadataId)?.releasesResetAt shouldBe ACQUISITION_TIME
                }
            }
        }

        test("a person chooses which file belongs to a version") {
            with(fixture) {
                val movie = addMovie("movie", hasFile = true)
                val second = library.addFile(movie)
                val version = want(movie)
                items.find(version.id, movie)?.fileState shouldBe WantedFileState.UNCLEAR
                run {
                    send(HttpMethod.Put, "/wanted/movie/file", ChooseFileBody(version.id, second)).status shouldBe HttpStatusCode.NoContent
                    send(HttpMethod.Put, "/wanted/movie/file", ChooseFileBody(version.id, MediaLinkId("other")))
                        .shouldFailWith(AcquisitionProblem.NOT_POSSIBLE_NOW)
                }
                releases.find(second)?.versionId shouldBe version.id
                items.find(version.id, movie)?.keepsFile shouldBe true
            }
        }

        test("suggestions are passed on with who has decided") {
            with(fixture) {
                coEvery { downloads.accept(any(), any()) } throws AcquisitionException(AcquisitionProblem.RELEASE_REFUSED)
                coEvery { downloads.reject(any(), any()) } returns Unit
                run {
                    send(HttpMethod.Post, "/wanted/suggestions/search").shouldFailWith(AcquisitionProblem.RELEASE_REFUSED)
                    send(HttpMethod.Delete, "/wanted/suggestions/search").status shouldBe HttpStatusCode.NoContent
                    send(HttpMethod.Delete, "/wanted/suggestions/search", user = VIEWER).status shouldBe HttpStatusCode.Forbidden
                }
                coVerify(exactly = 1) { downloads.reject(any(), match<Requester> { it.userId == UserId(MANAGER) }) }
            }
        }

        test("movies whose dates weren't loaded yet count as missing") {
            with(fixture) {
                coEvery { space.find(any()) } returns null
                val movies = listOf(200, 100, -5).map { age ->
                    addMovie("movie$age", releasedAt = ACQUISITION_TIME - age.days).also { want(it) }
                }
                lists.preview(ContentAccess.All).missingCount shouldBe 2
                movies.forEach { db.replaceTitleSearch(TitleSearchInfoRow(it, datesLoadedAt = ACQUISITION_TIME), emptyList()) }
                wantedItems.refresh(movies)
                // Nothing else is known, so it can be that they are only in the cinemas.
                lists.preview(ContentAccess.All).missingCount shouldBe 0
            }
        }

        test("a movie that is being downloaded doesn't count as missing") {
            with(fixture) {
                coEvery { space.find(any()) } returns null
                val version = want(addMovie("a"))
                want(addMovie("b"))
                lists.preview(ContentAccess.All).missingCount shouldBe 2
                val download = createAcquisition("download", version.metadataId, version.libraryId, AcquisitionState.DOWNLOADING)
                AcquisitionDao(db).insert(download.copy(versionId = version.id), listOf(version.metadataId))
                lists.preview(ContentAccess.All).missingCount shouldBe 1
            }
        }

        test("the space of a disk only counts once, and isn't guessed") {
            with(fixture) {
                val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                want(addMovie("a"))
                val second = want(addMovie("b"), other)
                want(addMovie("c")) { it.copy(isMonitored = false) }
                coEvery { space.find(any()) } returns DiskSpace("/movies", "disk", 100, 30)
                lists.preview(ContentAccess.All) shouldBe AutomationPreview(2, 9_000_000_000, freeBytes = 70)
                lists.preview(ContentAccess.All, listOf(second.id)).missingCount shouldBe 1
                coEvery { space.find(match { it.libraryId == other }) } returns null
                lists.preview(ContentAccess.All).freeBytes.shouldBeNull()
            }
        }

        test("the page of a movie only tells others its state and date, and how the date is known") {
            with(fixture) {
                val movie = addMovie("movie")
                want(movie) { it.copy(isMonitored = false) }
                want(movie, index = 2)
                val pages = TitleAcquisitions(mockk { coEvery { findForTitles(any(), any(), any()) } returns emptyMap() }, wanted, statuses)
                val page = MovieResponse(
                    Movie(
                        id = movie,
                        title = "movie",
                        overview = "",
                        tmdbId = -1,
                        imdbId = null,
                        runtime = Duration.ZERO,
                        releaseDate = null,
                        createdAt = ACQUISITION_TIME,
                        contentRating = null,
                    ),
                )

                suspend fun find(canManage: Boolean) = (pages.addTo(page, ContentAccess.All, canManage) as MovieResponse).wanted
                val status = find(canManage = true).shouldNotBeNull()
                status.state shouldBe WantedState.MISSING
                status.obstacle shouldBe StartObstacle.SUGGESTS_ONLY
                find(canManage = false) shouldBe WantedStatus(WantedState.MISSING, status.availableAt, status.basis.shouldNotBeNull())
                (pages.addTo(page, ContentAccess(emptySet()), true) as MovieResponse).wanted.shouldBeNull()
            }
        }
    })

private class Client(
    val http: HttpClient,
) {
    suspend inline fun <reified T : Any> get(path: String): T = send(HttpMethod.Get, path).body()

    suspend inline fun <reified T : Any> send(
        method: HttpMethod,
        path: String,
        body: T,
        user: String = MANAGER,
    ): HttpResponse =
        http.request(path) {
            this.method = method
            bearerAuth(user)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    suspend fun send(
        method: HttpMethod,
        path: String,
        user: String = MANAGER,
    ): HttpResponse =
        http.request(path) {
            this.method = method
            bearerAuth(user)
        }
}

private suspend fun HttpResponse.shouldFailWith(problem: AcquisitionProblem) = body<AcquisitionError>().problem shouldBe problem
