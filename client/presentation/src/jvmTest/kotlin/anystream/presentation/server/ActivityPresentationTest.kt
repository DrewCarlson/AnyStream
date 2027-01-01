/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.server

import anystream.client.json
import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.RejectionReason
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityItemsResponse
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityResult
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.EpisodeOption
import anystream.models.api.EpisodeOptionSeason
import anystream.models.api.EpisodeOptionShow
import anystream.models.api.EpisodeOptions
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ProblemFileView
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupMatchBody
import anystream.models.api.ProblemGroupResult
import anystream.models.api.ProblemGroupView
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Instant

private const val NOW = "/api/activity/now"
private const val HISTORY = "/api/activity/history"
private const val GROUPS = "/api/activity/problems/groups"
private const val PAUSE = "/api/activity/pause"

class ActivityPresentationTest :
    FunSpec({
        val epoch = Instant.fromEpochSeconds(0)
        val scan = ActivityTask(
            id = "scan",
            kind = ActivityKind.SCAN,
            state = ActivityState.RUNNING,
            libraryName = "Movies",
            canCancel = true,
            startedAt = epoch,
        )

        fun group(
            name: String,
            problem: ProblemCode,
        ) = ProblemGroupView(
            name = name,
            libraryId = LibraryId("shows"),
            libraryName = "TV Shows",
            mediaKind = MediaKind.TV,
            files = 2,
            problems = mapOf(problem to 2),
            directoryId = DirectoryId(name.take(1).lowercase()),
        )

        fun FakeServer.sendsNow(snapshot: ActivitySnapshot) {
            bodies[NOW] = { json.encodeToString(snapshot) }
        }

        fun open(
            server: FakeServer,
            vararg permissions: Permission,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = server.client()
            server.session.writePermissions(permissions.toSet())
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(OverviewPage.ACTIVITY)
            present({ presenter.model(props) }, block)
        }

        suspend fun StateFlow<Any>.awaitActivity(isReady: (ActivityModel) -> Boolean) = awaitModel(isReady)

        fun FakeServer.sent(path: String): List<String> =
            requests.filter { it.method != HttpMethod.Get && it.url.encodedPath == path }.map { (it.body as? TextContent)?.text.orEmpty() }

        test("an older server has to be updated, a failure can be tried again") {
            val server = FakeServer()
            open(server, Permission.Global) { models ->
                val failed = models.awaitActivity { it.hasFailed }
                failed.isServerOutdated shouldBe false
                server.missing += NOW
                failed.onRetry()
                val outdated = models.awaitActivity { it.isServerOutdated }
                outdated.snapshot.shouldBeNull()
                server.missing.clear()
                server.sendsNow(ActivitySnapshot(1))
                outdated.onRetry()
                models.awaitActivity { it.snapshot != null }.isServerOutdated shouldBe false
            }
        }

        test("the titles of a task and of finished work are shown") {
            val server = FakeServer()
            val task = scan.copy(kind = ActivityKind.METADATA, id = "metadata", done = 1, current = listOf("Northbound"))
            val running = ActivityItem("Northbound", mediaKind = MediaKind.TV, libraryName = "Shows", state = ActivityItemState.RUNNING)
            val done = running.copy(title = "Dune", state = ActivityItemState.DONE, finishedAt = epoch)
            val entry =
                ActivityHistoryEntry(
                    7,
                    ActivityKind.METADATA,
                    result = ActivityResult.DONE,
                    done = 1,
                    startedAt = epoch,
                    finishedAt = epoch,
                )
            server.sendsNow(ActivitySnapshot(1, listOf(task)))
            server.bodies[HISTORY] =
                { json.encodeToString(ActivityHistoryPage(listOf(entry.copy(itemCount = 1, item = done), entry.copy(id = 6)))) }
            server.missing += "/api/activity/tasks/metadata/items"
            open(server, Permission.ConfigureSystem) { models ->
                val loaded = models.awaitActivity { it.snapshot != null && it.recent.size == 2 }
                loaded.taskItems.shouldBeNull()
                loaded.onTaskShown("metadata")
                // An older server only knows the present names.
                val names = models.awaitActivity { it.taskItems?.groups != null }.taskItems!!
                names.groups!!.single().run { title to items.map { it.title } } shouldBe ("Running" to listOf("Northbound"))

                server.missing.clear()
                server.bodies["/api/activity/tasks/metadata/items"] = { json.encodeToString(ActivityItemsResponse(listOf(running, done))) }
                models
                    .awaitActivity { it.taskItems?.groups?.size == 2 }
                    .taskItems!!
                    .groups!!
                    .map { it.title to it.items.single() } shouldBe listOf("Running" to running, "Finished" to done)

                server.bodies["/api/activity/history/7/items"] = { json.encodeToString(ActivityItemsResponse(listOf(done))) }
                loaded.recent.map { it.onShowItems != null } shouldBe listOf(true, false)
                loaded.recent.first().details shouldContain "Dune"
                loaded.recent.first().onShowItems!!()
                val shown = models.awaitActivity { it.entryItems?.items?.groups != null }.entryItems!!
                shown.items.isShortened shouldBe false
                shown.onDismiss()
                models.awaitActivity { it.entryItems == null }
            }
        }

        test("a task is cancelled and background work is paused") {
            val server = FakeServer()
            server.sendsNow(ActivitySnapshot(1, listOf(scan)))
            server.bodies[HISTORY] = { json.encodeToString(ActivityHistoryPage()) }
            open(server, Permission.ConfigureSystem) { models ->
                val loaded = models.awaitActivity { it.snapshot != null && it.canPause }
                loaded.onCancel(scan)
                val refused = models.awaitActivity { it.feedback.message != null }
                refused.feedback.message shouldBe "Couldn't cancel this. Try again."
                refused.feedback.onShown()
                server.bodies["/api/activity/tasks/scan/cancel"] = { "" }
                server.sendsNow(ActivitySnapshot(2))
                refused.onCancel(scan)
                val idle = models.awaitActivity { it.snapshot?.tasks?.isEmpty() == true }

                server.bodies[PAUSE] = { "" }
                server.sendsNow(ActivitySnapshot(3, isPaused = true))
                idle.onPause(PauseLength.UNLIMITED)
                val paused = models.awaitActivity { it.snapshot?.isPaused == true }
                server.sendsNow(ActivitySnapshot(4))
                paused.onResume()
                models.awaitActivity { it.snapshot?.isPaused == false }
            }
            server.sent(PAUSE).map { json.decodeFromString<ActivityPauseRequest>(it) } shouldBe
                listOf(ActivityPauseRequest(isPaused = true), ActivityPauseRequest(isPaused = false))
            // Nothing needs attention.
            server.requests.filter { it.url.encodedPath == GROUPS }.shouldBeEmpty()
        }

        test("who manages the libraries decides what files are, but doesn't pause anything") {
            val server = FakeServer()
            server.sendsNow(ActivitySnapshot(1, attentionCount = 4))
            val groups = listOf(group("Varnholm (2019)", ProblemCode.NO_MATCH), group("Tidewrack", ProblemCode.UNCERTAIN_MATCH))
            server.bodies[GROUPS] = { json.encodeToString(ProblemGroupListView(groups, total = 2, files = 4)) }
            server.bodies["$GROUPS/v/matches"] = {
                json.encodeToString(listOf(ItemMatchCandidate("wire:tv:1", "Varnholm", 2019, "A town.", mediaKind = MediaKind.TV)))
            }
            server.bodies["$GROUPS/v/match"] = { json.encodeToString(ProblemGroupResult(files = 2)) }
            server.bodies["$GROUPS/t/keep"] = { json.encodeToString(ProblemGroupResult(files = 2)) }
            open(server, Permission.ManageCollection) { models ->
                val loaded = models.awaitActivity { it.attention?.size == 2 }
                loaded.canPause shouldBe false
                loaded.hasRecentFailed shouldBe false
                val (unmatched, uncertain) = loaded.attention.shouldNotBeNull()
                unmatched.onChooseTitle()
                val finder = models.awaitActivity { it.titleFinder?.options != null }.titleFinder.shouldNotBeNull()
                finder.heading shouldBe "Choose show"
                finder.description shouldBe "For 2 files in Varnholm (2019)"
                finder.query shouldBe "Varnholm"
                val option = finder.options.shouldNotBeNull().single()
                option.detail shouldBe "2019 · A town."
                option.onChoose()
                val matching = models.awaitActivity { it.feedback.message != null && it.titleFinder == null }
                matching.feedback.message shouldBe "Matching 2 files with Varnholm"
                matching.feedback.onShown()

                uncertain.onKeepMatch()
                models.awaitActivity { it.feedback.message == "Match kept" }
            }
            val match = server.sent("$GROUPS/v/match").single()
            json.decodeFromString<ProblemGroupMatchBody>(match) shouldBe ProblemGroupMatchBody("wire:tv:1")
            server.sent("$GROUPS/t/keep").size shouldBe 1
            // The server would refuse it.
            server.requests.filter { it.url.encodedPath == HISTORY }.shouldBeEmpty()
        }

        test("a title isn't told as chosen while the server refuses it") {
            val server = FakeServer()
            server.sendsNow(ActivitySnapshot(1, attentionCount = 1))
            val file = ProblemGroupView(
                name = "Dune",
                libraryId = LibraryId("movies"),
                libraryName = "Movies",
                mediaKind = MediaKind.MOVIE,
                files = 1,
                problems = mapOf(ProblemCode.NO_MATCH to 1),
                mediaLinkId = MediaLinkId("dune"),
            )
            server.bodies[GROUPS] = { json.encodeToString(ProblemGroupListView(listOf(file), total = 1, files = 1)) }
            server.bodies["/api/activity/items/dune/matches"] = {
                json.encodeToString(listOf(ItemMatchCandidate("wire:movie:1", "Dune", 2021, "Sand.", mediaKind = MediaKind.MOVIE)))
            }

            fun answer(acceptance: CommandAcceptance) {
                server.bodies["/api/activity/items/dune/match"] = { json.encodeToString<CommandAcceptance>(acceptance) }
            }
            answer(CommandAcceptance.Rejected(RejectionReason.ConflictsWithRunningJob(JobId(1))))
            open(server, Permission.ManageCollection) { models ->
                models
                    .awaitActivity { it.attention?.size == 1 }
                    .attention
                    .shouldNotBeNull()
                    .single()
                    .onChooseTitle()

                suspend fun choose() =
                    models
                        .awaitActivity { it.titleFinder?.run { options != null && !isChoosing } == true }
                        .titleFinder
                        ?.options
                        .shouldNotBeNull()
                        .single()
                        .onChoose()
                choose()
                val refused = models.awaitActivity { it.titleFinder?.message != null }
                refused.titleFinder?.message shouldBe "The file is being processed. Try again in a moment."
                refused.feedback.message.shouldBeNull()

                answer(CommandAcceptance.Accepted(JobId(2)))
                choose()
                models.awaitActivity { it.titleFinder == null && it.feedback.message != null }.feedback.message shouldBe
                    "Matching 1 file with Dune"
            }
        }

        test("the episodes of each file in a folder are chosen, a single one at once") {
            val server = FakeServer()
            server.sendsNow(ActivitySnapshot(1, attentionCount = 2))
            val shows = listOf(group("Varnholm", ProblemCode.NEEDS_EPISODE), group("Tidewrack", ProblemCode.NEEDS_EPISODE))
            server.bodies[GROUPS] = { json.encodeToString(ProblemGroupListView(shows, total = 2, files = 3)) }

            fun file(id: String) = ProblemFileView(MediaLinkId(id), "$id.mkv", listOf(ProblemCode.NEEDS_EPISODE))
            server.bodies["$GROUPS/v/files"] = { json.encodeToString(listOf(file("one"), file("two"))) }
            server.bodies["$GROUPS/t/files"] = { json.encodeToString(listOf(file("only"))) }
            val pilot = EpisodeOption("wire:tv:1-1-1", 1, 1, "Pilot")
            listOf("one", "two", "only").forEach { id ->
                server.bodies["/api/activity/items/$id/episodes"] = {
                    val show = EpisodeOptionShow("wire:tv:1", "Varnholm")
                    val seasons = listOf(EpisodeOptionSeason(1, "Season 1", listOf(pilot)))
                    json.encodeToString(EpisodeOptions("$id.mkv", "Varnholm", show, seasons))
                }
                server.bodies["/api/activity/items/$id/match"] = {
                    json.encodeToString<CommandAcceptance>(CommandAcceptance.Accepted(JobId(1)))
                }
            }

            suspend fun StateFlow<Any>.choose() {
                awaitActivity { it.episodePicker?.hasEpisodes == true }
                    .episodePicker
                    .shouldNotBeNull()
                    .episodes
                    .single()
                    .onChoose()
                awaitActivity { it.episodePicker?.canSave == true }.episodePicker.shouldNotBeNull().onSave()
            }
            open(server, Permission.ManageCollection) { models ->
                val (several, single) = models.awaitActivity { it.attention?.size == 2 }.attention.shouldNotBeNull()
                several.onChooseEpisodes()
                val files = models
                    .awaitActivity { it.episodeFiles?.files != null }
                    .episodeFiles
                    .shouldNotBeNull()
                    .files
                    .shouldNotBeNull()
                files.map { it.fileName to it.details } shouldBe listOf("one", "two").map { "$it.mkv" to "Episode not found" }
                files.first().onChoose()
                models.choose()
                val left = models.awaitActivity { it.episodePicker == null && it.episodeFiles?.files?.size == 1 }
                left.feedback.message shouldBe "Matching one.mkv with S1 E1 · Pilot"
                left.episodeFiles
                    ?.files
                    ?.single()
                    ?.onChoose
                    .shouldNotBeNull()()
                models.choose()
                models.awaitActivity { it.episodePicker == null && it.episodeFiles == null }

                single.onChooseEpisodes()
                models.choose()
                models.awaitActivity { it.episodePicker == null && it.episodeFiles == null }
            }
            server.sent("/api/activity/items/only/match").size shouldBe 1
        }

        test("finished work is loaded again when the server has saved it") {
            fun page(vararg names: String) =
                json.encodeToString(
                    ActivityHistoryPage(
                        names.mapIndexed { index, name ->
                            ActivityHistoryEntry(
                                id = (names.size - index).toLong(),
                                kind = ActivityKind.SERVER_TASK,
                                name = name,
                                result = ActivityResult.DONE,
                                startedAt = epoch,
                                finishedAt = epoch,
                            )
                        },
                    ),
                )
            val server = FakeServer()
            server.sendsNow(ActivitySnapshot(1))
            server.bodies[HISTORY] = { page("Backup") }
            open(server, Permission.Global) { models ->
                val loaded = models.awaitActivity { it.recent.size == 1 }
                // Too short to be seen as a task.
                server.bodies[HISTORY] = { page("Cleanup", "Backup") }
                server.sendsNow(ActivitySnapshot(2, historyAt = epoch))
                loaded.onRetry()
                models
                    .awaitActivity { it.recent.size == 2 }
                    .recent
                    .first()
                    .title shouldBe "Cleanup"
            }
        }

        test("older work is loaded, and files that failed are tried again") {
            fun entry(id: Long) =
                ActivityHistoryEntry(
                    id = id,
                    kind = ActivityKind.PREVIEWS,
                    result = ActivityResult.DONE,
                    failed = 1,
                    startedAt = epoch,
                    finishedAt = epoch,
                )
            val server = FakeServer()
            server.sendsNow(ActivitySnapshot(1))
            server.bodies[HISTORY] = {
                val isOlder = server.requests
                    .last { it.url.encodedPath == HISTORY }
                    .url.parameters["before"] == "2"
                val page = if (isOlder) ActivityHistoryPage(listOf(entry(1))) else ActivityHistoryPage(listOf(entry(2)), nextBefore = 2)
                json.encodeToString(page)
            }
            val failures = "/api/activity/failures/PREVIEWS"
            server.bodies[failures] = {
                json.encodeToString(listOf(ActivityFailure(MediaLinkId("a"), ActivityKind.PREVIEWS, "a.mkv", failedAt = epoch)))
            }
            server.bodies["$failures/retry"] = { "" }
            open(server, Permission.Global) { models ->
                models.awaitActivity { it.hasMoreRecent }.onShowMoreRecent()
                val (failed, older) = models.awaitActivity { it.recent.size == 2 && !it.hasMoreRecent }.recent
                // The server only knows which files fail now.
                older.onShowFailures.shouldBeNull()
                failed.onShowFailures.shouldNotBeNull()()
                val opened = models.awaitActivity { it.failures?.files != null }.failures.shouldNotBeNull()
                opened.files
                    .shouldNotBeNull()
                    .single()
                    .fileName shouldBe "a.mkv"
                opened.onTryAgain()
                models.awaitActivity { it.failures == null && it.feedback.message == "Trying again" }
            }
            server.sent("$failures/retry").size shouldBe 1
        }
    })
