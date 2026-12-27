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

import anystream.acquisition.release.AudioCodec
import anystream.acquisition.release.AudioFormat
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseLanguages
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.VideoCodec
import anystream.acquisition.wanted.toProfile
import anystream.db.QualityProfileDao
import anystream.db.bindTestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

class StoredProfilesTest :
    FunSpec({
        val db by bindTestDatabase()

        test("the included profiles are those of a new database") {
            QualityProfileDao(db).findAll().map { it.toProfile() } shouldContainExactlyInAnyOrder includedProfiles
        }
    })

class ProfileRulesTest :
    FunSpec({
        context("sizes") {
            val remux = Quality(Resolution.P1080, ReleaseSource.BLURAY, QualityModifier.REMUX)

            test("depend on the resolution, the kind and the runtime") {
                profile.sizeRangeOf(web1080, 10.minutes) shouldBe SizeRange(60_000_000, 450_000_000, 1_500_000_000)
                profile.sizeRangeOf(remux, 10.minutes) shouldBe SizeRange(800_000_000, 2_000_000_000, 4_000_000_000)
                profile.sizeRangeOf(dvd, 10.minutes)?.preferred shouldBe 80_000_000L
                profile.sizeRangeOf(web1080, null) shouldBe null
                profile.sizeRangeOf(web1080, 0.minutes) shouldBe null
                profile.copy(sizes = emptyList()).sizeRangeOf(web1080, 10.minutes) shouldBe null
            }

            test("fit from the minimum to the maximum") {
                val range = SizeRange(10, 20, 30)
                listOf(9L, 10L, 30L, 31L).map(range::fit) shouldBe listOf(SizeFit.TOO_SMALL, SizeFit.FITS, SizeFit.FITS, SizeFit.TOO_LARGE)
                range.copy(maximum = null).fit(1000) shouldBe SizeFit.FITS
            }

            test("small and large keep the minimum") {
                fun limit(scale: SizeScale) = defaultSizeLimits(scale).first { it.resolution == Resolution.P1080 && !it.isRemux }
                limit(SizeScale.SMALL) shouldBe SizeLimit(Resolution.P1080, minimum = 6.0, preferred = 22.5, maximum = 75.0)
                limit(SizeScale.LARGE) shouldBe SizeLimit(Resolution.P1080, minimum = 6.0, preferred = 90.0, maximum = 300.0)
            }
        }

        context("languages") {
            fun match(
                languages: ReleaseLanguages,
                wanted: AudioLanguage,
                original: String? = "eng",
                multi: Set<String> = emptySet(),
            ) = languages.match(wanted, original, multi)
            val nothing = ReleaseLanguages()
            val german = ReleaseLanguages(setOf("deu"))
            val several = ReleaseLanguages(hasSeveral = true)

            test("the original one") {
                match(english, AudioLanguage.Original) shouldBe LanguageMatch.STATED
                match(german, AudioLanguage.Original) shouldBe LanguageMatch.OTHER
                match(nothing, AudioLanguage.Original) shouldBe LanguageMatch.ASSUMED
                match(several, AudioLanguage.Original) shouldBe LanguageMatch.STATED
                match(german.copy(hasOriginal = true), AudioLanguage.Original) shouldBe LanguageMatch.STATED
                match(german, AudioLanguage.Original, original = null) shouldBe LanguageMatch.OTHER
                match(nothing, AudioLanguage.Original, original = null) shouldBe LanguageMatch.ASSUMED
            }

            test("a chosen one") {
                val wanted = AudioLanguage.Chosen("deu")
                match(german, wanted) shouldBe LanguageMatch.STATED
                match(english, wanted) shouldBe LanguageMatch.OTHER
                match(nothing, wanted) shouldBe LanguageMatch.OTHER
                match(nothing, wanted, original = "deu") shouldBe LanguageMatch.ASSUMED
                match(several, wanted) shouldBe LanguageMatch.OTHER
                match(several, wanted, multi = setOf("deu")) shouldBe LanguageMatch.STATED
            }

            test("any") {
                match(german, AudioLanguage.Any) shouldBe LanguageMatch.STATED
            }
        }

        context("preferences") {
            val release = movieName.copy(
                videoCodec = VideoCodec.H265,
                hdr = setOf(HdrKind.DOLBY_VISION),
                audio = listOf(AudioFormat(AudioCodec.EAC3, "5.1", isAtmos = true), AudioFormat(AudioCodec.AAC, "2.0")),
                service = "AMZN",
                edition = "Director's Cut",
            )
            val subject = PreferenceSubject(release, sizeBytes = 100, downloadFactor = 0.0, originalLanguage = "eng")

            fun matches(vararg conditions: PreferenceCondition): Boolean =
                Preference(conditions = conditions.toList(), effect = PreferenceEffect.PREFER).matches(subject)

            test("each condition") {
                val met = listOf(
                    PreferenceCondition.OfResolution(Resolution.P1080),
                    PreferenceCondition.OfSource(ReleaseSource.WEB_DL),
                    PreferenceCondition.OfModifier(QualityModifier.NONE),
                    PreferenceCondition.OfVideoCodec(VideoCodec.H265),
                    PreferenceCondition.OfHdr(setOf(HdrKind.DOLBY_VISION), isWithoutFallback = true),
                    PreferenceCondition.OfAudio(AudioCodec.EAC3, "5.1", isAtmos = true),
                    PreferenceCondition.OfLanguage(null),
                    PreferenceCondition.OfLanguage("eng"),
                    PreferenceCondition.OfService("amzn"),
                    PreferenceCondition.OfGroup("group"),
                    PreferenceCondition.OfEdition("^director"),
                    PreferenceCondition.OfWords("""\bx26[45]\b"""),
                    PreferenceCondition.OfSize(99, 100),
                    PreferenceCondition.OfYear(1970, 1979),
                    PreferenceCondition.IsFreeleech(),
                )
                val others = listOf(
                    PreferenceCondition.OfResolution(Resolution.P720),
                    PreferenceCondition.OfSource(ReleaseSource.BLURAY),
                    PreferenceCondition.OfModifier(QualityModifier.REMUX),
                    PreferenceCondition.OfVideoCodec(VideoCodec.H264),
                    PreferenceCondition.OfHdr(emptySet()),
                    // All of it must be the same track.
                    PreferenceCondition.OfAudio(AudioCodec.AAC, "5.1"),
                    PreferenceCondition.OfLanguage("deu"),
                    PreferenceCondition.OfService("NF"),
                    PreferenceCondition.OfGroup("other"),
                    PreferenceCondition.OfEdition("extended"),
                    PreferenceCondition.OfWords("("),
                    PreferenceCondition.OfSize(100, 200),
                    PreferenceCondition.OfYear(1980, 1989),
                    PreferenceCondition.OfEpisodes(EpisodeCount.ONE),
                    PreferenceCondition.IsFreeleech(isNegated = true),
                )
                met.filterNot { matches(it) } shouldBe emptyList()
                others.filter { matches(it) } shouldBe emptyList()
            }

            test("Dolby Vision with another kind has a fallback") {
                val both = subject.copy(release = release.copy(hdr = setOf(HdrKind.DOLBY_VISION, HdrKind.HDR10)))
                avoidDolbyVisionOnly.matches(subject) shouldBe true
                avoidDolbyVisionOnly.matches(both) shouldBe false
                profile.checkPreferences(subject).points shouldBe -50
            }

            test("one condition of a kind is enough, unless it's required") {
                val right = PreferenceCondition.OfResolution(Resolution.P1080)
                val wrong = PreferenceCondition.OfResolution(Resolution.P720)
                matches(right, wrong) shouldBe true
                matches(right, wrong.copy(isRequired = true)) shouldBe false
                matches(right, PreferenceCondition.OfGroup("other")) shouldBe false
                matches(right, PreferenceCondition.OfGroup("other", isNegated = true)) shouldBe true
                matches() shouldBe false
            }

            test("episodes are counted") {
                fun count(episodes: ReleaseEpisodes): EpisodeCount =
                    EpisodeCount.entries.single { kind ->
                        val condition = PreferenceCondition.OfEpisodes(kind)
                        Preference(conditions = listOf(condition), effect = PreferenceEffect.PREFER)
                            .matches(subject.copy(release = release.copy(episodes = episodes)))
                    }
                count(ReleaseEpisodes.Numbers(1, listOf(1))) shouldBe EpisodeCount.ONE
                count(ReleaseEpisodes.Numbers(1, listOf(1, 2))) shouldBe EpisodeCount.SEVERAL
                count(ReleaseEpisodes.Absolute(listOf(1, 2), isPack = true)) shouldBe EpisodeCount.SEVERAL
                count(ReleaseEpisodes.Seasons(listOf(1))) shouldBe EpisodeCount.SEASON
            }
        }
    })
