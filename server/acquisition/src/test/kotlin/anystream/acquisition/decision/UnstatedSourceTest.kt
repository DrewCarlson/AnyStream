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
package anystream.acquisition.decision

import anystream.models.ChosenBy
import anystream.models.MediaLinkId
import anystream.models.RefusalReason
import anystream.models.api.PolicyMissing
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days

private const val JAPANESE = "[SubsPlease] Paper Lanterns - 02 (1080p) [ABCD1234].mkv"
private const val SUBTITLES = "[Erai-raws] Paper Lanterns - 02 [1080p][Multiple Subtitle][ENG][POR-BR][SPA-LA][FRE]"
private const val BOTH = "[Judas] Paper Lanterns - S01E02 [1080p][HEVC x265 10bit][Dual-Audio][Eng-Subs]"
private const val BOTH_WEB = "[EMBER] Paper Lanterns S01E02 [1080p] [Dual Audio HEVC WEBRip]"
private const val DUB = "[Yameii] Paper Lanterns - S01E02 [English Dub] [1080p] [ABCD1234]"
private const val FRENCH = "Paper.Lanterns.S01E02.VOSTFR.1080p.WEB.x264-FOX"

/** Both languages, then only the dub, then only Japanese. */
private val animePolicy = policyOf(
    item(PolicyType.PICTURE, "1080p", "720p", "!2160p", missing = PolicyMissing.REPLACE_LATER),
    item(PolicyType.LANGUAGE, "original+server", "server", "original", missing = PolicyMissing.REPLACE_LATER),
    item(PolicyType.CODEC, "hevc", "h264", points = 1),
)

/** The names of anime rarely say where a release is from. */
class UnstatedSourceTest :
    FunSpec({
        fun decideOn(
            name: String,
            profile: QualityProfile = animePolicy,
            file: PresentFile? = null,
            chosenBy: ChosenBy = ChosenBy.SERVER,
        ): ReleaseDecision {
            val candidate = episodeRelease(1).run { copy(name = nameOf(name).copy(episodes = this.name!!.episodes)) }
            val wanted = wantedShow(episode(1, file)).copy(originalLanguage = "jpn")
            return decide(candidate, wanted, profile, state.copy(chosenBy = chosenBy))
        }

        fun rank(vararg names: String): List<String?> {
            val wanted = wantedShow(episode(1)).copy(originalLanguage = "jpn")
            return names
                .map(::decideOn)
                .sortedWith(ReleaseRanking(animePolicy, wanted, now))
                .map { it.candidate.name?.group }
        }

        fun fileOf(
            name: String,
            isBound: Boolean = true,
            chosenBy: ChosenBy? = ChosenBy.SERVER,
        ): PresentFile {
            val grade = animePolicy.grading.grade(subject(name, "jpn", source = null, isShow = true))
            return PresentFile(
                id = MediaLinkId("file"),
                items = setOf(episodeId(1)),
                isBound = isBound,
                release = nameOf(name),
                tier = grade.tier,
                points = grade.points,
                importedAt = now - 1.days,
                score = grade.score,
                chosenBy = chosenBy,
            )
        }

        for (name in listOf(JAPANESE, SUBTITLES, BOTH, BOTH_WEB, DUB)) {
            test("the resolution is enough for a policy: $name") {
                decideOn(name).refusals.shouldBeEmpty()
                if (name != BOTH_WEB) decideOn(name, profile).reasons shouldContain RefusalReason.QUALITY_UNKNOWN
            }
        }

        test("the languages decide, not whether the source is known") {
            rank(JAPANESE, DUB, BOTH) shouldContainExactly listOf("Judas", "Yameii", "SubsPlease")
            rank(FRENCH, JAPANESE) shouldContainExactly listOf("SubsPlease", "FOX")
            rank(FRENCH, SUBTITLES) shouldContainExactly listOf("Erai-raws", "FOX")
        }

        test("a file without a source is replaced by one with both languages, and not the other way round") {
            decideOn(BOTH, file = fileOf(JAPANESE)).refusals.shouldBeEmpty()
            decideOn(BOTH_WEB, file = fileOf(DUB)).refusals.shouldBeEmpty()
            decideOn(JAPANESE, file = fileOf(BOTH)).reasons shouldContain RefusalReason.FILE_AS_GOOD
            // Nobody knows what a file is that the server didn't download.
            decideOn(BOTH, file = fileOf(JAPANESE, isBound = false)).isAccepted shouldBe false
            // Or who has picked it.
            decideOn(BOTH, file = fileOf(JAPANESE, chosenBy = null)).isAccepted shouldBe false
        }

        test("a file that a person has picked stays until a person picks another one") {
            for (name in listOf(JAPANESE, BOTH_WEB)) {
                val file = fileOf(name, chosenBy = ChosenBy.PERSON)
                decideOn(BOTH, file = file).reasons shouldContain RefusalReason.FILE_KEPT
                decideOn(BOTH, file = file, chosenBy = ChosenBy.PERSON).reasons shouldNotContain RefusalReason.FILE_KEPT
            }
        }

        test("a name that says nothing about the picture isn't enough") {
            decideOn("[Foxes] Paper Lanterns - 02 [ABCD1234].mkv").reasons shouldContain RefusalReason.QUALITY_UNKNOWN
        }

        test("copies from a cinema stay refused, also when only the time gives them away") {
            for (source in listOf("HDTS", "HDCAM", "TELESYNC", "CAM")) {
                decide(movieRelease(nameOf("Alien.1979.1080p.$source.x264-FOX")), profile = animePolicy).isAccepted shouldBe false
            }
            val unstated = movieRelease(nameOf("Alien.1979.1080p.x264-FOX"))
            decide(unstated, profile = animePolicy).reasons shouldNotContain RefusalReason.QUALITY_UNKNOWN
            // It's from ten days ago, so it stays one after the movie is published for home.
            for (homeAt in listOf(null, now + 5.days, now - 9.days)) {
                val item = movieItem.copy(homeAt = homeAt)
                decide(unstated, wantedMovie.copy(items = listOf(item)), animePolicy).reasons shouldContain RefusalReason.QUALITY_UNKNOWN
            }
            val inCinemas = wantedMovie.copy(items = listOf(movieItem.copy(homeAt = null)))
            decide(movieRelease(nameOf("Alien.1979.1080p.WEB-DL.x264-FOX")), inCinemas, animePolicy).reasons shouldNotContain
                RefusalReason.QUALITY_UNKNOWN
        }

        test("without a source, a release counts like the worst that it usually is") {
            fun placeOf(vararg choices: String): Int? =
                policyOf(item(PolicyType.PICTURE, *choices))
                    .scoreOf(subject(JAPANESE, "jpn"))
                    .parts
                    .single()
                    .place
            placeOf("1080p", "720p") shouldBe 0
            placeOf("720p", "1080p") shouldBe 1
            placeOf("1080p/bluray", "1080p/web", "1080p") shouldBe 1
            placeOf("1080p/web", "1080p/bluray") shouldBe 1
            // It could be one that isn't allowed.
            placeOf("1080p/bluray", "!1080p") shouldBe null
        }

        test("the explanation names what is there") {
            val policy = policyOf(item(PolicyType.PICTURE, "1080p"), item(PolicyType.GROUP_BEFORE, "same", "other"))

            fun valueOf(followed: String?) =
                policy
                    .scoreOf(subject(JAPANESE, "jpn", followedGroup = followed, isShow = true))
                    .parts
                    .last()
                    .value
                    .shouldNotBeNull()
            valueOf(null) shouldBe "No group yet"
            valueOf("SubsPlease") shouldBe "SubsPlease"
            valueOf("Judas") shouldBe "SubsPlease, not Judas"
        }
    })
