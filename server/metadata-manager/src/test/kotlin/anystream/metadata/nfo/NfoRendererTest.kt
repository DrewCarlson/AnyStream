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
package anystream.metadata.nfo

import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderRating
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.datetime.LocalDate

class NfoRendererTest :
    FunSpec({
        val movie = NfoEntry(
            kind = NfoKind.MOVIE,
            title = NfoTitle(
                title = "Tom & Jerry <3 \"A\"",
                originalTitle = "Fünf",
                sortTitle = "Tom",
                tagline = "Tag",
                overview = "One\n\nTwo ]]> &amp;",
                releaseDate = LocalDate(1999, 12, 31),
                contentRating = "PG-13",
                contentRatingCountry = "US",
                runtimeMinutes = 90,
                trailerId = "Rq9eM4ZXRgs",
                genres = listOf("Drama", "Science Fiction"),
                companies = listOf("Studio"),
                credits = listOf(
                    ProviderCredit("Actor", type = ProviderCreditType.CAST, character = "Role", order = 0),
                    ProviderCredit("Director", type = ProviderCreditType.CREW, job = "DIRECTOR"),
                    ProviderCredit("Writer", type = ProviderCreditType.CREW, job = "WRITER"),
                ),
                ratings = listOf(ProviderRating("imdb", 8.5, 12), ProviderRating("rottentomatoes", 90.0)),
            ),
            ids = ExternalIds(tmdb = 1, imdb = "tt0000001"),
            year = 1999,
        )

        test("what is written is read the same") {
            parseNfo(renderNfo(listOf(movie)))?.entries shouldBe listOf(movie)
        }

        test("episodes keep their numbers") {
            val episodes = (1..2).map {
                NfoEntry(NfoKind.EPISODE, NfoTitle(title = "Episode $it"), seasonNumber = 1, episodeNumber = it)
            }
            parseNfo(renderNfo(episodes))?.entries shouldBe episodes
            val season = NfoEntry(NfoKind.SEASON, NfoTitle(title = "Specials"), seasonNumber = 0)
            parseNfo(renderNfo(listOf(season)))?.entries shouldBe listOf(season)
        }

        test("a file is only recognized until somebody changes it") {
            val file = renderNfo(listOf(movie))
            isUnchangedNfo(file) shouldBe true
            val text = file.decodeToString()
            isUnchangedNfo(text.replace("Tag", "Tab").encodeToByteArray()) shouldBe false
            isUnchangedNfo("$text\n".encodeToByteArray()) shouldBe false
            isUnchangedNfo(text.replace("\n", "\r\n").encodeToByteArray()) shouldBe false
            isUnchangedNfo("<movie></movie>".encodeToByteArray()) shouldBe false
            isUnchangedNfo(ByteArray(0)) shouldBe false
        }

        test("characters that XML can't contain and empty values are left out") {
            val text = renderNfo(listOf(NfoEntry(NfoKind.MOVIE, NfoTitle(title = "A\u0000B", overview = " ")))).decodeToString()
            parseNfo(text.encodeToByteArray())?.entries?.map { it.title } shouldBe listOf(NfoTitle(title = "AB"))
            text shouldNotContain "<plot>"
        }
    })
