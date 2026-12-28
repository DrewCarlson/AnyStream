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
package anystream.presentation.releases

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.AutomationMode
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.RefusalReason
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddWantedBody
import anystream.models.api.AutomationInfo
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.LeftOutItem
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.SearchNowResponse
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedKey
import anystream.models.api.WantedLookupResponse
import anystream.models.api.WantedLookupResult
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Instant

private const val LOOKUP = "/api/wanted/lookup"
private const val LIBRARIES = "/api/acquisitions/libraries"
private const val PROFILES = "/api/quality-profiles"
private val movies = DownloadLibrary(LibraryId("movies"), "Movies", MediaKind.MOVIE, isSetUp = true)
private val shows = DownloadLibrary(LibraryId("shows"), "Shows", MediaKind.TV, isSetUp = true)
private val hd = QualityProfileInfo(QualityProfileId("hd"), "1080p", isDefault = true)
private val uhd = QualityProfileInfo(QualityProfileId("uhd"), "2160p")

class NewTitlesPresenterTest :
    FunSpec({
        fun result(
            id: String,
            metadataId: String? = null,
            hasFiles: Boolean = false,
        ) = WantedLookupResult(id, MediaKind.MOVIE, id, metadataId = metadataId?.let(::MetadataId), hasFiles = hasFiles)

        fun server(vararg libraries: DownloadLibrary) =
            FakeServer().apply { answer(LIBRARIES, DownloadLibrariesResponse(libraries.toList())) }

        test("titles that are in a library aren't new") {
            val server = server(movies)
            server.answer(
                LOOKUP,
                WantedLookupResponse(
                    listOf(result("new"), result("known", "k"), result("found", "f"), result("there", "t", hasFiles = true)),
                ),
            )
            val presenter = NewTitlesPresenter(server.client())
            present({ presenter.model(NewTitlesProps("harbour", setOf(MetadataId("f")))) }) { models ->
                val titles = models.awaitModel<NewTitlesModel> { it.titles != null }.titles.orEmpty()
                titles.map { it.title } shouldContainExactly listOf("new", "known")
                titles.last().metadataId shouldBe MetadataId("k")
            }
            // Without a library for shows, none can be added.
            server.requests.filter { it.url.encodedPath == LOOKUP }.map { it.url.parameters["kind"] } shouldBe listOf("MOVIE")
        }

        test("nothing is asked before the libraries were searched, and each text only once") {
            val server = server(movies, shows)
            server.answer(LOOKUP, WantedLookupResponse(listOf(result("new"))))
            val presenter = NewTitlesPresenter(server.client())
            var props by mutableStateOf(NewTitlesProps(null, emptySet()))
            present({ presenter.model(props) }) { models ->
                models.awaitModel<NewTitlesModel>().isSearching shouldBe false
                server.count(HttpMethod.Get, LOOKUP) shouldBe 0
                props = NewTitlesProps("harbour", emptySet())
                models.awaitModel<NewTitlesModel> { it.titles?.size == 2 }
                props = NewTitlesProps("harbour", setOf(MetadataId("x")))
                models.awaitModel<NewTitlesModel> { it.titles?.size == 2 }
            }
            server.count(HttpMethod.Get, LOOKUP) shouldBe 2
        }

        test("a provider that doesn't answer is told and can be asked again") {
            val server = server(movies)
            server.answer(LOOKUP, AcquisitionError(AcquisitionProblem.PROVIDER_UNREACHABLE))
            server.statuses[LOOKUP] = HttpStatusCode.BadGateway
            val presenter = NewTitlesPresenter(server.client())
            present({ presenter.model(NewTitlesProps("harbour", emptySet())) }) { models ->
                val failed = models.awaitModel<NewTitlesModel> { it.failure != null }
                failed.titles.shouldBeNull()
                server.statuses -= LOOKUP
                server.answer(LOOKUP, WantedLookupResponse(listOf(result("new"))))
                failed.onRetry()
                models.awaitModel<NewTitlesModel> { it.titles?.size == 1 }.failure.shouldBeNull()
            }
        }

        fun FakeServer.showForm(
            form: VersionForm,
            onSaved: (WantedTitleInfo) -> Unit = {},
            onNotSearched: (String) -> Unit = {},
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val presenter = VersionFormPresenter(client())
            present({ presenter.model(VersionFormProps(form, onNotSearched, onSaved)) }, block)
        }

        val wanted = WantedTitleInfo(
            metadataId = MetadataId("m"),
            versions = listOf(WantedVersion(WantedVersionId("v"), movies.id, folder = "Varnholm (2020)", isMonitored = true)),
        )

        test("a field with one possible value isn't shown") {
            val server = server(movies, shows)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.answer("/api/wanted", wanted)
            val saved = mutableListOf<WantedTitleInfo>()
            server.showForm(VersionForm.NewTitle(MediaKind.MOVIE, "wire:movie:77"), { saved += it }) { models ->
                val form = models.awaitModel<VersionFormModel> { it.canSave }
                form.library?.isShown shouldBe false
                form.quality?.isShown shouldBe false
                form.episodes.shouldBeNull()
                form.name.shouldBeNull()
                form.onSave()
                models.awaitModel<VersionFormModel> { saved.isNotEmpty() && !it.isSaving }
            }
            val body = server.sent<AddWantedBody>(HttpMethod.Post, "/api/wanted").single()
            body.remoteId shouldBe "wire:movie:77"
            body.version shouldBe WantedVersion(libraryId = movies.id, qualityProfileId = hd.id, isMonitored = true)
            body.rule.shouldBeNull()
        }

        test("a movie can be added without monitoring or searching for it") {
            val server = server(movies, shows)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.answer("/api/wanted", wanted)
            server.answer("/api/wanted/search", SearchNowResponse())
            val saved = mutableListOf<WantedTitleInfo>()

            fun add(change: suspend (StateFlow<Any>) -> Unit) =
                server.showForm(VersionForm.NewTitle(MediaKind.MOVIE, "wire:movie:77"), { saved += it }) { models ->
                    val count = saved.size
                    change(models)
                    models.awaitModel<VersionFormModel> { it.canSave }.onSave()
                    models.awaitModel<VersionFormModel> { saved.size > count && !it.isSaving }
                }
            add { models ->
                val form = models.awaitModel<VersionFormModel> { it.canSave }
                form.monitor.shouldNotBeNull().onChange(false)
                form.searchNow.shouldNotBeNull().onChange(false)
                models.awaitModel<VersionFormModel> { it.monitor?.isOn == false && it.searchNow?.isOn == false }
            }
            server.count(HttpMethod.Post, "/api/wanted/search") shouldBe 0
            add { }
            server.count(HttpMethod.Post, "/api/wanted/search") shouldBe 1
            server.sent<AddWantedBody>(HttpMethod.Post, "/api/wanted").map { it.version.isMonitored } shouldBe listOf(false, true)
        }

        test("a new movie that isn't searched says why") {
            val server = server(movies)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.answer("/api/wanted", wanted)
            val told = mutableListOf<String>()

            fun add() =
                server.showForm(VersionForm.NewTitle(MediaKind.MOVIE, "wire:movie:77"), onNotSearched = { told += it }) { models ->
                    val count = told.size
                    models.awaitModel<VersionFormModel> { it.canSave }.onSave()
                    models.awaitModel<VersionFormModel> { told.size > count && !it.isSaving }
                }
            val key = WantedKey(WantedVersionId("v"), MetadataId("m"))
            val date = Instant.parse("2090-06-16T00:00:00Z")
            val leftOut = LeftOutItem(key, "Varnholm", RefusalReason.NOT_AVAILABLE_YET, date)
            server.answer("/api/wanted/search", SearchNowResponse(listOf(leftOut)))
            add()
            server.statuses["/api/wanted/search"] = HttpStatusCode.InternalServerError
            add()
            told shouldBe listOf(
                "Added, but not searched: Expected around June 2090",
                "Added, but the search couldn't start",
            )
        }

        test("nothing is searched while no site is on") {
            val server = server(movies)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.answer("/api/wanted", wanted)
            server.answer("/api/automation", AutomationInfo(AutomationMode.SUGGEST, hasProviders = false))
            var isSaved = false
            server.showForm(VersionForm.NewTitle(MediaKind.MOVIE, "wire:movie:77"), { isSaved = true }) { models ->
                val form = models.awaitModel<VersionFormModel> { it.canSave }
                form.searchNow.shouldBeNull()
                form.onSave()
                models.awaitModel<VersionFormModel> { isSaved && !it.isSaving }
            }
            server.count(HttpMethod.Post, "/api/wanted/search") shouldBe 0
        }

        test("a show is added with a choice of episodes") {
            val server = server(movies, shows)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd, uhd)))
            server.answer("/api/wanted", wanted)
            server.showForm(VersionForm.NewTitle(MediaKind.TV, "wire:tv:5")) { models ->
                val form = models.awaitModel<VersionFormModel> { it.canSave }
                form.quality?.isShown shouldBe true
                form.quality?.selected shouldBe hd.id
                form.quality?.onSelect?.invoke(uhd.id)
                form.episodes.shouldNotBeNull().onSelect(MonitoringRule.NEW)
                models
                    .awaitModel<VersionFormModel> { it.quality?.selected == uhd.id && it.episodes?.selected == MonitoringRule.NEW }
                    .onSave()
                models.awaitModel<VersionFormModel> { !it.isSaving && server.count(HttpMethod.Post, "/api/wanted") == 1 }
            }
            val body = server.sent<AddWantedBody>(HttpMethod.Post, "/api/wanted").single()
            body.rule shouldBe MonitoringRule.NEW
            body.version.qualityProfileId shouldBe uhd.id
            body.version.libraryId shouldBe shows.id
        }

        test("another version starts with another quality, and the first one stays as it is") {
            val server = server(movies)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd, uhd)))
            server.answer("/api/wanted/m", wanted)
            server.showForm(VersionForm.NewVersion(MediaKind.MOVIE, wanted)) { models ->
                val form = models.awaitModel<VersionFormModel> { it.canSave }
                form.quality?.selected shouldBe uhd.id
                form.nameExample shouldBe "2160p"
                form.onSave()
                models.awaitModel<VersionFormModel> { !it.isSaving && server.count(HttpMethod.Put, "/api/wanted/m") == 1 }
            }
            val body = server.sent<UpdateWantedBody>(HttpMethod.Put, "/api/wanted/m").single()
            body.versions shouldBe wanted.versions +
                WantedVersion(libraryId = movies.id, qualityProfileId = uhd.id, label = "2160p", isMonitored = true)
        }

        test("a version stays monitored when it's changed") {
            val server = server(movies)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd, uhd)))
            server.answer("/api/wanted/m", wanted)
            server.showForm(VersionForm.Change(MediaKind.MOVIE, wanted, wanted.versions.single())) { models ->
                models
                    .awaitModel<VersionFormModel> { it.canSave }
                    .quality
                    ?.onSelect
                    ?.invoke(uhd.id)
                models.awaitModel<VersionFormModel> { it.quality?.selected == uhd.id }.onSave()
                models.awaitModel<VersionFormModel> { !it.isSaving && server.count(HttpMethod.Put, "/api/wanted/m") == 1 }
            }
            val version = server
                .sent<UpdateWantedBody>(HttpMethod.Put, "/api/wanted/m")
                .single()
                .versions
                .single()
            version.qualityProfileId shouldBe uhd.id
            version.isMonitored shouldBe true
        }

        test("a kind without a library can't be added") {
            val server = server(movies)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.showForm(VersionForm.NewTitle(MediaKind.TV, "wire:tv:5")) { models ->
                models.awaitModel<VersionFormModel> { it.hasNoLibrary }.canSave shouldBe false
            }
        }
    })
