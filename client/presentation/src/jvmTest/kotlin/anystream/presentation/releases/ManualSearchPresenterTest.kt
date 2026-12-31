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

import anystream.client.api.AcquisitionsException
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.PresentFileInfo
import anystream.models.api.RefusedRelease
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchableProvider
import anystream.models.api.SearchableProvidersResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow

private const val SITES = "/api/releases/providers"

class ManualSearchPresenterTest :
    FunSpec({
        fun server() =
            FakeServer().apply {
                answer(
                    SITES,
                    SearchableProvidersResponse(
                        listOf(
                            SearchableProvider(ReleaseProviderId("a"), "A", DownloadProtocol.TORRENT, listOf("MOVIES", "NEW_ONE")),
                            SearchableProvider(ReleaseProviderId("b"), "B", DownloadProtocol.USENET, listOf("BOOKS")),
                            SearchableProvider(ReleaseProviderId("c"), "C", DownloadProtocol.TORRENT, hasTextSearch = false),
                        ),
                    ),
                )
            }

        fun FakeServer.show(
            session: ManualSearchSession = ManualSearchSession(),
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val presenter = ManualSearchPresenter(client())
            present({ presenter.model(ManualSearchProps(session)) }, block)
        }

        suspend fun StateFlow<Any>.search(text: String): ManualSearchModel {
            awaitModel<ManualSearchModel> { it.sites != null }.onTextChange(text)
            awaitModel<ManualSearchModel> { it.canSearch }.onSearch()
            return awaitModel { it.results?.status?.isSearching == false }
        }

        test("only the chosen sites and category are searched") {
            val server = server()
            server.answer(SEARCHES, search(release("1")))
            server.show { models ->
                val start = models.awaitModel<ManualSearchModel> { it.sites != null }
                start.sites?.map { it.name } shouldBe listOf("A", "B")
                start.categories shouldContainExactly listOf(SearchCategory.MOVIES, SearchCategory.BOOKS)
                start.canSearch shouldBe false
                start.results.shouldBeNull()
                start.sites
                    ?.last()
                    ?.onChange
                    ?.invoke(false)
                start.onCategoryChange(SearchCategory.MOVIES)
                models.search(" varnholm ")
            }
            server.sent<SearchReleasesBody>(HttpMethod.Post, SEARCHES).single() shouldBe
                SearchReleasesBody(text = "varnholm", category = SearchCategory.MOVIES, providerIds = setOf(ReleaseProviderId("a")))
        }

        test("the last letters before Enter are searched too") {
            val server = server()
            server.answer(SEARCHES, search(release("1")))
            server.show { models ->
                val start = models.awaitModel<ManualSearchModel> { it.sites != null }
                start.onTextChange("varn")
                val typing = models.awaitModel<ManualSearchModel> { it.text == "varn" }
                typing.onTextChange("varnholm")
                typing.onSearch()
                models.awaitModel<ManualSearchModel> { it.results?.status?.isSearching == false }.results?.text shouldBe "varnholm"
            }
            server.sent<SearchReleasesBody>(HttpMethod.Post, SEARCHES).single().text shouldBe "varnholm"
        }

        test("nothing can be searched without a site") {
            server().show { models ->
                val start = models.awaitModel<ManualSearchModel> { it.sites != null }
                start.onTextChange("varnholm")
                start.sites?.forEach { it.onChange(false) }
                models.awaitModel<ManualSearchModel> { model -> model.sites?.none { it.isChosen } == true }.canSearch shouldBe false
            }
        }

        test("results are sorted and filtered") {
            val server = server()
            server.answer(
                SEARCHES,
                search(
                    release("few", seeders = 1, sizeBytes = 9_000_000_000),
                    release("many", seeders = 50, sizeBytes = 2_000_000_000, quality = "720p WEBRip"),
                    release("nzb", seeders = null, quality = null, protocol = DownloadProtocol.USENET, sites = listOf("b")),
                ),
            )
            server.show { models ->
                val results = checkNotNull(models.search("varnholm").results)
                results.releases.map { it.id } shouldContainExactly listOf("many", "few", "nzb")
                results.qualities shouldContainExactly listOf("1080p", "720p", OTHER_QUALITY)
                results.sites.map { it.second } shouldContainExactly listOf("A", "B")
                results.protocols shouldContainExactly listOf(DownloadProtocol.TORRENT, DownloadProtocol.USENET)

                val largest = ReleaseOrder(ReleaseSort.SIZE)
                results.sorting.options.none { it.first == ReleaseSort.BEST } shouldBe true
                results.sorting.onChange(largest)
                models
                    .awaitModel<ManualSearchModel> { it.results?.sorting?.order == largest }
                    .results
                    ?.releases
                    ?.map { it.id } shouldBe
                    listOf("few", "nzb", "many")

                suspend fun filtered(filter: ReleaseFilter): List<String>? {
                    results.onFilterChange(filter)
                    val shown = models.awaitModel<ManualSearchModel> { it.results?.filter == filter }.results
                    shown?.totalCount shouldBe 3
                    return shown?.releases?.map { it.id }
                }
                filtered(ReleaseFilter(quality = OTHER_QUALITY)) shouldBe listOf("nzb")
                filtered(ReleaseFilter(siteId = ReleaseProviderId("a"))) shouldBe listOf("few", "many")
                filtered(ReleaseFilter(protocol = DownloadProtocol.USENET)) shouldBe listOf("nzb")
                filtered(ReleaseFilter(text = "VARN many")) shouldBe listOf("many")
            }
        }

        test("the results are still there after another page") {
            val server = server()
            val session = ManualSearchSession()
            server.answer(SEARCHES, search(release("1")))
            server.show(session) { it.search("varnholm") }
            server.show(session) { models ->
                val model = models.awaitModel<ManualSearchModel> { it.sites != null }
                model.text shouldBe "varnholm"
                model.results?.releases?.size shouldBe 1
            }
            server.count(HttpMethod.Post, SEARCHES) shouldBe 1
        }

        test("a release that doesn't suit is only downloaded when a person ignores that") {
            val server = server()
            val path = "$SEARCHES/s/download"
            server.answer(SEARCHES, search(release("1")))
            server.answer(path, AcquisitionError(AcquisitionProblem.RELEASE_REFUSED))
            server.statuses[path] = HttpStatusCode.Conflict
            server.show { models ->
                val model = models.search("varnholm")
                val release = checkNotNull(model.results).releases.single()
                val refused = shouldThrow<AcquisitionsException> {
                    model.download(
                        release,
                        null,
                        emptyList(),
                        null,
                    )
                }.toRefusedModel().shouldNotBeNull()
                server.statuses -= path
                server.answer(path, startedDownload)
                model.download(release, null, emptyList(), refused)
                models.awaitModel<ManualSearchModel> {
                    it.results
                        ?.releases
                        ?.single()
                        ?.isAdded == true
                }
            }
            server.sent<DownloadReleaseBody>(HttpMethod.Post, path).map { it.ignoresRefusals } shouldBe listOf(false, true)
        }

        test("the file that would be replaced is named before") {
            val server = server()
            val path = "$SEARCHES/s/download"
            val target = AcquisitionTarget(MetadataId("m"))
            val file = PresentFileInfo(MediaLinkId("f"), "mine.mkv", isOwn = true, sizeBytes = 5, modifiedAt = 7)
            val refusal = Refusal(RefusalReason.FILE_NOT_BOUND)
            val refused = RefusedRelease(release("1", refusal, filesToConfirm = listOf("f")), listOf(file))
            server.answer(SEARCHES, search(release("1")))
            server.answer(path, AcquisitionError(AcquisitionProblem.RELEASE_REFUSED, refused = refused))
            server.statuses[path] = HttpStatusCode.Conflict
            server.show { models ->
                val model = models.search("varnholm")
                val release = checkNotNull(model.results).releases.single()
                val question = shouldThrow<AcquisitionsException> {
                    model.download(
                        release,
                        target,
                        emptyList(),
                        null,
                    )
                }.toRefusedModel().shouldNotBeNull()
                question.action shouldBe ReleaseAction.REPLACE
                question.release?.replacedFiles shouldBe listOf("mine.mkv")
                server.statuses -= path
                server.answer(path, startedDownload)
                model.download(release, target, emptyList(), question)
            }
            server.sent<DownloadReleaseBody>(HttpMethod.Post, path) shouldContainExactly listOf(
                DownloadReleaseBody("1", target),
                DownloadReleaseBody("1", target, replacedFiles = listOf(file)),
            )
        }

        test("the download waits while a person chooses one of several files") {
            val server = server()
            val path = "$SEARCHES/s/download"
            server.answer(SEARCHES, search(release("1")))
            server.answer(path, FakeSites.files)
            server.statuses[path] = HttpStatusCode.Conflict
            server.show { models ->
                val model = models.search("varnholm")
                val release = checkNotNull(model.results).releases.single()
                coroutineScope {
                    val dismissed = async { runCatching { model.download(release, null, emptyList(), null) } }
                    models
                        .awaitModel<ManualSearchModel> { it.fileChoice != null }
                        .fileChoice
                        ?.onDismiss
                        ?.invoke()
                    dismissed.await().exceptionOrNull().shouldBeInstanceOf<CancellationException>()
                    models.awaitModel<ManualSearchModel> { it.fileChoice == null }
                    val chosen = async { model.download(release, null, emptyList(), null) }
                    val asked = models.awaitModel<ManualSearchModel> { it.fileChoice != null }
                    server.statuses -= path
                    server.answer(path, startedDownload)
                    asked.fileChoice
                        ?.files
                        ?.first()
                        ?.onChoose
                        ?.invoke()
                    chosen.await().id shouldBe startedDownload.id
                }
                models.awaitModel<ManualSearchModel> {
                    it.fileChoice == null && it.results
                        ?.releases
                        ?.single()
                        ?.isAdded == true
                }
            }
            server.sent<DownloadReleaseBody>(HttpMethod.Post, path).map { it.fileId } shouldBe listOf(null, null, "a")
        }

        test("sites that couldn't be loaded can be tried again") {
            val server = FakeServer()
            server.show { models ->
                val failed = models.awaitModel<ManualSearchModel> { it.haveSitesFailed }
                server.answer(SITES, SearchableProvidersResponse())
                failed.onRetrySites()
                models.awaitModel<ManualSearchModel> { it.sites?.isEmpty() == true && !it.haveSitesFailed }
            }
        }
    })
