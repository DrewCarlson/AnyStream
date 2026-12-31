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
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.GroupStatistics
import anystream.acquisition.wanted.DeletedTitles
import anystream.acquisition.wanted.SeasonGroupChoices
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
import anystream.db.RecycledFileDao
import anystream.db.ReleaseGroupStatsDao
import anystream.db.ReleaseSearchDao
import anystream.db.SeasonGroupDao
import anystream.db.TEST_PROFILE
import anystream.db.TestLibrary
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.UserAccessDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.json
import anystream.library.files.LibraryFiles
import anystream.library.observability.NotificationBus
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Permission
import anystream.models.ReleaseOrigin
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ChooseGroupBody
import anystream.models.api.EpisodeGroup
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import anystream.models.api.SeasonGroup
import anystream.models.api.SeasonGroupVersion
import anystream.models.api.SeasonGroupsResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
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
import kotlin.time.Duration.Companion.days

private const val VERSION = "/wanted/versions/version/seasons/2/group"

class SeasonGroupRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        fun run(
            choices: SeasonGroupChoices,
            block: suspend HttpClient.() -> Unit,
        ) = testApplication {
            application {
                install(io.ktor.server.plugins.contentnegotiation.ContentNegotiation) { json(json) }
                install(Authentication) {
                    bearer {
                        authenticate {
                            val permission = if (it.token == "viewer") Permission.ViewCollection else Permission.ManageTorrents
                            UserSession(UserId(it.token), setOf(permission))
                        }
                    }
                }
                install(PermissionAuthorization) {
                    global(Permission.Global)
                    extract { (it as UserSession).permissions }
                }
                routing { SeasonGroupRoutes(choices, UserAccessDao(db)).init(this) }
            }
            createClient { install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) { json(json) } }.block()
        }

        suspend fun HttpClient.send(
            method: HttpMethod,
            path: String,
            body: Any? = null,
            user: String = "manager",
        ): HttpResponse =
            request(path) {
                this.method = method
                bearerAuth(user)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }

        test("the groups of a season are read, chosen and used for other episodes") {
            val response = SeasonGroupsResponse(
                listOf(
                    SeasonGroupVersion(
                        versionId = WantedVersionId("version"),
                        libraryId = LibraryId("library"),
                        group = SeasonGroup(
                            season = 2,
                            group = "FOX",
                            episodes = listOf(EpisodeGroup(MetadataId("episode"), group = null, waitsForGroup = true)),
                        ),
                    ),
                ),
            )
            val choices = mockk<SeasonGroupChoices>(relaxUnitFun = true) { coEvery { find(any(), any(), any()) } returns response }
            run(choices) {
                send(HttpMethod.Get, "/wanted/show/groups?season=2").body<SeasonGroupsResponse>() shouldBe response
                send(HttpMethod.Get, "/wanted/show/groups?season=two").status shouldBe HttpStatusCode.UnprocessableEntity
                send(HttpMethod.Put, VERSION, ChooseGroupBody(" OWL ")).status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Put, VERSION, ChooseGroupBody(null)).status shouldBe HttpStatusCode.NoContent
                send(HttpMethod.Post, "$VERSION/replace").status shouldBe HttpStatusCode.NoContent
            }
            val version = WantedVersionId("version")
            coVerify(exactly = 1) {
                choices.find(MetadataId("show"), 2, any())
                choices.choose(version, 2, "OWL", any())
                choices.choose(version, 2, null, any())
                choices.replaceOthers(version, 2, any())
            }
        }

        test("a season follows the group of its files until a person chooses another one, whose releases are looked for then") {
            val clock = object : Clock {
                override fun now() = ACQUISITION_TIME
            }
            val library = TestLibrary(db)
            val wanted = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val releases = MediaLinkReleaseDao(db)
            val profiles = QualityProfileDao(db)
            val acquisitions = AcquisitionDao(db)
            val groups = SeasonGroups(SeasonGroupDao(db), wanted)
            val files = mockk<LibraryFiles> { coEvery { isConnected(any()) } returns true }
            val wantedItems = WantedItems(
                wantedDao = wanted,
                itemDao = items,
                dateDao = TitleReleaseDateDao(db),
                searchDao = TitleSearchDao(db),
                metadataDao = MetadataDao(db),
                profileDao = profiles,
                releaseDao = releases,
                mediaLinkDao = MediaLinkDao(db),
                libraryDao = LibraryDao(db),
                requestDao = MediaRequestDao(db),
                deletedTitles = DeletedTitles(DeletedTitleDao(db), LibraryDao(db), files, fs),
                seasonGroups = groups,
                library = files,
                states = AcquisitionStates(acquisitions, clock),
                bus = NotificationBus(),
                titleLocks = TitleLocks(),
                fs = fs,
                clock = clock,
            )
            val choices = SeasonGroupChoices(
                groups = groups,
                statistics = GroupStatistics(ReleaseGroupStatsDao(db), clock),
                wantedDao = wanted,
                itemDao = items,
                releaseDao = releases,
                profileDao = profiles,
                searchDao = ReleaseSearchDao(db),
                acquisitionDao = acquisitions,
                recycledDao = RecycledFileDao(db),
                wantedItems = wantedItems,
                downloads = mockk(relaxUnitFun = true),
                clock = clock,
            )

            suspend fun save(vararg policyItems: PolicyItem) {
                val profile = profiles.find(TEST_PROFILE)!!.toProfile()
                profiles.save(profile.withPolicy(ReleasePolicy(policyItems.toList()), savedAt = null).toRow())
            }
            val picture = PolicyItem("picture", 10, listOf(PolicyChoice("1080p")), PolicyMissing.REPLACE_LATER)
            val sameGroup = PolicyItem("group_before", 5, listOf(PolicyChoice("same"), PolicyChoice("other")), PolicyMissing.WAIT)
            save(picture, sameGroup)

            val show = library.addShow("show", mapOf(1 to 4), hasFile = { _, _ -> false }, airedAt = ACQUISITION_TIME - 60.days)
            val libraryId = library.libraryId(MediaKind.TV)
            val version = createWantedVersion(show, libraryId)
            wanted.addVersion(createWantedTitle(show).copy(rule = MonitoringRule.ALL), version)
            val episodes = (1..4).map { MetadataId("show-s1e$it") }
            listOf("FOX", "FOX", "OWL").forEachIndexed { index, group ->
                val name = "Show.S01E0${index + 1}.1080p.WEB-DL.H.264-$group"
                val file = library.addFile(episodes[index], show)
                val download = createAcquisition("download$index", show, libraryId, AcquisitionState.FINISHED, infoHash = "$index")
                acquisitions.insert(download.copy(versionId = version.id, chosenBy = ChosenBy.SERVER), listOf(episodes[index]))
                releases.save(
                    MediaLinkReleaseRow(
                        mediaLinkId = file,
                        versionId = version.id,
                        acquisitionId = download.id,
                        releaseTitle = name,
                        release = json.encodeToString(ReleaseName.serializer(), ReleaseParser(clock).parse(name)!!),
                        origin = ReleaseOrigin.IMPORTED,
                        importedAt = ACQUISITION_TIME - 5.days,
                    ),
                )
            }
            wantedItems.refresh(listOf(show))
            UserAccessDao(db).save(library.addUser("limited"), ContentAccess(setOf(library.libraryId(MediaKind.MOVIE))))

            suspend fun states() = episodes.map { items.find(version.id, it)?.fileState }
            val path = "/wanted/versions/${version.id}/seasons/1/group"
            run(choices) {
                suspend fun find() = send(HttpMethod.Get, "/wanted/show/groups?season=1").body<SeasonGroupsResponse>().versions.single()
                find().run {
                    versionId shouldBe version.id
                    this.libraryId shouldBe libraryId
                    group.season shouldBe 1
                    group.group shouldBe "FOX"
                    group.isChosen shouldBe false
                    group.otherGroups shouldBe listOf("OWL")
                    group.episodes.map { it.episodeId to it.group } shouldBe episodes.zip(listOf("FOX", "FOX", "OWL"))
                }
                send(HttpMethod.Get, "/wanted/show/groups?season=2").body<SeasonGroupsResponse>().versions shouldBe emptyList()

                val before = states()
                before.take(3) shouldBe List(3) { WantedFileState.COMPLETE }
                send(HttpMethod.Put, path, ChooseGroupBody("OWL")).status shouldBe HttpStatusCode.NoContent
                find().group.run {
                    group shouldBe "OWL"
                    isChosen shouldBe true
                }
                states() shouldBe before
                send(HttpMethod.Post, "$path/replace").status shouldBe HttpStatusCode.NoContent
                states() shouldBe
                    listOf(
                        WantedFileState.BELOW_TARGET,
                        WantedFileState.BELOW_TARGET,
                        WantedFileState.COMPLETE,
                        WantedFileState.NONE,
                    )
                find().group.episodes.map { it.searchesUntil != null } shouldBe listOf(true, true, false)

                // Nobody learns whether something is there that they can't see.
                val unknown = "/wanted/versions/gone/seasons/1/group"
                for ((user, address) in listOf("limited" to path, "manager" to unknown, "manager" to path.replace("/1/", "/7/"))) {
                    send(HttpMethod.Put, address, ChooseGroupBody("LYNX"), user).status shouldBe HttpStatusCode.NotFound
                    send(HttpMethod.Post, "$address/replace", user = user).status shouldBe HttpStatusCode.NotFound
                }
                send(HttpMethod.Get, "/wanted/show/groups", user = "limited").body<SeasonGroupsResponse>() shouldBe SeasonGroupsResponse()
                find().group.group shouldBe "OWL"

                send(HttpMethod.Put, path, ChooseGroupBody(null)).status shouldBe HttpStatusCode.NoContent
                find().group.run {
                    group shouldBe null
                    isChosen shouldBe false
                }

                save(picture)
                send(HttpMethod.Get, "/wanted/show/groups").body<SeasonGroupsResponse>() shouldBe SeasonGroupsResponse()
                send(HttpMethod.Post, "$path/replace").status shouldBe HttpStatusCode.Conflict
            }
            releases.findVideos(libraryId, episodes) shouldHaveSize 3
        }

        test("invalid names, unknown versions and users without the permission are refused") {
            val problem = AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
            val choices = mockk<SeasonGroupChoices> {
                coEvery { choose(any(), any(), any(), any()) } throws problem
                coEvery { replaceOthers(any(), any(), any()) } throws problem
            }
            run(choices) {
                for (name in listOf(" ", "a".repeat(61), "two\nlines")) {
                    send(HttpMethod.Put, VERSION, ChooseGroupBody(name)).status shouldBe HttpStatusCode.UnprocessableEntity
                }
                coVerify(exactly = 0) { choices.choose(any(), any(), any(), any()) }
                send(HttpMethod.Put, VERSION, ChooseGroupBody("FOX")).status shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Post, "$VERSION/replace").status shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Put, "/wanted/versions/version/seasons/x/group", ChooseGroupBody("FOX")).status shouldBe
                    HttpStatusCode.NotFound
                send(HttpMethod.Get, "/wanted/show/groups", user = "viewer").status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Post, "$VERSION/replace", user = "viewer").status shouldBe HttpStatusCode.Forbidden
            }
        }
    })
