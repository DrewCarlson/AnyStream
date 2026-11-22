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
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Clock

/**
 * Direct unit coverage of [SupplementaryFileLinker] name matching.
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

        fun link(
            name: String,
            descriptor: Descriptor = Descriptor.VIDEO,
            metadataId: String? = name,
            mediaKind: MediaKind = MediaKind.TV,
        ) = MediaLink(
            id = MediaLinkId(name),
            metadataId = metadataId?.let(::MetadataId),
            directoryId = DirectoryId("dir"),
            filePath = "/dir/$name",
            descriptor = descriptor,
            mediaKind = mediaKind,
            type = MediaLinkType.LOCAL,
            createdAt = Clock.System.now(),
            updatedAt = Clock.System.now(),
        )

        fun findVideo(
            subtitle: String,
            vararg videos: MediaLink,
        ): String? =
            SupplementaryFileLinker
                .findVideo(link(subtitle, Descriptor.SUBTITLE, metadataId = null), videos.toList())
                ?.id
                ?.value

        test("longest matching video name wins") {
            val videos = arrayOf(link("Movie.mkv"), link("Movie.2.mkv"), link("Movie 2.mkv"))
            videos.toList().let { listOf(it, it.reversed()) }.forEach { order ->
                findVideo("Movie.srt", *order.toTypedArray()) shouldBe "Movie.mkv"
                findVideo("Movie.en.hi.srt", *order.toTypedArray()) shouldBe "Movie.mkv"
                findVideo("Movie.2.srt", *order.toTypedArray()) shouldBe "Movie.2.mkv"
                findVideo("Movie 2.en.srt", *order.toTypedArray()) shouldBe "Movie 2.mkv"
            }
        }

        test("episode names sharing a prefix do not clash") {
            val videos = arrayOf(link("Episode 1.mkv"), link("Episode 10.mkv"))
            findVideo("Episode 1.en.srt", *videos) shouldBe "Episode 1.mkv"
            findVideo("Episode 10.en.srt", *videos) shouldBe "Episode 10.mkv"
        }

        test("unrelated name only links when all videos share the same metadata") {
            findVideo("English.srt", link("Movie.mkv")) shouldBe "Movie.mkv"
            findVideo("English.srt", link("Movie.mkv"), link("Other.mkv")) shouldBe null
            findVideo("English.srt", link("Movie.mkv"), link("Other.mkv", metadataId = null)) shouldBe null
            findVideo("English.srt", link("4K.mkv", metadataId = "m"), link("HD.mkv", metadataId = "m")) shouldBe "4K.mkv"
        }

        test("subtitle of a missing episode is not linked to the only remaining episode") {
            findVideo("Show S01E02.srt", link("Show S01E01.mkv")) shouldBe null
            findVideo("S01E01 English.srt", link("Show S01E01.mkv")) shouldBe "Show S01E01.mkv"
        }

        test("subtitle naming an episode without the release suffix links to that episode") {
            val videos = arrayOf(link("Show.S01E01.1080p.mkv"), link("Show.S01E02.1080p.mkv"), link("Extras.mkv"))
            findVideo("Show.S01E01.en.srt", *videos) shouldBe "Show.S01E01.1080p.mkv"
            findVideo("Show.S01E02.en.srt", *videos) shouldBe "Show.S01E02.1080p.mkv"
            findVideo("Show.S01E03.en.srt", *videos) shouldBe null
        }

        test("episode numbers are compared together with the season") {
            findVideo("Show.S02E01.en.srt", link("Show.S01E01.1080p.mkv"), link("Show.S02E01.1080p.mkv")) shouldBe "Show.S02E01.1080p.mkv"
            findVideo("Show.S02E01.en.srt", link("Show.S01E01.1080p.mkv")) shouldBe null
        }

        test("episode with several versions links only when they share the same metadata") {
            fun versions(second: String) = arrayOf(link("S01E01.4K.mkv", metadataId = "e1"), link("S01E01.HD.mkv", metadataId = second))
            findVideo("S01E01 English.srt", *versions("e1"), link("S01E02.HD.mkv")) shouldBe "S01E01.4K.mkv"
            findVideo("S01E01 English.srt", *versions("other"), link("S01E02.HD.mkv")) shouldBe null
        }

        test("subtitles of episodes without a season or with a date") {
            val numbers = arrayOf(link("[Group] Show - 05 [1080p].mkv"), link("[Group] Show - 06 [1080p].mkv"))
            findVideo("Show - 05.en.srt", *numbers) shouldBe "[Group] Show - 05 [1080p].mkv"
            findVideo("06.srt", *numbers) shouldBe "[Group] Show - 06 [1080p].mkv"
            findVideo("07.srt", *numbers) shouldBe null
            findVideo("Show - 07.srt", numbers[0]) shouldBe null

            val dates = arrayOf(link("Show.2024.03.15.1080p.mkv"), link("Show.2024.03.16.1080p.mkv"))
            findVideo("Show.2024-03-16.en.srt", *dates) shouldBe "Show.2024.03.16.1080p.mkv"
            findVideo("Show.2024-03-17.en.srt", *dates) shouldBe null
        }

        test("the number of a subtitle is not the one of an episode") {
            findVideo("02_English.srt", link("Show.S01E01.mkv")) shouldBe "Show.S01E01.mkv"
            findVideo("02.srt", link("Show.S01E01.mkv")) shouldBe "Show.S01E01.mkv"
            findVideo("02.srt", link("Show.S01E01.mkv"), link("Show.S01E02.mkv")) shouldBe "Show.S01E02.mkv"
        }
    })
