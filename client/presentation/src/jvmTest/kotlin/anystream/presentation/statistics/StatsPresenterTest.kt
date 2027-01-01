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
package anystream.presentation.statistics

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsDay
import anystream.models.api.StatsKind
import anystream.models.api.StatsLibraries
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsNeverWatched
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlays
import anystream.models.api.StatsReview
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTitles
import anystream.models.api.StatsUnwatchedTitle
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.TestTimeSource

private const val OWN = "/api/statistics"
private const val SERVER = "/api/admin/statistics"

private val today = Clock.System
    .now()
    .toLocalDateTime(TimeZoneContext.System.currentTimeZone())
    .date
private val lastYear = today.year - 1
private val first = LocalDate(today.year - 3, 2, 10)
private val someone = UserPublic(UserId("other"), "other", "Other")

private fun row(
    id: String,
    kind: StatsKind = StatsKind.MOVIES,
) = StatsTitleRow(MetadataId(id), kind, "Title $id", amount = StatsAmount(2.hours, 1, 1))

private fun play(id: String) =
    StatsPlay(
        id = id,
        kind = StatsKind.MOVIES,
        title = "Title $id",
        titleId = MetadataId(id),
        startedAt = Instant.parse("2025-03-01T12:00:00Z"),
        endedAt = Instant.parse("2025-03-01T14:00:00Z"),
        played = 2.hours,
    )

/** Has a history of more than two years, with everything on it. */
private fun statisticsServer(options: StatsOptions = StatsOptions(first = first, years = (today.year downTo first.year).toList())) =
    FakeServer().apply {
        listOf(OWN, SERVER).forEach { root ->
            bodies["$root/options"] = { json.encodeToString(options.copy(users = if (root == SERVER) listOf(someone) else emptyList())) }
            bodies["$root/overview"] = { json.encodeToString(StatsOverview(first, today, StatsAmount(5.hours, 3, 2))) }
            bodies["$root/titles"] = { json.encodeToString(StatsTitles(listOf(row("a")), count = 1)) }
            bodies["$root/titles/a"] = { json.encodeToString(StatsTitle(row("a"))) }
            bodies["$root/plays"] = { json.encodeToString(StatsPlays(listOf(play("a")), total = StatsAmount(2.hours, 1, 1))) }
        }
        bodies["$SERVER/people"] = { json.encodeToString(StatsPeople()) }
        bodies["$OWN/review"] = { json.encodeToString(StatsReview(lastYear, LocalDate(lastYear, 12, 31))) }
    }

private fun FakeServer.requestsOf(path: String) = requests.filter { it.url.encodedPath == path }.map { it.url.parameters }

class StatsPresenterTest :
    FunSpec({
        test("everything is shown first, and only the own history is asked for") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            // Somebody else can't be asked for with an address either.
            val initial = StatsPlace(StatsTab.PEOPLE, StatsFilter(userId = someone.id))
            present({ presenter.model(StatsProps(initial = initial, zoneId = "Europe/Berlin")) }) { models ->
                val model = models.awaitModel<StatsPageModel> { it.content != null }
                model.tabs shouldBe listOf(StatsTab.OVERVIEW, StatsTab.TITLES, StatsTab.HISTORY)
                (model.content as StatsContent.Overview).overview.total.plays shouldBe 3
                model.place shouldBe StatsPlace()
                model.canGoBack shouldBe false
                model.hasLongHistory shouldBe true
            }
            server.requestsOf("$OWN/overview").first().run {
                get("zone") shouldBe "Europe/Berlin"
                listOf("from", "to", "user").mapNotNull { get(it) }.shouldBeEmpty()
            }
            server.requests.none { it.url.encodedPath.startsWith("/api/admin") } shouldBe true
        }

        test("charts lead to parts of the history, and back leads out again") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            val places = mutableListOf<Pair<StatsPlace, Boolean>>()
            val props = StatsProps(onPlaceChanged = { place, replaces -> places += place to replaces })
            present({ presenter.model(props) }) { models ->
                models.awaitModel<StatsPageModel> { it.content != null }.onAction(StatsAction.OpenRange(StatsRange.Year(lastYear)))
                val year = models.awaitModel<StatsPageModel> {
                    it.content
                        ?.place
                        ?.filter
                        ?.range == StatsRange.Year(lastYear)
                }
                listOf(year.canGoBack, year.canStepBack, year.canStepForward, year.canCompare) shouldBe listOf(true, true, true, true)
                // Controls change the place without a step back.
                year.onAction(StatsAction.Step(1))
                val current = models.awaitModel<StatsPageModel> { it.filter.range == StatsRange.Year(today.year) }
                current.canStepForward shouldBe false
                current.onAction(StatsAction.OpenHistory(current.filter.copy(genre = "Drama")))
                val history = models.awaitModel<StatsPageModel> { it.content is StatsContent.History }
                history.chips shouldBe listOf(StatsChip(StatsChipKind.GENRE, "Drama"))
                history.onAction(StatsAction.Back)
                models.awaitModel<StatsPageModel> { it.tab == StatsTab.OVERVIEW }.filter.range shouldBe StatsRange.Year(today.year)
                history.onAction(StatsAction.Back)
                val start = models.awaitModel<StatsPageModel> { it.filter.range == StatsRange.AllTime }
                start.canGoBack shouldBe false
                start.canCompare shouldBe false
            }
            places.map { (place, replaces) -> Triple(place.tab, place.filter.range, replaces) } shouldBe listOf(
                Triple(StatsTab.OVERVIEW, StatsRange.Year(lastYear), false),
                Triple(StatsTab.OVERVIEW, StatsRange.Year(today.year), true),
                Triple(StatsTab.HISTORY, StatsRange.Year(today.year), false),
                Triple(StatsTab.OVERVIEW, StatsRange.Year(today.year), true),
                Triple(StatsTab.OVERVIEW, StatsRange.AllTime, true),
            )
            server.requestsOf("$OWN/plays").first().run {
                listOf(get("from"), get("to"), get("genre")) shouldBe listOf("${today.year}-01-01", "${today.year}-12-31", "Drama")
            }
        }

        test("a day is opened with its timeline, and what was loaded is shown again at once") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps(initial = StatsPlace(StatsTab.HISTORY))) }) { models ->
                val history = models.awaitModel<StatsPageModel> { it.content is StatsContent.History }
                val day = StatsRange.Day(today.minus(3, DateTimeUnit.DAY))
                history.onAction(StatsAction.OpenRange(day))
                models.awaitModel<StatsPageModel> { it.content is StatsContent.Overview }.filter.range shouldBe day
                server.bodies.clear()
                history.onAction(StatsAction.Back)
                models.awaitModel<StatsPageModel> { it.content is StatsContent.History && !it.isLoading }.hasFailed shouldBe false
            }
        }

        test("the page of a title has all of its plays, whatever its genre is") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            val opened = mutableListOf<String>()
            val props = StatsProps(
                initial = StatsPlace(filter = StatsFilter(genre = "Drama", device = "TV", measure = StatsMeasure.TITLES)),
                onOpenTitle = { opened += "title ${it.value}" },
                onOpenAlbum = { opened += "album ${it.value}" },
            )
            present({ presenter.model(props) }) { models ->
                models.awaitModel<StatsPageModel> { it.content != null }.onAction(StatsAction.OpenTitle(MetadataId("a")))
                val title = models.awaitModel<StatsPageModel> { it.content is StatsContent.Title }
                title.measures shouldBe listOf(StatsMeasure.TIME, StatsMeasure.PLAYS)
                title.onAction(StatsAction.LeaveToTitle(MetadataId("a")))
                server.bodies["$OWN/titles/a"] = { json.encodeToString(StatsTitle(row("a", StatsKind.MUSIC))) }
                title.onAction(StatsAction.Retry)
                models
                    .awaitModel<StatsPageModel> { (it.content as? StatsContent.Title)?.title?.title?.kind == StatsKind.MUSIC }
                    .onAction(StatsAction.LeaveToTitle(MetadataId("a")))
            }
            opened shouldBe listOf("title a", "album a")
            listOf("$OWN/titles/a", "$OWN/plays").forEach { path ->
                server.requestsOf(path).first().run {
                    listOf(get("genre"), get("device"), get("measure")) shouldBe listOf(null, "TV", "PLAYS")
                }
            }
            server.requestsOf("$OWN/plays").first()["title"] shouldBe "a"
        }

        test("the page of a title only names the filters that count there, and can show all plays") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            val filter = StatsFilter(StatsRange.Year(lastYear), device = "TV", genre = "Drama", method = StatsMethod.DIRECT)
            present({ presenter.model(StatsProps(initial = StatsPlace(filter = filter))) }) { models ->
                models.awaitModel<StatsPageModel> { it.content != null }.onAction(StatsAction.OpenTitle(MetadataId("a")))
                val title = models.awaitModel<StatsPageModel> { it.content is StatsContent.Title }
                title.chips.map { it.kind } shouldBe listOf(StatsChipKind.METHOD)
                title.canCompare shouldBe false
                title.titleReset shouldBe (StatsText.RESET_FILTERS to StatsAction.ResetFilters)
                title.onAction(StatsAction.OpenTitle(MetadataId("a"), withAllPlays = true))
                val all = models.awaitModel<StatsPageModel> { it.place.filter == StatsFilter() }
                all.place.titleId shouldBe MetadataId("a")
                all.chips.shouldBeEmpty()
            }
        }

        test("without other filters all time is enough to see the plays of a title") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            val initial = StatsPlace(titleId = MetadataId("a"), filter = StatsFilter(StatsRange.Year(lastYear), genre = "Drama"))
            present({ presenter.model(StatsProps(initial = initial)) }) { models ->
                models.awaitModel<StatsPageModel> { it.content != null }.titleReset shouldBe
                    (StatsText.SHOW_ALL_TIME to StatsAction.SetRange(StatsRange.AllTime))
            }
        }

        test("going up to a longer time leaves the parts of it behind") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps()) }) { models ->
                val start = models.awaitModel<StatsPageModel> { it.content != null }
                val ranges = listOf(
                    StatsRange.Year(lastYear),
                    StatsRange.Month(lastYear, 3),
                    StatsRange.Day(LocalDate(lastYear, 3, 5)),
                )
                ranges.forEach { range ->
                    start.onAction(StatsAction.OpenRange(range))
                    models.awaitModel<StatsPageModel> { it.filter.range == range }
                }
                start.onAction(StatsAction.SetRange(ranges.first()))
                models.awaitModel<StatsPageModel> { it.filter.range == ranges.first() }
                start.onAction(StatsAction.Back)
                models.awaitModel<StatsPageModel> { it.filter.range !in ranges.take(1) }.run {
                    filter.range shouldBe StatsRange.AllTime
                    canGoBack shouldBe false
                }
            }
        }

        test("everyone leads back to the list of people, with what was chosen since") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps(isServer = true, initial = StatsPlace(StatsTab.PEOPLE))) }) { models ->
                models.awaitModel<StatsPageModel> { it.content != null }.onAction(StatsAction.OpenUser(someone))
                val person = models.awaitModel<StatsPageModel> { it.content is StatsContent.Overview }
                person.onAction(StatsAction.SetRange(StatsRange.Year(lastYear)))
                models.awaitModel<StatsPageModel> { it.filter.range == StatsRange.Year(lastYear) }
                person.onAction(StatsAction.OpenUser(null))
                val people = models.awaitModel<StatsPageModel> { it.filter.userId == null }
                people.place shouldBe StatsPlace(StatsTab.PEOPLE, StatsFilter(StatsRange.Year(lastYear)))
                people.canGoBack shouldBe false
            }
        }

        test("what wasn't recorded before isn't compared") {
            val limited = StatsPlace(filter = StatsFilter(StatsRange.Year(lastYear), device = "TV", compares = true))

            suspend fun canCompare(
                detailsSince: LocalDate?,
                place: StatsPlace,
            ): Boolean {
                val server = statisticsServer(StatsOptions(first, listOf(lastYear), detailsSince = detailsSince))
                val presenter = StatsPresenter(server.client())
                var result = false
                present({ presenter.model(StatsProps(initial = place)) }) { models ->
                    result = models.awaitModel<StatsPageModel> { it.content != null }.canCompare
                }
                server.requestsOf("$OWN/overview").first()["compare"] shouldBe if (result) "true" else null
                return result
            }
            canCompare(LocalDate(lastYear - 1, 6, 1), limited) shouldBe false
            canCompare(null, limited) shouldBe false
            canCompare(LocalDate(lastYear - 1, 1, 1), limited) shouldBe true
            canCompare(null, limited.copy(filter = limited.filter.copy(device = null))) shouldBe true
        }

        test("the server shows a person with the same filters") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            val year = StatsFilter(StatsRange.Year(lastYear))
            present({ presenter.model(StatsProps(isServer = true, initial = StatsPlace(StatsTab.PEOPLE, year))) }) { models ->
                val people = models.awaitModel<StatsPageModel> { it.content is StatsContent.People }
                people.tabs shouldBe StatsTab.entries
                people.reviewYear.shouldBeNull()
                people.onAction(StatsAction.OpenUser(someone))
                val person = models.awaitModel<StatsPageModel> { it.content is StatsContent.Overview }
                person.person shouldBe someone
                person.place shouldBe StatsPlace(filter = year.copy(userId = someone.id))
                person.tabs shouldBe listOf(StatsTab.OVERVIEW, StatsTab.TITLES, StatsTab.PLAYBACK, StatsTab.HISTORY)
                person.onAction(StatsAction.Back)
                models.awaitModel<StatsPageModel> { it.person == null }.tab shouldBe StatsTab.PEOPLE
            }
            server.requestsOf("$SERVER/overview").first()["user"] shouldBe "other"
        }

        test("an older server is told apart from a failure") {
            val server = statisticsServer()
            server.missing += "$OWN/options"
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps()) }) { models ->
                val outdated = models.awaitModel<StatsPageModel> { it.hasFailed }
                outdated.isServerOutdated shouldBe true
                server.missing.clear()
                server.statuses["$OWN/overview"] = HttpStatusCode.InternalServerError
                outdated.onAction(StatsAction.Retry)
                models.awaitModel<StatsPageModel> { it.hasFailed && !it.isServerOutdated }
                server.statuses.clear()
                outdated.onAction(StatsAction.Retry)
                models.awaitModel<StatsPageModel> { it.content != null && !it.hasFailed }
            }
        }

        test("without any history nothing else is loaded") {
            val server = statisticsServer(StatsOptions())
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps()) }) { models ->
                val model = models.awaitModel<StatsPageModel> { it.isEmpty && !it.isLoading }
                model.content.shouldBeNull()
                model.reviewYear.shouldBeNull()
            }
            server.requests.map { it.url.encodedPath }.filter { OWN in it } shouldBe listOf("$OWN/options")
        }

        test("an entry is removed, and stays when that fails") {
            val server = statisticsServer()
            val page = StatsPlays(
                plays = listOf(play("a"), play("b")),
                days = listOf(StatsDay(LocalDate(2025, 3, 1), StatsAmount(4.hours, 2, 2))),
                total = StatsAmount(4.hours, 2, 2),
            )
            server.bodies["$OWN/plays"] = { json.encodeToString(page) }
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps(initial = StatsPlace(StatsTab.HISTORY))) }) { models ->
                val history = models.awaitModel<StatsPageModel> { it.content != null }
                history.onAction(StatsAction.OpenPlay(play("a")))
                models.awaitModel<StatsPageModel> { it.play != null }.onAction(StatsAction.RemovePlay(play("a")))
                val failed = models.awaitModel<StatsPageModel> { it.message != null }
                failed.play.shouldBeNull()
                (failed.content as StatsContent.History).history.plays.size shouldBe 2
                failed.onAction(StatsAction.MessageShown)
                server.bodies["$OWN/plays/a"] = { "" }
                failed.onAction(StatsAction.RemovePlay(play("a")))
                val removed = models.awaitModel<StatsPageModel> { (it.content as StatsContent.History).history.plays.size == 1 }
                removed.message.shouldBeNull()
                (removed.content as StatsContent.History).history.total.run { time to plays } shouldBe (2.hours to 1)
            }
        }

        test("lists go on where they ended") {
            val server = statisticsServer()

            fun libraries(
                id: String,
                cursor: String?,
            ) = json.encodeToString(
                StatsLibraries(
                    neverWatched = StatsNeverWatched(
                        count = 2,
                        sizeBytes = 5,
                        titles = listOf(StatsUnwatchedTitle(row(id), 5, Instant.parse("2025-03-01T12:00:00Z"))),
                        nextCursor = cursor,
                    ),
                ),
            )
            server.bodies["$SERVER/libraries"] = { libraries("a", "next") }
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps(isServer = true, initial = StatsPlace(StatsTab.LIBRARY))) }) { models ->
                val library = models.awaitModel<StatsPageModel> { it.content is StatsContent.Library }
                server.bodies.remove("$SERVER/libraries")
                library.onAction(StatsAction.LoadMore)
                models.awaitModel<StatsPageModel> { (it.content as StatsContent.Library).paging.hasFailed }
                server.bodies["$SERVER/libraries"] = { libraries("b", null) }
                library.onAction(StatsAction.LoadMore)
                val all = models.awaitModel<StatsPageModel> { (it.content as StatsContent.Library).neverWatched.size == 2 }
                (all.content as StatsContent.Library).paging shouldBe StatsPaging()
            }
            server.requestsOf("$SERVER/libraries").map { it["cursor"] } shouldBe listOf(null, "next", "next")
        }

        test("a long history has quarters on narrow screens, a year keeps its months") {
            val server = statisticsServer(StatsOptions(first = LocalDate(today.year - 6, 1, 1), years = listOf(today.year)))
            val presenter = StatsPresenter(server.client())
            present({ presenter.model(StatsProps()) }) { models ->
                val model = models.awaitModel<StatsPageModel> { it.content != null }
                server.requests.clear()
                model.onAction(StatsAction.SetNarrow(true))
                // What is shown in the end is the same, which doesn't count as another model.
                withTimeout(1.minutes) { while (server.requestsOf("$OWN/overview").isEmpty()) delay(1.milliseconds) }
                models.awaitModel<StatsPageModel> { !it.isLoading }
                model.onAction(StatsAction.SetRange(StatsRange.Year(lastYear)))
                models.awaitModel<StatsPageModel> {
                    it.content
                        ?.place
                        ?.filter
                        ?.range == StatsRange.Year(lastYear)
                }
            }
            server.requestsOf("$OWN/overview").map { it["unit"] } shouldBe listOf("QUARTER", null)
        }

        test("the review of a year leads back to the statistics") {
            val server = statisticsServer()
            val presenter = StatsPresenter(server.client())
            val lastLoaded = LastLoaded()
            present({ presenter.model(StatsProps(lastLoaded = lastLoaded)) }) { models ->
                models.awaitModel<StatsPageModel> { it.content != null }.onAction(StatsAction.OpenReview(lastYear))
                models.awaitModel<StatsPageModel> { it.content is StatsContent.Review }.canGoBack shouldBe true
            }
            // Returning from a title shows the same place at once.
            present({ presenter.model(StatsProps(lastLoaded = lastLoaded)) }) { models ->
                val review = models.awaitModel<StatsPageModel>()
                review.place.reviewYear shouldBe lastYear
                review.onAction(StatsAction.OpenRange(StatsRange.Month(lastYear, 3)))
                models.awaitModel<StatsPageModel> { it.content is StatsContent.Overview }.filter.range shouldBe
                    StatsRange.Month(lastYear, 3)
            }
        }

        test("options are loaded again after a while, also when they were used meanwhile") {
            val time = TestTimeSource()
            val options = KeptStatsOptions(time)
            var loads = 0

            suspend fun get() = options.get { StatsOptions(years = listOf(++loads)) }.years.single()
            get() shouldBe 1
            time += 3.minutes
            get() shouldBe 1
            time += 3.minutes
            get() shouldBe 2
            options.expire()
            options.value?.years shouldBe listOf(2)
            get() shouldBe 3
        }
    })
