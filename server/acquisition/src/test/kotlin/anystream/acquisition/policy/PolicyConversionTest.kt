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
package anystream.acquisition.policy

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.Preference
import anystream.acquisition.decision.PreferenceCondition
import anystream.acquisition.decision.PreferenceEffect
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.QualityTier
import anystream.acquisition.decision.dvd
import anystream.acquisition.decision.includedProfiles
import anystream.acquisition.decision.item
import anystream.acquisition.decision.now
import anystream.acquisition.decision.profile
import anystream.acquisition.decision.web1080
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.release.AudioCodec
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.VideoCodec
import anystream.models.DownloadProtocol
import anystream.models.api.POLICY_WAIT_MINUTES_MAX
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private fun QualityProfile.itemOf(type: String): PolicyItem? = toPolicy().items.find { it.type == type }

/** Those that are never taken have a `!`. */
private fun QualityProfile.choicesOf(type: String): List<String>? =
    itemOf(type)?.choices?.map { if (it.isNever) "!${it.value}" else it.value }

private fun with(vararg preferences: Preference) = profile.copy(preferences = preferences.toList())

private fun preference(
    condition: PreferenceCondition,
    points: Int = 0,
    effect: PreferenceEffect = PreferenceEffect.PREFER,
) = Preference(conditions = listOf(condition), effect = effect, points = points)

class PolicyConversionTest :
    FunSpec({
        test("included profiles look like what they do") {
            includedProfiles.associate { it.name to it.choicesOf(PolicyType.PICTURE)?.first() } shouldBe
                mapOf("1080p" to "1080p", "4K" to "2160p", "720p" to "720p", "Any" to "2160p")
            includedProfiles.forEach { it.itemOf(PolicyType.LANGUAGE) shouldBe item("language", "original", points = 5) }
            profile.itemOf(PolicyType.PICTURE)?.missing shouldBe PolicyMissing.REPLACE_LATER
            profile.copy(targetTier = null).itemOf(PolicyType.PICTURE)?.missing shouldBe PolicyMissing.TAKE_OTHER
        }

        test("a policy stays as it is") {
            val policy = ReleasePolicy(listOf(item("picture", "720p"), item("from_a_newer_version", "a")))
            profile.withPolicy(policy, savedAt = now).toPolicy() shouldBe policy
        }

        test("sources that are apart stay apart") {
            val tiers = listOf(web1080, Quality(Resolution.P720, ReleaseSource.TV), Quality(Resolution.P1080, ReleaseSource.TV), dvd)
            profile
                .copy(tiers = tiers.map { QualityTier(setOf(it)) })
                .choicesOf(PolicyType.PICTURE) shouldBe listOf("1080p/web", "1080p/tv", "720p/tv", "sd")
        }

        test("languages and waits are carried over") {
            val chosen = profile.copy(audioLanguage = AudioLanguage.Chosen("deu"), waitMinutes = 90)
            chosen.choicesOf(PolicyType.LANGUAGE) shouldBe listOf("deu")
            chosen.copy(serverLanguage = "deu").choicesOf(PolicyType.LANGUAGE) shouldBe listOf("server")
            profile.copy(audioLanguage = AudioLanguage.Any).itemOf(PolicyType.LANGUAGE).shouldBeNull()
            chosen.toPolicy().waitMinutes shouldBe 90
            chosen.itemOf(PolicyType.PICTURE)?.missing shouldBe PolicyMissing.WAIT
            chosen.copy(waitMinutes = Int.MAX_VALUE).toPolicy().waitMinutes shouldBe POLICY_WAIT_MINUTES_MAX

            val usenet = profile.copy(preferredProtocol = DownloadProtocol.USENET, protocolWaitMinutes = 45)
            usenet.itemOf(PolicyType.PROTOCOL) shouldBe item("protocol", "usenet", "torrent", points = 1, missing = PolicyMissing.WAIT)
            usenet.toPolicy().waitMinutes shouldBe 45
        }

        test("simple preferences become items, and what was never taken stays that way") {
            val converted = with(
                preference(PreferenceCondition.OfVideoCodec(VideoCodec.H265), 100),
                preference(PreferenceCondition.OfVideoCodec(VideoCodec.AV1), effect = PreferenceEffect.NEVER),
                preference(
                    PreferenceCondition.OfHdr(setOf(HdrKind.DOLBY_VISION), isWithoutFallback = true),
                    -10_000,
                    PreferenceEffect.AVOID,
                ),
                preference(PreferenceCondition.OfAudio(AudioCodec.EAC3), effect = PreferenceEffect.REQUIRE),
                preference(PreferenceCondition.OfGroup("LYNX"), 50),
                preference(PreferenceCondition.OfGroup("FOX"), 75),
                preference(PreferenceCondition.OfWords("\\QDirector's Cut\\E"), 25),
            )
            converted.itemOf(PolicyType.CODEC) shouldBe item("codec", "hevc", "h264", "!av1", points = 4)
            converted.choicesOf(PolicyType.HDR) shouldBe listOf("!dv_only")
            converted.itemOf(PolicyType.AUDIO)?.missing shouldBe PolicyMissing.REFUSE
            converted.choicesOf(PolicyType.GROUP) shouldBe listOf("FOX", "LYNX")
            converted.choicesOf(PolicyType.WORDS) shouldBe listOf("Director's Cut")
        }

        test("what a policy can't say is left out") {
            with(
                preference(PreferenceCondition.OfWords("\\b(cam|ts)\\b"), effect = PreferenceEffect.NEVER),
                preference(PreferenceCondition.OfGroup("FOX", isNegated = true), 10),
                preference(PreferenceCondition.OfGroup("x".repeat(200)), 10),
                Preference(
                    conditions = listOf(PreferenceCondition.OfGroup("FOX"), PreferenceCondition.OfVideoCodec(VideoCodec.H264)),
                    effect = PreferenceEffect.PREFER,
                    points = 10,
                ),
            ).toPolicy().items.filter { it.type != PolicyType.PICTURE && it.type != PolicyType.LANGUAGE }.shouldBeEmpty()
        }
    })
