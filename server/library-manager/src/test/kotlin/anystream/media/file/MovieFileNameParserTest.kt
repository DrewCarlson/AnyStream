/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.media.file

import io.kotest.core.spec.style.FunSpec
import kotlin.io.path.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class MovieFileNameParserTest :
    FunSpec({
        lateinit var fileNameParser: MovieFileNameParser

        beforeTest {
            fileNameParser = MovieFileNameParser()
        }

        test("parse movie file") {
            val fileName = Path("The Shawshank Redemption (1994).mp4")
            val result = fileNameParser.parseFileName(fileName)

            assertIs<ParsedFileNameResult.MovieFile>(result)
            assertEquals("The Shawshank Redemption", result.name)
            assertEquals(1994, result.year)
        }

        test("parse movie file without year") {
            val fileName = Path("Inception.mkv")
            val result = fileNameParser.parseFileName(fileName)

            assertIs<ParsedFileNameResult.MovieFile>(result)
            assertEquals("Inception", result.name)
            assertNull(result.year)
        }

        test("parse release names") {
            mapOf(
                "The Kid (1921) 1080p.mkv" to ("The Kid" to 1921),
                "The Kid [1921].mkv" to ("The Kid" to 1921),
                "The.Kid.1921.1080p.BluRay.x264-GROUP.mkv" to ("The Kid" to 1921),
                "The Kid {tmdb-10098}.mkv" to ("The Kid" to null),
                "The Kid {edition-Final Cut} (1921) [tmdbid-10098].mkv" to ("The Kid" to 1921),
                "The.Kid.1921.{imdb-tt0012349}.1080p.mkv" to ("The Kid" to 1921),
                "The_Kid_1921.mkv" to ("The Kid" to 1921),
                "The Kid 1921 1080p WEB-DL.mkv" to ("The Kid" to 1921),
                "The.Kid.1080p.mkv" to ("The Kid" to null),
                "Blade.Runner.2049.2017.2160p.mkv" to ("Blade Runner 2049" to 2017),
                "2001.A.Space.Odyssey.1968.720p.mkv" to ("2001 A Space Odyssey" to 1968),
                "2012 (2009).mkv" to ("2012" to 2009),
                "S.W.A.T.2003.1080p.mkv" to ("S.W.A.T" to 2003),
                "R.I.P.D.mkv" to ("R.I.P.D" to null),
                "1917.mkv" to ("1917" to null),
                "Wonder Woman 1984.mkv" to ("Wonder Woman 1984" to null),
                "Wonder Woman 1984 (2020).mkv" to ("Wonder Woman 1984" to 2020),
                "The Cabinet of Dr. Caligari (1920).mp4" to ("The Cabinet of Dr. Caligari" to 1920),
                "Mr. & Mrs. Smith.mkv" to ("Mr. & Mrs. Smith" to null),
            ).forEach { (file, expected) ->
                val result = assertIs<ParsedFileNameResult.MovieFile>(fileNameParser.parseFileName(Path(file)))
                assertEquals(expected, result.name to result.year, file)
            }
        }
    })
