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
import anystream.models.TvSeason
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddWantedBody
import anystream.models.api.AutomationInfo
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.LeftOutItem
import anystream.models.api.MonitoringPreview
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyUse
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
            // Nobody has picked one, so the server chooses it.
            body.version shouldBe WantedVersion(libraryId = movies.id, isMonitored = true)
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
                form.episodes.shouldNotBeNull().onSelect(EpisodeSelection.NEW)
                models
                    .awaitModel<VersionFormModel> {
                        it.canSave && it.quality?.selected == uhd.id && it.episodes?.selected == EpisodeSelection.NEW
                    }.onSave()
                models.awaitModel<VersionFormModel> { !it.isSaving && server.count(HttpMethod.Post, "/api/wanted") == 1 }
            }
            val body = server.sent<AddWantedBody>(HttpMethod.Post, "/api/wanted").single()
            body.rule shouldBe MonitoringRule.NEW
            body.version.qualityProfileId shouldBe uhd.id
            body.version.libraryId shouldBe shows.id
            // Nobody could tell how much that is.
            body.includesMissing shouldBe false
        }

        test("a new show starts with all of its episodes, after telling how much that is") {
            val server = server(shows)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.answer("/api/wanted", wanted)
            val preview = MonitoringPreview(missingCount = 62, missingBytes = 90_000_000_000)
            server.answer("/api/wanted/preview", preview)
            server.showForm(VersionForm.NewTitle(MediaKind.TV, "wire:tv:5")) { models ->
                val form = models.awaitModel<VersionFormModel> { it.canSave && it.missing?.includesMissing != null }
                form.episodes.shouldNotBeNull().selected shouldBe EpisodeSelection.ALL
                // Nothing is known about its seasons.
                form.episodes
                    .shouldNotBeNull()
                    .options
                    .map { it.first } shouldContainExactly
                    listOf(EpisodeSelection.ALL, EpisodeSelection.NEW, EpisodeSelection.NONE)
                form.missing.shouldNotBeNull().includesMissing shouldBe true
                form.missing.shouldNotBeNull().text shouldBe "62 aired episodes are missing, about 90 GB."
                form.onSave()
                models.awaitModel<VersionFormModel> { !it.isSaving && server.count(HttpMethod.Post, "/api/wanted") == 1 }
            }
            server.sent<AddWantedBody>(HttpMethod.Post, "/api/wanted").single().run {
                rule shouldBe MonitoringRule.ALL
                version.isMonitored shouldBe true
                includesMissing shouldBe true
                expected shouldBe preview
            }
        }

        test("only the chosen seasons of a new show are monitored, and a new preview has to be seen first") {
            val server = server(shows)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.answer("/api/wanted/preview", MonitoringPreview(missingCount = 10))
            server.answer("/api/wanted", MonitoringPreview(missingCount = 12))
            server.statuses["/api/wanted"] = HttpStatusCode.Conflict
            val seasons = listOf(0, 1, 2).map { TvSeason(MetadataId("s$it"), "Season $it", "", it, airDate = null, tmdbId = null) }
            server.showForm(VersionForm.NewTitle(MediaKind.TV, "wire:tv:5", seasons)) { models ->
                models
                    .awaitModel<VersionFormModel> { it.canSave }
                    .episodes
                    .shouldNotBeNull()
                    .onSelect(EpisodeSelection.SEASONS)
                val chosen = models.awaitModel<VersionFormModel> { it.seasons != null }
                chosen.canSave shouldBe false
                chosen.seasons.shouldNotBeNull().map { it.label } shouldContainExactly listOf("Season 1", "Season 2", "Specials")
                chosen.seasons
                    .shouldNotBeNull()[1]
                    .switch
                    .onChange(true)
                models.awaitModel<VersionFormModel> { it.canSave && it.missing?.includesMissing != null }.onSave()
                val refused = models.awaitModel<VersionFormModel> { it.error != null && !it.isSaving }
                refused.missing.shouldNotBeNull().text shouldBe "12 aired episodes are missing."
            }
            server.sent<AddWantedBody>(HttpMethod.Post, "/api/wanted").single().run {
                rule shouldBe MonitoringRule.NONE
                this.seasons shouldBe setOf(2)
                expected shouldBe MonitoringPreview(missingCount = 10)
            }
        }

        test("the form shows the policy of the kind, and only sends one that a person has picked") {
            val server = server(movies, shows)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd, uhd)))
            server.answer(
                "/api/policies",
                PoliciesResponse(
                    assignments = listOf(PolicyAssignment(PolicyUse.MOVIES, hd.id), PolicyAssignment(PolicyUse.SHOWS, uhd.id)),
                ),
            )
            server.answer("/api/wanted", wanted)
            server.answer("/api/wanted/preview", MonitoringPreview())
            val picks = listOf(null to uhd.id, hd.id to hd.id, uhd.id to uhd.id)
            for ((picked, shown) in picks) {
                val count = server.count(HttpMethod.Post, "/api/wanted")
                server.showForm(VersionForm.NewTitle(MediaKind.TV, "wire:tv:5")) { models ->
                    val form = models.awaitModel<VersionFormModel> { it.quality != null }
                    form.quality?.selected shouldBe uhd.id
                    if (picked != null) form.quality?.onSelect?.invoke(picked)
                    models.awaitModel<VersionFormModel> { it.canSave && it.quality?.selected == shown }.onSave()
                    models.awaitModel<VersionFormModel> { !it.isSaving && server.count(HttpMethod.Post, "/api/wanted") > count }
                }
            }
            server
                .sent<AddWantedBody>(
                    HttpMethod.Post,
                    "/api/wanted",
                ).map { it.version.qualityProfileId to it.version.isProfileChosen } shouldBe
                listOf(null to false, hd.id to true, uhd.id to true)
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

        test("another version of a movie is monitored, also when the first one was only requested") {
            val server = server(movies)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd, uhd)))
            val requested = WantedTitleInfo(MetadataId("m"), versions = listOf(WantedVersion(WantedVersionId("v"), movies.id)))
            server.showForm(VersionForm.NewVersion(MediaKind.MOVIE, requested)) { models ->
                models.awaitModel<VersionFormModel> { it.canSave }.monitor?.isOn shouldBe true
            }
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

        test("another quality of a monitored show is only saved after telling what it replaces") {
            val server = server(shows)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd, uhd)))
            val version = WantedVersion(WantedVersionId("v"), shows.id, qualityProfileId = hd.id, isMonitored = true)
            val show = WantedTitleInfo(MetadataId("m"), rule = MonitoringRule.ALL, versions = listOf(version))
            server.answer("/api/wanted/m", show)
            val preview = MonitoringPreview(upgradeCount = 62)
            server.answer("/api/wanted/m/preview", preview)
            server.showForm(VersionForm.Change(MediaKind.TV, show, version)) { models ->
                val form = models.awaitModel<VersionFormModel> { it.canSave }
                form.missing.shouldBeNull()
                form.quality?.onSelect?.invoke(uhd.id)
                val changed = models.awaitModel<VersionFormModel> { it.canSave && it.missing?.others?.isNotEmpty() == true }
                changed.missing?.others shouldBe listOf("62 episodes could get a better file.")
                changed.onSave()
                models.awaitModel<VersionFormModel> { !it.isSaving && server.count(HttpMethod.Put, "/api/wanted/m") == 1 }
            }
            val body = server.sent<UpdateWantedBody>(HttpMethod.Put, "/api/wanted/m").single()
            body.expected shouldBe preview
            body.includesMissing shouldBe false
        }

        test("a kind without a library can't be added") {
            val server = server(movies)
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd)))
            server.showForm(VersionForm.NewTitle(MediaKind.TV, "wire:tv:5")) { models ->
                models.awaitModel<VersionFormModel> { it.hasNoLibrary }.canSave shouldBe false
            }
        }
    })
