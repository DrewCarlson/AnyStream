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

import anystream.acquisition.decision.ReleaseCandidate
import anystream.acquisition.decision.ReleaseDecision
import anystream.acquisition.decision.episodeId
import anystream.acquisition.decision.episodeRelease
import anystream.acquisition.decision.seasonPack
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

private fun ids(vararg numbers: Int): Set<MetadataId> = numbers.map(::episodeId).toSet()

/** @param tier the lowest is the best. */
private fun ReleaseCandidate.found(
    key: String,
    items: Set<MetadataId>,
    tier: Int = 0,
    skipped: Set<MetadataId> = emptySet(),
) = SearchedRelease(
    key = key,
    locations = emptyList(),
    name = name,
    refusals = emptyList(),
    decision = ReleaseDecision(this, refusals = emptyList(), tier = tier, points = 0, items = items, skippedItems = skipped),
    broughtItems = items - skipped,
)

private fun single(
    key: String,
    vararg numbers: Int,
    tier: Int = 0,
) = episodeRelease(*numbers).found(key, ids(*numbers), tier)

private fun pack(
    key: String,
    numbers: IntRange,
    tier: Int = 0,
    skipped: Set<MetadataId> = emptySet(),
    protocol: DownloadProtocol = DownloadProtocol.TORRENT,
) = seasonPack(numbers).copy(protocol = protocol).found(key, numbers.map(::episodeId).toSet(), tier, skipped)

private fun split(
    needed: Set<MetadataId>,
    vararg releases: SearchedRelease,
): List<Pair<Set<MetadataId>, List<String>>> =
    ReleaseGroups.split(releases.toList(), needed).map { group -> group.items to group.releases.map { it.key } }

class ReleaseGroupsTest :
    FunSpec({
        test("each episode gets its best release, and the others are for later") {
            split(ids(1, 2, 3), single("a1", 1), single("a2", 2), single("b1", 1)) shouldBe
                listOf(ids(1) to listOf("a1", "b1"), ids(2) to listOf("a2"))
            split(ids(3), single("a1", 1)).shouldBeEmpty()
        }

        test("a pack goes before single episodes, and nothing comes twice") {
            split(ids(1, 2, 3, 4), single("a1", 1), pack("pack", 1..4), single("a2", 2)) shouldBe listOf(ids(1, 2, 3, 4) to listOf("pack"))
        }

        test("single episodes that are better go before a pack when they are at least half of it") {
            val singles = arrayOf(single("a1", 1), single("a2", 2))
            split(ids(1, 2, 3, 4), *singles, pack("pack", 1..4, tier = 1)) shouldBe
                listOf(ids(1) to listOf("a1"), ids(2) to listOf("a2"))
            split(ids(1, 2, 3, 4), singles[0], pack("pack", 1..4, tier = 1)) shouldBe listOf(ids(1, 2, 3, 4) to listOf("pack"))
        }

        test("a pack has to bring half of its episodes, and two thirds from Usenet") {
            split(ids(1, 2), pack("pack", 1..4)) shouldBe listOf(ids(1, 2) to listOf("pack"))
            split(ids(1), pack("pack", 1..4)).shouldBeEmpty()
            split(ids(1, 2), pack("pack", 1..4, skipped = ids(1))).shouldBeEmpty()
            split(ids(1, 2, 3), pack("pack", 1..6, protocol = DownloadProtocol.USENET)).shouldBeEmpty()
            split(ids(1, 2, 3, 4), pack("pack", 1..6, protocol = DownloadProtocol.USENET)) shouldBe
                listOf(ids(1, 2, 3, 4) to listOf("pack"))
        }

        test("a pack that somebody has to be asked about doesn't hold up single episodes") {
            val unsure = pack("pack", 1..3).withRefusals(listOf(Refusal(RefusalReason.UNKNOWN_FOR_POLICY)))
            split(ids(1, 2, 3), unsure) shouldBe listOf(ids(1, 2, 3) to listOf("pack"))
            split(ids(1, 2, 3), unsure, single("a1", 1)) shouldBe listOf(ids(1) to listOf("a1", "pack"))
        }

        test("nor single episodes that only wait") {
            val refusals = { reason: RefusalReason -> listOf(Refusal(reason)) }
            val unsure = pack("pack", 1..3).withRefusals(refusals(RefusalReason.UNKNOWN_FOR_POLICY))
            val waiting = single("a1", 1).withRefusals(refusals(RefusalReason.WAITING_FOR_BETTER))
            split(ids(1, 2, 3), unsure, waiting) shouldBe listOf(ids(1) to listOf("a1", "pack"))
        }

        test("nor a smaller pack or single episodes when it's one that brings more") {
            val refusals = { reason: RefusalReason -> listOf(Refusal(reason)) }
            val thanked = pack("both", 1..4).withRefusals(refusals(RefusalReason.THANKS_NEEDED))
            val waiting = pack("pack", 1..2).withRefusals(refusals(RefusalReason.WAITING_FOR_BETTER))
            split(ids(1, 2, 3, 4), thanked, waiting) shouldBe listOf(ids(1, 2) to listOf("pack", "both"))
            val double = single("double", 1, 2).withRefusals(refusals(RefusalReason.THANKS_NEEDED))
            split(ids(1, 2), double, single("a1", 1), single("a2", 2)) shouldBe listOf(ids(1) to listOf("a1"), ids(2) to listOf("a2"))
        }

        test("a file with two episodes counts for both") {
            split(ids(1, 2, 3), single("double", 1, 2), single("a1", 1), single("a3", 3)) shouldBe
                listOf(ids(1, 2) to listOf("double"), ids(3) to listOf("a3"))
            split(ids(1, 2), single("a1", 1), single("double", 1, 2), single("a2", 2)) shouldBe
                listOf(ids(1) to listOf("a1"), ids(2) to listOf("a2"))
        }
    })
