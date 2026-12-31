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
package anystream.acquisition.wanted

import anystream.acquisition.decision.FollowedGroups
import anystream.models.MetadataId
import anystream.models.SeasonGroupRow
import anystream.models.WantedVersionId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private val VERSION = WantedVersionId("version")
private val NOW = Instant.parse("2026-12-27T12:00:00Z")

/** @param week in how many weeks before [NOW] it aired. */
private fun episode(
    season: Int,
    number: Int,
    week: Int = 10,
    group: String? = null,
    importedAt: Instant? = if (group == null) null else NOW - (week * 7).days + 5.hours,
    points: Int = 100,
    isLookedFor: Boolean = true,
    hasFile: Boolean = group != null,
) = EpisodeOfGroup(
    id = MetadataId("s${season}e$number"),
    season = season,
    number = number,
    airsAt = NOW - (week * 7).days,
    hasFile = hasFile,
    group = group,
    importedAt = importedAt,
    points = points,
    isLookedFor = isLookedFor,
    lastSearchAt = NOW - 1.days,
)

private fun row(
    season: Int,
    group: String,
    since: Instant = NOW - 300.days,
    isChosen: Boolean = false,
    order: String = "",
) = SeasonGroupRow(VERSION, season, order, group, isChosen, episodeId = null, updatedAt = since)

private fun changes(
    vararg episodes: EpisodeOfGroup,
    stored: List<SeasonGroupRow> = emptyList(),
    order: String = "",
) = SeasonGroupRules.findChanges(VERSION, order, stored, episodes.toList(), NOW)

private fun List<SeasonGroupRow>.groups() = associate { it.season to it.releaseGroup }

class SeasonGroupsTest :
    FunSpec({
        test("the first episode decides, and nothing is learned without a group") {
            changes(episode(1, 1), episode(1, 2, hasFile = true)).shouldBeEmpty()
            changes(episode(1, 1, group = "FOX"), episode(1, 2)) shouldBe
                listOf(row(1, "FOX", since = NOW).copy(episodeId = MetadataId("s1e1")))
        }

        test("a stand-in changes nothing") {
            changes(
                episode(1, 1, 10, "FOX"),
                episode(1, 2, 9, "OWL"),
                episode(1, 3, 8, "FOX"),
                stored = listOf(row(1, "FOX")),
            ).shouldBeEmpty()
        }

        test("a new season has the group of the one before, whatever its first file is") {
            val stored = listOf(row(1, "OWL"), row(2, "FOX"))
            changes(episode(3, 1, 1, "OWL"), stored = stored) shouldBe listOf(row(3, "FOX"))
            FollowedGroups(stored).find(3)?.name shouldBe "FOX"
            FollowedGroups(stored).find(1)?.name shouldBe "OWL"
            FollowedGroups(stored).find(0).shouldBeNull()
        }

        test("in the middle of a show the most files decide, without a difference between capital letters") {
            val files = arrayOf(
                episode(1, 1, group = "FOX"),
                episode(2, 1, group = "OWL"),
                episode(2, 2, group = "Lynx"),
                episode(2, 3, group = "LYNX"),
                episode(3, 1),
            )
            val learned = changes(*files)
            learned.groups() shouldBe mapOf(1 to "FOX", 2 to "Lynx")
            FollowedGroups(learned).find(3)?.name shouldBe "Lynx"
        }

        test("specials stand alone") {
            changes(episode(0, 1, group = "OWL"), episode(1, 1, group = "FOX")).groups() shouldBe mapOf(0 to "OWL", 1 to "FOX")
        }

        context("a group that has stopped") {
            val fox = listOf(row(1, "FOX"))

            test("is followed by the best other one, and the files from before stay") {
                val since = changes(
                    episode(1, 1, 10, "FOX"),
                    episode(1, 2, 9, "OWL", points = 90),
                    episode(1, 3, 8, "LYNX", points = 95),
                    episode(1, 4, 7, "LYNX", points = 95),
                    stored = fox,
                )
                since.groups() shouldBe mapOf(1 to "LYNX")
                since.single().updatedAt shouldBe NOW
            }

            test("is only known two weeks after two episodes") {
                changes(episode(1, 1, 5, "FOX"), episode(1, 2, 2, "OWL"), episode(1, 3, 1, "OWL"), stored = fox).shouldBeEmpty()
                changes(episode(1, 1, 5, "FOX"), episode(1, 2, 3, "OWL"), episode(1, 3, 2, "OWL"), stored = fox).groups() shouldBe
                    mapOf(1 to "OWL")
            }

            test("goes on when it's back, or nobody else is there") {
                changes(
                    episode(1, 1, 5, "OWL"),
                    episode(1, 2, 4, "OWL"),
                    episode(1, 3, 1, "FOX"),
                    stored = fox,
                ).shouldBeEmpty()
                changes(episode(1, 1, 5), episode(1, 2, 4), stored = fox).shouldBeEmpty()
            }

            test("isn't judged by episodes that nobody looks for or that are from before") {
                changes(
                    episode(1, 1, 5, "OWL", isLookedFor = false),
                    episode(1, 2, 4, "OWL", isLookedFor = false),
                    stored = fox,
                ).shouldBeEmpty()
                val early = row(1, "FOX", since = NOW - 1.days)
                changes(episode(1, 1, 5, "OWL"), episode(1, 2, 4, "OWL"), stored = listOf(early)).shouldBeEmpty()
            }

            test("stays when a person has chosen it") {
                changes(episode(1, 1, 5, "OWL"), episode(1, 2, 4, "OWL"), stored = listOf(row(1, "FOX", isChosen = true))).shouldBeEmpty()
            }
        }

        test("an old season waits for the group of the one before only until two of its episodes come from others") {
            // Everything that will ever appear is there already, so nobody has to wait for two weeks.
            fun standIn(number: Int) = episode(2, number, 50, "OWL", importedAt = NOW - 1.hours)
            val before = row(1, "FOX")
            changes(standIn(1), episode(2, 2, 50), stored = listOf(before)).groups() shouldBe mapOf(2 to "FOX")
            val inherited = row(2, "FOX")
            changes(standIn(1), episode(2, 2, 50, isLookedFor = false), stored = listOf(before, inherited)).shouldBeEmpty()
            changes(standIn(1), standIn(2), stored = listOf(before, inherited)).groups() shouldBe mapOf(2 to "OWL")
            // One episode of the group is enough to stay with it.
            changes(standIn(1), standIn(2), episode(2, 3, 50, "FOX", importedAt = NOW), stored = listOf(before, inherited)).shouldBeEmpty()
        }

        test("the next download decides when a person wants that") {
            val open = row(1, "", since = NOW - 3.days)
            changes(episode(1, 1, 5, "FOX"), stored = listOf(open)).shouldBeEmpty()
            FollowedGroups(listOf(open)).find(1).shouldBeNull()
            changes(
                episode(1, 1, 5, "FOX"),
                episode(1, 2, 0, "OWL", importedAt = NOW - 1.hours),
                stored = listOf(open),
            ).groups() shouldBe mapOf(1 to "OWL")
        }

        test("another order of the episodes has its own groups") {
            changes(episode(1, 1, group = "OWL"), stored = listOf(row(1, "FOX", isChosen = true)), order = "dvd") shouldBe
                listOf(row(1, "OWL", since = NOW, order = "dvd").copy(episodeId = MetadataId("s1e1")))
        }
    })
