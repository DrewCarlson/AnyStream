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
package anystream.ui.calendar

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.MetadataId
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import anystream.presentation.calendar.CalendarMonth
import anystream.presentation.calendar.CalendarState
import anystream.presentation.calendar.CalendarView
import anystream.ui.ScreenFixture
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.datetime.LocalDate

private const val SATURDAY = "Saturday, January 10, 2 releases"
private const val FRIDAY = "Friday, January 16, 6 releases"

private fun CalendarOnScreen.show(
    width: Int,
    height: Int,
    isTelevision: Boolean = false,
) = ScreenFixture(
    width = width,
    height = height,
    isTelevision = isTelevision,
    hasTabs = width >= 600,
    screens = mapOf(
        "calendar" to { CalendarScreen(model, { opened += it }, {}) },
        "details" to {},
    ),
)

private fun CalendarOnScreen.phone() = show(390, 844)

private fun CalendarOnScreen.tablet() = show(1194, 834)

private fun CalendarOnScreen.television() = show(960, 540, isTelevision = true)

/** Also inside of what can be pressed as a whole. */
private val ScreenFixture.texts: List<String>
    get() = nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

private fun ScreenFixture.isSelected(name: String) =
    nodes.any {
        it.name == name &&
            it.config.getOrNull(SemanticsProperties.Selected) == true
    }

class CalendarScreenTest :
    FunSpec({
        test("the first view fits the window, afterwards it is the chosen one") {
            listOf(
                Triple(390 to 844, false, "Agenda"),
                Triple(844 to 390, false, "Agenda"),
                Triple(744 to 1133, false, "Agenda"),
                Triple(960 to 540, true, "Agenda"),
                Triple(1024 to 1366, false, "Month"),
                Triple(1194 to 834, false, "Month"),
            ).forEach { (size, isTelevision, expected) ->
                withClue("$size, TV: $isTelevision") {
                    val calendar = CalendarOnScreen()
                    calendar.show(size.first, size.second, isTelevision).use { screen ->
                        screen.isSelected(expected) shouldBe true
                        screen.click("Week")
                        screen.isSelected("Week") shouldBe true
                        calendar.model.view shouldBe CalendarView.WEEK
                    }
                }
            }
        }

        test("older servers only have the list of new episodes") {
            val calendar = CalendarOnScreen(newEpisodes = listOf(newEpisode(1))).apply { change { copy(isSupported = false) } }
            calendar.phone().use { screen ->
                screen.names shouldContain "New episodes"
                screen.names shouldContain "New show 1"
                screen.names shouldNotContain "Calendar"
                screen.names shouldNotContain "Agenda"
            }
        }

        test("the agenda opens titles and says more only about what isn't clear from the day") {
            val calendar = CalendarOnScreen(CalendarView.AGENDA)
            calendar.phone().use { screen ->
                screen.names shouldContain "Today"
                screen.texts shouldContain "Season premiere"
                screen.texts shouldContain CalendarState.MONITORED.label
                screen.texts shouldNotContain CalendarState.UPCOMING.label
                screen.click("Paper Moons")
                calendar.opened shouldBe listOf(MetadataId("Paper Moons"))
            }
        }

        test("several new episodes of a show are one tile above the calendar") {
            val episodes = listOf(newEpisode(1), newEpisode(1).copy(metadataId = MetadataId("second")), newEpisode(2))
            val calendar = CalendarOnScreen(CalendarView.AGENDA, episodes)
            calendar.phone().use { screen ->
                screen.texts shouldContain "2 new episodes"
                screen.click("New show 1")
                screen.click("New show 2")
                calendar.opened shouldBe listOf(MetadataId("show1"), MetadataId("new2"))
            }
        }

        test("the agenda loads later days at its end, and only when nothing is loading") {
            var loads = 0
            val calendar = CalendarOnScreen(CalendarView.AGENDA)
            val days = calendar.model.agenda.days!!
            calendar.change {
                copy(agenda = agenda.copy(days = days.take(1), hasLater = true, isLoading = true), onLoadLater = { loads += 1 })
            }
            calendar.phone().use { screen ->
                loads shouldBe 0
                calendar.change { copy(agenda = agenda.copy(isLoading = false)) }
                screen.press(Key.F1)
                loads shouldBe 1
                calendar.change { copy(agenda = agenda.copy(hasFailed = true)) }
                screen.press(Key.F1)
                loads shouldBe 1
                screen.names shouldContain "Try again"
            }
        }

        test("earlier days appear above the present ones, which stay in sight") {
            listOf(false, true).forEach { isTelevision ->
                val earlier = (1..9).flatMap { day -> (1..3).map { release(LocalDate(2026, 1, day), "Earlier $day-$it") } }.toDays()
                val calendar = CalendarOnScreen(CalendarView.AGENDA)
                calendar.change {
                    copy(
                        agenda = agenda.copy(hasEarlier = true),
                        onLoadEarlier = {
                            calendar.change {
                                copy(
                                    agenda = agenda.copy(days = earlier + agenda.days!!, hasEarlier = false),
                                )
                            }
                        },
                    )
                }
                val size = if (isTelevision) 960 to 540 else 390 to 844
                calendar.show(size.first, size.second, isTelevision).use { screen ->
                    withClue("TV: $isTelevision") {
                        if (isTelevision) {
                            screen.focused shouldBe "Paper Moons"
                            screen.press(Key.DirectionUp)
                            screen.press(Key.DirectionCenter)
                            screen.focused shouldBe "Earlier 9-3"
                        } else {
                            screen.click("Earlier")
                        }
                        screen.names shouldContain "Earlier 9-3"
                        screen.names shouldContain "Paper Moons"
                        screen.names shouldNotContain "Earlier 1-1"
                    }
                }
            }
        }

        test("an empty agenda leads to all releases or to the earlier ones") {
            val calendar = CalendarOnScreen(CalendarView.AGENDA, releases = emptyList())
            var loads = 0
            calendar.change { copy(scope = CalendarScope.MINE, agenda = agenda.copy(hasEarlier = true), onLoadEarlier = { loads += 1 }) }
            calendar.phone().use { screen ->
                screen.names shouldContain "Nothing is coming up."
                screen.click("Clear filters")
                calendar.model.isFiltered shouldBe false
                screen.click("Earlier")
                loads shouldBe 1
            }
        }

        test("the filter chooses whose releases and which kind") {
            val calendar = CalendarOnScreen(CalendarView.AGENDA)
            calendar.phone().use { screen ->
                screen.click("Filter")
                screen.click("Mine")
                screen.click("Filter")
                screen.click("Movies")
                calendar.model.scope shouldBe CalendarScope.MINE
                calendar.model.kinds shouldBe setOf(CalendarKind.MOVIE)
                screen.node("Filter").config[SemanticsProperties.StateDescription] shouldBe "Mine, Movies"
            }
        }

        test("a day of the month shows its releases below it on phones") {
            val calendar = CalendarOnScreen(CalendarView.MONTH)
            calendar.phone().use { screen ->
                screen.isSelected(SATURDAY) shouldBe true
                screen.names shouldContain "Paper Moons"
                screen.click(FRIDAY)
                screen.names shouldContain "Fri, Jan 16"
                screen.names shouldContain "Low Season"
                screen.click("Sunday, January 11, no releases")
                screen.names shouldContain "Nothing comes out on this day."
                screen.click("Next month")
                screen.names shouldContain "February 2026"
                screen.click("Previous month")
                screen.click("Previous month")
                screen.names shouldContain "December 2025"
            }
        }

        test("a finger moves to the next month and week") {
            val calendar = CalendarOnScreen(CalendarView.MONTH)
            calendar.phone().use { screen ->
                screen.swipe(Offset(300f, 300f), Offset(80f, 300f))
                calendar.model.selected shouldBe LocalDate(2026, 2, 10)
                screen.swipe(Offset(80f, 300f), Offset(300f, 300f))
                calendar.model.selected shouldBe today
                // Too short.
                screen.swipe(Offset(100f, 300f), Offset(130f, 300f))
                calendar.model.selected shouldBe today
                screen.click("Week")
                screen.swipe(Offset(300f, 215f), Offset(80f, 215f))
                calendar.model.selected shouldBe LocalDate(2026, 1, 17)
            }
        }

        test("a month without releases leads to the next one, and one that failed to another try") {
            var retries = 0
            val calendar = CalendarOnScreen(CalendarView.MONTH)
            listOf(390 to 844, 1194 to 834, 844 to 390).forEach { (width, height) ->
                calendar.change { copy(selected = LocalDate(2026, 5, 5)) }
                calendar.show(width, height).use { screen ->
                    withClue("$width x $height") {
                        screen.names shouldContain "Nothing comes out this month."
                        screen.click("Next release: Jan 30")
                        calendar.model.selected shouldBe LocalDate(2026, 1, 30)
                    }
                }
            }
            calendar.change {
                copy(
                    days = emptyMap(),
                    months = mapOf(month to CalendarMonth(hasFailed = true)),
                    onRetry = { retries += 1 },
                )
            }
            calendar.tablet().use { screen ->
                screen.names shouldNotContain "Nothing comes out this month."
                screen.click("Try again")
                retries shouldBe 1
            }
        }

        test("the days of a wide month open with all of their releases") {
            val calendar = CalendarOnScreen(CalendarView.MONTH)
            calendar.tablet().use { screen ->
                screen.click("Sunday, January 18, no releases")
                screen.names shouldNotContain "Sun, Jan 18"
                screen.click(FRIDAY)
                screen.names shouldContain "Fri, Jan 16"
                screen.click("Winter Garden")
                calendar.opened shouldBe listOf(MetadataId("Winter Garden"))
                screen.names shouldNotContain "Fri, Jan 16"
            }
        }

        test("the arrow keys go through the days, their releases and to other months") {
            val calendar = CalendarOnScreen(CalendarView.MONTH)
            calendar.television().use { screen ->
                screen.focused shouldBe SATURDAY
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe FRIDAY
                calendar.opened shouldBe emptyList()

                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Low Season"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                calendar.opened shouldBe listOf(MetadataId("Second Sun"))
                screen.goBack()
                screen.focused shouldBe FRIDAY

                screen.press(Key.DirectionRight, times = 2)
                screen.focused shouldBe "Sunday, January 18, no releases"
                // The last week also has the first day of the next month.
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Sunday, February 1, no releases"
                screen.names shouldContain "February 2026"
                screen.press(Key.DirectionDown, times = 4)
                screen.focused shouldBe "Sunday, March 1, no releases"
                screen.names shouldContain "March 2026"
                screen.press(Key.DirectionUp)
                screen.focused shouldStartWith "Next month"
            }
        }

        test("the arrow keys reach the buttons, the views and the menu beside the calendar") {
            val calendar = CalendarOnScreen(CalendarView.MONTH)
            calendar.television().use { screen ->
                screen.press(Key.DirectionUp, times = 2)
                screen.moveTo("Next month", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "February 2026"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Previous month"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Today"
                // The button is gone then.
                screen.press(Key.DirectionCenter)
                calendar.model.selected shouldBe today
                screen.focused shouldBe "Previous month"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe SATURDAY
                screen.press(Key.DirectionUp, times = 3)
                screen.focused shouldBe "Month"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Week"
                screen.press(Key.DirectionCenter)
                calendar.model.view shouldBe CalendarView.WEEK
                screen.press(Key.DirectionDown, times = 2)
                // The first Saturday of the year was passed on the way up.
                screen.focused shouldBe "Next release: Jan 6"
                screen.press(Key.DirectionCenter)
                screen.focused shouldStartWith "The Quiet Coast"
                screen.press(Key.DirectionRight, times = 3)
                screen.focused shouldStartWith "Paper Moons"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "The Long Way Home"
                screen.press(Key.DirectionLeft, times = 5)
                screen.focused shouldBe "Home"
            }
        }

        test("returning from a title continues at it") {
            CalendarView.entries.drop(1).forEach { view ->
                withClue(view) {
                    CalendarOnScreen(view).television().use { screen ->
                        if (view == CalendarView.MONTH) screen.press(Key.DirectionCenter)
                        screen.press(Key.DirectionDown)
                        screen.focused shouldStartWith "The Long Way Home"
                        screen.open("details")
                        screen.open("calendar")
                        screen.focused shouldStartWith "The Long Way Home"
                    }
                }
            }
        }

        test("a week without releases can be left with the remote control") {
            val calendar = CalendarOnScreen(CalendarView.WEEK).apply { change { copy(selected = LocalDate(2026, 3, 3)) } }
            calendar.television().use { screen ->
                screen.names shouldContain "Nothing comes out this week."
                screen.focused shouldBe "Next release: Jan 30"
                screen.press(Key.DirectionCenter)
                screen.focused shouldStartWith "Glass Harbor"
            }
        }
    })
