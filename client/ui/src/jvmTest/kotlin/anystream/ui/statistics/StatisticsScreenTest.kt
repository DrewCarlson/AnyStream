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
package anystream.ui.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsBinge
import anystream.models.api.StatsBucket
import anystream.models.api.StatsDay
import anystream.models.api.StatsDeviceAmount
import anystream.models.api.StatsEpisode
import anystream.models.api.StatsGenre
import anystream.models.api.StatsHighlights
import anystream.models.api.StatsKind
import anystream.models.api.StatsLibrary
import anystream.models.api.StatsLibraryName
import anystream.models.api.StatsMethod
import anystream.models.api.StatsMethodAmount
import anystream.models.api.StatsMonth
import anystream.models.api.StatsNetworkAmount
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeak
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPerson
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsReason
import anystream.models.api.StatsReasonAmount
import anystream.models.api.StatsReview
import anystream.models.api.StatsSeason
import anystream.models.api.StatsStreak
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTop
import anystream.models.api.StatsUnit
import anystream.models.api.StatsUnwatchedTitle
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsChip
import anystream.presentation.statistics.StatsChipKind
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsFilter
import anystream.presentation.statistics.StatsHistory
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsPaging
import anystream.presentation.statistics.StatsPlace
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsTab
import anystream.ui.ScreenFixture
import anystream.ui.checkAccessibility
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotStartWith
import io.kotest.matchers.string.shouldStartWith
import kotlinx.datetime.LocalDate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private val today = LocalDate(2025, 12, 20)
private val lea = UserPublic(UserId("lea"), "lea", "Lea")
private val alex = UserPublic(UserId("alex"), "alex", "Alex")
private val amount = StatsAmount(3.hours, 4, 2)

private val options = StatsOptions(
    first = LocalDate(2022, 3, 1),
    years = listOf(2025, 2024, 2023, 2022),
    kinds = listOf(StatsKind.SHOWS, StatsKind.MOVIES),
    devices = listOf("Living room", "Phone"),
    libraries = listOf("Movies" to MediaKind.MOVIE, "Shows" to MediaKind.TV).map { (name, kind) ->
        StatsLibraryName(LibraryId(name), name, kind)
    },
    users = listOf(lea, alex),
    importedUntil = LocalDate(2023, 1, 1),
    detailsSince = LocalDate(2025, 11, 1),
)

private fun row(
    id: String,
    kind: StatsKind = StatsKind.MOVIES,
) = StatsTitleRow(MetadataId(id), kind, "Title $id", year = 2020, amount = amount, lastPlayed = today, finished = 1)

private fun play(id: String) =
    StatsPlay(
        id = id,
        kind = StatsKind.MOVIES,
        title = "Title $id",
        titleId = MetadataId(id),
        startedAt = Instant.parse("2025-12-13T18:00:00Z"),
        endedAt = Instant.parse("2025-12-13T20:00:00Z"),
        played = 2.hours,
        user = lea,
        device = "Living room",
        method = StatsMethod.DIRECT,
    )

private val overview = StatsOverview(
    from = LocalDate(2025, 11, 1),
    to = today,
    total = StatsAmount(9.hours, 4, 3),
    activeDays = 10,
    days = 50,
    hasImported = true,
    unit = StatsUnit.MONTH,
    buckets = listOf(
        StatsBucket(
            from = LocalDate(2025, 11, 1),
            to = LocalDate(2025, 11, 30),
            amounts = mapOf(StatsKind.SHOWS to StatsAmount(2.hours, 2, 1), StatsKind.MOVIES to StatsAmount(1.hours, 1, 1)),
            total = StatsAmount(3.hours, 3, 2),
        ),
        StatsBucket(
            from = LocalDate(2025, 12, 1),
            to = LocalDate(2025, 12, 31),
            amounts = mapOf(StatsKind.SHOWS to StatsAmount(6.hours, 1, 1)),
            total = StatsAmount(6.hours, 1, 1),
        ),
    ),
    months = listOf(StatsMonth(2025, 11, amount), StatsMonth(2025, 12, amount)),
    hours = List(168) { if (it % 24 == 20) 1.hours else Duration.ZERO },
    genres = listOf(StatsGenre("Drama", amount), StatsGenre("Comedy", StatsAmount(1.hours, 1, 1))),
    top = listOf(StatsTop(StatsKind.SHOWS, listOf(row("a", StatsKind.SHOWS))), StatsTop(StatsKind.MOVIES, listOf(row("b"), row("c")))),
    calendar = listOf(StatsDay(LocalDate(2025, 12, 13), amount)),
    highlights = StatsHighlights(
        streak = StatsStreak(12, LocalDate(2025, 1, 3), LocalDate(2025, 1, 14)),
        longestDay = StatsDay(LocalDate(2025, 12, 13), amount),
        binge = StatsBinge(row("a", StatsKind.SHOWS), 5, LocalDate(2025, 12, 13)),
        first = play("b"),
    ),
)

private val review = StatsReview(
    year = 2025,
    to = today,
    total = StatsAmount(9.hours, 4, 3),
    top = listOf(row("a", StatsKind.SHOWS), row("b")),
    months = List(12) { StatsMonth(2025, it + 1, if (it == 2) amount else StatsAmount()) },
    genres = overview.genres,
    videoTitles = 3,
    newTitles = 2,
    longestDay = StatsDay(LocalDate(2025, 12, 13), amount),
    calendar = overview.calendar,
)

private val playback = StatsPlayback(
    total = StatsAmount(9.hours, 4, 3),
    methods = listOf(StatsMethodAmount(StatsMethod.DIRECT, amount), StatsMethodAmount(StatsMethod.TRANSCODE, amount)),
    networks = listOf(StatsNetworkAmount(false, amount), StatsNetworkAmount(true, amount)),
    devices = listOf(StatsDeviceAmount("Living room", amount), StatsDeviceAmount("Phone", amount)),
    reasons = listOf(StatsReasonAmount(StatsReason.BANDWIDTH, amount)),
    peak = 3,
    peakDate = today,
    unit = StatsUnit.MONTH,
    peaks = listOf(
        StatsPeak(LocalDate(2025, 11, 1), LocalDate(2025, 11, 30), 3),
        StatsPeak(LocalDate(2025, 12, 1), LocalDate(2025, 12, 31), 1),
    ),
)

private val history = StatsHistory(listOf(play("a"), play("b")), total = StatsAmount(4.hours, 2, 2), paging = StatsPaging(hasMore = true))

private val show = StatsTitle(
    title = row("a", StatsKind.SHOWS).copy(episodesFinished = 2, episodeCount = 3),
    genres = listOf("Drama"),
    firstPlayed = LocalDate(2025, 11, 1),
    total = amount,
    unit = StatsUnit.MONTH,
    buckets = overview.buckets,
    seasons = listOf(
        StatsSeason(1, listOf(StatsEpisode(1, "Pilot", 2), StatsEpisode(2, "Second", 1), StatsEpisode(3, "Third", 0))),
    ),
)

private fun page(
    content: StatsContent?,
    isServer: Boolean = false,
    onAction: (StatsAction) -> Unit = {},
) = StatsPageModel(
    isServer = isServer,
    place = content?.place ?: StatsPlace(),
    options = options,
    tabs = if (isServer) StatsTab.entries else listOf(StatsTab.OVERVIEW, StatsTab.TITLES, StatsTab.HISTORY),
    content = content,
    today = today,
    canCompare = true,
    canStepBack = true,
    reviewYear = 2025.takeUnless { isServer },
    onAction = onAction,
)

private fun overviewAt(range: StatsRange) = StatsContent.Overview(StatsPlace(filter = StatsFilter(range)), overview)

private fun at(tab: StatsTab) = StatsPlace(tab)

private val pages = mapOf(
    "the overview" to page(overviewAt(StatsRange.AllTime)),
    "the overview of a year" to page(overviewAt(StatsRange.Year(2025)))
        .copy(chips = listOf(StatsChip(StatsChipKind.GENRE, "Drama"), StatsChip(StatsChipKind.HOURS, "Fridays, 20:00–21:00"))),
    "a day" to page(
        StatsContent.Overview(
            place = StatsPlace(filter = StatsFilter(StatsRange.Day(LocalDate(2025, 12, 13)))),
            overview = overview.copy(from = LocalDate(2025, 12, 13), to = LocalDate(2025, 12, 13), plays = listOf(play("a"))),
        ),
    ),
    "the titles" to page(StatsContent.Titles(at(StatsTab.TITLES), listOf(row("a"), row("b")), 2, listOf("Drama", "Comedy"))),
    "the history" to page(StatsContent.History(at(StatsTab.HISTORY), history)),
    "a title" to page(StatsContent.Title(StatsPlace(titleId = MetadataId("a")), show, history)),
    "the review of a year" to page(StatsContent.Review(StatsPlace(reviewYear = 2025), review)),
    "the people" to page(
        StatsContent.People(
            place = at(StatsTab.PEOPLE),
            people = StatsPeople(
                people = listOf(
                    StatsPerson(lea, amount, Instant.parse("2025-12-13T18:00:00Z"), "Living room", List(24) { it.hours }),
                    StatsPerson(alex, StatsAmount()),
                ),
                total = amount,
            ),
        ),
        isServer = true,
    ),
    "the playback" to page(StatsContent.Playback(at(StatsTab.PLAYBACK), playback), isServer = true),
    "the playback before it was recorded" to
        page(StatsContent.Playback(at(StatsTab.PLAYBACK), StatsPlayback(total = amount, peak = 2)), isServer = true),
    "the libraries" to page(
        StatsContent.Library(
            place = at(StatsTab.LIBRARY),
            libraries = options.libraries.map { StatsLibrary(it, titles = 10, titlesPlayed = 4, amount) },
            others = StatsAmount(),
            neverWatched = listOf(StatsUnwatchedTitle(row("c"), 40_000_000_000, Instant.parse("2025-01-13T18:00:00Z"))),
            neverWatchedCount = 1,
            neverWatchedBytes = 40_000_000_000,
        ),
        isServer = true,
    ),
    "no history" to page(null).copy(options = StatsOptions()),
    "an older server" to page(null).copy(options = null, hasFailed = true, isServerOutdated = true),
)

private fun phone(content: @Composable () -> Unit) =
    ScreenFixture(390, 844, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

class StatisticsScreenTest :
    FunSpec({
        pages.forEach { (name, model) ->
            listOf(390 to 844, 1194 to 834).forEach { (width, height) ->
                test("$name can be used with a screen reader and fingers in $width x $height") {
                    checkAccessibility(width, height) { StatsScreen(model, onBackClick = {}) }
                }
            }
            test("$name is read with a remote control") {
                ScreenFixture { StatsScreen(model, onBackClick = {}) }.use { screen ->
                    // The focus starts at the button of a message where there is one.
                    screen.press(Key.DirectionUp, times = 6)
                    val top = screen.focused.shouldNotBeNull()
                    // Whatever is reached can be left again.
                    screen.press(Key.DirectionDown, times = 6)
                    screen.press(Key.DirectionUp, times = 14)
                    screen.focused shouldBe top
                }
            }
        }

        test("a chart is one stop for the focus, and the arrow keys move inside of it") {
            val actions = mutableListOf<StatsAction>()
            val model = page(overviewAt(StatsRange.AllTime), onAction = { actions += it })
            ScreenFixture { StatsScreen(model, onBackClick = {}) }.use { screen ->
                screen.focused shouldBe "Time: All time"
                screen.moveTo("Time watched. December 2025, 6 hours. Shows 6 hours", Key.DirectionDown)
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Time watched. November 2025, 3 hours. Shows 2 hours, Movies 1 hour"
                screen.press(Key.DirectionCenter)
                actions.last() shouldBe StatsAction.OpenRange(StatsRange.Month(2025, 11))
                screen.press(Key.DirectionDown)
                screen.focused!! shouldNotStartWith "Time watched."
                screen.press(Key.DirectionUp)
                // It remembers its place.
                screen.focused!! shouldStartWith "Time watched. November 2025"
            }
        }

        test("a part that hasn't come yet is passed over, and an empty one can't be opened") {
            val actions = mutableListOf<StatsAction>()
            val empty = StatsAmount()
            val buckets = listOf(
                overview.buckets.first(),
                StatsBucket(LocalDate(2025, 12, 1), LocalDate(2025, 12, 31), emptyMap(), empty),
                StatsBucket(LocalDate(2026, 1, 1), LocalDate(2026, 1, 31), emptyMap(), empty),
            )
            val content = StatsContent.Overview(StatsPlace(), overview.copy(buckets = buckets))
            var model by mutableStateOf(page(content, onAction = { actions += it }))
            ScreenFixture { StatsScreen(model, onBackClick = {}) }.use { screen ->
                repeat(10) { if (screen.focused?.startsWith("Time watched. ") != true) screen.press(Key.DirectionDown) }
                screen.focused!! shouldStartWith "Time watched. December 2025"
                actions.clear()
                screen.press(Key.DirectionCenter)
                actions.shouldBeEmpty()
                screen.press(Key.DirectionLeft)
                screen.press(Key.DirectionCenter)
                actions.last() shouldBe StatsAction.OpenRange(StatsRange.Month(2025, 11))

                // Another time with as many columns, where the first one is all that has come.
                screen.press(Key.DirectionRight)
                val later = listOf(
                    overview.buckets.last(),
                    StatsBucket(LocalDate(2026, 1, 1), LocalDate(2026, 1, 31), emptyMap(), empty),
                    StatsBucket(LocalDate(2026, 2, 1), LocalDate(2026, 2, 28), emptyMap(), empty),
                )
                model = model.copy(content = content.copy(overview = overview.copy(buckets = later)))
                screen.advance(100.milliseconds)
                screen.focused!! shouldStartWith "Time watched. December 2025"
            }
        }

        test("the arrow keys pass over parts that can't be used") {
            val parts = ChartParts(
                count = 4,
                initial = 0,
                tipOf = { error("Not shown") },
                boundsOf = { _, _ -> Rect.Zero },
                next = { index, direction -> nextInRow(index, 4, direction) },
                onOpen = null,
                isUsed = { it != 1 && it != 3 },
            )
            parts.nextUsed(0, FocusDirection.Right) shouldBe 2
            parts.nextUsed(2, FocusDirection.Left) shouldBe 0
            parts.nextUsed(2, FocusDirection.Right).shouldBeNull()
        }

        test("the part that is drawn above others is the one that is touched") {
            val parts = ChartParts(
                count = 2,
                initial = 0,
                tipOf = { error("Not shown") },
                boundsOf = { index, _ -> Rect(40f * index, 0f, 40f * index + 60f, 10f) },
                next = { _, _ -> null },
                onOpen = null,
            )

            fun find(x: Float) = with(parts) { Density(1f).find(Offset(x, 5f), Size(200f, 10f)) }
            find(50f) shouldBe 1
            find(20f) shouldBe 0
            find(110f) shouldBe 1
            find(150f).shouldBeNull()
        }

        test("a month of the whole history ends before the next one") {
            val first = LocalDate(2023, 1, 1)
            monthDays(first, 2023, 1) shouldBe 0..30
            monthDays(first, 2023, 2) shouldBe 31..58
            // What starts with March isn't in February.
            monthDays(first, 2023, 3).first shouldBe 59
            monthDays(first, 2023, 4).count() shouldBe 30
            monthDays(first, 2024, 2).count() shouldBe 29
            monthDays(LocalDate(2023, 1, 20), 2023, 1) shouldBe 0..11
        }

        test("only what belongs to other filters is shown as former") {
            val current = page(overviewAt(StatsRange.AllTime))
            val other = current.copy(place = StatsPlace(filter = StatsFilter(StatsRange.Year(2024))))
            current.copy(isLoading = true).showsFormerContent shouldBe false
            current.copy(hasFailed = true).showsFormerContent shouldBe false
            other.copy(isLoading = true).showsFormerContent shouldBe true
            other.copy(hasFailed = true).showsFormerContent shouldBe true
        }

        test("a library with the name of a kind can be chosen on phones") {
            val actions = mutableListOf<StatsAction>()
            val libraries = listOf("films", "more").zip(listOf("Films", "Movies")) { id, name ->
                StatsLibraryName(LibraryId(id), name, MediaKind.MOVIE)
            }
            val model = page(overviewAt(StatsRange.AllTime), isServer = true, onAction = { actions += it })
                .copy(options = options.copy(libraries = libraries))
            phone { StatsScreen(model, onBackClick = {}) }.use { screen ->
                screen.click("Filters")
                screen.click("Media")
                val choices = screen.run { nodes.filter { it.name == "Movies" && SemanticsActions.OnClick in it.config } }
                checkNotNull(choices.last().config[SemanticsActions.OnClick].action)()
                screen.advance(500.milliseconds)
            }
            actions.last() shouldBe StatsAction.SetFilter(StatsFilter(StatsRange.AllTime, libraryId = LibraryId("more")))
        }

        test("a time that is opened further down is shown from the top, and back leads to where it was") {
            val march = StatsRange.Month(2025, 3)
            var model by mutableStateOf(page(overviewAt(StatsRange.AllTime)))
            phone { StatsScreen(model, onBackClick = {}) }.use { screen ->
                repeat(12) { screen.scrollAt(200f, 600f) }
                repeat(8) { screen.swipe(Offset(200f, 700f), Offset(200f, 200f)) }
                val below = screen.names
                below shouldNotContain "Statistics"
                model = page(overviewAt(march))
                screen.advance(500.milliseconds)
                screen.names shouldContain "Statistics"
                model = page(overviewAt(StatsRange.AllTime))
                screen.advance(500.milliseconds)
                screen.names shouldBe below
            }
        }

        test("the page of a title doesn't repeat it in its history") {
            phone { StatsScreen(pages.getValue("a title"), onBackClick = {}) }.use { screen ->
                repeat(8) { screen.swipe(Offset(200f, 700f), Offset(200f, 200f)) }
                val names = screen.names
                names.any { "13 Dec" in it } shouldBe true
                names.none { it == "Title b" } shouldBe true
            }
        }

        test("a title without plays offers what brings them back") {
            val actions = mutableListOf<StatsAction>()
            val none = StatsTitle(row("a").copy(amount = StatsAmount()))
            val place = StatsPlace(titleId = MetadataId("a"), filter = StatsFilter(StatsRange.Year(2024)))
            val model = page(StatsContent.Title(place, none, StatsHistory(emptyList())), onAction = { actions += it })
            phone { StatsScreen(model, onBackClick = {}) }.use { it.click("Show all time") }
            actions.last() shouldBe StatsAction.SetRange(StatsRange.AllTime)
            val limited = model.copy(chips = listOf(StatsChip(StatsChipKind.METHOD, "Transcoding")))
            phone { StatsScreen(limited, onBackClick = {}) }.use { it.click("Reset filters") }
            actions.last() shouldBe StatsAction.ResetFilters
        }

        test("the genres of a review say how long they were watched") {
            phone { StatsScreen(pages.getValue("the review of a year"), onBackClick = {}) }.use { screen ->
                val seen = mutableSetOf<String>()
                repeat(12) {
                    seen += screen.names
                    screen.swipe(Offset(200f, 700f), Offset(200f, 300f))
                }
                seen.none { it.endsWith("%") } shouldBe true
                seen.any { "Drama" in it } shouldBe true
            }
        }

        test("all plays of a title are shown without the filters") {
            val actions = mutableListOf<StatsAction>()
            val model = page(StatsContent.History(at(StatsTab.HISTORY), history), onAction = { actions += it }).copy(play = play("a"))
            phone { StatsScreen(model, onBackClick = {}) }.use { it.click("All plays of this title") }
            actions shouldContain StatsAction.OpenTitle(MetadataId("a"), withAllPlays = true)
        }

        test("the time is chosen with a remote control") {
            val actions = mutableListOf<StatsAction>()
            val model = page(overviewAt(StatsRange.AllTime), onAction = { actions += it })
            ScreenFixture { StatsScreen(model, onBackClick = {}) }.use { screen ->
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "All time"
                // Dates would have to be typed.
                screen.names shouldNotContain "Other dates"
                screen.moveTo("Last 30 days", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                actions.last() shouldBe StatsAction.SetRange(StatsRange.Last(30))
                screen.focused shouldBe "Time: All time"
            }
        }

        test("the first touch shows a value, and the second one opens it") {
            val actions = mutableListOf<StatsAction>()
            val model = page(overviewAt(StatsRange.AllTime), onAction = { actions += it })
            phone { StatsScreen(model, onBackClick = {}) }.use { screen ->
                val chart = screen.boundsOf("Time watched. December 2025, 6 hours. Shows 6 hours")
                val december = Offset(chart.right - 30, chart.center.y)
                screen.names shouldNotContain "6 hr"
                actions.clear()
                screen.drag(december, distance = 0f, holdFor = 40.milliseconds)
                screen.advance(100.milliseconds)
                screen.names shouldContain "6 hr"
                actions.shouldBeEmpty()
                screen.drag(december, distance = 0f, holdFor = 40.milliseconds)
                screen.advance(100.milliseconds)
                actions shouldBe listOf(StatsAction.OpenRange(StatsRange.Month(2025, 12)))
            }
        }

        test("charts can be read as a table") {
            phone { StatsScreen(page(overviewAt(StatsRange.AllTime)), onBackClick = {}) }.use { screen ->
                screen.click("Time watched: Show as table")
                screen.names shouldContain "November 2025, All 3 hr, Shows 2 hr, Movies 1 hr"
                screen.click("Time watched: Show as chart")
                screen.names shouldContain "Time watched. December 2025, 6 hours. Shows 6 hours"
            }
        }

        test("only the own entries can be removed, after asking") {
            val actions = mutableListOf<StatsAction>()
            val model = page(StatsContent.History(at(StatsTab.HISTORY), history), onAction = { actions += it }).copy(play = play("a"))
            phone { StatsScreen(model, onBackClick = {}) }.use { screen ->
                screen.click("Remove from history")
                actions.none { it is StatsAction.RemovePlay } shouldBe true
                screen.click("Remove")
                actions shouldContain StatsAction.RemovePlay(play("a"))
            }
            phone { StatsScreen(model.copy(isServer = true), onBackClick = {}) }.use { screen ->
                screen.names shouldContain "All plays of this title"
                screen.names shouldNotContain "Remove from history"
            }
        }

        test("back leads through the statistics first, and then out of them") {
            val actions = mutableListOf<StatsAction>()
            var backClicks = 0
            val model = page(overviewAt(StatsRange.AllTime), onAction = { actions += it })
            phone {
                StatsScreen(
                    model.copy(canGoBack = true),
                    onBackClick = { backClicks++ },
                )
            }.use { it.click("Return to previous screen") }
            actions.last() shouldBe StatsAction.Back
            backClicks shouldBe 0
            phone { StatsScreen(model, onBackClick = { backClicks++ }) }.use { it.click("Return to previous screen") }
            backClicks shouldBe 1
        }

        test("nothing is compared or limited before there is a choice") {
            val short = StatsOptions(first = LocalDate(2025, 12, 15), years = listOf(2025), kinds = listOf(StatsKind.MOVIES))
            val model = page(overviewAt(StatsRange.AllTime)).copy(options = short, canCompare = false)
            val content = @Composable { StatsScreen(model, onBackClick = {}) }
            ScreenFixture(1194, 834, isTelevision = false, screens = mapOf("screen" to content)).use { screen ->
                listOf("Media: All media", "Device: All devices").forEach { screen.names shouldNotContain it }
                screen.names.none { it.startsWith("Compare") } shouldBe true
            }
        }
    })
