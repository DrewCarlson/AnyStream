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
package anystream.library.workers

import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrderEpisode
import anystream.metadata.core.api.ProviderOrders
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.api.EpisodeOrderKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

private val TITLES = listOf(
    "Romance Dawn",
    "The Great Swordsman",
    "Morgan versus Luffy",
    "Luffys Past",
    "Fear",
    "Desperate Situation",
    "The Clown Captain",
    "Showdown",
    "Honorable Liar",
    "Weakest Crew",
    "Against Kuro",
    "The Hunter",
)

private fun remoteId(number: Int) = RemoteId.parseOrThrow("wire:tv:1-1-$number")

/** An order whose seasons have the [seasons] of the default numbers, null for episodes that only this order has. */
private fun order(
    id: String,
    kind: EpisodeOrderKind,
    vararg seasons: List<Int?>,
    isContinuous: Boolean = false,
): ProviderOrder {
    var count = 0
    val episodes = seasons.flatMapIndexed { index, numbers ->
        numbers.mapIndexed { position, number ->
            count++
            val episode = if (isContinuous) count else position + 1
            ProviderOrderEpisode(index + 1, episode, number?.let(::remoteId), "Extra".takeIf { number == null })
        }
    }
    return ProviderOrder(id, id, kind, "tvdb", seasons.size, episodes.size, episodes)
}

/** A show whose default order has a single season with all episodes. */
class OrderFinderTest :
    FunSpec({
        val now = Instant.fromEpochMilliseconds(0)
        val episodes = TITLES.mapIndexed { index, title ->
            Metadata(
                id = MetadataId("${index + 1}"),
                remoteId = remoteId(index + 1).canonical,
                title = title,
                parentIndex = 1,
                index = index + 1,
                mediaKind = MediaKind.TV,
                mediaType = MediaType.TV_EPISODE,
                createdAt = now,
                updatedAt = now,
            )
        }
        val default = order("default", EpisodeOrderKind.DEFAULT, (1..12).toList())
        val halves = order("halves", EpisodeOrderKind.AIRED, (1..6).toList(), (7..12).toList())
        val reversed = order("reversed", EpisodeOrderKind.DVD, (1..6).toList(), (7..12).reversed().toList())

        fun file(
            season: Int?,
            number: Int,
            title: String? = null,
        ) = NamedEpisode(
            path = "/tv/Show/S${season}E$number $title.mkv",
            folder = "/tv/Show",
            episode = if (season == null) EpisodeFile(absoluteNumber = number) else EpisodeFile(season, number),
            title = title,
        )

        fun find(
            files: List<NamedEpisode>,
            vararg others: ProviderOrder,
            current: String? = null,
            otherTitles: Map<RemoteId, String> = emptyMap(),
        ): String? =
            OrderFinder(files, listOf("Show")).findBetter(ProviderOrders(default, others.toList(), otherTitles), current, episodes)?.id

        val firstSeason = (1..6).map { file(1, it) }

        test("only files that don't fit are a reason to ask for the orders") {
            fun hasMisfits(files: List<NamedEpisode>) = OrderFinder(files, listOf("Show")).hasMisfits(episodes)
            hasMisfits(firstSeason) shouldBe false
            hasMisfits((1..6).map { file(1, it, TITLES[it - 1]) }) shouldBe false
            // Two of them can be mistakes, and a new season isn't known everywhere.
            hasMisfits(firstSeason + listOf(file(2, 1), file(2, 2))) shouldBe false
            // Copies count once, and specials not at all.
            hasMisfits(firstSeason + listOf(file(2, 1), file(2, 1, "a"), file(2, 1, "b"), file(0, 1), file(0, 2))) shouldBe false
            hasMisfits(firstSeason + (1..3).map { file(2, it) }) shouldBe true
            hasMisfits((1..6).map { file(1, it, TITLES[12 - it]) }) shouldBe true
        }

        test("the only order with all numbers is the one of the files") {
            val files = firstSeason + (1..6).map { file(2, it) }
            find(files, halves) shouldBe "halves"
            // The provider can know the same order twice.
            find(files, halves, halves.copy(id = "copy")) shouldBe "halves"
            // Nothing tells which one it is.
            find(files, halves, reversed).shouldBeNull()
            // Episodes of another version, which the show doesn't have.
            val version = order("version", EpisodeOrderKind.OTHER, (1..6).toList(), listOf(null, null, null) + (10..12))
            find(files, version, halves) shouldBe "halves"
            // It has only one of the seasons.
            find(files + file(3, 1), halves).shouldBeNull()
        }

        test("an order isn't better because it has episodes that the show doesn't have") {
            val extras = order("extras", EpisodeOrderKind.AIRED, (1..12).toList(), listOf(null, null, null))
            find(firstSeason + (1..3).map { file(2, it) }, extras).shouldBeNull()
        }

        test("titles tell between orders with the same numbers") {
            val files = firstSeason + (1..6).map { file(2, it, TITLES[12 - it]) }
            find(files, halves, reversed) shouldBe "reversed"
            find(files, reversed, reversed.copy(id = "copy")) shouldBe "reversed"
        }

        test("titles of files can be other ones of the provider") {
            val files = firstSeason + (1..4).map { file(2, it, "Other name $it of it") }
            val names = (1..4).associate { remoteId(13 - it) to "Other name $it of it" }
            find(files, halves, reversed, otherTitles = names) shouldBe "reversed"
        }

        test("no file loses the episode with its title") {
            val files = listOf(file(1, 8, TITLES[7])) + (1..6).map { file(2, it, TITLES[5 + it]) }
            find(files, halves).shouldBeNull()
        }

        test("the titles of another show are no evidence") {
            val files = firstSeason + (1..6).map { file(2, it, "Something completely different $it") }
            find(files, halves).shouldBeNull()
        }

        test("files can turn out to be in the default order after all") {
            find((1..12).map { file(1, it) }, halves, current = "halves") shouldBe "default"
            find(firstSeason, halves, current = "halves").shouldBeNull()
        }

        test("files gain or lose by another order") {
            fun findGain(
                files: List<NamedEpisode>,
                current: String?,
                next: ProviderOrder,
            ) = OrderFinder(files, listOf("Show")).findGain(ProviderOrders(default, listOf(halves, reversed)), current, next, episodes)

            val inHalves = firstSeason + (1..6).map { file(2, it) }
            findGain(inHalves, null, halves) shouldBe 6
            findGain(inHalves, "halves", default) shouldBe -6
            findGain((1..12).map { file(1, it) }, null, halves) shouldBe -6
            // They have the same numbers in both.
            findGain(firstSeason, null, halves) shouldBe 0
            findGain(inHalves, "halves", reversed) shouldBe 0
            val titled = (1..6).map { file(2, it, TITLES[12 - it]) }
            findGain(titled, "halves", reversed) shouldBe 6
            findGain(titled, "reversed", halves) shouldBe -6
        }

        test("absolute numbers follow the only absolute order") {
            val absolute = order("absolute", EpisodeOrderKind.ABSOLUTE, (3..12).toList())
            val other = order("other", EpisodeOrderKind.ABSOLUTE, (12 downTo 1).toList())

            fun findAbsolute(
                files: List<NamedEpisode>,
                vararg others: ProviderOrder,
                numbered: List<Metadata> = episodes,
            ) = OrderFinder(files, emptyList()).findAbsolute(ProviderOrders(default, others.toList()), episodes, numbered)

            findAbsolute(listOf(file(null, 5)), halves).shouldBeNull()
            findAbsolute(listOf(file(null, 5)), halves, absolute)?.id shouldBe "absolute"
            // The newest one isn't known yet.
            findAbsolute(listOf(file(null, 5), file(null, 11)), absolute)?.id shouldBe "absolute"
            findAbsolute(listOf(file(null, 5)), absolute, other).shouldBeNull()
            findAbsolute((1..4).map { file(null, it, TITLES[12 - it]) }, absolute, other)?.id shouldBe "other"
            findAbsolute((1..4).map { file(null, it, TITLES[12 - it]) }, absolute).shouldBeNull()
            // Its numbers go on in the next season.
            val seasons = order("seasons", EpisodeOrderKind.ABSOLUTE, (1..6).toList(), (7..12).toList(), isContinuous = true)
            findAbsolute(listOf(file(null, 8)), seasons)?.episodes?.map { it.seasonNumber }?.toSet() shouldBe setOf(1)
            // They start again.
            findAbsolute(listOf(file(null, 2)), halves.copy(kind = EpisodeOrderKind.ABSOLUTE)).shouldBeNull()
        }

        test("only the absolute numbers that orders disagree about stay open") {
            val absolute = order("absolute", EpisodeOrderKind.ABSOLUTE, (1..40).toList())
            val swapped = order("swapped", EpisodeOrderKind.ABSOLUTE, listOf(1, 3, 2) + (4..40))
            val files = (1..4).map { file(null, it) }
            val found = OrderFinder(files, emptyList()).findAbsolute(ProviderOrders(default, listOf(absolute, swapped)), episodes, episodes)
            found?.episodes?.map { it.episodeNumber } shouldBe listOf(1) + (4..40)
        }

        test("absolute numbers in the folder of a season only speak for an order with its episodes") {
            fun inSeason(
                season: Int,
                number: Int,
            ) = file(
                null,
                number,
            ).copy(path = "/tv/Show/Season $season/Show - $number.mkv", episode = EpisodeFile(season, absoluteNumber = number))
            val absolute = order("absolute", EpisodeOrderKind.ABSOLUTE, (1..12).toList())
            val shown = episodes.inOrder(halves.places)

            fun findAbsolute(vararg files: NamedEpisode) =
                OrderFinder(files.toList(), emptyList()).findAbsolute(ProviderOrders(default, listOf(absolute)), episodes, shown)?.id
            findAbsolute(inSeason(2, 8)) shouldBe "absolute"
            // It is in the second one.
            findAbsolute(inSeason(1, 8)).shouldBeNull()
            // The numbers of the season start again.
            findAbsolute(inSeason(2, 3)).shouldBeNull()
        }

        test("one giant season isn't shown instead of several") {
            val giant = order("giant", EpisodeOrderKind.PRODUCTION, (1..12).toList())
            ProviderOrders(default, listOf(giant)).isShowable(giant) shouldBe true
            ProviderOrders(halves, listOf(giant)).isShowable(giant) shouldBe false
            ProviderOrders(default, listOf(giant)).isShowable(giant.copy(kind = EpisodeOrderKind.ABSOLUTE)) shouldBe false
        }
    })
