/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import anystream.db.normalizeName
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class MusicNamesTest :
    FunSpec({
        test("untagged files are named by their folders") {
            fun parse(path: String): String {
                val parts = path.split('/')
                return parseNames(parts.dropLast(1), parts.last()).run {
                    listOf(artist, album, year, disc, number, title).joinToString("|") { it?.toString() ?: "-" }
                }
            }
            parse("Queen/A Night at the Opera (1975)/01 - Death on Two Legs") shouldBe
                "Queen|A Night at the Opera|1975|-|1|Death on Two Legs"
            parse("Queen/1975 - A Night at the Opera [FLAC]/11 Bohemian Rhapsody") shouldBe
                "Queen|A Night at the Opera|1975|-|11|Bohemian Rhapsody"
            parse("Queen/Queen - Jazz (1978)/03. Queen - Jealousy") shouldBe "Queen|Jazz|1978|-|3|Jealousy"
            parse("Queen - Innuendo (1991)/02_I'm_Going_Slightly_Mad") shouldBe "Queen|Innuendo|1991|-|2|I'm Going Slightly Mad"
            parse("Pink Floyd/The Wall/CD 2/01 Hey You") shouldBe "Pink Floyd|The Wall|-|2|1|Hey You"
            parse("Pink Floyd/The Wall/Disc 1/1-04 Another Brick") shouldBe "Pink Floyd|The Wall|-|1|4|Another Brick"
            parse("Pink Floyd/The Wall/2-04 Vera") shouldBe "Pink Floyd|The Wall|-|2|4|Vera"
            parse("Hits/05 - Cher - Believe") shouldBe "Cher|Hits|-|-|5|Believe"
            parse("Cher - Believe") shouldBe "Cher|-|-|-|-|Believe"
            parse("7 rings") shouldBe "-|-|-|-|-|7 rings"
            parse("Prince/1999/01 1999") shouldBe "Prince|1999|-|-|-|01 1999"
            parse("1979") shouldBe "-|-|-|-|-|1979"
        }

        test("tags are more reliable than names") {
            val names = parseNames(listOf("Folder", "Album (2001)", "CD 2"), "07 - Name")
            complete(ReadTags(), names).run {
                listOf(title, artist, album, albumArtist, disc, number, year) shouldBe listOf("Name", "Folder", "Album", null, 2, 7, 2001)
            }
            complete(ReadTags(title = "T", artist = "A", album = "B", number = 1, isCompilation = true), names).run {
                listOf(title, artist, album, albumArtist, disc, number, year) shouldBe listOf("T", "A", "B", VARIOUS_ARTISTS, 2, 1, null)
            }
            complete(ReadTags(), ReadTags(title = "x")).run { listOf(artist, album) shouldBe listOf(UNKNOWN_ARTIST, UNKNOWN_ALBUM) }
        }

        test("tags of all formats are understood") {
            createTags(
                mapOf(
                    "track" to "03/12",
                    "disc" to "1/2",
                    "date" to "12.05.1997",
                    "genre" to "Rock; Pop/Rock",
                    "compilation" to "1",
                    "albumartist" to "Someone",
                ),
            ) shouldBe ReadTags(
                albumArtist = "Someone",
                disc = 1,
                number = 3,
                year = 1997,
                genres = listOf("Rock", "Pop", "Rock"),
                isCompilation = true,
            )
            createTags(mapOf("originaldate" to "1975-11-21", "date" to "2011", "track" to "0", "disc" to "A")) shouldBe
                ReadTags(year = 1975)
        }

        test("guests don't make another artist") {
            mainArtist("Rihanna feat. Jay-Z") shouldBe "Rihanna"
            mainArtist("Rihanna (ft. Jay-Z)") shouldBe "Rihanna"
            mainArtist("Daft Punk") shouldBe "Daft Punk"
            mainArtist("A;B") shouldBe "A"
            normalizeName("  The\u00a0 Beatles ") shouldBe "the beatles"
        }
    })
