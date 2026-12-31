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
package anystream.acquisition.release

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class ReleaseLanguagesTest :
    FunSpec({
        test("two languages aren't the same as several") {
            val names = mapOf(
                "Alien.1979.DUAL.1080p.WEB-DL.x264-A" to (true to true),
                "Alien.1979.1080p.WEB-DL.Dual.Audio.x264-A" to (true to true),
                "Alien.1979.1080p.WEB-DL.Dual-Audio.x264-A" to (true to true),
                "Alien.1979.German.DL.1080p.WEB-DL.x264-A" to (true to true),
                "Alien.1979.German.ML.1080p.WEB-DL.x264-A" to (true to false),
                "Alien.1979.MULTi.1080p.WEB-DL.x264-A" to (true to false),
                "Alien.1979.MULTi.DUAL.1080p.WEB-DL.x264-A" to (true to false),
                "Alien.1979.Multi-Audio.1080p.WEB-DL.x264-A" to (true to false),
                "Alien.1979.1080p.WEB-DL.x264-A" to (false to false),
            )
            for ((name, expected) in names) {
                withClue(name) {
                    TEST_PARSER
                        .parse(name)
                        .shouldNotBeNull()
                        .languages
                        .run { hasSeveral to isDual } shouldBe expected
                }
            }
        }
    })
