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
import anystream.acquisition.FileChoiceException
import anystream.acquisition.automation.AutomationGate
import anystream.acquisition.decision.DiskSpace
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.DeletedTitles
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.WantedStatuses
import anystream.commands.WorkerOutcome
import anystream.data.UserSession
import anystream.db.ACQUISITION_TIME
import anystream.db.AcquisitionDao
import anystream.db.DeletedTitleDao
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.SeasonGroupDao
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
import anystream.db.replaceReleaseDates
import anystream.db.replaceTitleSearch
import anystream.db.tables.references.METADATA
import anystream.json
import anystream.library.files.LibraryFiles
import anystream.library.observability.NotificationBus
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderRecord
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.Episode
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Movie
import anystream.models.Namesake
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.RefusalReason
import anystream.models.ReleaseDateType
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseOrigin
import anystream.models.RemoteId
import anystream.models.StartObstacle
import anystream.models.SuggestReason
import anystream.models.TitleAvailability
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedState
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddWantedBody
import anystream.models.api.AutomationPreview
import anystream.models.api.ChooseFileBody
import anystream.models.api.ChooseFileConflict
import anystream.models.api.MonitoringPreview
import anystream.models.api.MovieResponse
import anystream.models.api.PolicyUse
import anystream.models.api.ReleaseFileChoice
import anystream.models.api.ReleaseFileOption
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchWantedBody
import anystream.models.api.SeasonResponse
import anystream.models.api.SeasonWanted
import anystream.models.api.TvShowResponse
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateNamesakeBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedEpisodesResponse
import anystream.models.api.WantedKey
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.service.acquisition.MonitoringPreviews
import anystream.service.acquisition.ShowChanges
import anystream.service.acquisition.ShowWish
import anystream.service.acquisition.TitleAcquisitions
import anystream.service.acquisition.TitleLookup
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
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTime

private const val MANAGER = "manager"
private const val LIMITED = "limited"
private const val VIEWER = "viewer"
private const val SHOW_COUNT = 499
private const val LARGEST_SHOW = 1_071
private const val EPISODES_OF_SEASON = 25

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
            val space = mockk<SpaceCheck> { coEvery { find(any()) } returns null }
            val planner = mockk<SearchPlanner> { coEvery { searchNow(any(), any(), any(), any()) } returns SearchNowResponse() }
            val downloads = mockk<WantedDownloads>()
            private val libraries = LibraryDao(db)
            private val profiles = QualityProfileDao(db)
            private val sources = ImportSourceDao(db)
            private val clock = object : Clock {
                override fun now() = ACQUISITION_TIME
            }
            private val gate = mockk<AutomationGate> { coEvery { findObstacle(any(), any()) } returns StartObstacle.SUGGESTS_ONLY }
            val statuses = WantedStatuses(
                wanted,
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
            private val files = mockk<LibraryFiles> { coEvery { isConnected(any()) } returns true }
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
                requestDao = MediaRequestDao(db),
                deletedTitles = DeletedTitles(DeletedTitleDao(db), libraries, files, fs),
                seasonGroups = SeasonGroups(SeasonGroupDao(db), wanted),
                library = files,
                states = AcquisitionStates(AcquisitionDao(db), clock),
                bus = NotificationBus(),
                titleLocks = TitleLocks(),
                fs = fs,
                clock = clock,
            )
            private val previews = MonitoringPreviews(
                wantedDao = wanted,
                itemDao = items,
                metadataDao = metadata,
                searchDao = TitleSearchDao(db),
                profileDao = profiles,
                wantedItems = wantedItems,
                space = space,
                clock = clock,
            )
            val showChanges = ShowChanges(wanted, wantedItems, clock)
            val provider = mockk<CoreMetadataService>()
            val lists = WantedLists(
                wantedDao = wanted,
                itemDao = items,
                metadataDao = metadata,
                libraryDao = libraries,
                profileDao = profiles,
                sourceDao = sources,
                releaseDao = releases,
                wantedItems = wantedItems,
                statuses = statuses,
                previews = previews,
                showChanges = showChanges,
                planner = planner,
                clock = clock,
            )
            private val titles = WantedTitles(
                lookup = TitleLookup(provider, metadata, queries = mockk(), clock),
                metadataDao = metadata,
                wantedDao = wanted,
                profileDao = profiles,
                libraryDao = libraries,
                sourceDao = sources,
                importer = mockk(),
                wantedItems = wantedItems,
                statuses = statuses,
                previews = previews,
                showChanges = showChanges,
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

            suspend fun shows(): LibraryId = library.libraryId(MediaKind.TV)

            /** All of its episodes have aired, and none has a file. */
            suspend fun addShow(
                id: String = "show",
                seasons: Map<Int, Int> = mapOf(0 to 1, 1 to 3, 2 to 2),
            ): MetadataId = library.addShow(id, seasons, hasFile = { _, _ -> false }, airedAt = ACQUISITION_TIME - 900.days)

            /** Turned on with a rule, so that nothing of it is only suggested. */
            suspend fun wantShow(
                id: MetadataId,
                rule: MonitoringRule = MonitoringRule.ALL,
                libraryId: LibraryId? = null,
                index: Int = 1,
            ): WantedVersionRow {
                val version = createWantedVersion(id, libraryId ?: shows(), index)
                wanted.addVersion(createWantedTitle(id).copy(rule = rule), version)
                wantedItems.refresh(listOf(id))
                return version
            }

            suspend fun episode(
                version: WantedVersionRow,
                name: String,
            ) = items.find(version.id, MetadataId("${version.metadataId}-$name")).shouldNotBeNull()

            /** Of those that are monitored. */
            suspend fun monitored(version: WantedVersionRow): Set<String> =
                items
                    .findByVersions(listOf(version.id))
                    .filter { it.isMonitored == true }
                    .map { it.metadataId.value.substringAfterLast('-') }
                    .toSet()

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
                    // The list also goes on after a title that isn't wanted anymore.
                    wanted.delete(MetadataId("299")) shouldBe true
                    val third = get<WantedListResponse>("/wanted?state=MISSING&cursor=${second.nextCursor}")
                    third.items.map { it.title } shouldBe (300..350).map { "$it" }
                    third.nextCursor.shouldBeNull()
                    listOf("x", "x.y%3D", "299").forEach {
                        send(HttpMethod.Get, "/wanted?cursor=$it").status shouldBe HttpStatusCode.UnprocessableEntity
                    }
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
                    coVerify(exactly = 0) { planner.searchNow(any(), any(), any(), any()) }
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

        test("movies with files in several libraries get monitored in the chosen one") {
            with(fixture) {
                val otherDirectory = library.addDirectory(MediaKind.MOVIE)
                val otherLibrary = checkNotNull(otherDirectory.libraryId)
                // Whichever library comes first in the database.
                listOf("first" to movies(), "second" to otherLibrary).forEach { (name, chosen) ->
                    val movie = addMovie(name, hasFile = true)
                    library.addFile(movie, directory = otherDirectory)
                    val body = UpdateMonitoringBody(listOf(movie), isMonitored = true, libraryId = chosen)
                    run { send(HttpMethod.Put, "/wanted/monitoring", body).status shouldBe HttpStatusCode.NoContent }
                    wanted
                        .find(movie)
                        .shouldNotBeNull()
                        .versions
                        .single()
                        .libraryId shouldBe chosen
                }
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

        test("another quality for a monitored movie tells that its file would be replaced") {
            with(fixture) {
                val movie = addMovie("movie", hasFile = true)
                val profiles = QualityProfileDao(db)
                val present = profiles.findDefault().shouldNotBeNull()
                val other = present.copy(id = QualityProfileId("other"), name = "Other", isDefault = false)
                profiles.save(other)
                profiles.save(present.copy(targetTier = null))
                val version = want(movie)
                val name = checkNotNull(ReleaseParser().parse("Movie.2020.720p.WEB-DL.x264-GROUP"))
                val file = releases.findVideos(movies(), listOf(movie)).single().link
                releases.save(
                    MediaLinkReleaseRow(file.id, version.id, origin = ReleaseOrigin.IMPORTED, release = json.encodeToString(name)),
                )
                wantedItems.refresh(listOf(movie))
                items.find(version.id, movie)?.fileState shouldBe WantedFileState.COMPLETE
                run {
                    fun body(
                        profile: QualityProfileId,
                        label: String? = null,
                        expected: MonitoringPreview? = null,
                    ) = UpdateWantedBody(
                        versions = listOf(
                            WantedVersion(version.id, version.libraryId, label = label, qualityProfileId = profile, isMonitored = true),
                        ),
                        expected = expected,
                    )
                    send(HttpMethod.Post, "/wanted/movie/preview", body(present.id, label = "Other name"))
                        .body<MonitoringPreview>() shouldBe MonitoringPreview()
                    val preview = send(HttpMethod.Post, "/wanted/movie/preview", body(other.id)).body<MonitoringPreview>()
                    preview.upgradeCount shouldBe 1
                    send(HttpMethod.Put, "/wanted/movie", body(other.id, expected = MonitoringPreview())).status shouldBe
                        HttpStatusCode.Conflict
                    wanted.findVersion(version.id)?.qualityProfileId shouldBe present.id
                    send(HttpMethod.Put, "/wanted/movie", body(other.id, expected = preview)).status shouldBe HttpStatusCode.OK
                    wanted.findVersion(version.id)?.qualityProfileId shouldBe other.id
                }
            }
        }

        test("a movie that is only in the cinemas counts as missing when that is enough") {
            with(fixture) {
                val releasedAt = ACQUISITION_TIME - 10.days
                val movie = addMovie("movie", releasedAt = releasedAt)
                db.replaceTitleSearch(TitleSearchInfoRow(movie, datesLoadedAt = ACQUISITION_TIME), emptyList())
                val date = releasedAt.toLocalDateTime(TimeZone.UTC).date
                db.replaceReleaseDates(movie, listOf(TitleReleaseDateRow(movie, ReleaseDateType.CINEMA, "", date)))
                val version = want(movie)
                run {
                    fun body(availability: TitleAvailability?) =
                        UpdateWantedBody(
                            availability = availability,
                            versions = listOf(
                                WantedVersion(
                                    version.id,
                                    version.libraryId,
                                    qualityProfileId = version.qualityProfileId,
                                    isMonitored = true,
                                ),
                            ),
                        )
                    send(HttpMethod.Post, "/wanted/movie/preview", body(null)).body<MonitoringPreview>().missingCount shouldBe 0
                    send(HttpMethod.Post, "/wanted/movie/preview", body(TitleAvailability.CINEMA))
                        .body<MonitoringPreview>()
                        .missingCount shouldBe 1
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
                    coVerify(exactly = 2) { planner.searchNow(any(), any(), any(), any()) }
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
                    coVerify { planner.searchNow(listOf(key), any(), false, isNamed = true) }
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
                coEvery { downloads.accept(any(), any(), any()) } throws AcquisitionException(AcquisitionProblem.RELEASE_REFUSED)
                coEvery { downloads.reject(any(), any()) } returns Unit
                run {
                    send(HttpMethod.Post, "/wanted/suggestions/search").shouldFailWith(AcquisitionProblem.RELEASE_REFUSED)
                    val files = ReleaseFileChoice(listOf(ReleaseFileOption("site:7", "Film.mkv", 5)))
                    coEvery { downloads.accept(any(), any(), "site:7") } throws FileChoiceException(files)
                    send(HttpMethod.Post, "/wanted/suggestions/search?fileId=site:7").run {
                        status shouldBe HttpStatusCode.Conflict
                        body<ReleaseFileChoice>() shouldBe files
                    }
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

        test("a movie that is missing in two versions is one title") {
            with(fixture) {
                coEvery { space.find(any()) } returns null
                val movie = addMovie("a")
                want(movie)
                want(movie, index = 2)
                want(addMovie("b"))
                lists.preview(ContentAccess.All).run {
                    missingCount shouldBe 3
                    missingTitleCount shouldBe 2
                }
            }
        }

        test("the space of a disk only counts once, and isn't guessed") {
            with(fixture) {
                val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                want(addMovie("a"))
                val second = want(addMovie("b"), other)
                want(addMovie("c")) { it.copy(isMonitored = false) }
                coEvery { space.find(any()) } returns DiskSpace("/movies", "disk", 100, 30)
                lists.preview(ContentAccess.All) shouldBe AutomationPreview(2, 9_000_000_000, freeBytes = 70, missingTitleCount = 2)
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
                find(canManage = false) shouldBe
                    WantedStatus(WantedState.MISSING, status.availableAt, status.basis.shouldNotBeNull(), wasSearched = false)
                (pages.addTo(page, ContentAccess(emptySet()), true) as MovieResponse).wanted.shouldBeNull()
            }
        }

        test("a show is one entry with the states of its episodes, next to the movies") {
            with(fixture) {
                want(addMovie("movie"))
                val version = wantShow(addShow("a show"))
                items.update(version.id, MetadataId("a show-s1e1")) { it.copy(fileState = WantedFileState.GONE) }
                items.update(version.id, MetadataId("a show-s1e2")) { it.copy(availableAt = ACQUISITION_TIME + 3.days) }
                run {
                    val all = get<WantedListResponse>("/wanted")
                    all.items.map { it.title to it.kind } shouldBe listOf("a show" to MediaKind.TV, "movie" to MediaKind.MOVIE)
                    val show = all.items.first()
                    show.version.status.shouldBeNull()
                    show.nextAirDate shouldBe LocalDate(2026, 12, 30)
                    show.counts.associate { it.state to it.count } shouldBe mapOf(
                        WantedState.NOT_MONITORED to 1,
                        WantedState.FILE_GONE to 1,
                        WantedState.NOT_RELEASED to 1,
                        WantedState.MISSING to 3,
                    )
                    // A title counts once for each of its states, and one special doesn't make a show unmonitored.
                    all.counts.associate { it.state to it.count } shouldBe mapOf(
                        WantedState.FILE_GONE to 1,
                        WantedState.NOT_RELEASED to 1,
                        WantedState.MISSING to 2,
                    )
                    get<WantedListResponse>("/wanted?kind=TV").items.map { it.title } shouldBe listOf("a show")
                    get<WantedListResponse>("/wanted?kind=MOVIE").items.map { it.title } shouldBe listOf("movie")
                    get<WantedListResponse>("/wanted?state=FILE_GONE").items.map { it.title } shouldBe listOf("a show")
                    get<WantedListResponse>("/wanted?state=NOT_MONITORED").items shouldHaveSize 0
                    send(HttpMethod.Get, "/wanted?kind=BOOK").status shouldBe HttpStatusCode.UnprocessableEntity
                }
            }
        }

        test("the episodes of a show come in pages") {
            with(fixture) {
                val show = addShow(seasons = mapOf(1 to 3, 2 to 510))
                val version = wantShow(show)
                items.update(version.id, MetadataId("show-s1e2")) { it.copy(fileState = WantedFileState.GONE) }
                run {
                    val path = "/wanted/show/episodes?versionId=${version.id}"
                    val first = get<WantedEpisodesResponse>(path)
                    first.items shouldHaveSize 500
                    first.items.first().run {
                        season shouldBe 1
                        number shouldBe 1
                        isMonitored shouldBe true
                        status.state shouldBe WantedState.MISSING
                    }
                    val second = get<WantedEpisodesResponse>("$path&cursor=${first.nextCursor}")
                    second.items.map { it.number } shouldBe (498..510).toList()
                    second.nextCursor.shouldBeNull()
                    get<WantedEpisodesResponse>("$path&season=1").items shouldHaveSize 3
                    get<WantedEpisodesResponse>("$path&state=FILE_GONE").items.map { it.id.value } shouldBe listOf("show-s1e2")
                    send(HttpMethod.Get, "$path&season=one").status shouldBe HttpStatusCode.UnprocessableEntity
                    send(HttpMethod.Get, "$path&cursor=x").status shouldBe HttpStatusCode.UnprocessableEntity
                    send(HttpMethod.Get, "/wanted/show/episodes?versionId=other").shouldFailWith(AcquisitionProblem.TITLE_NOT_FOUND)
                }
            }
        }

        test("a show is added after its preview, and nothing starts that wasn't shown") {
            with(fixture) {
                addShow()
                run {
                    val version = WantedVersion(libraryId = shows(), isMonitored = true)

                    fun body(expected: MonitoringPreview?) =
                        AddWantedBody(
                            remoteId = "show",
                            version = version,
                            rule = MonitoringRule.ALL,
                            includesMissing = true,
                            expected = expected,
                        )
                    val preview = send(HttpMethod.Post, "/wanted/preview", body(null)).body<MonitoringPreview>()
                    preview.missingCount shouldBe 5
                    // 45 minutes each, with 45 MB per minute.
                    preview.missingBytes shouldBe 5 * 2_025_000_000L
                    wanted.find(MetadataId("show")).shouldBeNull()

                    val outdated = send(HttpMethod.Post, "/wanted", body(MonitoringPreview(missingCount = 4)))
                    outdated.status shouldBe HttpStatusCode.Conflict
                    outdated.body<MonitoringPreview>() shouldBe preview
                    wanted.find(MetadataId("show")).shouldBeNull()

                    send(HttpMethod.Post, "/wanted", body(preview)).body<WantedTitleInfo>().rule shouldBe MonitoringRule.ALL
                    val stored = wanted
                        .find(MetadataId("show"))
                        .shouldNotBeNull()
                        .versions
                        .single()
                    stored.isMonitored shouldBe true
                    monitored(stored) shouldBe setOf("s1e1", "s1e2", "s1e3", "s2e1", "s2e2")
                    items.findByVersions(listOf(stored.id)).mapNotNull { it.suggestsBecause } shouldHaveSize 0
                    // What is on already isn't turned on again.
                    send(HttpMethod.Post, "/wanted/preview", body(null)).body<MonitoringPreview>() shouldBe MonitoringPreview()
                }
            }
        }

        for (includesMissing in listOf(true, false)) {
            test("a second version of a show also gets the episodes from before when that is chosen: $includesMissing") {
                with(fixture) {
                    val first = wantShow(addShow())

                    fun body(expected: MonitoringPreview?) =
                        UpdateWantedBody(
                            rule = MonitoringRule.ALL,
                            versions = listOf(
                                WantedVersion(first.id, first.libraryId, qualityProfileId = first.qualityProfileId, isMonitored = true),
                                WantedVersion(libraryId = first.libraryId, label = "4K", isMonitored = true),
                            ),
                            includesMissing = includesMissing,
                            expected = expected,
                        )
                    run {
                        val preview = send(HttpMethod.Post, "/wanted/show/preview", body(null)).body<MonitoringPreview>()
                        preview.missingCount shouldBe 5
                        send(HttpMethod.Put, "/wanted/show", body(MonitoringPreview())).status shouldBe HttpStatusCode.Conflict
                        val second = send(HttpMethod.Put, "/wanted/show", body(preview))
                            .body<WantedTitleInfo>()
                            .versions
                            .single { it.label == "4K" }
                        val monitored = items.findByVersions(listOf(second.id.shouldNotBeNull())).filter { it.isMonitored == true }
                        monitored shouldHaveSize 5
                        monitored.map { it.suggestsBecause }.toSet() shouldBe setOf(SuggestReason.EXISTING.takeUnless { includesMissing })
                    }
                }
            }
        }

        test("only the chosen seasons of a new show are monitored, and later ones follow the rule") {
            with(fixture) {
                addShow()
                run {
                    val version = WantedVersion(libraryId = shows(), isMonitored = true)
                    val body = AddWantedBody("show", version, rule = MonitoringRule.ALL, seasons = setOf(2))
                    send(HttpMethod.Post, "/wanted", body).body<WantedTitleInfo>().run {
                        chosenSeasons shouldBe mapOf(1 to false, 2 to true)
                        chosenEpisodeCount shouldBe 0
                        hasOtherOrder shouldBe false
                    }
                    val stored = wanted
                        .find(MetadataId("show"))
                        .shouldNotBeNull()
                        .versions
                        .single()
                    monitored(stored) shouldBe setOf("s2e1", "s2e2")
                    episode(stored, "s2e1").suggestsBecause shouldBe SuggestReason.EXISTING
                    db.execute("INSERT INTO show_order (metadata_id, applied_order) VALUES ('show', 'dvd')")
                    get<WantedTitleInfo>("/wanted/show").hasOtherOrder shouldBe true
                }
            }
        }

        test("the preview of a title that the server doesn't have asks the provider and stores nothing") {
            with(fixture) {
                val id = RemoteId.parseOrThrow("tmdb:tv:7")

                fun episode(
                    season: Int,
                    number: Int,
                    airDate: Instant?,
                ) = ProviderRecord.TvEpisode(
                    remoteId = RemoteId.parseOrThrow("tmdb:tv:7-$season-$number"),
                    showRemoteId = id,
                    seasonNumber = season,
                    episodeNumber = number,
                    title = "Title",
                    airDate = airDate,
                    runtime = 60.minutes,
                )
                val aired = ACQUISITION_TIME - 100.days
                val record: ProviderRecord = ProviderRecord.TvShow(
                    remoteId = id,
                    title = "Show",
                    seasons = listOf(0, 1, 2).map { season ->
                        ProviderRecord.TvSeason(
                            remoteId = RemoteId.parseOrThrow("tmdb:tv:7-$season"),
                            showRemoteId = id,
                            seasonNumber = season,
                            episodes = listOf(
                                episode(season, 1, aired),
                                episode(season, 2, ACQUISITION_TIME + 100.days),
                                episode(season, 3, null),
                            ),
                        )
                    },
                )
                coEvery { provider.fetch(id) } returns WorkerOutcome.Success(record)
                run {
                    suspend fun preview(
                        rule: MonitoringRule?,
                        seasons: Set<Int>? = null,
                    ): MonitoringPreview {
                        val version = WantedVersion(libraryId = shows(), isMonitored = true)
                        val body = AddWantedBody(id.canonical, version, rule = rule, seasons = seasons)
                        return send(HttpMethod.Post, "/wanted/preview", body).body()
                    }
                    preview(MonitoringRule.ALL).run {
                        missingCount shouldBe 2
                        missingBytes shouldBe 2 * 2_700_000_000
                    }
                    preview(MonitoringRule.NEW).missingCount shouldBe 0
                    preview(MonitoringRule.NONE, setOf(0, 2)).missingCount shouldBe 2
                    preview(MonitoringRule.ALL, setOf(2)).missingCount shouldBe 1
                }
                wanted.findAllWanted() shouldHaveSize 0
            }
        }

        test("the rule of a show changes, and stays when an app doesn't know it") {
            with(fixture) {
                val version = wantShow(addShow(), MonitoringRule.NONE)
                run {
                    val present = WantedVersion(version.id, shows(), isMonitored = true)
                    val all = UpdateWantedBody(rule = MonitoringRule.ALL, versions = listOf(present))
                    send(HttpMethod.Post, "/wanted/show/preview", all).body<MonitoringPreview>().missingCount shouldBe 5
                    monitored(version) shouldBe emptySet()
                    val wrong = UpdateWantedBody(rule = MonitoringRule.ALL, versions = listOf(present), expected = MonitoringPreview())
                    send(HttpMethod.Put, "/wanted/show", wrong).status shouldBe HttpStatusCode.Conflict
                    monitored(version) shouldBe emptySet()
                    send(HttpMethod.Put, "/wanted/show", all).body<WantedTitleInfo>().rule shouldBe MonitoringRule.ALL
                    episode(version, "s1e1").suggestsBecause shouldBe SuggestReason.EXISTING
                    send(HttpMethod.Put, "/wanted/show", UpdateWantedBody(versions = listOf(present)))
                        .body<WantedTitleInfo>()
                        .rule shouldBe MonitoringRule.ALL
                    val new = UpdateWantedBody(rule = MonitoringRule.NEW, versions = listOf(present))
                    send(HttpMethod.Put, "/wanted/show", new)
                    wanted.find(version.metadataId)?.title?.ruleSetAt shouldBe ACQUISITION_TIME
                    monitored(version) shouldBe emptySet()
                }
            }
        }

        test("another quality for monitored shows tells how many files it would replace, and is refused when that has changed") {
            with(fixture) {
                val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, episode -> episode < 3 }, ACQUISITION_TIME - 900.days)
                val profiles = QualityProfileDao(db)
                val present = profiles.findDefault().shouldNotBeNull()
                val other = present.copy(id = QualityProfileId("other"), name = "Other", isDefault = false)
                profiles.save(other)
                profiles.save(present.copy(targetTier = null))
                val version = wantShow(show)
                for (file in releases.findVideos(shows(), (1..2).map { MetadataId("show-s1e$it") })) {
                    val name = checkNotNull(ReleaseParser().parse("Show.S01E01.720p.WEB-DL.x264-GROUP"))
                    val release = json.encodeToString(name)
                    releases.save(MediaLinkReleaseRow(file.link.id, version.id, origin = ReleaseOrigin.IMPORTED, release = release))
                }
                wantedItems.refresh(listOf(show))
                episode(version, "s1e1").fileState shouldBe WantedFileState.COMPLETE
                run {
                    val body = UpdateMonitoringBody(listOf(show), qualityProfileId = other.id)
                    val preview = send(HttpMethod.Post, "/wanted/monitoring/preview", body).body<MonitoringPreview>()
                    preview.upgradeCount shouldBe 2
                    val outdated = UpdateMonitoringBody(listOf(show), qualityProfileId = other.id, expected = MonitoringPreview())
                    send(HttpMethod.Put, "/wanted/monitoring", outdated).status shouldBe HttpStatusCode.Conflict
                    wanted.findVersion(version.id)?.qualityProfileId shouldBe present.id
                    val seen = UpdateMonitoringBody(listOf(show), qualityProfileId = other.id, expected = preview)
                    send(HttpMethod.Put, "/wanted/monitoring", seen).status shouldBe HttpStatusCode.NoContent
                    wanted.findVersion(version.id)?.qualityProfileId shouldBe other.id
                }
            }
        }

        test("seasons and episodes are monitored by themselves, and follow the rule again") {
            with(fixture) {
                val version = wantShow(addShow(), MonitoringRule.NONE)
                val path = "/wanted/show/episodes"
                run {
                    val on = UpdateEpisodesBody(setOf(1), setOf(MetadataId("show-s0e1")), isMonitored = true, includesMissing = true)
                    send(HttpMethod.Post, "$path/preview", on).body<MonitoringPreview>().missingCount shouldBe 4
                    monitored(version) shouldBe emptySet()
                    send(HttpMethod.Put, path, on).status shouldBe HttpStatusCode.NoContent
                    monitored(version) shouldBe setOf("s0e1", "s1e1", "s1e2", "s1e3")
                    episode(version, "s1e1").suggestsBecause.shouldBeNull()

                    val off = UpdateEpisodesBody(episodeIds = setOf(MetadataId("show-s1e2")), isMonitored = false)
                    send(HttpMethod.Put, path, off).status shouldBe HttpStatusCode.NoContent
                    get<WantedTitleInfo>("/wanted/show").run {
                        chosenSeasons shouldBe mapOf(1 to true)
                        chosenEpisodeCount shouldBe 2
                    }
                    send(HttpMethod.Put, path, UpdateEpisodesBody(setOf(1), isMonitored = null))
                    monitored(version) shouldBe setOf("s0e1")

                    send(HttpMethod.Put, path, UpdateEpisodesBody(isMonitored = true)).status shouldBe HttpStatusCode.UnprocessableEntity
                    listOf(UpdateEpisodesBody(setOf(9), isMonitored = true), UpdateEpisodesBody(setOf(), setOf(MetadataId("x")), true))
                        .forEach { send(HttpMethod.Put, path, it).shouldFailWith(AcquisitionProblem.EPISODES_NOT_FOUND) }
                    val outdated = UpdateEpisodesBody(setOf(2), isMonitored = true, expected = MonitoringPreview(1))
                    send(HttpMethod.Put, path, outdated).body<MonitoringPreview>().missingCount shouldBe 2
                    monitored(version) shouldBe setOf("s0e1")
                }
            }
        }

        test("several shows are changed at once, and new ones are added with a rule") {
            with(fixture) {
                val movie = want(addMovie("movie"))
                val first = wantShow(addShow("first"), MonitoringRule.NONE)
                val second = addShow("second")
                val ids = listOf(movie.metadataId, first.metadataId, second)
                run {
                    val body = UpdateMonitoringBody(ids, isMonitored = true, rule = MonitoringRule.ALL)
                    // The movie is on already, and is counted like before.
                    send(HttpMethod.Post, "/wanted/monitoring/preview", body).body<MonitoringPreview>().missingCount shouldBe 11
                    send(HttpMethod.Put, "/wanted/monitoring", body).status shouldBe HttpStatusCode.NoContent
                    monitored(first) shouldHaveSize 5
                    val added = wanted.find(second).shouldNotBeNull()
                    added.title.rule shouldBe MonitoringRule.ALL
                    added.versions.single().isMonitored shouldBe true
                    monitored(added.versions.single()) shouldHaveSize 5

                    val seasons = UpdateMonitoringBody(ids, seasons = setOf(1))
                    send(HttpMethod.Put, "/wanted/monitoring", seasons).status shouldBe HttpStatusCode.UnprocessableEntity
                    send(HttpMethod.Put, "/wanted/monitoring", UpdateMonitoringBody(listOf(second), seasons = setOf(1)))
                    monitored(added.versions.single()) shouldBe setOf("s1e1", "s1e2", "s1e3")
                    val reset = UpdateMonitoringBody(listOf(second), rule = MonitoringRule.ALL, keepsChoices = false)
                    send(HttpMethod.Put, "/wanted/monitoring", reset)
                    monitored(added.versions.single()) shouldHaveSize 5

                    items.update(first.id, MetadataId("first-s1e1")) { it.copy(searchRequestedAt = ACQUISITION_TIME) }
                    send(HttpMethod.Put, "/wanted/monitoring", UpdateMonitoringBody(ids, isMonitored = false))
                    wanted.findAllWanted().flatMap { it.versions }.none { it.isMonitored == true } shouldBe true
                    episode(first, "s1e1").run {
                        searchRequestedAt.shouldBeNull()
                        nextSearchAt.shouldBeNull()
                    }
                }
            }
        }

        test("new titles get the policy of their kind and a second version, and those that are there don't") {
            with(fixture) {
                val profiles = QualityProfileDao(db)
                val (hd, uhd, small) = (1..3).map { QualityProfileId("$it".padStart(24, '0')) }
                val present = want(addMovie("present"))
                val movie = addMovie("movie")
                val anime = addMovie("anime")
                db.replaceTitleSearch(TitleSearchInfoRow(anime, providerIsAnime = true), emptyList())
                addShow()
                profiles.assign(
                    mapOf(
                        PolicyUse.SHOWS to small,
                        PolicyUse.ANIME to small,
                        PolicyUse.SECOND_MOVIES to uhd,
                        PolicyUse.SECOND_SHOWS to uhd,
                    ),
                )
                run {
                    suspend fun add(
                        id: MetadataId,
                        libraryId: LibraryId,
                        profile: QualityProfileId?,
                    ): List<QualityProfileId?> {
                        val version = WantedVersion(libraryId = libraryId, qualityProfileId = profile, isMonitored = true)
                        val rule = MonitoringRule.ALL.takeIf { libraryId == shows() }

                        fun body(expected: MonitoringPreview?) = AddWantedBody(id.value, version, rule = rule, expected = expected)
                        val preview = send(HttpMethod.Post, "/wanted/preview", body(null)).body<MonitoringPreview>()
                        val added = send(HttpMethod.Post, "/wanted", body(preview)).body<WantedTitleInfo>()
                        added.versions.all { it.isMonitored } shouldBe true
                        preview.missingCount shouldBe (if (libraryId == shows()) 5 else 1) * added.versions.size
                        return added.versions.map { it.qualityProfileId }
                    }
                    // Apps always choose the default, which nobody has looked at.
                    add(movie, movies(), hd) shouldBe listOf(hd, uhd)
                    add(anime, movies(), null) shouldBe listOf(small, uhd)
                    add(MetadataId("show"), shows(), null) shouldBe listOf(small, uhd)
                    get<WantedTitleInfo>("/wanted/movie").versions.map { it.label } shouldBe listOf(null, "4K")

                    addMovie("many")
                    addShow("many-show")
                    val ids = listOf(MetadataId("many"), MetadataId("many-show"), present.metadataId)
                    val body = UpdateMonitoringBody(ids, isMonitored = true, rule = MonitoringRule.ALL)
                    val preview = send(HttpMethod.Post, "/wanted/monitoring/preview", body).body<MonitoringPreview>()
                    preview.missingCount shouldBe 13
                    send(HttpMethod.Put, "/wanted/monitoring", body).status shouldBe HttpStatusCode.NoContent
                    ids.map { id ->
                        wanted
                            .find(id)!!
                            .versions
                            .map { it.qualityProfileId }
                            .toSet()
                    } shouldBe
                        listOf(setOf(hd, uhd), setOf(small, uhd), setOf(hd))
                    wanted.findAllWanted().flatMap { it.versions }.all { it.isMonitored == true } shouldBe true
                }
            }
        }

        test("a policy that a person has picked stays, also when it's the default") {
            with(fixture) {
                val profiles = QualityProfileDao(db)
                val (hd, _, small) = (1..3).map { QualityProfileId("$it".padStart(24, '0')) }
                profiles.assign(mapOf(PolicyUse.ANIME to small))
                val anime = listOf("old", "new", "later").map { addMovie(it) }
                anime.forEach { db.replaceTitleSearch(TitleSearchInfoRow(it, providerIsAnime = true), emptyList()) }
                run {
                    suspend fun add(
                        id: MetadataId,
                        isProfileChosen: Boolean,
                    ): WantedTitleInfo {
                        val version = WantedVersion(libraryId = movies(), qualityProfileId = hd, isProfileChosen = isProfileChosen)
                        return send(HttpMethod.Post, "/wanted", AddWantedBody(id.value, version)).body()
                    }
                    add(anime[0], isProfileChosen = false).versions.single().qualityProfileId shouldBe small
                    add(anime[1], isProfileChosen = true).versions.single().run {
                        qualityProfileId shouldBe hd
                        this.isProfileChosen shouldBe false
                    }

                    val first = want(anime[2])
                    val versions = listOf(
                        WantedVersion(first.id, first.libraryId, qualityProfileId = hd),
                        WantedVersion(libraryId = first.libraryId, label = "Other"),
                    )
                    send(HttpMethod.Put, "/wanted/later", UpdateWantedBody(versions = versions))
                        .body<WantedTitleInfo>()
                        .versions
                        .associate { it.label to it.qualityProfileId } shouldBe mapOf(null to hd, "Other" to small)
                }
            }
        }

        test("a show that two people add at the same moment is stored once, together with the shows after it") {
            with(fixture) {
                val requester = Requester(null, ContentAccess.All)
                val first = addShow("first")
                val other = addShow("other")
                val added = listOf(first, other).map { show ->
                    val version = createWantedVersion(show, shows())
                    val second = createWantedVersion(show, shows(), 2).copy(followsId = version.id)
                    showChanges.findAdded(show, version, null, ShowWish(rule = MonitoringRule.ALL, seasons = null), requester, second)
                }
                val faster = wantShow(first, index = 3)
                showChanges.store(added)
                wanted.find(first)?.versions?.map { it.id } shouldBe listOf(faster.id)
                wanted.find(other)?.versions?.map { it.followsId } shouldBe listOf(null, added.last().version.id)
            }
        }

        test("a limited user only changes what applies to nobody else") {
            with(fixture) {
                val hiddenLibrary = checkNotNull(library.addDirectory(MediaKind.TV).libraryId)
                val show = addShow()
                val version = wantShow(show, MonitoringRule.NONE)
                val hidden = wantShow(show, libraryId = hiddenLibrary, index = 2)
                val other = wantShow(addShow("hiddenshow"), libraryId = hiddenLibrary)
                limit(ContentAccess(setOf(shows())))
                run {
                    val body = UpdateEpisodesBody(setOf(1), isMonitored = true)
                    for (method in listOf(HttpMethod.Put to "", HttpMethod.Post to "/preview")) {
                        send(method.first, "/wanted/show/episodes${method.second}", body, LIMITED)
                            .shouldFailWith(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
                        send(method.first, "/wanted/hiddenshow/episodes${method.second}", body, LIMITED)
                            .shouldFailWith(AcquisitionProblem.TITLE_NOT_FOUND)
                    }
                    send(HttpMethod.Put, "/wanted/show/name", UpdateNamesakeBody(false), LIMITED)
                        .shouldFailWith(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
                    send(HttpMethod.Get, "/wanted/show/episodes?versionId=${hidden.id}", user = LIMITED)
                        .shouldFailWith(AcquisitionProblem.TITLE_NOT_FOUND)
                    send(HttpMethod.Get, "/wanted/hiddenshow/episodes?versionId=${other.id}", user = LIMITED)
                        .shouldFailWith(AcquisitionProblem.TITLE_NOT_FOUND)
                    val update = UpdateWantedBody(
                        rule = MonitoringRule.ALL,
                        numbering = ReleaseNumbering.ABSOLUTE,
                        versions = listOf(WantedVersion(version.id, shows(), isMonitored = true)),
                        keepsChoices = false,
                    )
                    send(HttpMethod.Put, "/wanted/show", update, LIMITED).status shouldBe HttpStatusCode.OK
                    wanted.find(show).shouldNotBeNull().title.run {
                        rule shouldBe MonitoringRule.NONE
                        numbering.shouldBeNull()
                    }
                    send(HttpMethod.Get, "/wanted", user = LIMITED).bodyAsText().run {
                        this shouldNotContain hiddenLibrary.value
                        this shouldNotContain "hiddenshow"
                    }
                }
            }
        }

        test("a season is searched without what was deleted or chosen by a person") {
            with(fixture) {
                val version = wantShow(addShow(seasons = mapOf(1 to 4, 2 to 2)))

                fun key(name: String) = WantedKey(version.id, MetadataId("show$name"))
                items.update(version.id, key("-s1e1").metadataId) { it.copy(fileState = WantedFileState.GONE) }
                items.update(version.id, key("-s1e2").metadataId) { it.copy(fileState = WantedFileState.BELOW_TARGET, keepsFile = true) }
                db
                    .update(METADATA)
                    .set(METADATA.FIRST_AVAILABLE_AT, ACQUISITION_TIME + 5.days)
                    .where(METADATA.ID.eq(key("-s1e3").metadataId))
                    .execute()
                library.addFile(key("-s1e2").metadataId, version.metadataId)
                run {
                    val answer = send(HttpMethod.Post, "/wanted/search", SearchWantedBody(listOf(key("-s1")))).body<SearchNowResponse>()
                    answer.leftOut.map { it.item to it.reason } shouldBe listOf(key("-s1e1") to RefusalReason.FILE_GONE)
                    // Only one is left, but the person hasn't named it.
                    coVerify(exactly = 1) { planner.searchNow(listOf(key("-s1e4")), any(), false, isNamed = false) }

                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(listOf(key("-s1")), downloadsAgain = true))
                    val both = setOf(key("-s1e1"), key("-s1e4"))
                    coVerify(exactly = 1) { planner.searchNow(match { it.toSet() == both }, any(), false, isNamed = false) }
                    episode(version, "s1e1").fileState shouldBe WantedFileState.NONE
                    episode(version, "s1e2").keepsFile shouldBe true

                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(listOf(key("-s1e4"))))
                    coVerify(exactly = 1) { planner.searchNow(listOf(key("-s1e4")), any(), false, isNamed = true) }
                    // What is left of a season in a list that was loaded before.
                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(listOf(key("-s1e4")), isGroup = true))
                    coVerify(exactly = 2) { planner.searchNow(listOf(key("-s1e4")), any(), false, isNamed = false) }
                    val kept = SearchWantedBody(listOf(key("-s1e2")), ignoresDate = true, downloadsAgain = true, isGroup = true)
                    send(HttpMethod.Post, "/wanted/search", kept)
                    coVerify(exactly = 1) { planner.searchNow(listOf(key("-s1e2")), any(), true, isNamed = false) }
                    episode(version, "s1e2").keepsFile shouldBe true
                    send(HttpMethod.Post, "/wanted/search", SearchWantedBody(listOf(key(""))))
                    val all = listOf("-s1e1", "-s1e4", "-s2e1", "-s2e2").map(::key).toSet()
                    coVerify(exactly = 1) { planner.searchNow(match { it.toSet() == all }, any(), false, isNamed = false) }
                }
            }
        }

        /** The largest show has 1071 episodes, the others share the rest. Every second episode has a file. */
        suspend fun Fixture.shouldBeFast(
            episodeCount: Int,
            slowness: Int,
        ) {
            val others = (episodeCount - LARGEST_SHOW) / (SHOW_COUNT - 1)
            val sizes = listOf(LARGEST_SHOW) + List(SHOW_COUNT - 1) { others }
            sizes.forEachIndexed { index, size ->
                val seasons = (0..size / EPISODES_OF_SEASON).associate {
                    it + 1 to minOf(
                        EPISODES_OF_SEASON,
                        size - it * EPISODES_OF_SEASON,
                    )
                }
                val hasFile = { _: Int, number: Int -> number % 2 == 0 }
                val id = library.addShow("show$index", seasons.filterValues { it > 0 }, hasFile, airedAt = ACQUISITION_TIME - 900.days)
                wanted.addVersion(createWantedTitle(id).copy(rule = MonitoringRule.ALL), createWantedVersion(id, shows()))
            }
            val first = measureTime { wantedItems.repair() }
            val rows = items.findByVersions(wanted.findAllWanted().flatMap { it.versions }.map { it.id }).toSet()
            rows shouldHaveSize sizes.sum()
            val later = List(3) { measureTime { wantedItems.repair() } }.min()
            items.findByVersions(rows.map { it.versionId }.distinct()).toSet() shouldBe rows
            run {
                suspend fun measure(path: String) =
                    List(5) { measureTime { send(HttpMethod.Get, path).status shouldBe HttpStatusCode.OK } }.min()
                val list = measure("/wanted")
                val missing = measure("/wanted?state=MISSING")
                val show = measure("/wanted/show0/episodes")
                println("$episodeCount episodes: first $first, later $later, list $list, missing $missing, largest show $show")
                (first < 20.seconds * slowness) shouldBe true
                (later < 2.seconds * slowness) shouldBe true
                listOf(list, missing, show).forEach { (it < 200.milliseconds * slowness) shouldBe true }
            }
        }

        test("23000 episodes are checked and listed in a short time") {
            // The computers that run all tests are slower, and do more at the same time.
            fixture.shouldBeFast(23_000, slowness = 5)
        }

        for (count in listOf(23_000, 50_000)) {
            test("$count episodes are as fast as they should be").config(enabled = System.getenv("WANTED_SPEED") != null) {
                fixture.shouldBeFast(count, slowness = 1)
            }
        }

        test("a file with other episodes can't be taken away from them") {
            with(fixture) {
                val version = wantShow(addShow())
                val (first, second) = listOf("s1e1", "s1e2").map { MetadataId("show-$it") }
                val double = library.addFile(listOf(first, second), version.metadataId)
                wantedItems.refresh(listOf(version.metadataId))
                val single = library.addFile(first, version.metadataId)
                run {
                    val body = ChooseFileBody(version.id, single, itemId = first)
                    val answer = send(HttpMethod.Put, "/wanted/show/file", body)
                    answer.status shouldBe HttpStatusCode.Conflict
                    answer.body<ChooseFileConflict>().episodes.map { it.metadataId } shouldBe listOf(second)
                    send(HttpMethod.Put, "/wanted/show/file", ChooseFileBody(version.id, single)).status shouldBe
                        HttpStatusCode.UnprocessableEntity
                    send(HttpMethod.Put, "/wanted/show/file", ChooseFileBody(version.id, single, MetadataId("other")))
                        .shouldFailWith(AcquisitionProblem.EPISODES_NOT_FOUND)
                }
                releases.find(double)?.versionId shouldBe version.id
                episode(version, "s1e1").keepsFile shouldBe false
            }
        }

        test("a person says whether there's another show with the same name") {
            with(fixture) {
                val show = wantShow(addShow()).metadataId
                want(addMovie("movie"))
                run {
                    send(HttpMethod.Put, "/wanted/show/name", UpdateNamesakeBody(true)).status shouldBe HttpStatusCode.NoContent
                    get<WantedTitleInfo>("/wanted/show").hasNamesake shouldBe true
                    send(HttpMethod.Put, "/wanted/show/name", UpdateNamesakeBody(false))
                    wanted.find(show)?.title?.namesake shouldBe Namesake.ACCEPTED
                    get<WantedTitleInfo>("/wanted/show").hasNamesake shouldBe false
                    send(HttpMethod.Put, "/wanted/movie/name", UpdateNamesakeBody(false))
                        .shouldFailWith(AcquisitionProblem.TITLE_NOT_SUPPORTED)
                }
            }
        }

        test("automatic downloads count the missing episodes and their shows") {
            with(fixture) {
                want(addMovie("movie"))
                val version = wantShow(addShow())
                wantShow(addShow("off"), MonitoringRule.NONE)
                items.update(version.id, MetadataId("show-s1e1")) { it.copy(fileState = WantedFileState.GONE) }
                lists.preview(ContentAccess.All).run {
                    missingCount shouldBe 5
                    missingTitleCount shouldBe 2
                    missingBytes shouldBe 4_500_000_000 + 4 * 2_025_000_000L
                }
                lists.preview(ContentAccess.All, listOf(version.id)).missingCount shouldBe 4
                val download = createAcquisition("download", version.metadataId, version.libraryId, AcquisitionState.DOWNLOADING)
                AcquisitionDao(db).insert(download.copy(versionId = version.id), listOf(MetadataId("show-s1e2")))
                lists.preview(ContentAccess.All, listOf(version.id)).missingCount shouldBe 3
            }
        }

        test("the pages of a show, its seasons and episodes tell what is missing") {
            with(fixture) {
                val version = wantShow(addShow())
                items.update(version.id, MetadataId("show-s1e1")) { it.copy(fileState = WantedFileState.GONE) }
                val pages = TitleAcquisitions(mockk { coEvery { findForTitles(any(), any(), any()) } returns emptyMap() }, wanted, statuses)
                val show = TvShow(
                    id = version.metadataId,
                    name = "show",
                    tmdbId = -1,
                    overview = "",
                    firstAirDate = null,
                    createdAt = ACQUISITION_TIME,
                    contentRating = null,
                )

                suspend fun find(access: ContentAccess = ContentAccess.All) =
                    (pages.addTo(TvShowResponse(show, emptyList()), access, canManage = true) as TvShowResponse).wanted
                find().shouldNotBeNull().counts.associate { it.state to it.count } shouldBe
                    mapOf(WantedState.NOT_MONITORED to 1, WantedState.FILE_GONE to 1, WantedState.MISSING to 4)
                find(ContentAccess(emptySet())).shouldBeNull()

                suspend fun findSeason(canManage: Boolean): SeasonWanted? {
                    val episodes = (1..3).map { number ->
                        Episode(
                            id = MetadataId("show-s1e$number"),
                            showId = version.metadataId,
                            seasonId = MetadataId("show-s1"),
                            name = "Part $number",
                            tmdbId = -1,
                            overview = "",
                            airDate = null,
                            number = number,
                            seasonNumber = 1,
                            tmdbRating = null,
                        )
                    }
                    val season = TvSeason(MetadataId("show-s1"), "Season 1", "", 1, airDate = null, tmdbId = null)
                    return (pages.addTo(SeasonResponse(show, season, episodes), ContentAccess.All, canManage) as SeasonResponse).wanted
                }
                findSeason(canManage = true).shouldNotBeNull().isMonitored shouldBe true
                findSeason(canManage = false).shouldNotBeNull().run {
                    // Its episodes only say that they aren't monitored when others are.
                    isMonitored shouldBe true
                    goneCount shouldBe 0
                }
                items.findNextAirDates(listOf(version.id), ACQUISITION_TIME) shouldBe emptyMap()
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
