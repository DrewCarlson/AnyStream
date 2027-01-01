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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.json
import anystream.models.AcquisitionId
import anystream.models.AutomationMode
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.ChooseFileBody
import anystream.models.api.LeftOutItem
import anystream.models.api.PauseAutomationBody
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateAutomationBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedCount
import anystream.models.api.WantedKey
import anystream.models.api.WantedListItem
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.policies.FakePolicies
import anystream.presentation.present
import anystream.presentation.server.ServerFeedback
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val WANTED = "/api/wanted"
private const val AUTOMATION = "/api/automation"
private const val PREVIEW = "/api/automation/preview"
private val library = LibraryId("movies")
private val suggestion = WantedSuggestion(ReleaseSearchId("s"), "Varnholm.2020.1080p", foundAt = Clock.System.now())

class WantedPresentersTest :
    FunSpec({
        fun version(
            state: WantedState,
            id: String = "v",
        ) = WantedVersion(
            id = WantedVersionId(id),
            libraryId = library,
            isMonitored = true,
            status = WantedStatus(state, suggestion = suggestion.takeIf { state == WantedState.SUGGESTED }),
        )

        fun item(state: WantedState) = WantedListItem(MetadataId("m"), "Varnholm", 2020, "Movies", version(state))

        fun server(
            state: WantedState,
            vararg counts: WantedState,
        ) = FakeServer().apply {
            answer(WANTED, WantedListResponse(listOf(item(state)), (counts.toList() + state).map { WantedCount(it, 1) }))
        }

        fun FakeServer.askedStates() =
            requests.filter { it.url.encodedPath == WANTED && it.method == HttpMethod.Get }.map { it.url.parameters["state"] }

        fun FakeServer.showList(block: suspend (suspend ((WantedListModel) -> Boolean) -> WantedListModel) -> Unit) {
            val presenter = WantedListPresenter(client())
            present({ presenter.model(WantedListProps) }) { models -> block { models.awaitModel(it) } }
        }

        test("the first list that has something is shown, and only those have a filter") {
            val server = server(WantedState.SUGGESTED, WantedState.COMPLETE)
            server.showList { await ->
                val model = await { model ->
                    model.items != null && model.filters.any { it.isSelected && it.label == "Suggested" }
                }
                model.filters.map { it.label to it.count } shouldContainExactly listOf("Suggested" to 1, "All" to 2)
                model.filters.last().onSelect()
                await { it.items != null && it.filters.last().isSelected }
            }
            server.askedStates().distinct() shouldContainExactly listOf("MISSING", "SUGGESTED", null)
        }

        test("a suggestion is downloaded or rejected, and the list is loaded again") {
            val server = server(WantedState.SUGGESTED, WantedState.MISSING)
            server.bodies["/api/wanted/suggestions/s"] = { "{}" }
            server.showList { await ->
                val model = await { it.items?.isNotEmpty() == true }.items!!.single()
                model.actions.take(2) shouldContainExactly listOf(WantedAction.DOWNLOAD, WantedAction.REJECT)
                val before = server.count(HttpMethod.Get, WANTED)
                model.run(WantedAction.REJECT)
                await { !it.items!!.single().isBusy && server.count(HttpMethod.Get, WANTED) > before }
            }
            server.count(HttpMethod.Delete, "/api/wanted/suggestions/s") shouldBe 1
        }

        test("everything about a suggestion is shown, also what a person should know before the download") {
            val server = FakeServer()
            val path = "/api/wanted/suggestions/s"
            val found = release("x", Refusal(RefusalReason.UNKNOWN_FOR_POLICY, expected = "Audio"), score = FakePolicies.fox.score)
            server.answer(path, found)
            server.statuses[path] = HttpStatusCode.InternalServerError
            val presenter = SuggestedReleasePresenter(server.client())
            val suggestion = WantedSuggestion(ReleaseSearchId("s"), "Varnholm.2020", quality = "1080p WEB-DL", foundAt = Clock.System.now())
            present({ presenter.model(SuggestedReleaseProps(suggestion)) }) { models ->
                val failed = models.awaitModel<SuggestedReleaseModel> { it.failure != null }
                failed.name shouldBe "Varnholm.2020"
                failed.quality shouldBe "1080p WEB-DL"
                server.statuses -= path
                failed.onRetry()
                val shown = models.awaitModel<SuggestedReleaseModel> { it.release != null }
                shown.failure.shouldBeNull()
                val release = shown.release.shouldNotBeNull()
                release.action shouldBe ReleaseAction.DOWNLOAD
                release.reasons.shouldBeEmpty()
                release.hints.single() shouldContain "The name doesn't say everything"
                release.score.shouldNotBeNull().percentText shouldContain "87"
            }
        }

        test("a suggestion that the server would refuse now can't be downloaded from its details") {
            listOf(RefusalReason.NOT_ENOUGH_SPACE, RefusalReason.UNKNOWN_FILE, RefusalReason.FILE_AS_GOOD, null).forEach { reason ->
                val model = release("x", Refusal(reason)).toModel(files = emptyList(), isSuggested = true)
                model.action.shouldBeNull()
                (model.reasons + model.hints) shouldHaveSize 1
            }
        }

        test("a suggestion with several files is downloaded with the chosen one") {
            val server = server(WantedState.SUGGESTED, WantedState.MISSING)
            val path = "/api/wanted/suggestions/s"
            server.answer(path, FakeSites.files)
            server.statuses[path] = HttpStatusCode.Conflict
            server.showList { await ->
                await { it.items?.isNotEmpty() == true }.items!!.single().run(WantedAction.DOWNLOAD)
                val asked = await { it.fileChoice != null }
                asked.feedback.message.shouldBeNull()
                server.statuses -= path
                server.answer(path, startedDownload)
                asked.fileChoice!!
                    .files
                    .last()
                    .onChoose()
                await { it.fileChoice == null && it.feedback.message != null }.feedback.message.orEmpty() shouldContain
                    "is being downloaded"
            }
            server.requests
                .filter { it.url.encodedPath == path }
                .map { it.url.parameters["fileId"] } shouldContainExactly listOf(null, "c")
        }

        test("a question about files only holds up its own title") {
            class Shown(
                val actions: WantedActions,
                val choice: ReleaseFileChoiceModel?,
                val busy: Set<WantedKey>,
                val loads: Int,
            )

            fun target(id: String) = WantedTarget(listOf(WantedKey(WantedVersionId("v"), MetadataId(id))), id)

            fun status(id: String) =
                WantedStatus(
                    WantedState.SUGGESTED,
                    suggestion = WantedSuggestion(ReleaseSearchId(id), "Varnholm.$id", foundAt = Clock.System.now()),
                )
            listOf(listOf("a"), listOf("a", "b")).forEach { withFiles ->
                val server = FakeServer()
                listOf("a", "b").forEach { id ->
                    val path = "/api/wanted/suggestions/$id"
                    if (id in withFiles) {
                        server.answer(path, FakeSites.files)
                        server.statuses[path] = HttpStatusCode.Conflict
                    } else {
                        server.answer(path, startedDownload)
                    }
                }
                val client = server.client()
                present({
                    val scope = rememberCoroutineScope()
                    var loads by remember { mutableIntStateOf(0) }
                    val actions = remember { WantedActions(client, scope) { loads += 1 } }
                    Shown(actions, actions.fileChoice, actions.busy, loads)
                }) { models ->
                    val actions = models.awaitModel<Shown>().actions
                    listOf("a", "b").forEach { actions.run(WantedAction.DOWNLOAD, target(it), status(it)) }
                    val first = models.awaitModel<Shown> { it.choice != null && it.busy.isEmpty() }
                    first.choice?.text.orEmpty() shouldContain "for a."
                    first.loads shouldBe 2 - withFiles.size
                    first.choice?.onDismiss?.invoke()
                    if ("b" in withFiles) {
                        val second = models.awaitModel<Shown> { it.choice?.text?.contains("for b.") == true }
                        second.choice?.onDismiss?.invoke()
                    }
                    models.awaitModel<Shown> { it.choice == null }.loads shouldBe 2 - withFiles.size
                }
            }
        }

        test("a deleted file is only downloaded again when a person asks") {
            val server = server(WantedState.FILE_GONE, WantedState.MISSING)
            server.answer("/api/wanted/search", SearchNowResponse())
            server.showList { await ->
                val model = await { it.items?.isNotEmpty() == true }.items!!.single()
                model.run(WantedAction.DOWNLOAD_AGAIN)
                await { it.feedback.message != null }.feedback.message shouldBe
                    "Searching for Varnholm. The best release will be downloaded if there is one."
            }
            server.sent<SearchWantedBody>(HttpMethod.Post, "/api/wanted/search").single() shouldBe
                SearchWantedBody(listOf(WantedKey(WantedVersionId("v"), MetadataId("m"))), ignoresDate = true, downloadsAgain = true)
        }

        test("a search tells how it ended") {
            val ends = mapOf(
                WantedStatus(WantedState.MISSING, isSearching = true, isUnanswered = true) to
                    "The sites couldn't be reached. AnyStream searches for Varnholm again later.",
                WantedStatus(WantedState.MISSING) to "No suitable release was found for Varnholm",
                WantedStatus(WantedState.DOWNLOADING) to "Varnholm is being downloaded",
            )
            ends.forEach { (end, message) ->
                val server = server(WantedState.MISSING)
                server.answer("/api/wanted/search", SearchNowResponse())
                val statuses = ArrayDeque(listOf(WantedStatus(WantedState.MISSING, isSearching = true)))
                server.bodies["/api/wanted/m"] = {
                    val status = statuses.removeFirstOrNull() ?: end
                    val version = WantedVersion(WantedVersionId("v"), library, isMonitored = true, status = status)
                    json.encodeToString(WantedTitleInfo(MetadataId("m"), versions = listOf(version)))
                }
                server.showList { await ->
                    await { it.items?.isNotEmpty() == true }.items!!.single().run(WantedAction.SEARCH)
                    val searching = await { it.feedback.message != null }.feedback
                    searching.message.shouldNotBeNull() shouldContain "Searching for Varnholm"
                    await { it.feedback.message == message }.feedback.isError shouldBe end.isUnanswered
                }
            }
        }

        test("movies that nobody waits for aren't among all wanted ones, and the lists keep their order") {
            val server = server(WantedState.NOT_MONITORED, WantedState.SUGGESTED, WantedState.FILE_GONE)
            server.showList { await ->
                val model = await { model -> model.filters.any { it.isSelected && it.label == "Suggested" } }
                model.filters.map { it.label to it.count } shouldContainExactly
                    listOf("Suggested" to 1, "File deleted" to 1, "All" to 2)
                model.filters.single { it.label == "File deleted" }.onSelect()
                await { model -> model.filters.any { it.isSelected && it.label == "File deleted" } }
                server.answer(WANTED, WantedListResponse(emptyList(), listOf(WantedCount(WantedState.SUGGESTED, 1))))
                model.filters.last().onSelect()
                await { model -> model.filters.last().isSelected && model.items?.isEmpty() == true }
                    .filters
                    .map { it.label } shouldContainExactly listOf("Suggested", "All")
            }
        }

        test("a movie that isn't searched tells why") {
            val server = server(WantedState.MISSING)
            val key = WantedKey(WantedVersionId("v"), MetadataId("m"))
            server.answer("/api/wanted/search", SearchNowResponse(listOf(LeftOutItem(key, "Varnholm", RefusalReason.BLOCKED))))
            server.showList { await ->
                await { it.items?.isNotEmpty() == true }.items!!.single().run(WantedAction.SEARCH)
                await { it.feedback.message != null }.feedback.message.shouldNotBeNull() shouldContain "Varnholm isn't searched: "
            }
        }

        class Told(
            val actions: WantedActions,
            val feedback: ServerFeedback,
        )

        /** Searches for both versions of a movie. */
        fun FakeServer.searchVersions(
            leftOut: List<String>,
            block: suspend (suspend ((String) -> Boolean) -> String) -> Unit,
        ) {
            val keys = listOf("v", "w").map { WantedKey(WantedVersionId(it), MetadataId("m")) }
            val skipped = keys.filter { it.versionId.value in leftOut }
            answer("/api/wanted/search", SearchNowResponse(skipped.map { LeftOutItem(it, "Varnholm", RefusalReason.BLOCKED) }))
            val client = client()
            present({
                val scope = rememberCoroutineScope()
                val actions = remember { WantedActions(client, scope) {} }
                Told(actions, actions.feedback)
            }) { models ->
                val target = WantedTarget(keys, "Varnholm")
                models.awaitModel<Told>().actions.run(WantedAction.SEARCH, target, WantedStatus(WantedState.MISSING))
                block { isExpected ->
                    models
                        .awaitModel<Told> { it.feedback.message?.let(isExpected) == true }
                        .feedback.message
                        .shouldNotBeNull()
                }
            }
        }

        test("a version that is left out doesn't hide the search for the other one") {
            val server = FakeServer()
            val versions = listOf(version(WantedState.SUGGESTED), version(WantedState.DOWNLOADING, "w"))
            server.answer("/api/wanted/m", WantedTitleInfo(MetadataId("m"), versions = versions))
            server.searchVersions(leftOut = listOf("v")) { await ->
                await { true } shouldContain "Searching for Varnholm"
                await { "Searching" !in it } shouldBe "Varnholm is being downloaded"
            }
            FakeServer().searchVersions(leftOut = listOf("v", "w")) { await ->
                await { true } shouldContain "Varnholm isn't searched: "
            }
        }

        test("a season whose episodes are all left out isn't searched") {
            val server = FakeServer()
            val version = WantedVersionId("v")
            val skipped = listOf("e1", "e2").map { LeftOutItem(WantedKey(version, MetadataId(it)), it, RefusalReason.BLOCKED) }
            server.answer("/api/wanted/search", SearchNowResponse(skipped))
            val client = server.client()
            present({
                val scope = rememberCoroutineScope()
                val actions = remember { WantedActions(client, scope) {} }
                Told(actions, actions.feedback)
            }) { models ->
                val season = WantedKey(version, MetadataId("season"))
                val target = WantedTarget(listOf(season), "Varnholm Season 1", ShowPart(MetadataId("show"), season = 1), episodeCount = 2)
                models.awaitModel<Told>().actions.run(WantedAction.SEARCH, target, WantedStatus(state = null))
                models
                    .awaitModel<Told> { it.feedback.message != null }
                    .feedback.message
                    .shouldNotBeNull() shouldContain
                    "Varnholm Season 1 isn't searched: "
            }
        }

        test("a search for several versions tells the best result once all of them have ended") {
            val server = FakeServer()
            var isSearching = true
            server.bodies["/api/wanted/m"] = {
                val second = if (isSearching) {
                    WantedVersion(
                        id = WantedVersionId("w"),
                        libraryId = library,
                        isMonitored = true,
                        status = WantedStatus(WantedState.MISSING, isSearching = true),
                    )
                } else {
                    version(WantedState.SUGGESTED, "w")
                }
                json.encodeToString(WantedTitleInfo(MetadataId("m"), versions = listOf(version(WantedState.MISSING), second)))
            }
            server.searchVersions(leftOut = emptyList()) { await ->
                await { true } shouldContain "Searching for Varnholm"
                delay(10.seconds)
                await { true } shouldContain "Searching for Varnholm"
                isSearching = false
                await { "Searching" !in it } shouldBe "A release was found for Varnholm"
            }
        }

        test("one of several files is chosen") {
            val server = server(WantedState.FILE_UNCLEAR, WantedState.MISSING)
            server.bodies["/api/wanted/m/file"] = { "" }
            server.showList { await ->
                val model = await { it.items?.isNotEmpty() == true }.items!!.single()
                model.actions.first() shouldBe WantedAction.CHOOSE_FILE
                model.chooseFile(MediaLinkId("f"))
                await { it.feedback.message == "File chosen" }
            }
            server.requests.filter { it.url.encodedPath == "/api/wanted/m/file" }.size shouldBe 1
            val method = server.requests.first { it.url.encodedPath == "/api/wanted/m/file" }.method
            server.sent<ChooseFileBody>(method, "/api/wanted/m/file").single() shouldBe
                ChooseFileBody(WantedVersionId("v"), MediaLinkId("f"))
        }

        test("one of several versions is no longer monitored, the other one stays as it is") {
            val server = server(WantedState.MISSING)
            val versions = listOf(version(WantedState.MISSING), version(WantedState.COMPLETE, "other"))
            server.answer("/api/wanted/m", WantedTitleInfo(MetadataId("m"), versions = versions))
            server.showList { await ->
                await { it.items?.isNotEmpty() == true }.items!!.single().run(WantedAction.STOP_MONITORING)
                await { it.feedback.message == "Varnholm is no longer monitored" }
            }
            server
                .sent<UpdateWantedBody>(HttpMethod.Put, "/api/wanted/m")
                .single()
                .versions
                .map { it.isMonitored } shouldBe
                listOf(false, true)
        }

        fun FakeServer.changesOfMonitoring() =
            requests.filter { it.method == HttpMethod.Put && it.url.encodedPath in listOf("/api/wanted/m", "/api/wanted/monitoring") }

        test("a version that was removed meanwhile doesn't change the others") {
            for (left in listOf(listOf("other"), listOf("other", "another"))) {
                val server = server(WantedState.MISSING)
                val versions = left.map { version(WantedState.MISSING, it) }
                server.answer("/api/wanted/m", WantedTitleInfo(MetadataId("m"), versions = versions))
                server.showList { await ->
                    await { it.items?.isNotEmpty() == true }.items!!.single().run(WantedAction.STOP_MONITORING)
                    val stopped = await { it.feedback.message != null && !it.items!!.single().isBusy }
                    stopped.feedback.isError shouldBe false
                    stopped.items!!.single().run(WantedAction.MONITOR)
                    await { it.feedback.isError }
                }
                server.changesOfMonitoring().shouldBeEmpty()
            }
        }

        test("the only version is no longer monitored together with its title") {
            val server = server(WantedState.MISSING)
            server.answer("/api/wanted/m", WantedTitleInfo(MetadataId("m"), versions = listOf(version(WantedState.MISSING))))
            server.bodies["/api/wanted/monitoring"] = { "" }
            server.showList { await ->
                await { it.items?.isNotEmpty() == true }.items!!.single().run(WantedAction.STOP_MONITORING)
                await { it.feedback.message == "Varnholm is no longer monitored" }
            }
            server.changesOfMonitoring().map { it.url.encodedPath } shouldContainExactly listOf("/api/wanted/monitoring")
        }

        test("the page of a movie offers to monitor it when nothing is") {
            val server = FakeServer()
            server.bodies["/api/wanted/monitoring"] = { "" }
            var changes = 0
            val presenter = WantedTitlePresenter(server.client())
            val props = WantedTitleProps("Varnholm", WantedTitleInfo(MetadataId("m")), onChanged = { changes++ })
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<WantedTitleModel>()
                model.versions.size shouldBe 0
                model.onMonitor.shouldNotBeNull().invoke()
                models.awaitModel<WantedTitleModel> { it.feedback.message == "Varnholm is monitored" && changes == 1 }
            }
            server.requests.single { it.url.encodedPath == "/api/wanted/monitoring" }.let {
                server.sent<UpdateMonitoringBody>(it.method, "/api/wanted/monitoring").single().isMonitored shouldBe true
            }
        }

        fun FakeServer.showAutomation(block: suspend (suspend ((AutomationModel) -> Boolean) -> AutomationModel) -> Unit) {
            val presenter = AutomationPresenter(client())
            present({ presenter.model(AutomationProps()) }) { models -> block { models.awaitModel(it) } }
        }

        test("turning it on asks what happens with the missing movies, and only from now on is preselected") {
            val server = FakeServer()
            server.answer(AUTOMATION, AutomationInfo(AutomationMode.SUGGEST))
            server.answer(PREVIEW, AutomationPreview(missingCount = 312))
            server.showAutomation { await ->
                await { it.mode == AutomationMode.SUGGEST }.onSelectMode(AutomationMode.ON)
                val question = await { it.question != null && !it.isSaving }.question.shouldNotBeNull()
                question.includesMissing shouldBe false
                question.upgrades.shouldBeNull()
                server.count(HttpMethod.Put, AUTOMATION) shouldBe 0
                question.onSelect(true)
                server.answer(AUTOMATION, AutomationInfo(AutomationMode.ON))
                await { it.question?.includesMissing == true }.question!!.onConfirm()
                await { it.mode == AutomationMode.ON }.question.shouldBeNull()
            }
            server.sent<UpdateAutomationBody>(HttpMethod.Put, AUTOMATION).single() shouldBe UpdateAutomationBody(AutomationMode.ON, true)
        }

        test("turning it on also asks when only present files would be replaced") {
            val server = FakeServer()
            server.answer(AUTOMATION, AutomationInfo(AutomationMode.SUGGEST))
            server.answer(PREVIEW, AutomationPreview(upgradeCount = 400))
            server.showAutomation { await ->
                await { it.mode == AutomationMode.SUGGEST }.onSelectMode(AutomationMode.ON)
                val question = await { it.question != null && !it.isSaving }.question.shouldNotBeNull()
                question.missing.shouldBeNull()
                question.upgrades.shouldNotBeNull() shouldContain "400 movies and episodes"
                server.count(HttpMethod.Put, AUTOMATION) shouldBe 0
            }
        }

        test("a pause that can't be ended says so") {
            val server = FakeServer()
            server.answer(AUTOMATION, AutomationInfo(AutomationMode.ON, pausedAt = Clock.System.now()))
            server.showAutomation { await ->
                await { it.notices.isNotEmpty() }.onResume()
                await { it.error != null && !it.isSaving }.error.shouldNotBeNull() shouldContain "Couldn't resume automatic downloads. "
            }
        }

        test("users who can't manage downloads aren't asked to try again") {
            val server = FakeServer()
            server.answer(AUTOMATION, "")
            server.statuses[AUTOMATION] = HttpStatusCode.Forbidden
            server.showAutomation { await -> await { it.isForbidden }.mode.shouldBeNull() }
        }

        test("only the version of a download is no longer monitored") {
            val server = FakeServer()
            val versions = listOf(
                WantedVersion(WantedVersionId("hd"), library, label = "HD", isMonitored = true),
                WantedVersion(WantedVersionId("uhd"), library, label = "4K", isMonitored = true),
            )
            server.answer("/api/wanted/m", WantedTitleInfo(MetadataId("m"), versions = versions))
            server.client().stopMonitoring(
                AcquisitionInfo(
                    id = AcquisitionId("a"),
                    protocol = null,
                    metadataId = MetadataId("m"),
                    libraryId = library,
                    versionId = WantedVersionId("uhd"),
                    // It was renamed since.
                    versionLabel = "UHD",
                    state = null,
                    releaseTitle = "Varnholm.2020.2160p",
                    createdAt = Clock.System.now(),
                ),
            )
            val body = server.sent<UpdateWantedBody>(HttpMethod.Put, "/api/wanted/m").single()
            body.versions.map { it.isMonitored } shouldBe listOf(true, false)
        }

        test("nothing changes after a download for a version that was removed") {
            val server = FakeServer()
            server.answer("/api/wanted/m", WantedTitleInfo(MetadataId("m"), versions = listOf(version(WantedState.MISSING, "hd"))))
            server.client().stopMonitoring(
                AcquisitionInfo(
                    id = AcquisitionId("a"),
                    protocol = null,
                    metadataId = MetadataId("m"),
                    libraryId = library,
                    versionId = WantedVersionId("uhd"),
                    state = null,
                    releaseTitle = "Varnholm.2020.2160p",
                    createdAt = Clock.System.now(),
                ),
            )
            server.changesOfMonitoring().shouldBeEmpty()
        }

        test("without missing movies it's turned on without a question") {
            val server = FakeServer()
            server.answer(AUTOMATION, AutomationInfo(AutomationMode.OFF))
            server.answer(PREVIEW, AutomationPreview())
            server.showAutomation { await ->
                val model = await { it.mode == AutomationMode.OFF }
                model.canPause shouldBe false
                server.answer(AUTOMATION, AutomationInfo(AutomationMode.ON))
                model.onSelectMode(AutomationMode.ON)
                await { it.mode == AutomationMode.ON }
            }
            server.sent<UpdateAutomationBody>(HttpMethod.Put, AUTOMATION).single() shouldBe UpdateAutomationBody(AutomationMode.ON)
        }

        test("a pause has an end, or none until somebody resumes it") {
            val server = FakeServer()
            server.answer(AUTOMATION, AutomationInfo(AutomationMode.ON))
            server.answer("$AUTOMATION/pause", AutomationInfo(AutomationMode.ON, pausedAt = Clock.System.now()))
            server.answer("$AUTOMATION/resume", AutomationInfo(AutomationMode.ON))
            server.showAutomation { await ->
                await { it.canPause }.onPause(AutomationPause.ONE_HOUR)
                val paused = await { !it.canPause && !it.isSaving }
                paused.notices.map { it.resumeLabel } shouldContain "Resume"
                paused.onResume()
                await { it.canPause && !it.isSaving }.onPause(AutomationPause.UNTIL_RESUMED)
                await { !it.canPause && !it.isSaving }
            }
            val (hour, open) = server.sent<PauseAutomationBody>(HttpMethod.Post, "$AUTOMATION/pause")
            (hour.resumeAt.shouldNotBeNull() - Clock.System.now() > 58.minutes) shouldBe true
            open.resumeAt.shouldBeNull()
        }

        test("a server that refuses to turn it on says why") {
            val server = FakeServer()
            server.answer(AUTOMATION, AutomationInfo(AutomationMode.OFF))
            server.answer(PREVIEW, AcquisitionError(AcquisitionProblem.LIBRARY_REQUIRED))
            server.statuses[PREVIEW] = HttpStatusCode.UnprocessableEntity
            server.showAutomation { await ->
                await { it.mode == AutomationMode.OFF }.onSelectMode(AutomationMode.ON)
                val model = await { it.error != null && !it.isSaving }
                model.mode shouldBe AutomationMode.OFF
                model.question.shouldBeNull()
            }
        }
    })
