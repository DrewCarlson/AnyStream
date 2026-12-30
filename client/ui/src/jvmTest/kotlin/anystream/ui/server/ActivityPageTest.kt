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
package anystream.ui.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.MediaKind
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import anystream.presentation.manage.MatchOption
import anystream.presentation.server.ActivityEntryItems
import anystream.presentation.server.ActivityItemGroup
import anystream.presentation.server.ActivityItemsModel
import anystream.presentation.server.ActivityModel
import anystream.presentation.server.AttentionAction
import anystream.presentation.server.AttentionGroup
import anystream.presentation.server.EpisodeChoice
import anystream.presentation.server.EpisodeFilesModel
import anystream.presentation.server.EpisodePickerModel
import anystream.presentation.server.PauseLength
import anystream.presentation.server.RecentActivity
import anystream.presentation.server.SeasonChoice
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class ActivityPageTest :
    FunSpec({
        val previews = ActivityTask(
            id = "previews",
            kind = ActivityKind.PREVIEWS,
            state = ActivityState.RUNNING,
            done = 10,
            total = 422,
            current = listOf("One.mkv", "Two.mkv"),
            startedAt = Instant.fromEpochSeconds(0),
        )
        val scan = previews.copy(id = "scan", kind = ActivityKind.SCAN, libraryName = "Movies", canCancel = true, current = emptyList())
        val metadata = previews.copy(
            id = "metadata",
            kind = ActivityKind.METADATA,
            state = ActivityState.WAITING,
            waiting = ActivityWaitingReason.PROVIDER,
            canRetry = true,
        )

        test("a task is opened and cancelled with the remote control") {
            val done = mutableListOf<String>()
            var model by mutableStateOf(
                ActivityModel(
                    snapshot = ActivitySnapshot(1, listOf(scan, previews, metadata), attentionCount = 31),
                    canPause = true,
                    taskItems = ActivityItemsModel(
                        listOf(ActivityItemGroup("Running", listOf(ActivityItem("Two.mkv", state = ActivityItemState.RUNNING)))),
                    ),
                    onCancel = { done += "cancel ${it.id}" },
                    onTryNow = { done += "try ${it.id}" },
                    onPause = { done += "pause $it" },
                ),
            )
            ScreenFixture { OverviewPageScreen(model, {}, {}) }.use { screen ->
                screen.names shouldContain "31 files need attention"
                screen.moveTo("Scanning Movies", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Cancel task"
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("cancel scan")

                screen.focused shouldBe "Scanning Movies"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Two.mkv"
                screen.focused shouldBe "Pause background work"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe PauseLength.HOUR.label
                screen.press(Key.DirectionCenter)
                done.last() shouldBe "pause HOUR"

                screen.moveTo("Refreshing metadata", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Try now"
                // The sheet closes when the task is gone.
                model = model.copy(snapshot = ActivitySnapshot(2, listOf(scan)))
                screen.advance(800.milliseconds)
                screen.names shouldNotContain "Try now"
                // Later work has the same ID.
                model = model.copy(snapshot = ActivitySnapshot(3, listOf(scan, metadata)))
                screen.advance(800.milliseconds)
                screen.names shouldContain "Refreshing metadata"
                screen.names shouldNotContain "Try now"
            }
        }

        test("finished work shows its titles, and a task can be opened from elsewhere") {
            val shown = mutableListOf<String?>()
            val item = ActivityItem("Dune", mediaKind = MediaKind.MOVIE, libraryName = "4K", state = ActivityItemState.DONE)
            val items = ActivityItemsModel(listOf(ActivityItemGroup("Finished", listOf(item))))
            var model by mutableStateOf(
                ActivityModel(ActivitySnapshot(1, listOf(metadata)), firstTaskId = metadata.id, onTaskShown = {
                    shown +=
                        it
                }),
            )
            model = model.copy(
                recent = listOf(
                    RecentActivity(1, "Refreshed metadata", "2 titles", onShowItems = {
                        model =
                            model.copy(
                                entryItems = ActivityEntryItems("Refreshed metadata", "2 titles", items, onShowFailures = {
                                    shown +=
                                        "failures"
                                }),
                            )
                    }),
                ),
            )
            ScreenFixture(isTelevision = false, hasTabs = false) { OverviewPageScreen(model, {}, {}) }.use { screen ->
                screen.names shouldContain "Try now"
                shown shouldBe listOf(metadata.id)
                screen.click("Try now")
                screen.advance(800.milliseconds)
                shown.last() shouldBe null
                screen.click("Details: Refreshed metadata")
                screen.advance(800.milliseconds)
                screen.names.any { "Dune" in it } shouldBe true
                screen.click("Show failed files")
                shown.last() shouldBe "failures"
            }
        }

        test("a match is reviewed on a phone") {
            val done = mutableListOf<String>()
            val group = AttentionGroup(
                id = "a",
                name = "Dune",
                details = listOf("1 file with a match to review"),
                action = AttentionAction.REVIEW_MATCH,
                actionLabel = "Review match",
                matchedTitle = "Dune (2021)",
                chooseOtherLabel = "Choose another movie",
                onChooseTitle = { done += "choose" },
                onKeepMatch = { done += "keep" },
            )
            var model by mutableStateOf(ActivityModel(ActivitySnapshot(1, attentionCount = 1), attention = listOf(group)))
            ScreenFixture(isTelevision = false, hasTabs = false) { OverviewPageScreen(model, {}, {}) }.use { screen ->
                screen.names shouldNotContain "More"
                screen.click("Review match: Dune")
                screen.names shouldContain "Matched with Dune (2021)"
                screen.click("Keep this match")
                screen.click("Review match: Dune")
                screen.click("Choose another movie")
                done shouldBe listOf("keep", "choose")

                // It was solved elsewhere, and then has a problem again.
                screen.click("Review match: Dune")
                model = model.copy(attention = emptyList())
                screen.advance(800.milliseconds)
                model = model.copy(attention = listOf(group))
                screen.advance(800.milliseconds)
                screen.names shouldContain "Review match: Dune"
                screen.names shouldNotContain "Keep this match"
            }
        }

        test("the episodes of a file are chosen on a phone") {
            val done = mutableListOf<String>()

            fun episode(
                number: Int,
                title: String,
                isChosen: Boolean = false,
            ) = EpisodeChoice(
                id = title,
                number = "S11 E$number",
                title = title,
                airDate = "Jul 17, 2015",
                overview = "The cast meets a guest who has been there before.",
                isCurrent = isChosen,
                isChosen = isChosen,
                onChoose = { done += title },
            )
            val picker = EpisodePickerModel(
                fileName = "Whose Line - S11E18 - Key 4.mkv",
                showTitle = "Whose Line Is It Anyway? (1998)",
                seasons = listOf(SeasonChoice(10, "Season 10"), SeasonChoice(11, "Season 11", isSelected = true)),
                current = listOf(episode(18, "Key 5", isChosen = true)),
                suggested = listOf(episode(17, "Key 4")),
                episodes = listOf(episode(16, "Lauren Cohan")),
                chosenLabel = "S11 E18 · Key 5",
                saveLabel = "Keep this match",
                canChangeShow = true,
                onChangeShow = { done += "show" },
                onSave = { done += "save" },
            )
            var model by mutableStateOf(
                ActivityModel(
                    snapshot = ActivitySnapshot(1),
                    episodeFiles = EpisodeFilesModel(
                        name = "Whose Line",
                        files = listOf(
                            EpisodeFilesModel.EpisodeFile("a", "S11E18.mkv", "Match may be wrong", onChoose = { done += "file" }),
                        ),
                    ),
                ),
            )
            ScreenFixture(
                width = 411,
                height = 890,
                isTelevision = false,
                hasTabs = false,
                screens = mapOf(
                    "a" to {
                        OverviewPageScreen(model, {}, {})
                    },
                ),
            ).use { screen ->
                screen.advance(800.milliseconds)
                screen.click("S11E18.mkv")
                model = model.copy(episodePicker = picker)
                screen.advance(800.milliseconds)
                screen.names shouldContain "Suggested"
                screen.click("Keep this match")
                screen.click("Whose Line Is It Anyway? (1998)")
                done shouldBe listOf("file", "save", "show")

                val search = EpisodePickerModel.ShowSearch(
                    "Whose Line",
                    listOf(
                        MatchOption("a", "Whose Line UK", "1988", onChoose = {
                            done +=
                                "UK"
                        }),
                    ),
                )
                model = model.copy(episodePicker = picker.copy(showSearch = search))
                screen.advance(800.milliseconds)
                screen.names shouldNotContain "Keep this match"
                screen.click("Whose Line UK")
                done.last() shouldBe "UK"
            }
        }

        test("nothing to do and an older server are told") {
            fun namesOf(model: ActivityModel) = ScreenFixture { OverviewPageScreen(model, {}, {}) }.use { it.names }
            namesOf(ActivityModel(ActivitySnapshot(1))) shouldContain "Everything is up to date"
            namesOf(ActivityModel(isServerOutdated = true, hasFailed = true)) shouldContain
                "Update your server to see what it's working on."
        }
    })
