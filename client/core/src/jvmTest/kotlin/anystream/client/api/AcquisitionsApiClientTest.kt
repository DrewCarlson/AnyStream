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
package anystream.client.api

import anystream.client.AnyStreamClientException
import anystream.client.json
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.DownloadClientId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.AddAcquisitionBody
import anystream.models.api.AddWantedBody
import anystream.models.api.AssignFilesBody
import anystream.models.api.ChooseFileBody
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FileAssignment
import anystream.models.api.FileNamePatterns
import anystream.models.api.ImportDownloadBody
import anystream.models.api.LibraryImportSettings
import anystream.models.api.MonitoringPreview
import anystream.models.api.Notification
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateNamesakeBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedVersion
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.flowOf

private const val INFO =
    """{"id":"abc","protocol":"TORRENT","state":"SENDING","releaseTitle":"Name","createdAt":"2026-01-01T00:00:00Z"}"""

class AcquisitionsApiClientTest :
    FunSpec({
        val id = AcquisitionId("abc")
        val target = AcquisitionTarget(MetadataId("movie"))
        val settings = LibraryImportSettings(FileNamePatterns("{Movie Title}", "{Movie Title}"))

        test("each action has a request of its own") {
            val requests = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                requests += "${request.method.value} ${request.url.encodedPath}?${request.url.encodedQuery}"
                respondJson("{}")
            }
            val client = AcquisitionsApiClient(core)
            client.getQueue().acquisitions.shouldBeEmpty()
            client.getQueue(setOf(AcquisitionState.NEEDS_ATTENTION))
            client.pause(id)
            client.resume(id)
            client.retry(id)
            client.getFilesInTheWay(id).shouldBeEmpty()
            client.replaceFiles(id, emptyList())
            client.getPresentFiles(target, "Name").shouldBeEmpty()
            client.remove(id, withFiles = true)
            client.getFiles(id).files.shouldBeEmpty()
            client.getLibraries().shouldBeEmpty()
            client.getHistory(MetadataId("movie"), cursor = "20")
            client.getRecycled().shouldBeEmpty()
            client.getFilesInTheWay(RecycledFileId("file")).shouldBeEmpty()
            client.restore(RecycledFileId("file"))
            client.getBlocked().releases.shouldBeEmpty()
            client.unblock(7)
            client.lookUp("Memento", MediaKind.MOVIE).shouldBeEmpty()
            client.removeWanted(MetadataId("movie"))
            client.getWantedList().items.shouldBeEmpty()
            client.getWantedList(WantedState.MISSING, cursor = "100")
            client.updateMonitoring(UpdateMonitoringBody(listOf(MetadataId("movie")), isMonitored = true))
            client.previewMonitoring(UpdateMonitoringBody(emptyList())).missingCount shouldBe 0
            client.searchWanted(SearchWantedBody(emptyList())).leftOut.shouldBeEmpty()
            client.chooseFile(MetadataId("movie"), ChooseFileBody(WantedVersionId("version"), MediaLinkId("file")))
            client.rejectSuggestion(ReleaseSearchId("search"))
            client.getLibraryImports().libraries.shouldBeEmpty()
            client.deleteLibraryImport(LibraryId("movies"))
            requests shouldBe listOf(
                "GET /api/acquisitions?",
                "GET /api/acquisitions?state=NEEDS_ATTENTION",
                "POST /api/acquisitions/abc/pause?",
                "POST /api/acquisitions/abc/resume?",
                "POST /api/acquisitions/abc/retry?",
                "GET /api/acquisitions/abc/files-in-the-way?",
                "POST /api/acquisitions/abc/replace?",
                "POST /api/acquisitions/present-files?",
                "DELETE /api/acquisitions/abc?withFiles=true&block=false",
                "GET /api/acquisitions/abc/files?",
                "GET /api/acquisitions/libraries?",
                "GET /api/acquisitions/history?metadataId=movie&cursor=20",
                "GET /api/acquisitions/recycled?",
                "GET /api/acquisitions/recycled/file/files-in-the-way?",
                "POST /api/acquisitions/recycled/file/restore?",
                "GET /api/blocked-releases?",
                "DELETE /api/blocked-releases/7?",
                "GET /api/wanted/lookup?query=Memento&kind=MOVIE",
                "DELETE /api/wanted/movie?",
                "GET /api/wanted?",
                "GET /api/wanted?state=MISSING&cursor=100",
                "PUT /api/wanted/monitoring?",
                "POST /api/wanted/monitoring/preview?",
                "POST /api/wanted/search?",
                "PUT /api/wanted/movie/file?",
                "DELETE /api/wanted/suggestions/search?",
                "GET /api/library-imports?",
                "DELETE /api/library-imports/movies?",
            )
            engine.close()
        }

        test("a link is sent with its title, but isn't part of any text") {
            val bodies = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                bodies += request.body.toByteArray().decodeToString()
                respondJson(INFO)
            }
            val body = AddAcquisitionBody(target, link = "magnet:?xt=urn:btih:abc&tr=http://tracker.test/key")
            AcquisitionsApiClient(core).add(body).id shouldBe id
            val sent = json.decodeFromString<AddAcquisitionBody>(bodies.single())
            sent.link shouldBe body.link
            sent.target shouldBe target
            "$body" shouldNotContain "magnet"
            engine.close()
        }

        test("a download of a client can have any id") {
            val paths = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                paths += request.url.encodedPath
                respondJson(INFO)
            }
            AcquisitionsApiClient(core).assignDownload(DownloadClientId("client"), "a/b?c", ImportDownloadBody(target))
            paths shouldBe listOf("/api/client-downloads/client/a%2Fb%3Fc/import")
            engine.close()
        }

        test("files that are left out are sent without a title") {
            val bodies = mutableListOf<AssignFilesBody>()
            val (core, engine) = fakeCore { request ->
                bodies += json.decodeFromString<AssignFilesBody>(request.body.toByteArray().decodeToString())
                respondJson("{}")
            }
            val files = listOf(FileAssignment(0, listOf(MetadataId("episode"))), FileAssignment(1, emptyList()))
            AcquisitionsApiClient(core).assignFiles(id, files)
            bodies.single().files shouldBe files
            engine.close()
        }

        test("a title that isn't wanted is no failure") {
            val (core, engine) = fakeCore { respondJson("""{"problem":"TITLE_NOT_FOUND"}""", HttpStatusCode.NotFound) }
            AcquisitionsApiClient(core).getWanted(MetadataId("movie")).shouldBeNull()
            engine.close()
        }

        test("patterns that can't be saved come back with their issues") {
            var status = HttpStatusCode.BadRequest
            val (core, engine) = fakeCore {
                if (status == HttpStatusCode.OK) {
                    respondJson("""{"libraryId":"movies","name":"Movies","mediaKind":"MOVIE"}""")
                } else {
                    respondJson("""{"issues":[{"field":"FILE","kind":"MISSING_TITLE_OR_YEAR"}]}""", status)
                }
            }
            val client = AcquisitionsApiClient(core)
            client
                .saveLibraryImport(LibraryId("movies"), settings)
                .shouldNotBeNull()
                .issues.size shouldBe 1
            status = HttpStatusCode.OK
            client.saveLibraryImport(LibraryId("movies"), settings).shouldBeNull()
            engine.close()
        }

        test("the reason why it isn't possible is known") {
            var answer = """{"problem":"ALREADY_DOWNLOADING"}"""
            val (core, engine) = fakeCore { respondJson(answer, HttpStatusCode.Conflict) }
            val client = AcquisitionsApiClient(core)
            shouldThrow<AcquisitionsException> { client.pause(id) }.problem shouldBe AcquisitionProblem.ALREADY_DOWNLOADING
            answer = """{"problem":"CLIENT","clientProblem":"LOGIN_REFUSED"}"""
            shouldThrow<AcquisitionsException> { client.getQueue() }.clientProblem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
            answer = """{"problem":"RELEASE_REFUSED","refusal":{"reason":"FILE_AS_GOOD"}}"""
            shouldThrow<AcquisitionsException> { client.downloadSuggestion(ReleaseSearchId("search")) }.refusal shouldBe
                Refusal(RefusalReason.FILE_AS_GOOD)
            answer = """{"problem":"FROM_A_NEWER_SERVER"}"""
            shouldThrow<AcquisitionsException> { client.getQueue() }.problem.shouldBeNull()
            engine.close()
        }

        test("a release with several files is only downloaded with the chosen one") {
            val requests = mutableListOf<String>()
            val bodies = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                val body = request.body.toByteArray().decodeToString()
                requests += "${request.url.encodedPath}?${request.url.encodedQuery}"
                bodies += body
                if ("chosen" in body + request.url.encodedQuery) {
                    respondJson(INFO)
                } else {
                    respondJson("""{"files":[{"id":"chosen","title":"Name.1080p","sizeBytes":7}]}""", HttpStatusCode.Conflict)
                }
            }
            val client = AcquisitionsApiClient(core)
            val search = ReleaseSearchId("search")
            // With requests there is a second kind of conflict.
            listOf(emptySet(), setOf(7)).forEach { requestIds ->
                val body = DownloadReleaseBody("release", requestIds = requestIds)
                val choice = shouldThrow<ReleaseFileChoiceException> { client.downloadRelease(search, body) }.choice
                choice.files.single().title shouldBe "Name.1080p"
            }
            client.downloadRelease(search, DownloadReleaseBody("release", fileId = "chosen")).id shouldBe id
            json.decodeFromString<DownloadReleaseBody>(bodies.last()).fileId shouldBe "chosen"
            shouldThrow<ReleaseFileChoiceException> { client.downloadSuggestion(search) }
            client.downloadSuggestion(search, "chosen").id shouldBe id
            requests.takeLast(2) shouldBe listOf(
                "/api/wanted/suggestions/search?",
                "/api/wanted/suggestions/search?fileId=chosen",
            )
            engine.close()
        }

        test("any other failure is one of the server") {
            val (core, engine) = fakeCore { respondError(HttpStatusCode.InternalServerError) }
            shouldThrow<AnyStreamClientException> { AcquisitionsApiClient(core).getQueue() }
            engine.close()
        }

        test("only changes of downloads and lost ones load the queue again") {
            val (core, engine) = fakeCore { respondJson("{}") }
            val notifications = flowOf(
                Notification.AcquisitionsChanged,
                Notification.MediaProcessingStarted(MetadataId("movie")),
                Notification.ResyncRequired,
            )
            // With the one at the start.
            AcquisitionsApiClient(core, notifications).changes.count() shouldBe 3
            engine.close()
        }

        test("a show is asked for and changed by its episodes") {
            val requests = mutableListOf<Pair<String, String>>()
            val (core, engine) = fakeCore { request ->
                val path = "${request.method.value} ${request.url.encodedPath}?${request.url.encodedQuery}"
                requests += path to request.body.toByteArray().decodeToString()
                respondJson("{}")
            }
            val client = AcquisitionsApiClient(core)
            val show = MetadataId("show")
            client.getWantedList(kind = MediaKind.TV).items.shouldBeEmpty()
            client.getWantedEpisodes(show, WantedVersionId("version")).items.shouldBeEmpty()
            client.getWantedEpisodes(show, WantedVersionId("version"), WantedState.FILE_GONE, season = 0, cursor = "500")
            client.updateEpisodes(show, UpdateEpisodesBody(seasons = setOf(2), isMonitored = null))
            client.setNamesake(show, hasNamesake = false)
            requests.map { it.first } shouldBe listOf(
                "GET /api/wanted?kind=TV",
                "GET /api/wanted/show/episodes?versionId=version",
                "GET /api/wanted/show/episodes?versionId=version&state=FILE_GONE&season=0&cursor=500",
                "PUT /api/wanted/show/episodes?",
                "PUT /api/wanted/show/name?",
            )
            json.decodeFromString<UpdateEpisodesBody>(requests[3].second).seasons shouldBe setOf(2)
            json.decodeFromString<UpdateNamesakeBody>(requests[4].second).hasNamesake shouldBe false
            engine.close()
        }

        test("what adds or turns on something has a preview") {
            val requests = mutableListOf<Pair<String, String>>()
            val (core, engine) = fakeCore { request ->
                requests += "${request.method.value} ${request.url.encodedPath}" to request.body.toByteArray().decodeToString()
                respondJson("""{"missingCount":62,"missingBytes":90,"freeBytes":100}""")
            }
            val client = AcquisitionsApiClient(core)
            val show = MetadataId("show")
            val version = WantedVersion(libraryId = LibraryId("shows"), isMonitored = true)
            val add = AddWantedBody("tmdb:tv:1", version, seasons = setOf(1, 2), includesMissing = true)
            val episodes = UpdateEpisodesBody(setOf(3), setOf(MetadataId("episode")), isMonitored = true)
            val monitoring = UpdateMonitoringBody(listOf(show), isMonitored = true, seasons = setOf(1))
            listOf(
                client.previewWanted(add),
                client.previewEpisodes(show, episodes),
                client.previewMonitoring(monitoring),
                client.previewUpdate(show, UpdateWantedBody(versions = listOf(version))),
            ).distinct() shouldBe listOf(MonitoringPreview(missingCount = 62, missingBytes = 90, freeBytes = 100))
            requests.map { it.first } shouldBe listOf(
                "POST /api/wanted/preview",
                "POST /api/wanted/show/episodes/preview",
                "POST /api/wanted/monitoring/preview",
                "POST /api/wanted/show/preview",
            )
            json.decodeFromString<AddWantedBody>(requests[0].second) shouldBe add
            json.decodeFromString<UpdateEpisodesBody>(requests[1].second) shouldBe episodes
            json.decodeFromString<UpdateMonitoringBody>(requests[2].second) shouldBe monitoring
            engine.close()
        }

        test("an outdated preview comes back with what would be searched now") {
            val (core, engine) = fakeCore { respondJson("""{"missingCount":12,"goneCount":3}""", HttpStatusCode.Conflict) }
            val client = AcquisitionsApiClient(core)
            val expected = MonitoringPreview(missingCount = 2)
            val version = WantedVersion(libraryId = LibraryId("shows"))
            val failures = listOf<suspend () -> Unit>(
                { client.updateMonitoring(UpdateMonitoringBody(listOf(MetadataId("show")), isMonitored = true, expected = expected)) },
                { client.updateWanted(MetadataId("show"), UpdateWantedBody(versions = listOf(version), expected = expected)) },
                { client.addWanted(AddWantedBody("show", version, expected = expected)) },
                { client.updateEpisodes(MetadataId("show"), UpdateEpisodesBody(setOf(3), isMonitored = true, expected = expected)) },
            )
            failures.forEach { change ->
                shouldThrow<MonitoringPreviewException> { change() }.preview shouldBe MonitoringPreview(missingCount = 12, goneCount = 3)
            }
            engine.close()
        }

        test("a file isn't chosen when it would take others away") {
            var answer = """{"episodes":[{"metadataId":"e3","season":1,"number":3}]}"""
            val (core, engine) = fakeCore { respondJson(answer, HttpStatusCode.Conflict) }
            val client = AcquisitionsApiClient(core)
            val body = ChooseFileBody(WantedVersionId("version"), MediaLinkId("file"), itemId = MetadataId("e2"))
            client.chooseFile(MetadataId("show"), body).single().number shouldBe 3
            answer = """{"problem":"NOT_POSSIBLE_NOW"}"""
            shouldThrow<AcquisitionsException> { client.chooseFile(MetadataId("show"), body) }.problem shouldBe
                AcquisitionProblem.NOT_POSSIBLE_NOW
            shouldThrow<AcquisitionsException> { client.updateMonitoring(UpdateMonitoringBody(emptyList())) }.problem shouldBe
                AcquisitionProblem.NOT_POSSIBLE_NOW
            engine.close()
        }
    })
