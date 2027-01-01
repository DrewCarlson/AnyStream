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
import anystream.client.json
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.PresentFileInfo
import anystream.models.api.RefusedRelease
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchedProviderState
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.policies.FakePolicies
import anystream.presentation.present
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import anystream.presentation.settings.things.toDayAndTime
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

private val movie = AcquisitionTarget(MetadataId("m"))

class ReleaseListPresenterTest :
    FunSpec({
        fun FakeServer.show(
            target: AcquisitionTarget? = movie,
            onAdded: (AcquisitionInfo) -> Unit = {},
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val presenter = ReleaseListPresenter(client())
            val props = ReleaseListProps(target, onAdded)
            present({ presenter.model(props) }, block)
        }

        test("the best release that suits is first, other titles are last") {
            val server = FakeServer()
            server.answer(
                SEARCHES,
                search(
                    release("other", Refusal(RefusalReason.OTHER_TITLE, "Else")),
                    release("small", Refusal(RefusalReason.TOO_SMALL)),
                    release("best"),
                    release("second"),
                ),
            )
            server.show { models ->
                val list = models.awaitModel<ReleaseListModel> { it.best != null }
                list.best?.id shouldBe "best"
                list.suitable.map { it.id } shouldContainExactly listOf("best", "second")
                list.unsuitable.map { it.id } shouldContainExactly listOf("small", "other")
                list.empty.shouldBeNull()
                list.status.text shouldBe "1 site searched"
            }
            server.sent<SearchReleasesBody>(HttpMethod.Post, SEARCHES).single().target shouldBe movie
        }

        test("one of several files is chosen before the download starts") {
            val server = FakeServer()
            val path = "$SEARCHES/s/download"
            server.answer(SEARCHES, search(release("1")))
            server.answer(path, FakeSites.files)
            server.statuses[path] = HttpStatusCode.Conflict
            val added = mutableListOf<AcquisitionInfo>()
            server.show(onAdded = { added += it }) { models ->
                val list = models.awaitModel<ReleaseListModel> { it.best != null }
                val best = list.best.shouldNotBeNull()
                list.onDownload(best, null, false)
                val asked = models.awaitModel<ReleaseListModel> { it.fileChoice != null }
                asked.error.shouldBeNull()
                asked.best?.isAdding shouldBe false
                asked.fileChoice?.files?.map { it.text } shouldBe listOf("4.0 GB", "16.0 GB", null)
                asked.fileChoice?.onDismiss?.invoke()
                models.awaitModel<ReleaseListModel> { it.fileChoice == null }.best?.isAdded shouldBe false
                list.onDownload(best, null, false)
                val again = models.awaitModel<ReleaseListModel> { it.fileChoice != null }
                server.statuses -= path
                server.answer(path, startedDownload)
                again.fileChoice
                    ?.files
                    ?.get(1)
                    ?.onChoose
                    ?.invoke()
                models.awaitModel<ReleaseListModel> { it.best?.isAdded == true }.fileChoice.shouldBeNull()
            }
            added.size shouldBe 1
            server.sent<DownloadReleaseBody>(HttpMethod.Post, path) shouldContainExactly
                listOf(DownloadReleaseBody("1"), DownloadReleaseBody("1"), DownloadReleaseBody("1", fileId = "b"))
        }

        test("the best release says why it is, and the others how well they fit") {
            val server = FakeServer()
            val fox = FakePolicies.fox
            val lynx = FakePolicies.lynx
            val refused = FakePolicies.heron.score
            server.answer(
                SEARCHES,
                search(
                    release(
                        "1",
                        group = "FOX",
                        labels = listOf("1080p WEB", "French + English", "H.264"),
                        score = fox.score,
                        languages = listOf("fra", "eng"),
                    ),
                    release("2", group = "LYNX", score = lynx.score, seeders = 99, languages = listOf("fra", "MULTI")),
                    release("3", Refusal(null), group = "HERON", score = refused),
                    policyName = "Shows",
                ),
            )
            server.show { models ->
                val list = models.awaitModel<ReleaseListModel> { it.best != null }
                list.policyText shouldBe "Policy: Shows · 2 suitable releases"
                list.best?.explanation shouldBe
                    "FOX wins over LYNX because of the same group, although LYNX is better in video codec."
                list.best?.heading shouldBe "FOX"
                list.best?.labels.orEmpty() shouldContainExactly
                    listOf("1080p WEB", "French + English", "H.264", "4.0 GB", "12 seeders")
                list.suitable.map { it.score?.text } shouldContainExactly listOf("87%", "72%")
                list.suitable[1].explanation.shouldBeNull()
                list.suitable[1].labels[1] shouldBe "French + others"
                list.unsuitable.single().reasons shouldContainExactly listOf("The policy doesn't allow 4K")
                list.sorting?.onChange?.invoke(ReleaseOrder(ReleaseSort.SEEDERS))
                val sorted = models.awaitModel<ReleaseListModel> { it.suitable.first().id == "2" }
                sorted.suitable.map { it.explanation != null } shouldContainExactly listOf(false, true)
            }
        }

        test("a worse release is only best because of seeders when the next one has too few") {
            fun explain(
                seeders: Int?,
                protocol: DownloadProtocol = DownloadProtocol.TORRENT,
            ): String? {
                val server = FakeServer()
                val usual = release("1", group = "FOX", labels = listOf("H.264"), score = FakePolicies.lynx.score)
                val better = release(
                    "2",
                    group = "FOX",
                    labels = listOf("AV1"),
                    score = FakePolicies.fox.score,
                    seeders = seeders,
                    protocol = protocol,
                )
                server.answer(SEARCHES, search(usual, better, policyName = "Shows"))
                var explanation: String? = null
                server.show { models -> explanation = models.awaitModel<ReleaseListModel> { it.best != null }.best?.explanation }
                return explanation
            }

            val forSeason = "FOX (H.264) wins over FOX (AV1) because it's more like the other files of the season, " +
                "although FOX (AV1) fits better."
            explain(seeders = 200) shouldBe forSeason
            explain(seeders = null, protocol = DownloadProtocol.USENET) shouldBe forSeason
            explain(seeders = 2) shouldBe
                "FOX (H.264) wins over FOX (AV1) because FOX (AV1) has too few seeders, although it fits better."
        }

        test("a release without a group doesn't get one from another word of its name") {
            val server = FakeServer()
            server.answer(SEARCHES, search(release("1", score = FakePolicies.fox.score)))
            server.show { models ->
                val best = models.awaitModel<ReleaseListModel> { it.best != null }.best
                best?.group.shouldBeNull()
                best?.heading shouldBe "1080p WEB-DL"
            }
        }

        test("releases of an older server have no score") {
            val server = FakeServer()
            server.answer(SEARCHES, search(release("best"), release("second")))
            server.show { models ->
                val list = models.awaitModel<ReleaseListModel> { it.best != null }
                list.policyText.shouldBeNull()
                list.best?.score.shouldBeNull()
                list.best?.explanation.shouldBeNull()
                list.best?.heading shouldBe "1080p WEB-DL"
            }
        }

        test("the wanted season comes before others that aren't suitable either") {
            val server = FakeServer()
            server.answer(
                SEARCHES,
                search(
                    release("movie", Refusal(RefusalReason.OTHER_YEAR, "1998")),
                    release("s1", Refusal(RefusalReason.TOO_LARGE), Refusal(RefusalReason.OTHER_EPISODE)),
                    release("s2", Refusal(RefusalReason.TOO_LARGE)),
                ),
            )
            server.show { models ->
                val list = models.awaitModel<ReleaseListModel> { it.unsuitable.isNotEmpty() }
                list.unsuitable.map { it.id } shouldContainExactly listOf("s2", "s1", "movie")
            }
        }

        test("a search that is only starting doesn't count its sites") {
            val server = FakeServer()
            val starting = search(isRunning = true, sites = emptyList())
            server.answer(SEARCHES, starting)
            server.answer("$SEARCHES/s", starting)
            server.show { models ->
                val list = models.awaitModel<ReleaseListModel> { it.status.isSearching }
                list.status.text.shouldBeNull()
                delay(100)
                models
                    .awaitModel<ReleaseListModel>()
                    .status.text
                    .shouldBeNull()
            }
        }

        test("results are there before the slow sites have answered") {
            val server = FakeServer()
            val slow = site("b", SearchedProviderState.RUNNING)
            server.answer(SEARCHES, search(isRunning = true, sites = listOf(site("a", SearchedProviderState.RUNNING), slow)))
            server.answer("$SEARCHES/s", search(release("1"), isRunning = true, sites = listOf(site("a"), slow)))
            server.show { models ->
                val first = models.awaitModel<ReleaseListModel> { it.best != null }
                first.status.isSearching shouldBe true
                first.status.text shouldBe "1 of 2 sites finished · Waiting for B"
                val failed = site("b", SearchedProviderState.FAILED, ProviderProblem.TOO_SLOW)
                server.answer("$SEARCHES/s", search(release("1"), sites = listOf(site("a"), failed)))
                val last = models.awaitModel<ReleaseListModel> { !it.status.isSearching }
                last.status.text shouldBe "1 of 2 sites searched"
                last.status.failures shouldContainExactly listOf("B: The site took too long to answer")
            }
        }

        test("a paused site says until when it isn't asked") {
            val server = FakeServer()
            val pausedUntil = Clock.System.now() + 1.hours
            val skipped = SearchedProviderState.SKIPPED
            val sites = listOf(
                site("a", skipped, ProviderProblem.LIMIT_REACHED, pausedUntil),
                site("b", skipped, ProviderProblem.LIMIT_REACHED, pausedUntil - 2.hours),
                site("c", skipped, pausedUntil = pausedUntil),
                site("d", skipped),
            )
            server.answer(SEARCHES, search(sites = sites))
            server.show { models ->
                models.awaitModel<ReleaseListModel> { it.status.failures.isNotEmpty() }.status.failures shouldContainExactly listOf(
                    "A: The limit of the site is reached · Paused until ${pausedUntil.toDayAndTime()}",
                    "B: The limit of the site is reached",
                    "C: Paused until ${pausedUntil.toDayAndTime()}",
                    "D: The site can't be searched for this",
                )
            }
        }

        test("a search that nobody waits for anymore is stopped") {
            val server = FakeServer()
            val running = search(isRunning = true, sites = listOf(site("a", SearchedProviderState.RUNNING)))
            server.answer(SEARCHES, running)
            server.answer("$SEARCHES/s", running)
            server.show { models -> models.awaitModel<ReleaseListModel> { it.status.text != null } }
            server.count(HttpMethod.Delete, "$SEARCHES/s") shouldBe 1
        }

        test("each kind of nothing says what it is") {
            suspend fun StateFlow<Any>.empty() = awaitModel<ReleaseListModel> { it.empty != null }.empty.shouldNotBeNull()
            val server = FakeServer()
            server.answer(SEARCHES, search())
            server.show { it.empty().title shouldBe "No releases found" }
            server.answer(SEARCHES, search(sites = emptyList()))
            server.show { it.empty().needsSites shouldBe true }
            server.answer(SEARCHES, search(sites = listOf(site("a", SearchedProviderState.FAILED, ProviderProblem.BLOCKED))))
            server.show { it.empty().title shouldBe "None of the sites could be searched" }
        }

        test("a search that failed can be repeated") {
            val server = FakeServer()
            server.show { models ->
                val failed = models.awaitModel<ReleaseListModel> { it.empty != null }
                failed.empty?.isFailure shouldBe true
                server.answer(SEARCHES, search(release("1")))
                failed.onSearchAgain()
                models.awaitModel<ReleaseListModel> { it.best != null }
            }
        }

        test("the library is asked for when the server needs it") {
            val server = FakeServer()
            server.answer(SEARCHES, AcquisitionError(AcquisitionProblem.LIBRARY_REQUIRED))
            server.statuses[SEARCHES] = HttpStatusCode.Conflict
            server.show { models -> models.awaitModel<ReleaseListModel> { it.needsLibrary } }
        }

        test("nothing is searched before it's known for what") {
            val server = FakeServer()
            server.show(target = null) { models -> models.awaitModel<ReleaseListModel>().status.isSearching shouldBe false }
            server.count(HttpMethod.Post, SEARCHES) shouldBe 0
        }

        test("a download only ignores reasons when a person chose that") {
            val server = FakeServer()
            val added = mutableListOf<AcquisitionInfo>()
            server.answer(SEARCHES, search(release("good"), release("small", Refusal(RefusalReason.TOO_SMALL), needsToKeepOthers = true)))
            server.answer("$SEARCHES/s/download", startedDownload)
            server.show(onAdded = { added += it }) { models ->
                val list = models.awaitModel<ReleaseListModel> { it.best != null }
                list.onDownload(checkNotNull(list.best), null, false)
                models.awaitModel<ReleaseListModel> { it.best?.isAdded == true }
                val small = list.unsuitable.single()
                small.action shouldBe ReleaseAction.DOWNLOAD_ANYWAY
                list.onDownload(small, null, false)
                models.awaitModel<ReleaseListModel> { it.unsuitable.single().isAdded }
            }
            added.size shouldBe 2
            val (first, second) = server.sent<DownloadReleaseBody>(HttpMethod.Post, "$SEARCHES/s/download")
            first shouldBe DownloadReleaseBody("good")
            second.ignoresRefusals shouldBe true
            second.target?.keepsOthers shouldBe true
        }

        context("files that somebody added") {
            val files =
                listOf(
                    PresentFileInfo(MediaLinkId("f"), "mine.mkv", isOwn = true, sizeBytes = 5, modifiedAt = 7),
                    PresentFileInfo(MediaLinkId("g"), "two.mkv", isOwn = true),
                )
            val notBound = Refusal(RefusalReason.FILE_NOT_BOUND)
            val download = "$SEARCHES/s/download"

            test("are mentioned once and don't make a release unsuitable") {
                val server = FakeServer()
                server.answer(
                    SEARCHES,
                    search(
                        release(
                            "a",
                            notBound,
                            Refusal(RefusalReason.FILE_SOURCE_UNKNOWN),
                            filesToConfirm = listOf("f"),
                            replacesFiles = true,
                        ),
                        release("b", notBound, Refusal(RefusalReason.FILE_AS_GOOD, "720p", "1080p"), filesToConfirm = listOf("f")),
                        release("c", notBound, Refusal(RefusalReason.TOO_SMALL), filesToConfirm = listOf("f")),
                        files = files,
                    ),
                )
                server.answer(download, startedDownload)
                server.show { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.best != null }
                    list.notices shouldContainExactly
                        listOf("This title has a file that the server didn't add. It's only replaced if you confirm it.")
                    list.suitable.map { it.id } shouldContainExactly listOf("a", "b")
                    list.suitable.map { it.action } shouldContainExactly listOf(ReleaseAction.REPLACE, ReleaseAction.REPLACE)
                    list.suitable.map { it.hints } shouldContainExactly
                        listOf(emptyList(), listOf("Your file is as good or better (1080p)"))
                    list.suitable.first().replacedFiles shouldContainExactly listOf("mine.mkv")
                    list.unsuitable.single().run {
                        reasons shouldContainExactly listOf("It's too small for its quality")
                        action shouldBe ReleaseAction.DOWNLOAD_ANYWAY
                    }
                    list.onDownload(list.suitable.first(), null, false)
                    models.awaitModel<ReleaseListModel> { it.best?.isAdded == true }
                }
                server.sent<DownloadReleaseBody>(HttpMethod.Post, download).single() shouldBe
                    DownloadReleaseBody("a", replacedFiles = files.take(1))
            }

            test("a release is not the best when the file is as good") {
                val asGood = Refusal(RefusalReason.FILE_AS_GOOD, "720p", "1080p WEB-DL")
                val server = FakeServer()
                server.answer(SEARCHES, search(release("a", asGood), release("b", asGood), files = files))
                server.show { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.suitable.size == 2 }
                    list.best.shouldBeNull()
                    list.noneBetterText shouldBe "No release is better than your file (1080p WEB-DL)."
                    list.suitable.map { it.isAdvised } shouldContainExactly listOf(false, false)
                }
                server.answer(SEARCHES, search(release("a", asGood), release("b"), files = files))
                server.show { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.suitable.size == 2 }
                    list.best.shouldBeNull()
                    list.noneBetterText.shouldBeNull()
                }
            }

            test("a release is not the best when another version is there for it") {
                val other = Refusal(RefusalReason.FOR_OTHER_VERSION, "1080p", "1080p")
                val server = FakeServer()
                server.answer(SEARCHES, search(release("a", other), files = emptyList()))
                server.show { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.suitable.size == 1 }
                    list.best.shouldBeNull()
                    list.noneBetterText.shouldBeNull()
                    list.suitable.single().isAdvised shouldBe false
                }
            }

            test("stay when a season has more, unless the person wants otherwise") {
                val server = FakeServer()
                server.answer(
                    SEARCHES,
                    search(release("a", keptFiles = listOf("f", "g")), release("b", keptFiles = listOf("f")), files = files),
                )
                server.answer(download, startedDownload)
                server.show { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.best != null }
                    list.notices.single() shouldContain "files that the server didn't add"
                    list.best?.action shouldBe ReleaseAction.DOWNLOAD
                    list.best?.keptFiles shouldBe listOf("mine.mkv", "two.mkv")
                    list.onDownload(list.suitable[0], null, false)
                    models.awaitModel<ReleaseListModel> { it.suitable[0].isAdded }
                    list.onDownload(list.suitable[1], null, true)
                    models.awaitModel<ReleaseListModel> { it.suitable[1].isAdded }
                }
                server.sent<DownloadReleaseBody>(HttpMethod.Post, download).map { it.replacedFiles } shouldContainExactly
                    listOf(emptyList(), files.take(1))
            }

            test("that have come since the search are shown before anything is replaced") {
                val server = FakeServer()
                server.answer(SEARCHES, search(release("a"), files = emptyList()))
                val refused = RefusedRelease(release("a", notBound, filesToConfirm = listOf("f")), files.take(1))
                server.answer(download, AcquisitionError(AcquisitionProblem.RELEASE_REFUSED, refused = refused))
                server.statuses[download] = HttpStatusCode.Conflict
                server.show { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.suitable.isNotEmpty() }
                    list.suitable.single().action shouldBe ReleaseAction.DOWNLOAD
                    list.onDownload(list.suitable.single(), null, false)
                    val asked = models.awaitModel<ReleaseListModel> { it.error != null }
                    asked.suitable.single().action shouldBe ReleaseAction.REPLACE
                    asked.suitable.single().replacedFiles shouldBe listOf("mine.mkv")
                }
            }

            test("are also asked about with an older server") {
                val server = FakeServer()
                server.answer(SEARCHES, search(release("a", notBound), release("b")))
                server.answer(download, startedDownload)
                server.show { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.best != null }
                    list.notices.size shouldBe 1
                    list.suitable.map { it.action } shouldContainExactly listOf(ReleaseAction.REPLACE, ReleaseAction.DOWNLOAD)
                    list.onDownload(list.suitable.first(), null, false)
                    models.awaitModel<ReleaseListModel> { it.suitable.first().isAdded }
                }
                server.sent<DownloadReleaseBody>(HttpMethod.Post, download).single() shouldBe
                    DownloadReleaseBody("a", ignoresRefusals = true)
            }
        }

        test("releases can be sorted, and those that say nothing about it are last") {
            val now = Clock.System.now()
            val server = FakeServer()
            val usenet = DownloadProtocol.USENET
            server.answer(
                SEARCHES,
                search(
                    release("a", quality = "1080p WEB-DL", seeders = 5, sizeBytes = 3, publishedAt = now - 2.days, title = "b"),
                    release("b", quality = "1080p Blu-ray Remux", seeders = 9, sizeBytes = null, publishedAt = now - 1.days, title = "D"),
                    release("c", quality = "2160p WEBRip", seeders = null, grabs = 4, protocol = usenet, sizeBytes = 9, title = "a"),
                    release("d", quality = null, seeders = null, grabs = 70, protocol = usenet, sizeBytes = 5, title = "C"),
                ),
            )
            server.show { models ->
                val sorting = checkNotNull(models.awaitModel<ReleaseListModel> { it.best != null }.sorting)
                sorting.options.map { it.second } shouldContainExactly listOf("Best match", "Quality", "Size", "Age", "Seeders", "Name")

                suspend fun sorted(order: ReleaseOrder): String {
                    sorting.onChange(order)
                    return models.awaitModel<ReleaseListModel> { it.sorting?.order == order }.suitable.joinToString("") { it.id }
                }
                for ((sort, first, reversed) in listOf(
                    Triple(ReleaseSort.QUALITY, "cbad", "abcd"),
                    Triple(ReleaseSort.SIZE, "cdab", "adcb"),
                    Triple(ReleaseSort.AGE, "bacd", "abcd"),
                    Triple(ReleaseSort.SEEDERS, "badc", "abcd"),
                    Triple(ReleaseSort.NAME, "cadb", "bdac"),
                )) {
                    withClue(sort) {
                        sorted(ReleaseOrder(sort)) shouldBe first
                        sorted(ReleaseOrder(sort).reversed) shouldBe reversed
                    }
                }
                models.awaitModel<ReleaseListModel>().best.shouldBeNull()
                sorted(ReleaseOrder(ReleaseSort.BEST)) shouldBe "abcd"
            }
        }

        test("the name of a release can end a line after each of its words") {
            releaseNameWords("Quiet.River 2024_WEB-DL") shouldContainExactly listOf("Quiet.", "River ", "2024_", "WEB-DL")
        }

        test("a site that doesn't give the release is named as the reason") {
            val server = FakeServer()
            server.answer(SEARCHES, search(release("1")))
            server.answer("$SEARCHES/s/download", AcquisitionError(AcquisitionProblem.RELEASE_NOT_LOADED, null, ProviderProblem.NOT_FOUND))
            server.statuses["$SEARCHES/s/download"] = HttpStatusCode.BadGateway
            server.show { models ->
                val list = models.awaitModel<ReleaseListModel> { it.best != null }
                list.onDownload(checkNotNull(list.best), null, false)
                val failed = models.awaitModel<ReleaseListModel> { it.error != null }
                failed.error shouldBe "The site doesn't have the release anymore. Try another release."
                failed.best?.isAdded shouldBe false
            }
        }

        test("nobody can download a dangerous release, and that reason is first") {
            val model = release(
                "1",
                Refusal(RefusalReason.TOO_SMALL),
                Refusal(RefusalReason.DANGEROUS_FILE),
                canDownload = false,
            ).toModel()
            model.action.shouldBeNull()
            model.reasons.first() shouldBe "It contains a program or script"
        }

        test("releases of a show say which part they have") {
            fun part(name: String) = release("1", title = name).toModel().part
            part("Paper.Kingdom.S01.1080p.WEB-DL.H264-NTB") shouldBe "Season 1"
            part("Paper Kingdom S02E03 720p") shouldBe "S2 E3"
            part("Paper.Kingdom.s02e03e04.720p") shouldBe "S2 E3–4"
            part("Paper.Kingdom.S01E01-E03.1080p") shouldBe "S1 E1–3"
            part("Paper.Kingdom.S01-S03.1080p") shouldBe "Seasons 1–3"
            part("Paper.Kingdom.S01-1080p") shouldBe "Season 1"
            part("Paper.Kingdom.S00.1080p") shouldBe "Specials"
            part("Varnholm.2020.1080p.WEB-DL-GRPS01").shouldBeNull()
            part("Varnholm.2020.DTS5.1").shouldBeNull()
        }

        test("several files are replaced by a season") {
            fun note(vararg items: String) = release("1", replacesFiles = true, items = items.toList()).toModel().note
            note("e1") shouldBe "It replaces your present file, which stays in the recycle bin for 7 days."
            note("e1", "e2") shouldBe "It replaces your present files, which stay in the recycle bin for 7 days."
        }

        test("the sites of a release can be shown by themselves") {
            release("1", sites = listOf("a", "b", "a")).toModel().sites shouldBe "A, B"
            release("1", sites = emptyList()).toModel().sites shouldBe null
        }

        test("a language is named before the others that a release has") {
            fun details(vararg codes: String) = release("1", languages = codes.toList()).toModel().details[2]
            details("eng") shouldBe "English"
            details() shouldBe "Language unknown"
            details("MULTI") shouldBe "Several languages"
            details("deu", "MULTI") shouldBe "German and others"
        }

        test("torrents show seeders and Usenet shows the age") {
            val now = Clock.System.now()

            fun usenet(days: Int) =
                release("1", protocol = DownloadProtocol.USENET, seeders = null, publishedAt = now - days.days).toModel(now = now).details
            release("1", publishedAt = now).toModel(now = now).details shouldContainExactly
                listOf("4.0 GB", "12 seeders", "Language unknown", "A")
            usenet(3) shouldContainExactly listOf("4.0 GB", "3 days ago", "Language unknown", "A")
            usenet(90)[1] shouldBe "3 months ago"
            usenet(800)[1] shouldBe "2 years ago"
        }

        test("closing the list before the answer still tells that nothing was downloaded") {
            val ends = mapOf(
                HttpStatusCode.Conflict to "Nothing was downloaded, as a file has to be chosen.",
                HttpStatusCode.InternalServerError to null,
            )
            ends.forEach { (status, message) ->
                val server = FakeServer()
                val path = "$SEARCHES/s/download"
                server.answer(SEARCHES, search(release("1")))
                val gate = CompletableDeferred<Unit>()
                server.bodies[path] = {
                    gate.await()
                    json.encodeToString(FakeSites.files)
                }
                server.statuses[path] = status
                val told = mutableListOf<String>()
                var isOpen by mutableStateOf(true)
                val presenter = ReleaseListPresenter(server.client())
                val props = ReleaseListProps(movie, onAdded = {}, onLateProblem = { told += it })
                present({ if (isOpen) presenter.model(props) else "closed" }) { models ->
                    val list = models.awaitModel<ReleaseListModel> { it.best != null }
                    list.onDownload(list.best.shouldNotBeNull(), null, false)
                    models.awaitModel<ReleaseListModel> { it.best?.isAdding == true }
                    isOpen = false
                    models.awaitModel<String>()
                    gate.complete(Unit)
                    withTimeout(1.minutes) { while (told.isEmpty()) delay(50.milliseconds) }
                }
                told.size shouldBe 1
                if (message != null) told.single() shouldBe message
            }
        }
    })
