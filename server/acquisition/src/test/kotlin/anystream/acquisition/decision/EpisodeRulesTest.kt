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

import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseName
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.RefusalReason
import anystream.models.api.PolicyMissing
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** What happens to each episode when nobody has picked the release. */
class EpisodeRulesTest :
    FunSpec({
        val searchNow = state.copy(chosenBy = ChosenBy.SEARCH_NOW)
        val byHand = state.copy(chosenBy = ChosenBy.PERSON)

        val reasons: Map<RefusalReason, (WantedItemState) -> WantedItemState> = mapOf(
            RefusalReason.NOT_MONITORED to { it.copy(isMonitored = false) },
            RefusalReason.FILE_GONE to { it.copy(isFileGone = true) },
            RefusalReason.UNKNOWN_FILE to { it.copy(hasUnknownFile = true) },
            RefusalReason.FILE_KEPT to { it.copy(keepsFile = true) },
            RefusalReason.FILE_NOT_BOUND to { it.copy(isFileUnclear = true) },
            RefusalReason.TOO_MANY_ATTEMPTS to { it.copy(hasTooManyAttempts = true) },
            RefusalReason.AUTOMATIC_DOWNLOADS_OFF to { it.copy(isOnlySuggested = true) },
        )

        for ((reason, change) in reasons) {
            test("a pack leaves out an episode with $reason") {
                val show = wantedShow(episode(1), episode(2), episode(3), change(episode(4)), searched = setOf(episodeId(1)))
                decide(seasonPack(1..4), show).run {
                    refusals.shouldBeEmpty()
                    skippedItems shouldBe setOf(episodeId(4))
                    isPack shouldBe true
                }
                // A person sees everything that is in it.
                decide(seasonPack(1..4), show, state = byHand).skippedItems.shouldBeEmpty()
            }

            test("one file with two episodes is refused for $reason of one of them") {
                val show = wantedShow(episode(1), change(episode(2)), searched = setOf(episodeId(1)))
                decide(episodeRelease(1, 2), show).run {
                    this.reasons shouldContain reason
                    isPack shouldBe false
                }
                decide(episodeRelease(1, 2), show, state = byHand).isAccepted shouldBe true
            }
        }

        test("a person can choose episodes that have files, which stay until the person agrees") {
            val own = { number: Int -> episodeFile(number).copy(isBound = false) }
            val show = wantedShow(episode(1), episode(2, own(2)), episode(3, own(3)), episode(4, own(4)))
            decide(seasonPack(1..4), show).reasons shouldContain RefusalReason.TOO_MANY_EPISODES
            decide(seasonPack(1..4), show, state = byHand).run {
                isAccepted shouldBe true
                skippedItems shouldBe setOf(episodeId(2), episodeId(3), episodeId(4))
            }
            decide(seasonPack(1..4), show, state = byHand.copy(agreedFiles = setOf(own(3).id))).run {
                isAccepted shouldBe true
                skippedItems shouldBe setOf(episodeId(2), episodeId(4))
            }
            // The server itself never gets it that way.
            decide(episodeRelease(3), show, state = searchNow.copy(agreedFiles = setOf(own(3).id))).reasons shouldContain
                RefusalReason.FILE_NOT_BOUND
        }

        context("a pack for a season with files of several groups") {
            val policy = policyOf(
                item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = PolicyMissing.WAIT),
            )

            fun fileOf(
                number: Int,
                group: String,
                followedGroup: String,
            ): PresentFile {
                val name = ReleaseName(name = "present", quality = web1080, group = group)
                val grade = policy.grading.grade(PreferenceSubject(name, isShow = true, followedGroup = followedGroup))
                return episodeFile(number, quality = web1080).copy(
                    release = name,
                    points = grade.points,
                    score = grade.score,
                    followedGroup = followedGroup,
                )
            }

            /** From before, a stand-in and a missing one. */
            val show = wantedShow(
                episode(1, fileOf(1, "LYNX", followedGroup = "LYNX")).copy(followedGroup = "LYNX"),
                episode(2, fileOf(2, "OWL", followedGroup = "FOX")).copy(followedGroup = "FOX"),
                episode(3).copy(followedGroup = "FOX"),
            )

            fun decideFor(group: String): ReleaseDecision {
                val pack = seasonPack(1..3).run { copy(name = name!!.copy(group = group)) }
                return decide(pack, show, policy, state.copy(firstFoundAt = now))
            }

            test("the followed group brings what is missing and replaces the stand-in, but not what is from before") {
                decideFor("FOX").run {
                    refusals.shouldBeEmpty()
                    skippedItems shouldBe setOf(episodeId(1))
                }
            }

            test("the group from before is another one for what is missing") {
                for (group in listOf("LYNX", "OWL")) {
                    decideFor(group).run {
                        refusals.map { it.reason } shouldContain RefusalReason.WAITING_FOR_BETTER
                        skippedItems shouldBe setOf(episodeId(1), episodeId(2))
                    }
                }
            }
        }

        test("a file that is as good and a release that had it before count for each episode") {
            val show = wantedShow(episode(1), episode(2), episode(3, episodeFile(3, quality = web1080)), episode(4))
            val pack = seasonPack(1..4).copy(importedItems = setOf(episodeId(3)), downloadedItems = setOf(episodeId(4)))
            decide(pack, show).run {
                isAccepted shouldBe true
                skippedItems shouldBe setOf(episodeId(3), episodeId(4))
            }
            decide(pack, show.copy(searchedItems = setOf(episodeId(4)))).reasons shouldContain RefusalReason.ALREADY_DOWNLOADED
        }

        test("episodes that the gate forbids are left out") {
            val show = wantedShow(episode(1), episode(2), episode(3), episode(4))
            decide(seasonPack(1..4), show.copy(excludedItems = setOf(episodeId(2)))).skippedItems shouldBe setOf(episodeId(2))
            val most = setOf(episodeId(1), episodeId(2), episodeId(3))
            decide(seasonPack(1..4), show.copy(excludedItems = most)).reasons shouldContain RefusalReason.TOO_MANY_EPISODES
        }

        test("search now takes an unmonitored episode only when nothing speaks against it") {
            val other = episode(2).copy(isMonitored = false)
            val searched = setOf(episodeId(1))
            val show = wantedShow(episode(1), other, searched = searched)
            decide(episodeRelease(1, 2), show, state = searchNow).isAccepted shouldBe true
            decide(episodeRelease(1, 2), show).reasons shouldContain RefusalReason.NOT_MONITORED
            val deleted = wantedShow(episode(1), other.copy(isFileGone = true), searched = searched)
            decide(episodeRelease(1, 2), deleted, state = searchNow).reasons shouldContain RefusalReason.FILE_GONE
            // In a pack it can be left out.
            decide(seasonPack(1..2), show, state = searchNow).skippedItems shouldBe setOf(episodeId(2))
            decide(episodeRelease(2), wantedShow(episode(1), other), state = searchNow).isAccepted shouldBe true
        }

        test("the file of an episode with another number by now only makes room when it was searched itself") {
            val renumbered = episode(2, episodeFile(2)).copy(isRenumbered = true)
            val show = wantedShow(episode(1), renumbered, episode(3).copy(isRenumbered = true), searched = setOf(episodeId(1)))
            for (state in listOf(state, searchNow)) {
                decide(seasonPack(1..3), show, state = state).skippedItems shouldBe setOf(episodeId(2))
                decide(episodeRelease(1, 2), show, state = state).reasons shouldContain RefusalReason.EPISODE_RENUMBERED
            }
            decide(seasonPack(1..3), show, state = byHand).skippedItems.shouldBeEmpty()
            decide(episodeRelease(2), show.copy(searchedItems = setOf(episodeId(2))), state = searchNow).isAccepted shouldBe true
        }

        test("suggestions are never mixed with what may start") {
            val suggested = episode(2).copy(isOnlySuggested = true)
            val show = wantedShow(episode(1), suggested, searched = setOf(episodeId(1)))
            decide(seasonPack(1..2), show).skippedItems shouldBe setOf(episodeId(2))
            decide(seasonPack(1..2), show.copy(searchedItems = setOf(episodeId(2)))).run {
                isAccepted shouldBe true
                skippedItems shouldBe setOf(episodeId(1))
            }
        }

        test("Usenet loads everything, so more of a pack has to be needed") {
            fun show(needed: Int) = wantedShow(*(1..6).map { episode(it).copy(isMonitored = it <= needed) }.toTypedArray())
            val usenet = seasonPack(1..6).copy(protocol = DownloadProtocol.USENET, seeders = null, grabs = 100)
            decide(usenet, show(4)).isAccepted shouldBe true
            decide(usenet, show(3)).reasons shouldContainExactly listOf(RefusalReason.TOO_MANY_EPISODES)
            decide(seasonPack(1..6), show(3)).isAccepted shouldBe true
        }

        test("a pack isn't started for episodes that nobody has searched") {
            val show = wantedShow(episode(1).copy(isFileGone = true), episode(2), episode(3), searched = setOf(episodeId(1)))
            decide(seasonPack(1..3), show).reasons shouldContain RefusalReason.FILE_GONE
        }

        test("a batch of anime needs all episodes of its season") {
            fun batch(numbers: IntRange) =
                seasonPack(numbers).run { copy(name = name!!.copy(episodes = ReleaseEpisodes.Absolute(numbers.toList(), isPack = true))) }
            val show = wantedShow(episode(1), episode(2), episode(3))
            decide(batch(1..3), show).isAccepted shouldBe true
            decide(batch(1..2), show).reasons shouldContainExactly listOf(RefusalReason.PARTIAL_SEASON)
            decide(batch(1..2), show, state = byHand).isAccepted shouldBe true
        }

        test("an episode without a date has aired when a later one did long ago") {
            fun show(laterAt: Instant) =
                wantedShow(
                    episode(1).copy(number = 1),
                    episode(2).copy(number = 2, isAvailable = false, availableAt = null),
                    episode(3).copy(number = 3, availableAt = laterAt),
                )
            decide(seasonPack(1..3), show(now - 31.days)).isAccepted shouldBe true
            decide(seasonPack(1..3), show(now - 29.days)).reasons shouldContain RefusalReason.SEASON_NOT_OVER
            // Alone, only a person downloads it.
            decide(episodeRelease(2), show(now - 31.days)).reasons shouldContain RefusalReason.NOT_AVAILABLE_YET
        }

        test("the day of an episode begins earlier in the east") {
            val day = Instant.parse("2026-03-10T00:00:00Z")
            // Midnight at UTC+14, and the last moment before it.
            hasAired(day, day - 14.hours) shouldBe true
            hasAired(day, day - 14.hours - 1.hours) shouldBe false
            // At UTC-11 the day begins later than here.
            hasAired(day, day + 11.hours) shouldBe true
            hasAired(null, day) shouldBe false
        }
    })
