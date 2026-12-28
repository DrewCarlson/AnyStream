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
package anystream.acquisition.search

import anystream.acquisition.importing.ImportEpisode
import anystream.acquisition.importing.ImportTitle
import anystream.models.AvailabilityBasis
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ReleaseNumbering
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private val NOW = Instant.parse("2026-12-27T12:00:00Z")

private class Episode(
    val season: Int,
    val number: Int,
    val airsAt: Instant?,
) {
    val id = MetadataId("s${season}e$number")
}

private fun season(
    season: Int,
    count: Int,
    airsAt: (Int) -> Instant? = { NOW - 300.days + it.days },
) = (1..count).map { Episode(season, it, airsAt(it)) }

private fun plan(
    episodes: List<Episode>,
    due: Set<String> = episodes.map { it.id.value }.toSet(),
    numbering: ReleaseNumbering? = null,
    singleSeasons: Set<Int> = emptySet(),
    change: (WantedItemRow) -> WantedItemRow = { it },
): List<Set<String>> {
    val rows = episodes.map {
        WantedItemRow(
            versionId = WantedVersionId("version"),
            metadataId = it.id,
            availableAt = it.airsAt,
            availabilityBasis = AvailabilityBasis.AIR_DATE,
            fileState = WantedFileState.NONE,
            keepsFile = false,
            isMonitored = true,
        )
    }
    val title = ImportTitle(
        id = MetadataId("show"),
        kind = MediaKind.TV,
        title = "Show",
        episodes = episodes.map { episode ->
            ImportEpisode(episode.id, episode.season, episode.number, airDate = episode.airsAt?.toLocalDateTime(TimeZone.UTC)?.date)
        },
    )
    val dueIds = due.map(::MetadataId).toSet()
    return SearchGroups.plan(rows.map(change), dueIds, title, numbering, singleSeasons, NOW).map { ids -> ids.map { it.value }.toSet() }
}

private fun names(
    season: Int,
    numbers: IntRange,
) = numbers.map { "s${season}e$it" }.toSet()

class SearchGroupsTest :
    FunSpec({
        test("a season that is over is searched at once when enough of it is missing") {
            plan(season(1, 10)) shouldBe listOf(names(1, 1..10))
            plan(season(1, 10), names(1, 1..4)) shouldBe listOf(names(1, 1..4))
            plan(season(1, 10), names(1, 1..3)) shouldHaveSize 3
            plan(season(1, 4), names(1, 1..2)) shouldBe listOf(names(1, 1..2))
            plan(season(1, 10), emptySet()).shouldBeEmpty()
        }

        test("a season that still airs, or whose packs were bad, is searched by episode") {
            // Only the last one is still to come.
            plan(season(1, 5) { NOW + (it - 4).days - 1.hours }, names(1, 1..4)) shouldBe
                listOf("s1e4", "s1e3", "s1e2", "s1e1").map { setOf(it) }
            plan(season(1, 5), singleSeasons = setOf(1)) shouldHaveSize 5
            plan(season(0, 5)) shouldHaveSize 5
        }

        test("after a season was searched without success, it's the turn of its episodes") {
            plan(season(1, 5)) { it.copy(lastResult = WantedSearchResult(isSeason = true)) } shouldHaveSize 5
        }

        test("new episodes come first, then seasons, then old episodes") {
            val new = season(3, 2) { if (it == 1) NOW - 1.days else NOW + 6.days }
            val episodes = season(1, 6) + season(2, 8) + new
            plan(episodes, names(1, 1..1) + names(2, 1..8) + "s3e1") shouldBe listOf(setOf("s3e1"), names(2, 1..8), setOf("s1e1"))
        }

        test("a show gets ten searches for single episodes in a day, but a person all") {
            val airing = season(1, 30) { NOW - 59.days + (it * 2).days }
            plan(airing) shouldHaveSize 10
            val some = names(1, 1..4).map(::MetadataId).toSet()
            // Two times are two searches, however many episodes they were for.
            plan(airing) { row ->
                val hours = if (row.metadataId.value == "s1e1") 2 else 3
                if (row.metadataId in some) row.copy(lastSearchAt = NOW - hours.hours) else row
            } shouldHaveSize 8
            plan(airing) { it.copy(searchRequestedAt = NOW) } shouldHaveSize 30
        }

        test("a daily show is searched by day until its year is over") {
            val daily = season(2026, 120) { NOW - 200.days + it.days }
            plan(daily, names(2026, 1..5)) shouldHaveSize 5
            val last = season(2025, 120) { NOW - 700.days + it.days }
            plan(last) shouldBe listOf(names(2025, 1..120))
            plan(season(1, 5) { NOW - 10.days + it.days }, numbering = ReleaseNumbering.DAILY) shouldHaveSize 5
        }
    })
