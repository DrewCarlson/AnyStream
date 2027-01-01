/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.PreparedVersionState
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.ProblemReport
import anystream.presentation.prepared.PreparedVersionModel
import anystream.presentation.server.ActivityCardModel
import anystream.presentation.server.ActivityModel
import anystream.presentation.server.AttentionAction
import anystream.presentation.server.AttentionGroup
import anystream.presentation.server.AttentionItem
import anystream.presentation.server.FilesModel
import anystream.presentation.server.HealthModel
import anystream.presentation.server.OptimizedFilter
import anystream.presentation.server.OptimizedModel
import anystream.presentation.server.OverviewModel
import anystream.presentation.server.OverviewPageModel
import anystream.presentation.server.OverviewRow
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.ProblemsModel
import anystream.presentation.server.ScheduleRow
import anystream.presentation.server.SchedulesModel
import anystream.presentation.server.SettingLink
import anystream.presentation.server.SystemRow
import anystream.presentation.settings.things.ThingQuestion
import anystream.routing.OverviewPage
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

/** Also what isn't the first text of a row. */
private val ScreenFixture.texts: List<String>
    get() = nodes.flatMap { node ->
        node.config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text }
    }

class OverviewScreenTest :
    FunSpec({
        fun screen(
            width: Int,
            height: Int = 844,
            content: @Composable () -> Unit,
        ) = ScreenFixture(width, height, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

        fun page(
            model: OverviewPageModel,
            width: Int = 390,
        ) = screen(width) { OverviewPageScreen(model, {}, {}) }

        fun session(id: String) =
            PlayingSession(
                id = PlaybackSessionId(id),
                user = UserPublic(UserId("lea"), "lea", "Lea"),
                title = "Movie $id",
                method = "Direct play",
            )

        val attention = listOf(
            AttentionItem(OverviewPage.FILES, 3, "3 files need attention"),
            AttentionItem(OverviewPage.PROBLEMS, 2, "2 problem reports"),
        )
        val pages = listOf(
            OverviewRow(OverviewPage.FILES, badge = 3),
            OverviewRow(OverviewPage.STORAGE, "4.2 TB free"),
            OverviewRow(OverviewPage.HEALTH, "Everything works"),
        )

        fun activity(needsAttention: Boolean) =
            ActivityCardModel(ActivitySnapshot(1), showsAttention = false, needsAttention = needsAttention)

        test("what needs attention comes first and leads to its page") {
            val opened = mutableListOf<OverviewPage>()
            val model = OverviewModel(PlayingModel(emptyList()), activity(true), pages, attention, onPageClicked = { opened += it })
            ScreenFixture { OverviewScreen(model, {}) }.use { screen ->
                screen.focused shouldBe "3 files need attention"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "2 problem reports"
                screen.press(Key.DirectionCenter)
                screen.moveTo("Storage", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(OverviewPage.PROBLEMS, OverviewPage.STORAGE)
                screen.texts shouldContainAll listOf("Server overview", "Nothing is playing", "4.2 TB free")
                // It isn't told twice, and not all is well.
                screen.names.none { "Up to date" in it } shouldBe true
            }
        }

        test("each task leads to its details, and the rest of the card to all activity") {
            val opened = mutableListOf<Any>()
            val start = Instant.fromEpochSeconds(0)
            val scan = ActivityTask("scan", ActivityKind.SCAN, state = ActivityState.RUNNING, libraryName = "Movies", startedAt = start)
            val previews = scan.copy(id = "previews", kind = ActivityKind.PREVIEWS)
            val card = ActivityCardModel(ActivitySnapshot(1, listOf(scan, previews)), showsAttention = false)
            val model = OverviewModel(activity = card, onPageClicked = { opened += it }, onTaskClicked = { opened += it })
            ScreenFixture { OverviewScreen(model, {}) }.use { screen ->
                screen.focused shouldBe "Scanning Movies, running"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf("previews", OverviewPage.ACTIVITY)
            }
        }

        test("what needs attention is below each other on phones, with enough room for a finger") {
            val model = OverviewModel(attention = attention)
            for ((width, isBeside) in listOf(390 to false, 900 to true)) {
                screen(width) { OverviewScreen(model, {}) }.use { screen ->
                    val files = screen.boundsOf("3 files need attention")
                    val problems = screen.boundsOf("2 problem reports")
                    files.height shouldBeGreaterThanOrEqual 48f
                    (files.top == problems.top) shouldBe isBeside
                }
            }
        }

        test("the rows of a phone don't move when their state is there") {
            fun rowBelow(storage: OverviewRow): Float {
                val model = OverviewModel(pages = listOf(storage, OverviewRow(OverviewPage.PROBLEMS)))
                return screen(390) { OverviewScreen(model, {}) }.use { it.boundsOf("Problem reports").top }
            }
            rowBelow(OverviewRow(OverviewPage.STORAGE, isLoading = true)) shouldBe
                rowBelow(OverviewRow(OverviewPage.STORAGE, "4.2 TB free"))
        }

        test("without anything wrong there is nothing about it") {
            val model = OverviewModel(PlayingModel(emptyList()), activity(false), pages.drop(1))
            screen(390) { OverviewScreen(model, {}) }.use { screen ->
                screen.names.none { "attention" in it } shouldBe true
                screen.names.any { "Up to date" in it } shouldBe true
            }
        }

        test("two streams fit next to each other on a tablet, and the activity stays in sight") {
            val model = OverviewModel(PlayingModel(listOf("a", "b", "c").map(::session)), activity(false), pages)
            screen(680, 700) { OverviewScreen(model, {}) }.use { screen ->
                fun card(id: String) = screen.boundsOf(screen.names.first { it.startsWith("Movie $id") })
                card("a").top shouldBe card("b").top
                card("c").top shouldBeGreaterThan card("a").bottom
                (screen.boundsOf("Activity").bottom < 700f) shouldBe true
            }
        }

        test("files that need attention can be fixed, but not on a TV") {
            var tries = 0
            val group = AttentionGroup("dune", "Dune", listOf("2 files"), AttentionAction.TRY_AGAIN, "Try again", onTryAgain = { tries++ })
            val model = FilesModel(listOf(group))
            page(model).use { screen ->
                screen.click("Try again: Dune")
                tries shouldBe 1
            }
            ScreenFixture { OverviewPageScreen(model, {}, {}) }.use { screen ->
                screen.names shouldContain "Dune"
                screen.names shouldNotContain "Try again: Dune"
            }
            page(FilesModel(emptyList())).use { it.names shouldContain "No files need attention" }
        }

        test("a TV loads the next files that need attention, and tells when it couldn't") {
            val calls = mutableListOf<String>()
            val model = FilesModel(
                attention = listOf("Dune", "Alien").map { AttentionGroup(it, it, listOf("2 files")) },
                hasMore = true,
                onShowMore = { calls += "more" },
                onRetry = { calls += "retry" },
            )
            ScreenFixture { OverviewPageScreen(model, {}, {}) }.use { it.click("Show more") }
            ScreenFixture { OverviewPageScreen(model.copy(hasFailed = true), {}, {}) }.use { screen ->
                screen.names shouldContain "Dune"
                screen.names shouldContain "Couldn't load these files."
                screen.names shouldNotContain "Show more"
                screen.click("Try again")
            }
            calls shouldBe listOf("more", "retry")
        }

        test("scheduled tasks are closed on phones and can be started") {
            val calls = mutableListOf<Any>()
            val link = SettingLink("Change schedule", "libraries", "libraries.scan_interval")
            val model = ActivityModel(
                snapshot = ActivitySnapshot(1),
                schedules = SchedulesModel(
                    listOf(
                        ScheduleRow("libraries", "Scan libraries", "", schedule = "Every day", link = link, onStart = { calls += "run" }),
                        ScheduleRow("cleanup", "Clean up", ""),
                    ),
                ),
                onSettingClicked = { calls += it },
            )
            page(model, width = 900).use { it.names shouldContain "Scan libraries" }
            page(model).use { screen ->
                screen.names shouldNotContain "Scan libraries"
                screen.click("Scheduled tasks (2)")
                screen.click("Scan libraries")
                screen.click("Run now")
                screen.click("Scan libraries")
                screen.click("Change schedule")
                calls shouldBe listOf("run", link)
            }
        }

        test("optimized versions are filtered, tried again and deleted") {
            val calls = mutableListOf<Any?>()
            val ready = PreparedVersionModel(1, "Dune", "1080p", "Ready", null, canRetry = false, isQueued = false)
            val failed = PreparedVersionModel(2, "Heat", "720p", "Failed", "Not enough space", canRetry = true, isQueued = false)
            val model = OptimizedModel(
                versions = listOf(ready, failed),
                filters = listOf(
                    OptimizedFilter(null, "All", 2),
                    OptimizedFilter(PreparedVersionState.FAILED, "Failed", 1),
                    OptimizedFilter(PreparedVersionState.QUEUED, "Waiting", 0),
                ),
                space = "41 GB of 100 GB used",
                onFilterChanged = { calls += it },
                onTryAgain = { calls += "retry ${it.id}" },
                onDelete = { calls += "delete ${it.id}" },
            )
            page(model).use { screen ->
                screen.texts shouldContainAll listOf("41 GB of 100 GB used", "Not enough space")
                screen.names shouldNotContain "Waiting (0)"
                screen.click("Failed (1)")
                screen.click("Try again: Heat, 720p")
                screen.click("Delete: Dune, 1080p")
                calls shouldBe listOf(PreparedVersionState.FAILED, "retry 2", "delete 1")
            }
            val question = ThingQuestion("Cancel all?", null, "Cancel all", onConfirm = { calls += "all" }, onDismiss = {})
            page(model.copy(question = question)).use { screen ->
                screen.names shouldContain "Keep"
                screen.click("Cancel all")
                calls.last() shouldBe "all"
            }
        }

        test("health says what is wrong, and the log is only in the browser") {
            var checks = 0
            val model = HealthModel(
                summary = "1 check failed",
                checks = listOf(
                    HealthCheck("Transcoding", HealthStatus.ERROR, "FFmpeg wasn't found"),
                    HealthCheck("Database", HealthStatus.OK, "Works"),
                ),
                system = listOf(SystemRow("CPU", "12%", "8 cores")),
                webAddress = "http://server/settings/overview/health",
                onCheckAgain = { checks++ },
            )
            page(model).use { screen ->
                screen.texts shouldContainAll listOf("1 check failed", "FFmpeg wasn't found", "12%")
                screen.names shouldContainAll listOf("Failed", "Opens in the browser")
                screen.click("Check again")
                checks shouldBe 1
            }
            ScreenFixture { OverviewPageScreen(model, {}, {}) }.use { screen ->
                screen.names shouldNotContain "Opens in the browser"
                screen.names shouldContain "Log"
            }
        }

        test("an answer to a report is still there after a look at the title") {
            val report = ProblemReport(id = 1, title = "Movie", metadataId = MetadataId("a"), createdAt = Instant.fromEpochSeconds(0))
            val drafts = mutableStateMapOf<Int, String>()
            val opened = mutableListOf<MetadataId>()
            screen(390) {
                val model = ProblemsModel(
                    reports = listOf(report),
                    drafts = drafts.toMap(),
                    onDraftChanged = { of, text -> if (text == null) drafts.remove(of.id) else drafts[of.id] = text },
                )
                OverviewPageScreen(model, { opened += it }, {})
            }.use { screen ->
                fun text() =
                    screen.fields
                        .single()
                        .config[SemanticsProperties.EditableText]
                        .text
                screen.click("Movie")
                screen.enterText("It sounds fine here")
                screen.click("Open details")
                opened shouldBe listOf(MetadataId("a"))
                screen.click("Movie")
                text() shouldBe "It sounds fine here"
                screen.enterText("")
                screen.click("Cancel")
                drafts.toMap() shouldBe emptyMap<Int, String>()
                screen.click("Movie")
                text() shouldBe ""
            }
        }
    })
