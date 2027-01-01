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

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.decision.SizeLimit
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.policy.PolicyEffects
import anystream.acquisition.policy.PolicyPreviews
import anystream.acquisition.policy.PreviewKind
import anystream.acquisition.provider.ReleaseProvider
import anystream.acquisition.provider.ReleaseProviderAbilities
import anystream.acquisition.provider.ReleaseProviderConfig
import anystream.acquisition.provider.ReleaseProviderDescription
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.wanted.DeletedTitles
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.data.UserSession
import anystream.db.ACQUISITION_TIME
import anystream.db.AcquisitionDao
import anystream.db.DeletedTitleDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseProviderDao
import anystream.db.ReleaseSearchDao
import anystream.db.SeasonGroupDao
import anystream.db.SeenReleaseDao
import anystream.db.SettingsDao
import anystream.db.TEST_PROFILE
import anystream.db.TestLibrary
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.UserAccessDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createReleaseSearch
import anystream.db.createReleaseSearchResult
import anystream.db.createWantedItem
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.replaceTitleSearch
import anystream.db.tables.references.METADATA
import anystream.json
import anystream.library.LibraryCoordinator
import anystream.library.files.LibraryFiles
import anystream.library.observability.NotificationBus
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.RefreshDepth
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.ReleaseSearchId
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.TitleSearchInfoRow
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyEffect
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyPreviewBody
import anystream.models.api.PolicySetup
import anystream.models.api.PolicySetupBody
import anystream.models.api.PolicySetupResult
import anystream.models.api.PolicyUse
import anystream.models.api.ReleasePolicy
import anystream.models.api.SaveAssignmentsBody
import anystream.models.api.SavePolicyBody
import anystream.models.api.TitlePolicy
import anystream.service.acquisition.Policies
import anystream.service.acquisition.PolicySetups
import anystream.settings.ServerSettings
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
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
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.nio.file.FileSystem
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation

private const val ADMIN = "admin"
private const val MANAGER = "manager"
private const val LIMITED = "limited"
private val IN_4K = QualityProfileId("000000000000000000000002")
private val KINDS = listOf(PolicyUse.MOVIES, PolicyUse.SHOWS, PolicyUse.ANIME)

private fun item(
    type: String,
    vararg choices: String,
    missing: PolicyMissing = PolicyMissing.TAKE_OTHER,
) = PolicyItem(type, 5, choices.map { PolicyChoice(it) }, missing)

private val inFullHd = ReleasePolicy(listOf(item("picture", "1080p", missing = PolicyMissing.REPLACE_LATER), item("language", "original")))

class PolicyRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        class Fixture {
            var now: Instant = ACQUISITION_TIME
            val library = TestLibrary(db)
            val profiles = QualityProfileDao(db)
            val wanted = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val searches = TitleSearchDao(db)
            val providers = ReleaseProviderDao(db)
            val wantedItems = mockk<WantedItems>(relaxed = true)
            val coordinator = mockk<LibraryCoordinator>(relaxed = true)
            private val metadata = MetadataDao(db)
            private val access = UserAccessDao(db)
            private val clock = object : Clock {
                override fun now() = this@Fixture.now
            }
            private val sites = object : ReleaseProviderFactory {
                override val descriptions = listOf("one", "two").map {
                    ReleaseProviderDescription(
                        routeId = it,
                        siteId = it,
                        name = "Site $it",
                        protocol = DownloadProtocol.TORRENT,
                        addresses = listOf("https://$it.test"),
                        abilities = ReleaseProviderAbilities(),
                    )
                }

                override fun create(
                    routeId: String,
                    config: ReleaseProviderConfig,
                ): ReleaseProvider = error("No site is asked")
            }
            private val seasonGroups = SeasonGroups(SeasonGroupDao(db), wanted)
            val previews = PolicyPreviews(
                seenDao = SeenReleaseDao(db),
                metadataDao = metadata,
                searchDao = searches,
                profileDao = profiles,
                providers = mockk {
                    coEvery { findEnabled(any()) } returns emptyList()
                    coEvery { findNames() } returns emptyMap()
                },
                wantedDao = wanted,
                seasonGroups = seasonGroups,
                clock = clock,
            )
            val effects = PolicyEffects(wanted, items, MediaLinkReleaseDao(db), searches, metadata, seasonGroups, clock)
            private val policies = Policies(
                profileDao = profiles,
                providerDao = providers,
                sites = sites,
                wantedDao = wanted,
                searchDao = searches,
                metadataDao = metadata,
                library = coordinator,
                wantedItems = wantedItems,
                previews = previews,
                effects = effects,
                scope = CoroutineScope(Dispatchers.Unconfined),
                clock = clock,
            )
            private val setups = PolicySetups(policies, profiles, previews)

            /** Those of the server, for tests that look at more than that they are told. */
            fun createWantedItems(fs: FileSystem): WantedItems {
                val files = mockk<LibraryFiles> { coEvery { isConnected(any()) } returns true }
                return WantedItems(
                    wantedDao = wanted,
                    itemDao = items,
                    dateDao = TitleReleaseDateDao(db),
                    searchDao = searches,
                    metadataDao = metadata,
                    profileDao = profiles,
                    releaseDao = MediaLinkReleaseDao(db),
                    mediaLinkDao = MediaLinkDao(db),
                    libraryDao = LibraryDao(db),
                    requestDao = MediaRequestDao(db),
                    deletedTitles = DeletedTitles(DeletedTitleDao(db), LibraryDao(db), files, fs),
                    seasonGroups = SeasonGroups(SeasonGroupDao(db), wanted),
                    library = files,
                    states = AcquisitionStates(AcquisitionDao(db), clock),
                    bus = NotificationBus(),
                    titleLocks = TitleLocks(),
                    fs = fs,
                    clock = clock,
                )
            }

            suspend fun wantMovie(
                id: String,
                hasFile: Boolean = false,
            ): MetadataId {
                val movie = library.addMovie(id, hasFile)
                val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE))
                wanted.addVersion(createWantedTitle(movie), version)
                items.save(
                    listOf(createWantedItem(version).copy(fileState = if (hasFile) WantedFileState.COMPLETE else WantedFileState.NONE)),
                )
                return movie
            }

            /** Releases that the server has found for a movie or episode. */
            suspend fun find(
                titleId: MetadataId,
                kind: MediaKind,
                itemId: MetadataId,
                vararg names: String,
            ) {
                val version = createWantedVersion(titleId, library.libraryId(kind))
                wanted.addVersion(createWantedTitle(titleId), version)
                val search = createReleaseSearch(ReleaseSearchId("search-$titleId"), version)
                val results = names.mapIndexed { index, name ->
                    createReleaseSearchResult(search.id, index).copy(releaseTitle = name, sizeBytes = 2_000_000_000)
                }
                ReleaseSearchDao(db).save(search.copy(itemIds = listOf(itemId)), results)
            }

            suspend fun limit(access: ContentAccess) = this.access.save(library.addUser(LIMITED), access)

            suspend fun useLanguage(code: String) {
                SettingsDao(db).createSettings(listOf(ServerSettings.Language))
                SettingsDao(db).save(mapOf(ServerSettings.Language.key to "\"$code\""))
            }

            fun run(block: suspend PolicyClient.() -> Unit) =
                testApplication {
                    application {
                        install(ContentNegotiation) { json(json) }
                        install(Authentication) {
                            bearer {
                                authenticate {
                                    val permission = when (it.token) {
                                        ADMIN -> Permission.ConfigureSystem
                                        MANAGER, LIMITED -> Permission.ManageTorrents
                                        else -> Permission.ViewCollection
                                    }
                                    val permissions = setOf(permission) + setOf(Permission.ManageTorrents).filter { _ -> it.token == ADMIN }
                                    UserSession(UserId(it.token), permissions)
                                }
                            }
                        }
                        install(PermissionAuthorization) {
                            global(Permission.Global)
                            extract { (it as UserSession).permissions }
                        }
                        routing {
                            PolicyRoutes(policies, setups, access).init(this)
                            QualityProfileRoutes(profiles).init(this)
                        }
                    }
                    PolicyClient(createClient { install(ClientContentNegotiation) { json(json) } }).block()
                }
        }

        val fixture by bindForTest({ Fixture() })

        test("profiles of an older version look like policies and stay as they are") {
            with(fixture) {
                val before = profiles.findAll()
                wantMovie("movie")
                run {
                    val all = findAll(user = MANAGER)
                    all.isSetUp shouldBe false
                    all.policies shouldHaveSize 4
                    all.policies.first().run {
                        id shouldBe TEST_PROFILE
                        isOfOlderVersion shouldBe true
                        titleCount shouldBe 1
                        uses shouldBe KINDS
                        policy.items.map { it.type } shouldContain "picture"
                    }
                    all.assignments.associate { it.use to it.policyId } shouldBe
                        PolicyUse.entries.associateWith { use -> TEST_PROFILE.takeIf { use in KINDS } }
                    all.items.find { it.type == "site" }.shouldBeNull()
                }
                profiles.findAll() shouldBe before
            }
        }

        test("a site has its name, also when a policy still has one that isn't set up anymore") {
            with(fixture) {
                providers.save(
                    ReleaseProviderRow(
                        id = ReleaseProviderId("one"),
                        isEnabled = true,
                        priority = 1,
                        minimumSeeders = 1,
                        needsBothGoals = false,
                        packNeedsBothGoals = false,
                        multiLanguages = "[]",
                    ),
                )
                run {
                    findAll().siteNames() shouldContainExactly listOf("Site one")
                    create("Sites", ReleasePolicy(listOf(item("site", "two"))))
                    findAll().siteNames() shouldContainExactly listOf("Site one", "Site two")
                }
            }
        }

        test("only administrators change anything") {
            with(fixture) {
                run {
                    val body = SavePolicyBody("Name", inFullHd)

                    suspend fun status(
                        method: HttpMethod,
                        path: String,
                        body: suspend (String) -> HttpResponse = { send(method, path, it) },
                    ) = listOf(MANAGER, "viewer").map { body(it).status }.distinct() shouldBe listOf(HttpStatusCode.Forbidden)
                    status(HttpMethod.Post, "/policies") { send(HttpMethod.Post, "/policies", body, it) }
                    status(HttpMethod.Put, "/policies/x") { send(HttpMethod.Put, "/policies/$TEST_PROFILE", body, it) }
                    status(HttpMethod.Delete, "/policies/$TEST_PROFILE")
                    status(HttpMethod.Put, "") { send(HttpMethod.Put, "/policies/assignments", SaveAssignmentsBody(emptyList()), it) }
                    status(HttpMethod.Post, "") { send(HttpMethod.Post, "/policies/preview", PolicyPreviewBody(inFullHd), it) }
                    status(HttpMethod.Get, "/policies/setup")
                    status(HttpMethod.Post, "") { send(HttpMethod.Post, "/policies/setup", PolicySetupBody(emptyMap()), it) }
                    status(HttpMethod.Post, "") { send(HttpMethod.Post, "/policies/setup/preview", PolicySetupBody(emptyMap()), it) }
                    status(HttpMethod.Post, "") { send(HttpMethod.Post, "/policies/$TEST_PROFILE/effect", inFullHd, it) }
                    status(HttpMethod.Post, "/policies/$TEST_PROFILE/replace")
                    send(HttpMethod.Get, "/policies", "viewer").status shouldBe HttpStatusCode.Forbidden
                    send(HttpMethod.Get, "/wanted/movie/policy", "viewer").status shouldBe HttpStatusCode.Forbidden
                }
                profiles.findAll().none { it.policy != null } shouldBe true
            }
        }

        test("a policy is created, changed and deleted, and what this server doesn't know stays in it") {
            with(fixture) {
                run {
                    val unknown = item("smell", "roses", "tulips", missing = PolicyMissing.REFUSE)
                    val policy = inFullHd.copy(items = inFullHd.items + unknown + item("hdr", "hdr99"))
                    create("  Mine ", policy)
                    val created = findAll().policies.single { it.name == "Mine" }
                    created.policy shouldBe policy
                    created.isOfOlderVersion shouldBe false
                    findAll().isSetUp shouldBe true
                    profiles.find(created.id)?.policySavedAt shouldBe ACQUISITION_TIME

                    now += 1.days
                    send(HttpMethod.Put, "/policies/${created.id}", SavePolicyBody("Renamed", policy)).status shouldBe
                        HttpStatusCode.NoContent
                    profiles.find(created.id)?.policySavedAt shouldBe ACQUISITION_TIME
                    val changed = policy.copy(waitMinutes = 45)
                    send(HttpMethod.Put, "/policies/${created.id}", SavePolicyBody("Renamed", changed)).status shouldBe
                        HttpStatusCode.NoContent
                    findAll().policies.single { it.id == created.id }.run {
                        name shouldBe "Renamed"
                        this.policy shouldBe changed
                    }
                    profiles.find(created.id)?.policySavedAt shouldBe now

                    send(HttpMethod.Delete, "/policies/${created.id}").status shouldBe HttpStatusCode.NoContent
                    send(HttpMethod.Delete, "/policies/${created.id}").status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Put, "/policies/${created.id}", SavePolicyBody("Gone", policy)).status shouldBe HttpStatusCode.NotFound
                }
            }
        }

        test("changes that somebody else has saved are only replaced on purpose") {
            with(fixture) {
                run {
                    create("Mine", inFullHd)

                    suspend fun mine() = findAll().policies.single { it.uses.isEmpty() && it.policy.items == inFullHd.items }

                    suspend fun save(
                        name: String,
                        waitMinutes: Int,
                        version: String?,
                    ) = send(
                        HttpMethod.Put,
                        "/policies/${mine().id}",
                        SavePolicyBody(name, inFullHd.copy(waitMinutes = waitMinutes), version),
                    ).status
                    val opened = mine().version.shouldNotBeNull()
                    save("Mine", 45, opened) shouldBe HttpStatusCode.NoContent
                    save("Mine", 60, opened) shouldBe HttpStatusCode.Conflict
                    mine().policy.waitMinutes shouldBe 45
                    // The name is part of it.
                    val changed = mine().version
                    save("Other", 45, changed) shouldBe HttpStatusCode.NoContent
                    save("Mine", 45, changed) shouldBe HttpStatusCode.Conflict
                    save("Mine", 60, version = null) shouldBe HttpStatusCode.NoContent
                    mine().run { name to policy.waitMinutes } shouldBe ("Mine" to 60)
                }
            }
        }

        test("a policy in use can't be deleted") {
            with(fixture) {
                wantMovie("movie")
                run {
                    send(HttpMethod.Put, "/quality-profiles/$IN_4K/default").status shouldBe HttpStatusCode.NoContent
                    findAll().policies.first { it.id == IN_4K }.uses shouldBe KINDS
                    // The first one has a title, the other one is what new titles get.
                    send(HttpMethod.Delete, "/policies/$TEST_PROFILE").status shouldBe HttpStatusCode.Conflict
                    send(HttpMethod.Delete, "/policies/$IN_4K").status shouldBe HttpStatusCode.Conflict
                }
            }
        }

        test("the sizes of a profile of an older version stay when it's saved, and titles are checked again") {
            with(fixture) {
                val movie = wantMovie("movie")
                val sizes = listOf(SizeLimit(minimum = 1.0, preferred = 2.0))
                profiles.save(
                    profiles
                        .find(TEST_PROFILE)!!
                        .toProfile()
                        .copy(sizes = sizes, name = "x".repeat(60))
                        .toRow(),
                )
                run {
                    val old = findAll().policies.first { it.id == TEST_PROFILE }
                    val body = SavePolicyBody(old.name, old.policy.copy(stopAfterDays = 10))
                    send(HttpMethod.Put, "/policies/$TEST_PROFILE", body).status shouldBe HttpStatusCode.NoContent
                    findAll().policies.first { it.id == TEST_PROFILE }.isOfOlderVersion shouldBe false
                }
                profiles.find(TEST_PROFILE)!!.toProfile().sizes shouldBe sizes
                profiles.findDefault()?.id shouldBe TEST_PROFILE
                coVerify { wantedItems.refresh(listOf(movie)) }
            }
        }

        test("what can't be right is refused") {
            with(fixture) {
                run {
                    val picture = inFullHd.items.first()
                    val wrong = listOf(
                        inFullHd.copy(items = listOf(picture, picture)),
                        inFullHd.copy(items = listOf(picture.copy(type = " "))),
                        inFullHd.copy(items = listOf(picture.copy(points = 21))),
                        inFullHd.copy(items = listOf(picture.copy(points = -1))),
                        inFullHd.copy(items = listOf(item("group", "FOX", "FOX"))),
                        inFullHd.copy(items = listOf(item("group", "x".repeat(101)))),
                        inFullHd.copy(items = listOf(item("group", *Array(31) { "$it" }))),
                        inFullHd.copy(items = List(31) { item("$it", "a") }),
                        inFullHd.copy(waitMinutes = -1),
                        inFullHd.copy(checkMinutes = 0),
                        inFullHd.copy(stopAfterDays = 0),
                    )
                    val refused = HttpStatusCode.UnprocessableEntity
                    wrong.forEach { policy ->
                        send(HttpMethod.Post, "/policies", SavePolicyBody("Name", policy)).status shouldBe refused
                        send(HttpMethod.Post, "/policies/preview", PolicyPreviewBody(policy)).status shouldBe refused
                        send(HttpMethod.Post, "/policies/$TEST_PROFILE/effect", policy).status shouldBe refused
                    }
                    listOf(" ", "x".repeat(41), "a\nb").forEach {
                        send(HttpMethod.Post, "/policies", SavePolicyBody(it, inFullHd)).status shouldBe refused
                    }
                    send(HttpMethod.Post, "/policies", mapOf("name" to "Name")).status shouldBe refused
                    findAll().policies shouldHaveSize 4
                }
            }
        }

        test("every kind of title gets its policy, and only second versions can be turned off") {
            with(fixture) {
                run {
                    suspend fun assign(vararg assignments: Pair<PolicyUse?, QualityProfileId?>) =
                        send(
                            HttpMethod.Put,
                            "/policies/assignments",
                            SaveAssignmentsBody(assignments.map { (use, id) -> PolicyAssignment(use, id) }),
                        ).status
                    assign(PolicyUse.MOVIES to IN_4K, PolicyUse.SECOND_SHOWS to IN_4K) shouldBe HttpStatusCode.NoContent
                    findAll().policies.first { it.id == IN_4K }.uses shouldBe listOf(PolicyUse.MOVIES, PolicyUse.SECOND_SHOWS)
                    profiles.findDefault()?.id shouldBe IN_4K
                    assign(PolicyUse.SECOND_SHOWS to null) shouldBe HttpStatusCode.NoContent
                    assign(PolicyUse.SHOWS to null) shouldBe HttpStatusCode.UnprocessableEntity
                    assign(null to IN_4K) shouldBe HttpStatusCode.UnprocessableEntity
                    assign(PolicyUse.SHOWS to QualityProfileId("gone")) shouldBe HttpStatusCode.UnprocessableEntity
                    findAll().assignments.mapNotNull { it.policyId } shouldBe listOf(IN_4K, TEST_PROFILE, TEST_PROFILE)
                }
            }
        }

        test("a policy is tried with made-up releases, and with real ones that the server has seen") {
            with(fixture) {
                val movie = library.addMovie("movie", hasFile = false)
                val show = library.addShow("show", mapOf(2 to 1), hasFile = { _, _ -> false })
                val episode = MetadataId("show-s2e1")
                find(movie, MediaKind.MOVIE, movie, "Movie.2024.720p.WEB-DL.H.264-FOX", "Movie.2024.1080p.WEB-DL.H.264-LYNX")
                find(show, MediaKind.TV, episode, "Show.S02E01.1080p.WEB-DL.H.264-FOX")
                limit(ContentAccess(setOf(library.libraryId(MediaKind.TV))))
                run {
                    suspend fun preview(
                        id: MetadataId?,
                        isForShows: Boolean,
                    ): PolicyPreview = send(HttpMethod.Post, "/policies/preview", PolicyPreviewBody(inFullHd, id, isForShows)).body()

                    listOf(true, false).forEach { isForShows ->
                        preview(null, isForShows).run {
                            title.shouldBeNull()
                            titles shouldHaveSize 1
                            releases
                                .first()
                                .score.refused
                                .shouldBeNull()
                            releases
                                .last()
                                .score.refused
                                .shouldNotBeNull()
                            releases.forEach { it.group.shouldNotBeNull() }
                        }
                    }
                    preview(movie, isForShows = false).run {
                        title?.name shouldBe "movie"
                        releases.map { it.group } shouldBe listOf("LYNX", "FOX")
                        releases.map { it.score.refused == null } shouldBe listOf(true, false)
                        releases.first().labels shouldContain "2.0 GB"
                    }
                    preview(episode, isForShows = true).run {
                        title?.name shouldBe "show · Season 2, episode 1"
                        releases.single().title shouldBe "Show.S02E01.1080p.WEB-DL.H.264-FOX"
                    }
                    // Nothing was found for it.
                    preview(MetadataId("gone"), isForShows = false).title.shouldBeNull()
                }
            }
        }

        test("titles that a user can't see don't take the place of others") {
            with(fixture) {
                val hidden = (10..29).map { library.addMovie("hidden-$it", minAge = 18) }
                val visible = library.addMovie("visible", minAge = 6)
                // The newest searches come first, and then they are sorted by their id.
                (hidden + visible).forEach { find(it, MediaKind.MOVIE, it, "Movie.2024.720p.WEB-DL.H.264-FOX") }
                val access = ContentAccess(maxAge = 12)
                previews.findTitles(PreviewKind.MOVIES, access).map { it.name } shouldBe listOf("visible")
                previews.findTitles(PreviewKind.MOVIES, ContentAccess.All) shouldHaveSize 20

                val libraryId = library.libraryId(MediaKind.MOVIE)
                val releases = MediaLinkReleaseDao(db)
                val name = "Movie.2024.720p.WEB-DL.H.264-FOX"
                db.execute("UPDATE media_link SET size_bytes = 3000, modified_at = 1000")
                items.save((hidden + visible).map { createWantedItem(createWantedVersion(it, libraryId)) })
                releases.findVideos(libraryId, hidden + visible).forEach { file ->
                    releases.save(
                        MediaLinkReleaseRow(
                            mediaLinkId = file.link.id,
                            versionId = createWantedVersion(file.titleIds.single(), libraryId).id,
                            releaseTitle = name,
                            release = json.encodeToString(ReleaseName.serializer(), ReleaseParser(Clock.System).parse(name)!!),
                            origin = ReleaseOrigin.IMPORTED,
                            importedAt = ACQUISITION_TIME - 10.days,
                        ),
                    )
                }
                val profile = profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile()
                effects.find(profile, inFullHd, access).run {
                    fileCount shouldBe 21
                    titles shouldBe listOf("visible")
                }
                effects.find(profile, inFullHd, ContentAccess.All).titles shouldHaveSize 10
            }
        }

        test("the questions are in the language of the server, and answers that don't exist are refused") {
            with(fixture) {
                useLanguage("de")
                run {
                    val setup = send(HttpMethod.Get, "/policies/setup").body<PolicySetup>()
                    setup.questions.map { it.answers.size } shouldBe listOf(4, 3, 3, 3, 3, 3)
                    setup.questions.map { question -> question.answers.indexOfFirst { it.isSelected } } shouldBe listOf(1, 0, 0, 0, 0, 0)
                    json.encodeToString(PolicySetup.serializer(), setup).run {
                        this shouldContain "Your language is German."
                        this shouldNotContain "English"
                    }
                    setup.questions.forEach { question ->
                        question.answers.forEach { answer ->
                            val body = PolicySetupBody(mapOf(question.id to answer.id))
                            send(HttpMethod.Post, "/policies/setup/preview", body).body<PolicySetupResult>().examples.run {
                                map { it.title } shouldBe listOf(null, null, null)
                                forEach {
                                    it.releases
                                        .first()
                                        .score.refused
                                        .shouldBeNull()
                                }
                            }
                        }
                    }
                    val wrong = PolicySetupBody(mapOf("picture" to "8k"))
                    send(HttpMethod.Post, "/policies/setup/preview", wrong).status shouldBe HttpStatusCode.UnprocessableEntity
                    send(HttpMethod.Post, "/policies/setup", wrong).status shouldBe HttpStatusCode.UnprocessableEntity
                    findAll().isSetUp shouldBe false
                }
            }
        }

        test("each picture quality has examples in both languages") {
            with(fixture) {
                run {
                    val pictures = send(HttpMethod.Get, "/policies/setup").body<PolicySetup>().questions.first { it.id == "picture" }
                    for (answer in pictures.answers) {
                        val body = PolicySetupBody(mapOf("picture" to answer.id))
                        val examples = send(HttpMethod.Post, "/policies/setup/preview", body).body<PolicySetupResult>().examples
                        withClue(answer.id) { examples.forEach { it.releases.first().title shouldContain "DUAL" } }
                    }
                }
            }
        }

        test("the answers pick from titles of the library when there are some") {
            with(fixture) {
                val movie = library.addMovie("movie", hasFile = false)
                val anime = library.addShow("anime", mapOf(1 to 1), hasFile = { _, _ -> false })
                db.replaceTitleSearch(TitleSearchInfoRow(anime, originalLanguage = "ja", providerIsAnime = true), emptyList())
                find(movie, MediaKind.MOVIE, movie, "Movie.2024.1080p.WEB-DL.H.264-LYNX")
                find(anime, MediaKind.TV, MetadataId("anime-s1e1"), "Anime.S01E01.1080p.WEB-DL.JAPANESE.H.264-FOX")
                run {
                    val body = PolicySetupBody(emptyMap())
                    send(HttpMethod.Post, "/policies/setup/preview", body)
                        .body<PolicySetupResult>()
                        .examples
                        .map { it.title?.metadataId?.value } shouldBe listOf("movie", "anime-s1e1")
                }
            }
        }

        test("the setup makes the policies and uses them, and updates them the next time") {
            with(fixture) {
                run {
                    setUp()
                    val first = findAll()
                    first.isSetUp shouldBe true
                    first.usedNames() shouldBe mapOf("Movies" to PolicyUse.MOVIES, "Shows" to PolicyUse.SHOWS, "Anime" to PolicyUse.ANIME)
                    first.named("Movies").choicesOf("picture") shouldBe listOf("1080p", "720p", "2160p")
                    first.named("Movies").choicesOf("codec") shouldBe listOf("av1", "hevc", "h264")
                    first.named("Movies").choicesOf("group_before").shouldBeNull()
                    first.named("Shows").choicesOf("group_before").shouldNotBeNull()
                    first.named("Anime").choicesOf("language") shouldBe listOf("original+server", "server", "original")
                    first.policies.count { it.isOfOlderVersion } shouldBe 4

                    setUp("picture" to "both", "episodes" to "soon", "files" to "everywhere", "anime" to "original")
                    val second = findAll()
                    second.usedNames() shouldBe first.usedNames() +
                        mapOf("Movies in 4K" to PolicyUse.SECOND_MOVIES, "Shows in 4K" to PolicyUse.SECOND_SHOWS)
                    listOf("Movies", "Shows", "Anime").forEach { second.named(it).id shouldBe first.named(it).id }
                    second.named("Movies in 4K").choicesOf("picture") shouldBe listOf("2160p")
                    second.named("Shows").choicesOf("codec") shouldBe listOf("h264", "hevc", "av1")
                    second.named("Shows").choicesOf("group_before").shouldBeNull()
                    second.named("Anime").choicesOf("language") shouldBe listOf("original")

                    setUp("picture" to "2160p", "episodes" to "group_long")
                    val third = findAll()
                    third.usedNames() shouldBe first.usedNames()
                    third.policies shouldHaveSize second.policies.size
                    third.named("Movies").choicesOf("picture") shouldBe listOf("2160p", "1080p")
                    third.named("Shows").policy.waitMinutes shouldBe 1_440
                }
            }
        }

        test("the setup leaves a profile of an older version alone that has the same name") {
            with(fixture) {
                val old = profiles.find(IN_4K)!!.copy(name = "movies")
                profiles.save(old)
                run {
                    setUp()
                    val created = findAll().policies.single { it.uses == listOf(PolicyUse.MOVIES) }
                    created.name shouldBe "Movies 2"
                    profiles.find(IN_4K) shouldBe old
                    setUp("picture" to "720p")
                    findAll().policies.single { it.uses == listOf(PolicyUse.MOVIES) }.id shouldBe created.id
                    findAll().policies.count { it.name.startsWith("movies", ignoreCase = true) } shouldBe 2
                }
            }
        }

        test("files from before are only compared when somebody asks for it") {
            with(fixture) {
                val low = wantMovie("low", hasFile = true)
                val good = wantMovie("good", hasFile = true)
                val foreign = wantMovie("foreign", hasFile = true)
                val releases = MediaLinkReleaseDao(db)
                listOf(low to "720p", good to "1080p", foreign to "720p").forEach { (movie, picture) ->
                    val file = releases.findVideos(library.libraryId(MediaKind.MOVIE), listOf(movie)).single().link
                    db.execute("UPDATE media_link SET size_bytes = 3000, modified_at = 1000 WHERE id = ?", file.id.value)
                    // Files of others only go when their length is known.
                    val video = StreamEncoding(
                        id = StreamEncodingId("video-${file.id}"),
                        codecName = "h264",
                        duration = 100.minutes,
                        type = StreamEncodingType.VIDEO,
                        mediaLinkId = file.id,
                        default = true,
                    )
                    MediaLinkDao(db).insertStreamDetails(listOf(video))
                    val name = "Movie.2024.$picture.WEB-DL.H.264-FOX"
                    releases.save(
                        MediaLinkReleaseRow(
                            mediaLinkId = file.id,
                            versionId = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)).id,
                            releaseTitle = name,
                            release = json.encodeToString(ReleaseName.serializer(), ReleaseParser(Clock.System).parse(name)!!),
                            origin = if (movie == foreign) ReleaseOrigin.FILE_NAME else ReleaseOrigin.IMPORTED,
                            importedAt = ACQUISITION_TIME - 10.days,
                        ),
                    )
                }
                run {
                    val path = "/policies/$TEST_PROFILE"
                    // A profile of an older version has always compared them.
                    send(HttpMethod.Post, "$path/replace").status shouldBe HttpStatusCode.Conflict
                    send(HttpMethod.Put, path, SavePolicyBody("1080p", inFullHd)).status shouldBe HttpStatusCode.NoContent
                    profiles.find(TEST_PROFILE)?.policySavedAt shouldBe ACQUISITION_TIME

                    send(HttpMethod.Post, "$path/effect", inFullHd).body<PolicyEffect>().run {
                        titles shouldBe listOf("low")
                        fileCount shouldBe 1
                        sizeBytes shouldBe 3_000
                    }
                    wanted.setReplacesOwnFiles(foreign, true)
                    send(HttpMethod.Post, "$path/effect", inFullHd).body<PolicyEffect>().titles shouldBe listOf("foreign", "low")
                    wanted.setReplacesOwnFiles(foreign, false)
                    profiles.find(TEST_PROFILE)?.policySavedAt shouldBe ACQUISITION_TIME
                    now += 5.minutes
                    send(HttpMethod.Post, "$path/replace").status shouldBe HttpStatusCode.Accepted
                    profiles.find(TEST_PROFILE)!!.run {
                        policySavedAt.shouldBeNull()
                        policyReplacedAt shouldBe now
                    }
                    send(HttpMethod.Post, "/policies/gone/replace").status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Post, "/policies/gone/effect", inFullHd).status shouldBe HttpStatusCode.NotFound
                }
                releases.findVideos(library.libraryId(MediaKind.MOVIE), listOf(low, good, foreign)) shouldHaveSize 3
            }
        }

        test("files that were imported long ago are replaced as well after somebody asked for it, for as long as new ones") {
            with(fixture) {
                val movie = wantMovie("movie", hasFile = true)
                db
                    .update(METADATA)
                    .set(METADATA.FIRST_AVAILABLE_AT, ACQUISITION_TIME - 900.days)
                    .where(METADATA.ID.eq(movie))
                    .execute()
                val libraryId = library.libraryId(MediaKind.MOVIE)
                val version = wanted.find(movie)!!.versions.single()
                val releases = MediaLinkReleaseDao(db)
                val file = releases.findVideos(libraryId, listOf(movie)).single().link
                val name = "Movie.2024.720p.WEB-DL.H.264-FOX"
                releases.save(
                    MediaLinkReleaseRow(
                        mediaLinkId = file.id,
                        versionId = version.id,
                        releaseTitle = name,
                        release = json.encodeToString(ReleaseName.serializer(), ReleaseParser(Clock.System).parse(name)!!),
                        origin = ReleaseOrigin.IMPORTED,
                        importedAt = ACQUISITION_TIME - 100.days,
                    ),
                )
                val real = createWantedItems(fs)
                coEvery { wantedItems.refresh(any()) } coAnswers { real.refresh(firstArg()) }

                suspend fun item() = items.find(version.id, movie).shouldNotBeNull()
                run {
                    val path = "/policies/$TEST_PROFILE"
                    send(HttpMethod.Put, path, SavePolicyBody("1080p", inFullHd)).status shouldBe HttpStatusCode.NoContent
                    eventually(10.seconds) { coVerify(exactly = 1) { wantedItems.refresh(any()) } }
                    real.refresh(listOf(movie))
                    item().fileState shouldBe WantedFileState.COMPLETE

                    now += 1.days
                    send(HttpMethod.Post, "$path/replace").status shouldBe HttpStatusCode.Accepted
                    eventually(10.seconds) { item().fileState shouldBe WantedFileState.BELOW_TARGET }
                    item().run {
                        improvesUntil shouldBe now + 30.days
                        nextSearchAt.shouldNotBeNull()
                    }
                }
                now += 31.days
                real.refresh(listOf(movie))
                item().fileState shouldBe WantedFileState.COMPLETE
                releases
                    .findVideos(libraryId, listOf(movie))
                    .single()
                    .link.id shouldBe file.id
            }
        }

        test("a person says whether a title is anime, and which files can be replaced") {
            with(fixture) {
                val movie = wantMovie("movie")
                library.addMovie("other", hasFile = false)
                limit(ContentAccess(setOf(library.libraryId(MediaKind.TV))))
                run {
                    suspend fun read(): TitlePolicy = send(HttpMethod.Get, "/wanted/movie/policy", MANAGER).body()
                    read() shouldBe TitlePolicy()
                    db.replaceTitleSearch(TitleSearchInfoRow(movie, providerIsAnime = true), emptyList())
                    read() shouldBe TitlePolicy(isAnimeByMetadata = true)

                    val body = TitlePolicy(isAnime = false, replacesOwnFiles = true)
                    send(HttpMethod.Put, "/wanted/movie/policy", body, MANAGER).status shouldBe HttpStatusCode.NoContent
                    read() shouldBe TitlePolicy(isAnimeByMetadata = true, isAnime = false, replacesOwnFiles = true)
                    wanted.find(movie)?.title?.replacesOwnFilesAt shouldBe now
                    searches.isAnime(movie) shouldBe false
                    coVerify { wantedItems.refresh(listOf(movie)) }
                    send(HttpMethod.Put, "/wanted/movie/policy", body, MANAGER).status shouldBe HttpStatusCode.NoContent
                    // Once, for its usual cast instead of the voice actors.
                    coVerify(exactly = 1) { coordinator.refreshMetadata(MetadataTarget.Movie(movie), RefreshDepth.SELF_ONLY) }

                    send(HttpMethod.Get, "/wanted/other/policy", MANAGER).status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Get, "/wanted/movie/policy", LIMITED).status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Put, "/wanted/movie/policy", TitlePolicy(), LIMITED).status shouldBe HttpStatusCode.NotFound
                    read().isAnime shouldBe false
                }
            }
        }
    })

private class PolicyClient(
    val http: HttpClient,
) {
    suspend inline fun <reified T : Any> send(
        method: HttpMethod,
        path: String,
        body: T,
        user: String = ADMIN,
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
        user: String = ADMIN,
    ): HttpResponse =
        http.request(path) {
            this.method = method
            bearerAuth(user)
        }

    suspend fun findAll(user: String = ADMIN): PoliciesResponse = send(HttpMethod.Get, "/policies", user).body()

    suspend fun create(
        name: String,
        policy: ReleasePolicy,
    ) = send(HttpMethod.Post, "/policies", SavePolicyBody(name, policy)).status shouldBe HttpStatusCode.NoContent

    suspend fun setUp(vararg answers: Pair<String, String>) =
        send(HttpMethod.Post, "/policies/setup", PolicySetupBody(answers.toMap())).status shouldBe HttpStatusCode.NoContent
}

private fun PoliciesResponse.siteNames(): List<String> =
    items
        .single { it.type == "site" }
        .choices
        .map { it.name }

private fun PoliciesResponse.usedNames() = policies.flatMap { policy -> policy.uses.map { policy.name to it } }.toMap()

private fun PoliciesResponse.named(name: String): PolicyInfo = policies.single { it.name == name }

private fun PolicyInfo.choicesOf(type: String): List<String>? =
    policy.items
        .find { it.type == type }
        ?.choices
        ?.map { it.value }
