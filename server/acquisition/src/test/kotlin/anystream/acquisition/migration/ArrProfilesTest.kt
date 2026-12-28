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
package anystream.acquisition.migration

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.models.QualityProfileId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

/** What a release of each quality of Radarr is called. */
private val RELEASES = mapOf(
    1 to "Quiet.River.2024.480p.HDTV.x264-GROUP",
    2 to "Quiet.River.2024.DVDRip.x264-GROUP",
    3 to "Quiet.River.2024.1080p.WEB-DL.x264-GROUP",
    4 to "Quiet.River.2024.720p.HDTV.x264-GROUP",
    5 to "Quiet.River.2024.720p.WEB-DL.x264-GROUP",
    6 to "Quiet.River.2024.720p.BluRay.x264-GROUP",
    7 to "Quiet.River.2024.1080p.BluRay.x264-GROUP",
    8 to "Quiet.River.2024.480p.WEB-DL.x264-GROUP",
    9 to "Quiet.River.2024.1080p.HDTV.x264-GROUP",
    10 to "Quiet.River.2024.1080i.HDTV.MPEG2-GROUP",
    12 to "Quiet.River.2024.480p.WEBRip.x264-GROUP",
    14 to "Quiet.River.2024.720p.WEBRip.x264-GROUP",
    15 to "Quiet.River.2024.1080p.WEBRip.x264-GROUP",
    16 to "Quiet.River.2024.2160p.HDTV.x265-GROUP",
    17 to "Quiet.River.2024.2160p.WEBRip.x265-GROUP",
    18 to "Quiet.River.2024.2160p.WEB-DL.x265-GROUP",
    19 to "Quiet.River.2024.2160p.BluRay.x265-GROUP",
    20 to "Quiet.River.2024.480p.BluRay.x264-GROUP",
    21 to "Quiet.River.2024.576p.BluRay.x264-GROUP",
    22 to "Quiet.River.2024.1080p.COMPLETE.BluRay-GROUP",
    23 to "Quiet.River.2024.DVD9.MPEG2-GROUP",
    24 to "Quiet.River.2024.WORKPRINT.x264-GROUP",
    25 to "Quiet.River.2024.1080p.HDCAM.x264-GROUP",
    26 to "Quiet.River.2024.1080p.TELESYNC.x264-GROUP",
    27 to "Quiet.River.2024.TELECINE.x264-GROUP",
    28 to "Quiet.River.2024.DVDSCR.x264-GROUP",
    29 to "Quiet.River.2024.R5.x264-GROUP",
    30 to "Quiet.River.2024.1080p.BluRay.REMUX.AVC-GROUP",
    31 to "Quiet.River.2024.2160p.BluRay.REMUX.HEVC-GROUP",
)

private fun quality(
    id: Int,
    allowed: Boolean = true,
) = ArrProfileItem(quality = ArrQuality(id, "Quality $id"), allowed = allowed)

private fun group(
    id: Int,
    vararg qualities: Int,
) = ArrProfileItem(id = id, items = qualities.map { quality(it, allowed = false) }, allowed = true)

private fun profile(
    vararg items: ArrProfileItem,
    cutoff: Int = 7,
    upgradeAllowed: Boolean = true,
    language: ArrLanguage? = ArrLanguage(-2, "Original"),
    formats: List<ArrFormatScore> = emptyList(),
) = ArrProfile(1, "HD", upgradeAllowed, cutoff, items.toList(), language, formatItems = formats)

private fun ConvertedProfile.sources(): List<Set<ReleaseSource?>> =
    checkNotNull(profile).tiers.map { tier -> tier.qualities.mapTo(mutableSetOf()) { it.source } }

class ArrProfilesTest :
    FunSpec({
        test("a profile accepts the releases of each quality") {
            val parser = ReleaseParser()
            for ((id, name) in RELEASES) {
                val tiers = profile(quality(id))
                    .convert(0, ArrValues.RADARR)
                    .profile
                    .shouldNotBeNull()
                    .tiers
                withClue("$id: $name") {
                    tiers.single().qualities shouldContain parser.parse(name).shouldNotBeNull().quality
                }
            }
        }

        test("no release is in two qualities") {
            val all = RELEASES.keys.flatMap { radarrQualities[it].shouldNotBeNull() }
            all.distinct().size shouldBe all.size
        }

        test("the best comes first and groups stay together") {
            val converted = profile(quality(1), quality(4, allowed = false), group(1001, 3, 15), quality(7)).convert(90, ArrValues.RADARR)
            converted.sources() shouldContainExactly listOf(
                setOf(ReleaseSource.BLURAY),
                setOf(ReleaseSource.WEB_DL, ReleaseSource.WEB_RIP),
                setOf(ReleaseSource.TV),
            )
            converted.qualities shouldContainExactly listOf(listOf("Quality 7"), listOf("Quality 3", "Quality 15"), listOf("Quality 1"))
            converted.profile.shouldNotBeNull().run {
                targetTier shouldBe 0
                waitMinutes shouldBe 90
                audioLanguage shouldBe AudioLanguage.Original
            }
            converted.note.shouldBeNull()
        }

        test("the target can be a group, one of its qualities or not accepted at all") {
            fun findTarget(cutoff: Int) =
                profile(quality(1), quality(4), group(1001, 3, 15), quality(7), quality(19, allowed = false), cutoff = cutoff)
                    .convert(0, ArrValues.RADARR)
                    .profile
                    ?.targetTier

            findTarget(1001) shouldBe 1
            findTarget(15) shouldBe 1
            findTarget(1) shouldBe 3
            findTarget(19) shouldBe 0
            // It isn't in the profile at all.
            findTarget(99) shouldBe 3

            val withGap = profile(quality(1), quality(4, allowed = false), quality(7), cutoff = 4).convert(0, ArrValues.RADARR)
            withGap.profile?.targetTier shouldBe 0
            profile(quality(1), quality(7), upgradeAllowed = false)
                .convert(0, ArrValues.RADARR)
                .profile
                .shouldNotBeNull()
                .targetTier
                .shouldBeNull()
        }

        test("what isn't taken over is named") {
            val converted = profile(
                quality(0),
                quality(7),
                formats = listOf(ArrFormatScore("HDR", 100), ArrFormatScore("Unused", 0), ArrFormatScore("BR-DISK", -10_000)),
            ).convert(0, ArrValues.RADARR)
            converted.profile
                .shouldNotBeNull()
                .tiers.size shouldBe 1
            converted.notImported shouldContainExactly listOf("Quality 0", "HDR (+100)", "BR-DISK (-10000)")
            converted.note shouldBe "The quality Quality 0 isn't imported. Prefers or avoids 2 formats. They aren't imported."
            profile(quality(0)).convert(0, ArrValues.RADARR).profile.shouldBeNull()
        }

        test("languages are the same") {
            fun convert(language: ArrLanguage?) = profile(quality(7), language = language).convert(0, ArrValues.RADARR)

            convert(null).profile?.audioLanguage shouldBe AudioLanguage.Original
            convert(ArrLanguage(-1, "Any")).profile?.audioLanguage shouldBe AudioLanguage.Any
            convert(ArrLanguage(4, "German")).profile?.audioLanguage shouldBe AudioLanguage.Chosen("deu")
            convert(ArrLanguage(999, "Klingon")).run {
                profile?.audioLanguage shouldBe AudioLanguage.Original
                note shouldBe "The language Klingon isn't known, so it uses the original one."
            }
        }

        test("a new profile has the sizes of the server and can be compared again") {
            val imported = profile(quality(7), quality(30)).convert(30, ArrValues.RADARR).profile.shouldNotBeNull()
            val profile = imported.toProfile(QualityProfileId("new"), "HD")
            profile.isDefault shouldBe false
            profile.sizes.isNotEmpty() shouldBe true
            profile.toImported() shouldBe imported
            profile.tierOf(Quality(Resolution.P1080, ReleaseSource.BLURAY, QualityModifier.REMUX)) shouldBe 0
        }
    })
