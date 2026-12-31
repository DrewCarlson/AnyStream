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

import anystream.acquisition.release.ReleaseLanguages
import anystream.acquisition.release.Revision
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.orNull
import io.kotest.property.checkAll
import kotlin.math.sign
import kotlin.time.Duration.Companion.days

private val base = movieRelease()
private val usenet = base.copy(protocol = DownloadProtocol.USENET, seeders = null)
private val ranking = ReleaseRanking(profile, wantedMovie, now)

private fun decision(
    candidate: ReleaseCandidate = base,
    tier: Int? = 0,
    points: Int = 0,
) = ReleaseDecision(candidate, emptyList(), tier, points, items = setOf(movieId))

private fun ReleaseCandidate.withRevision(revision: Revision) = copy(name = name!!.copy(revision = revision))

/** Also when both change places. */
private infix fun ReleaseDecision.shouldWinAgainst(other: ReleaseDecision) {
    ranking.compare(this, other).sign shouldBe -1
    ranking.compare(other, this).sign shouldBe 1
}

/** Few different values, so that many steps are equal and the later ones are reached. */
private val decisions = arbitrary {
    val isTorrent = Arb.boolean().bind()
    val candidate = base.copy(
        providerId = Arb.element("a", "b").bind(),
        releaseId = Arb.int(0..5).bind().toString(),
        protocol = if (isTorrent) DownloadProtocol.TORRENT else DownloadProtocol.USENET,
        name = movieName
            .copy(
                revision = Revision(Arb.int(1..2).bind(), Arb.int(0..1).bind(), Arb.boolean().bind()),
                languages = Arb.element(ReleaseLanguages(), english, ReleaseLanguages(setOf("deu"))).bind(),
                quality = Arb.element(web1080, web720, dvd).bind(),
            ).takeIf { Arb.int(0..9).bind() > 0 },
        sizeBytes = Arb.element(0L, GB, 2 * GB, 9 * GB).orNull().bind(),
        publishedAt = Arb.element(now - 1.days, now - 400.days).orNull().bind(),
        grabs = Arb.element(0, 10, 100).orNull().bind(),
        seeders = if (isTorrent) Arb.element(0, 2, 3, 40, 300).orNull().bind() else null,
        provider = ProviderRules(priority = Arb.element(1, 25).bind()),
    )
    ReleaseDecision(
        candidate = candidate,
        refusals = decide(candidate).refusals.filter { Arb.boolean().bind() },
        tier = Arb.int(0..2).orNull().bind(),
        points = Arb.element(-50, 0, 25).bind(),
        items = setOf(movieId),
        skippedItems = Arb.element(emptySet<MetadataId>(), setOf(movieId)).bind(),
    )
}

@OptIn(ExperimentalKotest::class)
class ReleaseRankingTest :
    FunSpec({
        test("accepted releases come before refused ones") {
            val refused = decide(base.copy(isBlocked = true))
            decision(tier = 3) shouldWinAgainst refused
        }

        test("1. the tier") {
            decision(base.copy(seeders = 1), tier = 0) shouldWinAgainst decision(base.withRevision(Revision(3)), tier = 1, points = 500)
            decision(tier = 5) shouldWinAgainst decision(tier = null)
        }

        test("2. at least 3 seeders") {
            decision(base.copy(seeders = 3)) shouldWinAgainst decision(base.copy(seeders = 2).withRevision(Revision(2)), points = 500)
            decision(base.copy(seeders = 1)) shouldWinAgainst decision(base.copy(seeders = null, releaseId = "z"))
            // Usenet doesn't need other people.
            decision(usenet) shouldWinAgainst decision(base.copy(seeders = 2), points = 500)
        }

        test("3. the revision") {
            val good = base.copy(name = movieName.copy(languages = english))
            decision(base.withRevision(Revision(2))) shouldWinAgainst decision(good, points = 500)
            decision(base.withRevision(Revision(1, real = 1))) shouldWinAgainst decision(base.withRevision(Revision(3)))
        }

        test("4. the wanted language") {
            val german = base.copy(name = movieName.copy(languages = ReleaseLanguages(setOf("deu"))))
            decision(base) shouldWinAgainst decision(german, points = 500)
        }

        test("a name that says nothing about languages is as good as one with several") {
            val several = base.copy(name = movieName.copy(languages = ReleaseLanguages(hasSeveral = true)), seeders = 22)
            for (language in listOf("eng", null)) {
                val order = ReleaseRanking(profile, wantedMovie.copy(originalLanguage = language), now)
                order.compare(decision(base.copy(seeders = 84)), decision(several)).sign shouldBe -1
            }
        }

        test("a stated language comes before an assumed one when the title isn't English") {
            fun release(
                languages: ReleaseLanguages,
                multiLanguages: Set<String> = emptySet(),
            ) = decision(
                base.copy(
                    name = movieName.copy(languages = languages),
                    seeders = 60,
                    provider = ProviderRules(multiLanguages = multiLanguages),
                ),
            )
            val nothing = decision(base.copy(seeders = 260))
            for (language in listOf("fra", "jpn")) {
                for (wantedLanguage in listOf(AudioLanguage.Original, AudioLanguage.Chosen(language))) {
                    val order = ReleaseRanking(
                        profile.copy(audioLanguage = wantedLanguage),
                        wantedMovie.copy(originalLanguage = language),
                        now,
                    )
                    order.compare(release(ReleaseLanguages(setOf(language))), nothing).sign shouldBe -1
                    order.compare(release(ReleaseLanguages(hasOriginal = true)), nothing).sign shouldBe -1
                    order.compare(release(ReleaseLanguages(hasSeveral = true), setOf(language)), nothing).sign shouldBe -1
                    // It only says that there are several, so the seeders decide.
                    order.compare(nothing, release(ReleaseLanguages(hasSeveral = true))).sign shouldBe -1
                    // The language is worth more than points, but a wrong one is worse than none.
                    order.compare(release(ReleaseLanguages(setOf(language))), nothing.copy(points = 500)).sign shouldBe -1
                    order.compare(nothing, release(ReleaseLanguages(setOf("deu")))).sign shouldBe -1
                }
            }
        }

        test("5. the points") {
            decision(base.copy(seeders = 3), points = 1) shouldWinAgainst decision(base.copy(seeders = 500))
        }

        test("a preferred protocol only decides between equally good ones") {
            val prefers = ReleaseRanking(profile.copy(preferredProtocol = DownloadProtocol.USENET), wantedMovie, now)
            val old = usenet.copy(publishedAt = now - 2000.days)
            prefers.compare(decision(old), decision(base.copy(seeders = 500))).sign shouldBe -1
            prefers.compare(decision(old), decision(base, points = 1)).sign shouldBe 1
            ranking.compare(decision(old), decision(base.copy(seeders = 500))).sign shouldBe 1
        }

        test("6. the number of wanted episodes") {
            val show = wantedShow(episode(1), episode(2), episode(3))
            val order = ReleaseRanking(profile, show, now)
            val pack = decide(seasonPack(1..3).copy(seeders = 3), show)
            val single = decide(episodeRelease(1).copy(seeders = 500), show)
            order.compare(pack, single).sign shouldBe -1
            // Those that are left out don't count.
            order.compare(pack.copy(skippedItems = setOf(episodeId(1), episodeId(2))), single).sign shouldBe 1
        }

        test("7. the seeders in steps") {
            decision(base.copy(seeders = 50, provider = ProviderRules(priority = 50))) shouldWinAgainst decision(base.copy(seeders = 49))
            // 200 aren't better than 60.
            decision(base.copy(seeders = 60, provider = ProviderRules(priority = 1))) shouldWinAgainst decision(base.copy(seeders = 200))
        }

        test("Usenet releases by age and grabs, between few and very many seeders") {
            val fresh = decision(usenet)
            val old = decision(usenet.copy(publishedAt = now - 2000.days))
            fresh shouldWinAgainst old
            decision(old.candidate.copy(grabs = 100, provider = ProviderRules(priority = 1))) shouldWinAgainst fresh
            old shouldWinAgainst decision(base.copy(seeders = 9))
            decision(base.copy(seeders = 300)) shouldWinAgainst fresh
        }

        test("8. the priority of the provider") {
            // The preferred size is 4.5 GB.
            decision(base.copy(provider = ProviderRules(priority = 1), sizeBytes = 12 * GB)) shouldWinAgainst
                decision(base.copy(sizeBytes = 4_500_000_000))
        }

        test("9. the distance from the preferred size") {
            val ideal = decision(base.copy(sizeBytes = 4_500_000_000, seeders = 10))
            ideal shouldWinAgainst decision(base.copy(sizeBytes = 6 * GB, seeders = 40))
            ideal shouldWinAgainst decision(base.copy(sizeBytes = 3 * GB, seeders = 40))
            decision(base.copy(sizeBytes = 12 * GB)) shouldWinAgainst decision(base.copy(sizeBytes = null))
        }

        test("for a policy, only subtitles in other languages are worse than fewer points, but not than no seeders") {
            val foreign = "Alien.1979.VOSTFR.1080p.WEB-DL.x265-GROUP"
            val usual = "Alien.1979.JAPANESE.1080p.WEB-DL.x264-GROUP"

            fun best(
                policy: QualityProfile,
                seeders: Int = 20,
                original: String? = "jpn",
            ): String? {
                val wanted = wantedMovie.copy(originalLanguage = original)
                return listOf(base.copy(name = nameOf(foreign)), base.copy(name = nameOf(usual), seeders = seeders))
                    .map { decide(it, wanted, policy) }
                    .minWith(ReleaseRanking(policy, wanted, now))
                    .candidate.name
                    ?.name
            }
            val codec = item(PolicyType.CODEC, "hevc", "h264")
            best(policyOf(codec)) shouldBe usual
            best(policyOf(codec), seeders = 0) shouldBe foreign
            best(policyOf(codec), original = null) shouldBe foreign
            // Then its points say it.
            best(policyOf(codec, item(PolicyType.SUBTITLES, "fra"))) shouldBe foreign
        }

        test("equal releases have the same order each time") {
            decision(base.copy(releaseId = "a")) shouldWinAgainst decision(base.copy(releaseId = "b"))
            decision(base.copy(providerId = "a", releaseId = "b")) shouldWinAgainst decision(base.copy(providerId = "b", releaseId = "a"))
            ranking.compare(decision(), decision()) shouldBe 0
        }

        val config = PropTestConfig(seed = 20261227)

        test("the order is the same from both sides") {
            checkAll(2000, config, decisions, decisions) { a, b ->
                ranking.compare(a, b).sign shouldBe -ranking.compare(b, a).sign
                ranking.compare(a, a) shouldBe 0
                if (ranking.compare(a, b) == 0) {
                    (a.candidate.providerId to a.candidate.releaseId) shouldBe (b.candidate.providerId to b.candidate.releaseId)
                }
            }
        }

        test("the order has no circles") {
            checkAll(5000, config, decisions, decisions, decisions) { a, b, c ->
                val (first, second, third) = listOf(a, b, c).sortedWith(ranking)
                (ranking.compare(first, second) <= 0) shouldBe true
                (ranking.compare(second, third) <= 0) shouldBe true
                (ranking.compare(first, third) <= 0) shouldBe true
                // Equal ones behave the same towards a third.
                if (ranking.compare(a, b) == 0) ranking.compare(a, c).sign shouldBe ranking.compare(b, c).sign
            }
        }

        test("the best release doesn't depend on the order of the providers") {
            checkAll(200, config, Arb.list(decisions, 2..30)) { list ->
                val best = list.minWith(ranking)
                ranking.compare(list.shuffled().minWith(ranking), best) shouldBe 0
                ranking.compare(list.reversed().sortedWith(ranking).first(), best) shouldBe 0
            }
        }
    })
