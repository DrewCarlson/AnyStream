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
package anystream.media.processor

import anystream.models.Descriptor
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Direct unit coverage of [SupplementaryFileLinker.isSupplementaryName].
 */
class SupplementaryFileLinkerTest :
    FunSpec({

        test("plain subtitle next to video matches") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie.srt",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe true
        }

        test("language-tagged subtitle matches") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie.eng.srt",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe true
        }

        test("forced subtitle matches") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie.eng.forced.srt",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe true
        }

        test("sdh subtitle matches") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie.fr.sdh.vtt",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe true
        }

        test("ass / ssa / sub subtitle extensions match") {
            listOf("movie.eng.ass", "movie.de.ssa", "movie.en.sub").forEach {
                SupplementaryFileLinker.isSupplementaryName(
                    videoStem = "movie",
                    siblingFilename = it,
                    descriptor = Descriptor.SUBTITLE,
                ) shouldBe true
            }
        }

        test("unrelated subtitle does not match") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "other-movie.srt",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe false
        }

        test("subtitle with too many qualifier segments rejected") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie.eng.forced.cc.srt",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe false
        }

        test("poster with hyphen marker matches") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie-poster.jpg",
                descriptor = Descriptor.IMAGE,
            ) shouldBe true
        }

        test("poster with dot marker matches") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie.poster.png",
                descriptor = Descriptor.IMAGE,
            ) shouldBe true
        }

        test("fanart and thumb match") {
            listOf("movie-fanart.jpg", "movie-thumb.jpg").forEach {
                SupplementaryFileLinker.isSupplementaryName(
                    videoStem = "movie",
                    siblingFilename = it,
                    descriptor = Descriptor.IMAGE,
                ) shouldBe true
            }
        }

        test("image without known marker rejected") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie-cover.jpg",
                descriptor = Descriptor.IMAGE,
            ) shouldBe false
        }

        test("image for an unrelated stem rejected") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "other-poster.jpg",
                descriptor = Descriptor.IMAGE,
            ) shouldBe false
        }

        test("subtitle without an extension is ignored") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "movie",
                siblingFilename = "movie",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe false
        }

        test("episode-style stem match works") {
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "S01E05",
                siblingFilename = "S01E05.eng.srt",
                descriptor = Descriptor.SUBTITLE,
            ) shouldBe true
            SupplementaryFileLinker.isSupplementaryName(
                videoStem = "S01E05",
                siblingFilename = "S01E05-thumb.jpg",
                descriptor = Descriptor.IMAGE,
            ) shouldBe true
        }
    })
