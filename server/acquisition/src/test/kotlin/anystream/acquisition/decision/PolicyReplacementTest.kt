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
import anystream.models.StreamEncoding
import anystream.models.api.PolicyMissing
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** A file with this release that was imported before. */
private fun QualityProfile.fileOf(
    name: String,
    streams: List<StreamEncoding> = emptyList(),
    original: String = "fra",
    followedGroup: String? = null,
): PresentFile {
    val grade = grading.grade(subject(name, original, streams = streams, source = null, isShow = true, followedGroup = followedGroup))
    return PresentFile(
        id = MediaLinkId(name),
        items = setOf(movieId),
        isBound = true,
        release = nameOf(name),
        tier = grade.tier,
        points = grade.points,
        importedAt = now - 1.days,
        score = grade.score,
    )
}

private fun QualityProfile.replaces(
    new: String,
    file: PresentFile,
    followedGroup: String? = null,
): List<RefusalReason?> {
    val grade = grading.grade(subject(new, "fra", isShow = true, followedGroup = followedGroup))
    return file.refusalsFor(Replacement(nameOf(new), grade, setOf(movieId)), this, now).map { it.reason }
}

private const val EPISODE = "Winter.Bakery.S02E05"

class PolicyReplacementTest :
    FunSpec({
        context("a file is replaced") {
            test("by a release that is better in what is replaced later") {
                val file = showPolicy.fileOf("$EPISODE.720p.WEB-DL.DDP5.1.H.264-FOX")
                showPolicy.replaces("$EPISODE.1080p.WEB-DL.DDP5.1.H.264-OWL", file).shouldBeEmpty()
                showPolicy.replaces("$EPISODE.720p.WEB-DL.DUAL.DDP5.1.H.264-OWL", file).shouldBeEmpty()
            }

            test("not only for the codec or the sound") {
                val file = showPolicy.fileOf("$EPISODE.1080p.WEB-DL.AAC2.0.H.264-FOX")
                showPolicy.replaces("$EPISODE.1080p.WEB-DL.DDP5.1.AV1-FOX", file) shouldContainExactly listOf(RefusalReason.FILE_AS_GOOD)
            }

            test("not by a worse picture, whatever else is better") {
                val file = showPolicy.fileOf("$EPISODE.1080p.WEB-DL.H.264-OWL", followedGroup = "FOX")
                showPolicy.replaces("$EPISODE.720p.WEB-DL.DUAL.DDP5.1.AV1-FOX", file, "FOX") shouldContainExactly
                    listOf(RefusalReason.FILE_AS_GOOD)
                // The policy wants it, but it's still less.
                val small = policyOf(item(PolicyType.PICTURE, "720p", "1080p", missing = PolicyMissing.REPLACE_LATER))
                small.replaces("$EPISODE.720p.WEB-DL.H.264-A", small.fileOf("$EPISODE.1080p.WEB-DL.H.264-A")) shouldContainExactly
                    listOf(RefusalReason.FILE_AS_GOOD)
            }

            test("by the group of its season") {
                val file = showPolicy.fileOf("$EPISODE.1080p.WEB-DL.DUAL.DDP5.1.H.264-OWL", followedGroup = "FOX")
                showPolicy.replaces("$EPISODE.1080p.WEB-DL.DUAL.DDP5.1.H.264-FOX", file, "FOX").shouldBeEmpty()
                showPolicy.replaces("$EPISODE.1080p.WEB-DL.DUAL.DDP5.1.H.264-LYNX", file, "FOX") shouldContainExactly
                    listOf(RefusalReason.FILE_AS_GOOD)
            }

            test("never for something that isn't known") {
                val policy = policyOf(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                val unknown = policy.fileOf("$EPISODE.1080p.WEB-DL-A")
                policy.replaces("$EPISODE.1080p.WEB-DL.H.265-B", unknown) shouldContain RefusalReason.FILE_AS_GOOD
                val h264 = policy.fileOf("$EPISODE.1080p.WEB-DL.H.264-A")
                policy.replaces("$EPISODE.1080p.WEB-DL-B", h264) shouldContain RefusalReason.FILE_AS_GOOD
            }

            test("not when it has a better source that the policy says nothing about") {
                val remux = "$EPISODE.1080p.BluRay.Remux.AVC-A"
                val new = "$EPISODE.1080p.WEB-DL.H.265-B"
                val picture = policyOf(
                    item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER),
                    item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REPLACE_LATER),
                )
                picture.replaces(new, picture.fileOf(remux)) shouldContain RefusalReason.FILE_AS_GOOD
                val codec = policyOf(item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REPLACE_LATER))
                codec.replaces(new, codec.fileOf(remux)) shouldContain RefusalReason.FILE_AS_GOOD
            }

            test("by a correction of the same quality") {
                val file = showPolicy.fileOf("$EPISODE.1080p.WEB-DL.DUAL.DDP5.1.H.264-FOX")
                showPolicy.replaces("$EPISODE.PROPER.1080p.WEB-DL.DUAL.DDP5.1.H.264-OWL", file).shouldBeEmpty()
                showPolicy.replaces("$EPISODE.REPACK.1080p.WEB-DL.DUAL.DDP5.1.H.264-OWL", file) shouldContain
                    RefusalReason.CORRECTION_OF_OTHER_GROUP
                showPolicy.replaces("$EPISODE.PROPER.1080p.WEB-DL.DDP5.1.H.264-OWL", file) shouldContain RefusalReason.FILE_AS_GOOD
                // Nobody knows whether it has the same.
                showPolicy.replaces("$EPISODE.PROPER.1080p.WEB-DL-OWL", file) shouldContain RefusalReason.FILE_AS_GOOD
            }

            test("by a correction of its own group whose name says less") {
                val file = showPolicy.fileOf("$EPISODE.1080p.WEB-DL.DDP5.1.H.264-FOX")
                showPolicy.replaces("$EPISODE.REPACK.1080p.WEB-DL.H.264-fox", file).shouldBeEmpty()
                showPolicy.replaces("$EPISODE.PROPER.1080p.WEB-DL.H.264-OWL", file) shouldContain RefusalReason.FILE_AS_GOOD
                // It says that it has less.
                showPolicy.replaces("$EPISODE.REPACK.1080p.WEB-DL.AAC2.0.H.264-FOX", file) shouldContain RefusalReason.FILE_AS_GOOD
            }

            test("only by the group that a person has asked for") {
                val policy = policyOf(
                    item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER),
                    item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER),
                    item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = PolicyMissing.WAIT),
                )
                val file = policy.fileOf("$EPISODE.1080p.WEB-DL.H.264-OWL", followedGroup = "FOX").copy(followedGroup = "FOX")
                val asked = file.copy(importedAt = now - 100.days, replaceRequestedAt = now - 1.days)
                for ((name, isBrought) in listOf("H.265-LYNX" to false, "H.265-FOX" to true, "H.264-fox" to true)) {
                    policy.replaces("$EPISODE.1080p.WEB-DL.$name", file, "FOX").shouldBeEmpty()
                    policy.replaces("$EPISODE.1080p.WEB-DL.$name", asked, "FOX") shouldBe
                        if (isBrought) emptyList() else listOf(RefusalReason.FILE_AS_GOOD)
                }
                // One that has come since then can be improved like all others.
                policy.replaces("$EPISODE.1080p.WEB-DL.H.265-LYNX", asked.copy(importedAt = now), "FOX").shouldBeEmpty()
            }

            test("by any better one once somebody has asked for that after the group") {
                val policy = policyOf(
                    item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER),
                    item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = PolicyMissing.WAIT),
                )
                val asked = policy
                    .fileOf("$EPISODE.1080p.WEB-DL.H.264-OWL", followedGroup = "FOX")
                    .copy(followedGroup = "FOX", importedAt = now - 300.days, replaceRequestedAt = now - 15.days)
                val better = "$EPISODE.1080p.WEB-DL.H.265-LYNX"
                for ((days, isReplaced) in listOf(1 to true, 16 to false)) {
                    val reasons = if (isReplaced) emptyList() else listOf(RefusalReason.FILE_AS_GOOD)
                    policy.copy(policyReplacedAt = now - days.days).replaces(better, asked, "FOX") shouldBe reasons
                    policy.replaces(better, asked.copy(ownSince = now - days.days), "FOX") shouldBe reasons
                }
            }

            test("not by a flat one when it's in 3D") {
                val policy = policyOf(item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER))
                val file = policy.fileOf("$EPISODE.3D.1080p.BluRay.H.264-A")
                val new = "$EPISODE.1080p.BluRay.H.265-B"
                policy.replaces(new, file) shouldContainExactly listOf(RefusalReason.FILE_HAS_OTHER_EDITION)
                val tiers = profile.copy(targetTier = 0)
                tiers.replaces(new, file.copy(tier = 9, score = null)) shouldNotContain RefusalReason.FILE_HAS_OTHER_EDITION
            }
        }

        context("a file is finished") {
            val file = showPolicy.fileOf("$EPISODE.1080p.WEB-DL.DDP5.1.H.264-FOX")

            fun isFinished(
                profile: QualityProfile,
                file: PresentFile,
            ) = profile.grading.isFinished(file, file.importedAt, now)

            test("once everything that is replaced later is there") {
                isFinished(showPolicy, file) shouldBe false
                isFinished(showPolicy, showPolicy.fileOf("$EPISODE.1080p.WEB-DL.DUAL.H.264-FOX")) shouldBe true
                val other = showPolicy.fileOf("$EPISODE.1080p.WEB-DL.DUAL.H.264-OWL", followedGroup = "FOX")
                isFinished(showPolicy, other) shouldBe false
            }

            test("after the days of the policy") {
                isFinished(showPolicy, file.copy(importedAt = now - 29.days)) shouldBe false
                isFinished(showPolicy, file.copy(importedAt = now - 30.days)) shouldBe true
            }

            test("when it's older than the policy, until somebody wants to have it replaced") {
                val saved = showPolicy.withPolicy(showPolicy.policy!!, savedAt = now)
                isFinished(saved, file) shouldBe true
                saved.replaces("$EPISODE.1080p.WEB-DL.DUAL.DDP5.1.H.264-OWL", file) shouldContain RefusalReason.TARGET_REACHED
                saved.replaces("$EPISODE.PROPER.1080p.WEB-DL.DDP5.1.H.264-FOX", file).shouldBeEmpty()
                isFinished(saved, file.copy(importedAt = now + 1.minutes)) shouldBe false
            }

            test("with another time to look for better ones when somebody wants to have older files replaced") {
                val old = file.copy(importedAt = now - 100.days)
                val replaced = showPolicy.copy(policySavedAt = null, policyReplacedAt = now)
                isFinished(showPolicy, old) shouldBe true
                isFinished(replaced, old) shouldBe false
                replaced.grading.isFinished(old, old.importedAt, now + 29.days) shouldBe false
                replaced.grading.isFinished(old, old.importedAt, now + 30.days) shouldBe true
            }

            test("a policy that replaces nothing keeps all files") {
                val policy = policyOf(item(PolicyType.PICTURE, "1080p", "720p"))
                policy.replaces("$EPISODE.1080p.WEB-DL.H.264-A", policy.fileOf("$EPISODE.720p.WEB-DL.H.264-A")) shouldContainExactly
                    listOf(RefusalReason.UPGRADES_OFF)
            }
        }

        // All kinds of releases, also with names that say little and with files that have something else than their name.
        test("no order of releases leads back to one that was replaced") {
            val policy = policyOf(
                item(PolicyType.PICTURE, "1080p", "720p", points = 10, missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.LANGUAGE, "original+server", "original", "server", points = 5, missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.CODEC, "av1", "hevc", "h264", points = 7, missing = PolicyMissing.WAIT),
                item(PolicyType.SPEAKERS, "5.1", "stereo", points = 4),
                item(PolicyType.GROUP, "FOX", "OWL", points = 3, missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.SITE, "site", points = 20, missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.FREELEECH, "yes", "no", points = 20, missing = PolicyMissing.REPLACE_LATER),
            )
            val names = listOf("1080p", "720p").flatMap { resolution ->
                listOf("", ".DUAL", ".MULTi", ".ENGLISH").flatMap { language ->
                    listOf("", ".AV1", ".x265", ".x264").flatMap { codec ->
                        listOf("", ".AAC2.0", ".DDP5.1").map { sound ->
                            val group = listOf("FOX", "OWL", "LYNX")[(language.length + codec.length + sound.length) % 3]
                            "$EPISODE$language.$resolution.WEB-DL$sound$codec-$group"
                        }
                    }
                }
            }
            val measured = listOf(
                emptyList(),
                listOf(video("h264"), sound("fre", channels = 2)),
                listOf(video("hevc", height = 720), sound("fre"), sound("eng")),
                listOf(video("av1"), sound(null)),
            )
            val files = names.flatMap { name -> measured.map { policy.fileOf(name, it) } }
            val scores = files.map { it.score!! }
            val better = scores.map { new -> scores.map { old -> new.improves(old) } }

            better.indices.forEach { index -> better[index][index] shouldBe false }
            // Each step has to lead to more points than the one before had at most, so a circle is impossible.
            var count = 0
            for (new in scores.indices) {
                for (old in scores.indices) {
                    if (!better[new][old]) continue
                    count++
                    better[old][new] shouldBe false
                    scores[old].points shouldBeLessThan scores[new].points
                }
            }
            (count > 1000) shouldBe true
        }

        context("a release") {
            fun episodeOf(
                name: String,
                minutesAgo: Int = 0,
                followedGroup: String? = "FOX",
                profile: QualityProfile = showPolicy,
            ): ReleaseDecision {
                val release = nameOf(name)
                val candidate = episodeRelease(1).run { copy(name = release.copy(episodes = this.name!!.episodes)) }
                val wanted = wantedShow(episode(1).copy(followedGroup = followedGroup)).copy(originalLanguage = "fra")
                return decide(candidate, wanted, profile, state.copy(firstFoundAt = now - minutesAgo.minutes))
            }

            test("waits only for what is worth it") {
                episodeOf("$EPISODE.1080p.WEB-DL.H.264-FOX").isAccepted shouldBe true
                val other = episodeOf("$EPISODE.1080p.WEB-DL.DUAL.AV1-OWL")
                other.reasons shouldContainExactly listOf(RefusalReason.WAITING_FOR_BETTER)
                other.waitsUntil shouldBe now + 10.minutes
                episodeOf("$EPISODE.1080p.WEB-DL.DUAL.AV1-OWL", minutesAgo = 10).isAccepted shouldBe true
                episodeOf("$EPISODE.1080p.WEB-DL.DUAL.AV1-OWL", followedGroup = null).isAccepted shouldBe true
            }

            test("is refused with the reason that fits") {
                val policy = policyOf(
                    item(PolicyType.PICTURE, "1080p"),
                    item(PolicyType.LANGUAGE, "original"),
                    item(PolicyType.CODEC, "hevc", "!av1"),
                )

                fun reasonsOf(name: String) = episodeOf(name, profile = policy).refusals.map { Triple(it.reason, it.actual, it.expected) }
                reasonsOf("$EPISODE.720p.WEB-DL.H.264-A") shouldContainExactly
                    listOf(Triple(RefusalReason.QUALITY_NOT_WANTED, "720p WEB-DL", null))
                reasonsOf("$EPISODE.GERMAN.1080p.WEB-DL.H.264-A") shouldContainExactly
                    listOf(Triple(RefusalReason.OTHER_LANGUAGE, "deu", "fra"))
                reasonsOf("$EPISODE.1080p.WEB-DL.AV1-A") shouldContainExactly
                    listOf(Triple(RefusalReason.REFUSED_BY_POLICY, "AV1", "Video codec"))
                reasonsOf("$EPISODE.H.264-A").map { it.first } shouldContain RefusalReason.QUALITY_UNKNOWN
            }

            test("is left to a person when its name doesn't say enough") {
                val policy = policyOf(item(PolicyType.CODEC, "hevc", missing = PolicyMissing.REFUSE))
                episodeOf("$EPISODE.1080p.WEB-DL-A", profile = policy).run {
                    reasons shouldContainExactly listOf(RefusalReason.UNKNOWN_FOR_POLICY)
                    isSuitable shouldBe true
                    refusals.areAllPassing() shouldBe true
                }
            }

            test("comes first with enough seeders, then with the most points") {
                fun rank(vararg releases: Pair<String, Int>): List<String?> {
                    val decisions = releases.map { (name, seeders) ->
                        val release = movieRelease(nameOf(name)).copy(seeders = seeders)
                        ReleaseRules.decide(release, wantedMovie, showPolicy, state)
                    }
                    return decisions.sortedWith(ReleaseRanking(showPolicy, wantedMovie, now)).map { it.candidate.name?.group }
                }
                rank(
                    "Alien.1979.1080p.WEB-DL.DDP5.1.AV1-RARE" to 1,
                    "Alien.1979.720p.WEB-DL.DDP5.1.AV1-SMALL" to 500,
                    "Alien.1979.1080p.WEB-DL.DDP5.1.H.264-LATE" to 5,
                    "Alien.1979.REPACK.1080p.WEB-DL.DDP5.1.H.264-FIXED" to 5,
                    "Alien.1979.1080p.WEB-DL.DDP5.1.AV1-BEST" to 5,
                ) shouldBe listOf("BEST", "FIXED", "LATE", "SMALL", "RARE")
            }
        }

        test("a download that is better isn't started twice, except for a person") {
            val name = "Alien.1979.720p.WEB-DL.H.264-A"
            val grade = showPolicy.grading.grade(subject(name))
            val download = ActiveDownload(grade.tier, grade.points, nameOf(name), score = grade.score)
            val wanted = wantedMovie.copy(items = listOf(movieItem.copy(downloads = listOf(download))))
            val better = movieRelease(nameOf("Alien.1979.1080p.WEB-DL.H.264-A"))
            decide(better, wanted, showPolicy).reasons shouldContain RefusalReason.ALREADY_DOWNLOADING
            val ofPerson = state.copy(chosenBy = ChosenBy.PERSON)
            decide(better, wanted, showPolicy, ofPerson).reasons shouldNotContain RefusalReason.ALREADY_DOWNLOADING
        }

        test("single episodes are only better than a pack in what is worth another download") {
            fun score(name: String) = showPolicy.grading.grade(subject(name, "fra", isShow = true))
            val pack = score("Winter.Bakery.S02.720p.WEB-DL.DDP5.1.H.264-FOX")
            score("$EPISODE.1080p.WEB-DL.DDP5.1.H.264-FOX").isBetterThanPack(pack) shouldBe true
            score("$EPISODE.720p.WEB-DL.DDP5.1.AV1-FOX").isBetterThanPack(pack) shouldBe false
        }

        test("what older versions read is close to the policy") {
            showPolicy.run {
                tiers.map { it.qualities.first() } shouldBe listOf(web1080, web720)
                tierOf(tv1080) shouldBe 0
                targetTier shouldBe 0
                audioLanguage shouldBe AudioLanguage.Original
                waitMinutes shouldBe 10
            }
            val policy =
                policyOf(item(PolicyType.LANGUAGE, "original+deu", "deu"), item(PolicyType.GROUP, "!BAD", "GOOD"), waitMinutes = 60)
            policy.run {
                targetTier.shouldBeNull()
                audioLanguage shouldBe AudioLanguage.Chosen("deu")
                waitMinutes shouldBe 0
                preferences.map { it.effect } shouldBe listOf(PreferenceEffect.NEVER, PreferenceEffect.PREFER)
            }
        }

        test("the catalog has a name for each choice of its items") {
            for (info in PolicyItems("eng").all) {
                withClue(info.type) {
                    val known = info.choices.map { it.value }
                    known.distinct() shouldBe known
                    info.item.type shouldBe info.type
                    (info.item.choices.map { it.value } - known).shouldBeEmpty()
                }
            }
        }
    })
