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

import anystream.acquisition.release.EpisodeChoice
import anystream.acquisition.release.EpisodeMatch
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseIdentity
import anystream.acquisition.release.ReleaseLanguages
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleasePart
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.Revision
import anystream.acquisition.release.TitleMatch
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class ReleaseRulesTest :
    FunSpec({
        val byHand = state.copy(chosenBy = ChosenBy.PERSON)

        fun decideName(change: ReleaseName.() -> ReleaseName): ReleaseDecision = decide(movieRelease(movieName.change()))

        test("a good release has no reasons against it") {
            val decision = decide()
            decision.refusals.shouldBeEmpty()
            decision.isAccepted shouldBe true
            decision.tier shouldBe 0
            decision.items shouldBe setOf(movieId)
        }

        test("a version for a better picture leaves everything else to the earlier one") {
            val wanted = wantedMovie.copy(items = listOf(movieItem.copy(otherResolution = Resolution.P1080)))
            decide(wanted = wanted).run {
                isAccepted shouldBe false
                refusals.single().run {
                    reason shouldBe RefusalReason.FOR_OTHER_VERSION
                    (actual to expected) shouldBe ("1080p" to "1080p")
                }
            }
            // A person can take it anyway.
            val asked = decide(wanted = wanted, state = byHand)
            asked.refusals.all { it.isNotice } shouldBe true
            asked.items shouldBe setOf(movieId)
            decide(wanted = wantedMovie.copy(items = listOf(movieItem.copy(otherResolution = Resolution.P720)))).isAccepted shouldBe true
        }

        context("identity") {
            test("name not understood") {
                decide(movieRelease(name = null)).reasons shouldContainExactly listOf(RefusalReason.NAME_NOT_UNDERSTOOD)
            }

            test("other title, year or not sure") {
                fun decideTitle(match: TitleMatch) = decide(movieRelease().copy(identity = ReleaseIdentity(match)))
                decideTitle(TitleMatch.OTHER_TITLE).refusals shouldContainExactly listOf(Refusal(RefusalReason.OTHER_TITLE, "Alien"))
                decideTitle(TitleMatch.OTHER_YEAR).refusals shouldContainExactly listOf(Refusal(RefusalReason.OTHER_YEAR, "1979"))
                decideTitle(TitleMatch.UNCERTAIN).reasons shouldContainExactly listOf(RefusalReason.UNCERTAIN_TITLE)
            }

            test("an episode isn't a movie, but a movie can have a part in its title") {
                decideName { copy(episodes = ReleaseEpisodes.Numbers(1, listOf(1))) }.reasons shouldContainExactly
                    listOf(RefusalReason.OTHER_TITLE)
                decideName { copy(episodes = ReleaseEpisodes.Parts(listOf(1))) }.isAccepted shouldBe true
            }

            test("movie in several files") {
                decideName { copy(part = 1) }.reasons shouldContainExactly listOf(RefusalReason.MOVIE_IN_PARTS)
            }

            fun decideEpisodes(match: EpisodeMatch?) =
                decide(episodeRelease(1).copy(identity = ReleaseIdentity(TitleMatch.EXACT, match)), wantedShow(episode(1), episode(2)))

            test("other or uncertain episode") {
                decideEpisodes(null).reasons shouldContainExactly listOf(RefusalReason.OTHER_EPISODE)
                decideEpisodes(EpisodeMatch.None).reasons shouldContainExactly listOf(RefusalReason.OTHER_EPISODE)
                val choices = listOf(EpisodeChoice("aired", listOf(episodeId(1))), EpisodeChoice("dvd", listOf(episodeId(2))))
                decideEpisodes(EpisodeMatch.Uncertain(choices)).reasons shouldContainExactly listOf(RefusalReason.UNCERTAIN_EPISODE)
                val show = wantedShow(episode(1), episode(2), searched = setOf(episodeId(2)))
                decide(episodeRelease(1), show).reasons shouldContainExactly listOf(RefusalReason.OTHER_EPISODE)
            }

            test("parts of a season and several seasons") {
                decideEpisodes(EpisodeMatch.Certain(listOf(episodeId(1)), isPartialSeason = true)).reasons shouldContainExactly
                    listOf(RefusalReason.PARTIAL_SEASON)
                decideEpisodes(EpisodeMatch.Certain(listOf(episodeId(1)), seasonCount = 3)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.SEVERAL_SEASONS, "3"))
            }

            test("several seasons fit a person who searches the whole show") {
                val season2 = MetadataId("season2")
                val episodes = arrayOf(episode(1), episode(2).copy(seasonId = season2), episode(3).copy(seasonId = MetadataId("season3")))
                val pack = episodeRelease(1, 2).copy(
                    identity = ReleaseIdentity(TitleMatch.EXACT, EpisodeMatch.Certain(listOf(episodeId(1), episodeId(2)), seasonCount = 2)),
                )
                val refusal = listOf(Refusal(RefusalReason.SEVERAL_SEASONS, "2"))
                decide(pack, wantedShow(*episodes), state = byHand).refusals.shouldBeEmpty()
                // Not for a single season, and the server never picks one by itself.
                decide(pack, wantedShow(*episodes, searched = setOf(episodeId(1))), state = byHand).refusals shouldContainExactly refusal
                decide(pack, wantedShow(*episodes)).refusals shouldContainExactly refusal
            }

            test("a release with several seasons can follow one that failed, also when another season is there already") {
                val seasons = List(3) { MetadataId("season${it + 1}") }

                fun decideWith(file: PresentFile?): ReleaseDecision {
                    val episodes = seasons.mapIndexed { index, season ->
                        episode(index + 1, file.takeIf { index == 0 }).copy(seasonId = season)
                    }
                    val ids = episodes.map { it.id }
                    val pack = seasonPack(1..3).run {
                        copy(
                            name = name!!.copy(episodes = ReleaseEpisodes.Seasons(listOf(1, 2, 3))),
                            identity = ReleaseIdentity(TitleMatch.EXACT, EpisodeMatch.Certain(ids, seasonCount = 3)),
                        )
                    }
                    return decide(pack, wantedShow(*episodes.toTypedArray(), searched = ids.drop(1).toSet()), state = byHand)
                }
                decideWith(presentFile(items = setOf(episodeId(1)), quality = web1080)).run {
                    refusals.shouldBeEmpty()
                    skippedItems shouldBe setOf(episodeId(1))
                }
                decideWith(file = null).refusals shouldContainExactly listOf(Refusal(RefusalReason.SEVERAL_SEASONS, "3"))
            }

            test("bonus material isn't the season") {
                val pack = seasonPack(1..2)
                val extras = pack.copy(name = pack.name!!.copy(episodes = ReleaseEpisodes.Seasons(listOf(1), isExtras = true)))
                decide(extras, wantedShow(episode(1), episode(2))).reasons shouldContainExactly listOf(RefusalReason.OTHER_EPISODE)
            }

            test("a pack needs enough wanted episodes") {
                val good = episodeFile(1, quality = web1080)

                fun show(goodEpisodes: Int) =
                    wantedShow(
                        *(1..4).map { number -> episode(number, good.copyFor(number).takeIf { number <= goodEpisodes }) }.toTypedArray(),
                    )

                val half = decide(seasonPack(1..4), show(goodEpisodes = 2))
                half.isAccepted shouldBe true
                half.skippedItems shouldBe setOf(episodeId(1), episodeId(2))
                half.replacedFiles.shouldBeEmpty()

                decide(seasonPack(1..4), show(goodEpisodes = 3)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.TOO_MANY_EPISODES, "4", "1"))
                decide(seasonPack(1..4), show(goodEpisodes = 4)).reasons shouldContainExactlyInAnyOrder
                    listOf(RefusalReason.TOO_MANY_EPISODES, RefusalReason.TARGET_REACHED, RefusalReason.FILE_AS_GOOD)
            }

            test("a pack replaces only the files it improves") {
                val show = wantedShow(
                    episode(1, episodeFile(1, quality = web720)),
                    episode(2, episodeFile(2, quality = web1080)),
                    episode(3),
                )
                val decision = decide(seasonPack(1..3), show)
                decision.isAccepted shouldBe true
                decision.replacedFiles shouldBe setOf(show.items[0].file!!.id)
                decision.skippedItems shouldBe setOf(episodeId(2))
            }
        }

        context("time") {
            val future = movieItem.copy(isAvailable = false, availableAt = now + 5.days)

            test("not available yet") {
                val movie = wantedMovie.copy(items = listOf(future))
                decide(wanted = movie).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.NOT_AVAILABLE_YET, expected = (now + 5.days).toString()))
                decide(wanted = movie, state = byHand).isAccepted shouldBe true
            }

            test("season not over, also when the missing episode isn't in the pack") {
                val show = wantedShow(episode(1), episode(2), episode(3).copy(isAvailable = false, availableAt = now + 1.days))
                decide(seasonPack(1..2), show).reasons shouldContainExactly listOf(RefusalReason.SEASON_NOT_OVER)
                decide(episodeRelease(1), show).isAccepted shouldBe true
                decide(seasonPack(1..2), show, state = byHand).isAccepted shouldBe true
            }

            test("published before it aired") {
                val show = wantedShow(episode(1).copy(availableAt = now))
                decide(episodeRelease(1).copy(publishedAt = now - 2.days), show).reasons shouldContainExactly
                    listOf(RefusalReason.PUBLISHED_TOO_EARLY)
                // Another time zone.
                decide(episodeRelease(1).copy(publishedAt = now - 20.hours), show).isAccepted shouldBe true
                decide(episodeRelease(1).copy(publishedAt = null), show).isAccepted shouldBe true
            }
        }

        context("quality") {
            test("not in the profile or not known") {
                decideName { copy(quality = Quality(Resolution.P1080, ReleaseSource.CAM)) }.refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.QUALITY_NOT_WANTED, "1080p CAM"))
                decideName { copy(quality = Quality(Resolution.P1080)) }.refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.QUALITY_UNKNOWN, "1080p"))
                decideName { copy(unclear = setOf(ReleasePart.QUALITY)) }.reasons shouldContainExactly listOf(RefusalReason.QUALITY_UNKNOWN)
                decideName { copy(is3d = true) }.refusals shouldContainExactly listOf(Refusal(RefusalReason.QUALITY_NOT_WANTED, "3D"))
            }

            test("disc folders are never accepted by default") {
                val disc = movieName.copy(quality = Quality(Resolution.P1080, ReleaseSource.BLURAY, QualityModifier.DISC))
                for (included in includedProfiles) {
                    decide(movieRelease(disc), profile = included).reasons shouldContain RefusalReason.QUALITY_NOT_WANTED
                }
            }

            fun profileWith(
                effect: PreferenceEffect,
                points: Int = 0,
            ) = profile.copy(
                preferences = listOf(Preference("HDR", listOf(PreferenceCondition.OfHdr(setOf(HdrKind.HDR10))), effect, points)),
            )
            val hdr = movieRelease(movieName.copy(hdr = setOf(HdrKind.HDR10)))

            test("required and unwanted preferences") {
                decide(profile = profileWith(PreferenceEffect.REQUIRE)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.REQUIRED_PREFERENCE_MISSING, expected = "HDR"))
                decide(hdr, profile = profileWith(PreferenceEffect.REQUIRE)).isAccepted shouldBe true
                decide(hdr, profile = profileWith(PreferenceEffect.NEVER)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.UNWANTED_PREFERENCE, "HDR"))
                decide(profile = profileWith(PreferenceEffect.NEVER)).isAccepted shouldBe true
            }

            test("points and their minimum") {
                val prefers = profileWith(PreferenceEffect.PREFER, points = 30).copy(minimumPoints = 30)
                decide(hdr, profile = prefers).run { points to isAccepted } shouldBe (30 to true)
                decide(profile = prefers).refusals shouldContainExactly listOf(Refusal(RefusalReason.TOO_FEW_POINTS, "0", "30"))
            }

            test("audio language") {
                decideName { copy(languages = ReleaseLanguages(setOf("deu"))) }.refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.OTHER_LANGUAGE, "deu", "eng"))
            }

            test("a dub in an unknown language") {
                val dubbed = movieName.copy(unclear = setOf(ReleasePart.LANGUAGES))
                decide(movieRelease(dubbed)).refusals shouldContainExactly listOf(Refusal(RefusalReason.OTHER_LANGUAGE, null, "eng"))
                decide(movieRelease(dubbed), profile = profile.copy(audioLanguage = AudioLanguage.Any)).isAccepted shouldBe true
            }

            test("bonus material") {
                decideName { copy(isBonusMaterial = true) }.reasons shouldContainExactly listOf(RefusalReason.BONUS_MATERIAL)
            }

            test("burned in subtitles") {
                decideName { copy(languages = ReleaseLanguages(hasBurnedInSubtitles = true)) }.reasons shouldContainExactly
                    listOf(RefusalReason.BURNED_IN_SUBTITLES)
            }

            test("too small and too large for the runtime") {
                // 100 minutes in 1080p have 6 to 150 MB each.
                decide(movieRelease().copy(sizeBytes = 599_000_000)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.TOO_SMALL, "599000000", "600000000"))
                decide(movieRelease().copy(sizeBytes = 600_000_000)).isAccepted shouldBe true
                decide(movieRelease().copy(sizeBytes = 15 * GB)).isAccepted shouldBe true
                decide(movieRelease().copy(sizeBytes = 16 * GB)).reasons shouldContainExactly listOf(RefusalReason.TOO_LARGE)
            }

            test("the runtime of all episodes in the release counts") {
                val show = wantedShow(episode(1), episode(2))
                decide(episodeRelease(1).copy(sizeBytes = 10 * GB), show).reasons shouldContainExactly listOf(RefusalReason.TOO_LARGE)
                decide(episodeRelease(1, 2).copy(sizeBytes = 10 * GB), show).isAccepted shouldBe true
            }

            test("without a size or runtime, many need to have it") {
                val unknown = movieRelease().copy(sizeBytes = null)
                decide(unknown.copy(seeders = 9)).reasons shouldContainExactly listOf(RefusalReason.SIZE_UNKNOWN)
                decide(unknown.copy(seeders = 10)).isAccepted shouldBe true
                decide(unknown.copy(seeders = 9), state = byHand).isAccepted shouldBe true
                val post = unknown.copy(protocol = DownloadProtocol.USENET, seeders = null)
                decide(post).reasons shouldContainExactly listOf(RefusalReason.SIZE_UNKNOWN)
                decide(post.copy(grabs = 10)).isAccepted shouldBe true
                val movie = wantedMovie.copy(items = listOf(movieItem.copy(runtime = null)))
                decide(movieRelease().copy(seeders = 9), movie).reasons shouldContainExactly listOf(RefusalReason.SIZE_UNKNOWN)
            }
        }

        context("the present file") {
            test("a better one is replaced") {
                val wanted = wantedMovie.withFile(presentFile(quality = web720))
                val decision = decide(wanted = wanted)
                decision.isAccepted shouldBe true
                decision.replacedFiles shouldBe setOf(
                    wanted.items
                        .single()
                        .file!!
                        .id,
                )
            }

            test("as good or better") {
                val file = presentFile(quality = web720)
                decide(movieRelease(movieName.copy(quality = web720)), wantedMovie.withFile(file)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.FILE_AS_GOOD, "720p WEB-DL", "720p WEB-DL"))
            }

            test("target reached") {
                val file = presentFile(quality = web1080)
                val preference = Preference(
                    conditions = listOf(PreferenceCondition.OfGroup("group")),
                    effect = PreferenceEffect.PREFER,
                    points = 100,
                )
                val prefers = profile.copy(preferences = listOf(preference))
                decide(wanted = wantedMovie.withFile(file), profile = prefers).reasons shouldContainExactly
                    listOf(RefusalReason.TARGET_REACHED)
                // The target has points too, which the file doesn't have yet.
                decide(wanted = wantedMovie.withFile(file), profile = prefers.copy(targetPoints = 50)).isAccepted shouldBe true
            }

            test("no replacements at all") {
                val off = profile.copy(targetTier = null)
                decide(wanted = wantedMovie.withFile(presentFile()), profile = off).reasons shouldContainExactly
                    listOf(RefusalReason.UPGRADES_OFF)
                decide(profile = off).isAccepted shouldBe true
            }

            test("a file whose source isn't known") {
                val file = presentFile(quality = Quality(Resolution.P720))
                decide(wanted = wantedMovie.withFile(file)).reasons shouldContainExactly listOf(RefusalReason.FILE_SOURCE_UNKNOWN)
                // A profile can have a place for it anyway.
                decide(wanted = wantedMovie.withFile(file.copy(tier = 2))).reasons shouldContainExactly
                    listOf(RefusalReason.FILE_SOURCE_UNKNOWN)
                decide(wanted = wantedMovie.withFile(file.copy(release = null))).reasons shouldContainExactly
                    listOf(RefusalReason.FILE_SOURCE_UNKNOWN)
            }

            test("a file that isn't bound or has another edition") {
                val file = presentFile()
                val unbound = decide(wanted = wantedMovie.withFile(file.copy(isBound = false)))
                unbound.reasons shouldContainExactly listOf(RefusalReason.FILE_NOT_BOUND)
                unbound.replacedFiles.shouldBeEmpty()
                val extended = file.copy(release = file.release!!.copy(edition = "Extended"))
                decide(wanted = wantedMovie.withFile(extended)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.FILE_HAS_OTHER_EDITION, null, "Extended"))
                decide(movieRelease(movieName.copy(edition = "EXTENDED")), wantedMovie.withFile(extended)).isAccepted shouldBe true
            }

            test("a single episode never replaces a file with several") {
                val double = episodeFile(1, 2)
                val show = wantedShow(episode(1, double), episode(2, double))
                val single = decide(episodeRelease(1), show)
                single.refusals shouldContainExactly listOf(Refusal(RefusalReason.FILE_HAS_MORE_EPISODES, "1", "2"))
                single.replacedFiles.shouldBeEmpty()
                single.refusals
                    .single()
                    .reason!!
                    .canBeIgnored shouldBe false
                // Not by hand either.
                decide(episodeRelease(1), show, state = byHand).reasons shouldContainExactly listOf(RefusalReason.FILE_HAS_MORE_EPISODES)
                decide(seasonPack(1..2), show).run { isAccepted to replacedFiles } shouldBe (true to setOf(double.id))
            }

            test("one file with several episodes replaces those of each") {
                val files = listOf(episodeFile(1), episodeFile(2))
                val show = wantedShow(episode(1, files[0]), episode(2, files[1]))
                decide(episodeRelease(1, 2), show).run { isAccepted to replacedFiles } shouldBe (true to files.map { it.id }.toSet())
                // Nothing may get worse, and a single file can't be left out in part.
                val better = wantedShow(episode(1, files[0]), episode(2, episodeFile(2, quality = web1080)))
                decide(episodeRelease(1, 2), better).reasons shouldContain RefusalReason.FILE_AS_GOOD
            }

            test("a pack keeps a file with several episodes when one of them is left out") {
                val double = episodeFile(1, 2)
                val show = wantedShow(episode(1, double), episode(2, double).copy(isMonitored = false), episode(3), episode(4))
                val decision = decide(seasonPack(1..4), show)
                decision.isAccepted shouldBe true
                decision.replacedFiles.shouldBeEmpty()
                decision.skippedItems shouldBe setOf(episodeId(1), episodeId(2))
            }

            test("each version of a title has its own file") {
                val versions = listOf(presentFile(quality = web1080), null).map { wantedMovie.withFile(it) }
                versions.map { decide(wanted = it).isAccepted } shouldBe listOf(false, true)
            }
        }

        context("corrections") {
            fun correct(
                revision: Revision = Revision(2),
                group: String = "OTHER",
                file: PresentFile = presentFile(quality = web1080),
                quality: Quality = web1080,
            ) = decide(
                movieRelease(movieName.copy(revision = revision, group = group, quality = quality)),
                wantedMovie.withFile(file),
            )

            test("are taken for 14 days, also when the target is reached") {
                val file = presentFile(quality = web1080)
                correct().isAccepted shouldBe true
                correct(file = file.copy(importedAt = now - 14.days)).isAccepted shouldBe true
                correct(file = file.copy(importedAt = now - 15.days)).reasons shouldContain RefusalReason.TARGET_REACHED
                correct(file = file.copy(importedAt = null)).isAccepted shouldBe false
            }

            test("need the same quality and no fewer points") {
                correct(quality = tv1080).isAccepted shouldBe false
                correct(file = presentFile(quality = web1080, points = 10)).isAccepted shouldBe false
            }

            test("repacks only belong to the same group") {
                val repack = Revision(2, isRepack = true)
                correct(repack, group = "group").isAccepted shouldBe true
                correct(repack).refusals shouldContain Refusal(RefusalReason.CORRECTION_OF_OTHER_GROUP, "OTHER", "GROUP")
                // It's better anyway.
                correct(repack, file = presentFile(quality = web720)).isAccepted shouldBe true
            }

            test("versions of anime only belong to the same group") {
                fun anime(group: String): ReleaseCandidate {
                    val release = episodeRelease(1)
                    return release.copy(
                        name = release.name!!.copy(
                            episodes = ReleaseEpisodes.Absolute(listOf(1)),
                            revision = Revision(2),
                            group = group,
                        ),
                    )
                }
                val show = wantedShow(episode(1, episodeFile(1, quality = web1080)))
                decide(anime("GROUP"), show).isAccepted shouldBe true
                decide(anime("OTHER"), show).reasons shouldContain RefusalReason.CORRECTION_OF_OTHER_GROUP
            }
        }

        context("other downloads") {
            fun withDownload(download: ActiveDownload) = wantedMovie.copy(items = listOf(movieItem.copy(downloads = listOf(download))))

            test("the same or a better one is downloading") {
                val download = ActiveDownload(tier = 0, points = 0, release = movieName)
                decide(wanted = withDownload(download)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.ALREADY_DOWNLOADING, expected = movieName.name))
                decide(wanted = withDownload(download.copy(isStalled = true))).isAccepted shouldBe true
                decide(wanted = withDownload(download.copy(tier = 2)), state = byHand).isAccepted shouldBe true
                decide(wanted = withDownload(download.copy(points = -25)), state = byHand).isAccepted shouldBe true
                decide(wanted = withDownload(download.copy(points = -24)), state = byHand).isAccepted shouldBe false
            }

            test("only a person starts a better one next to it") {
                val wanted = withDownload(ActiveDownload(tier = 2, points = -100, release = movieName))
                for (chosenBy in listOf(ChosenBy.SEARCH_NOW, ChosenBy.SERVER)) {
                    decide(wanted = wanted, state = state.copy(chosenBy = chosenBy)).reasons shouldContainExactly
                        listOf(RefusalReason.ALREADY_DOWNLOADING)
                }
            }

            test("one that was downloaded before is only taken again by a person") {
                val release = movieRelease().copy(wasDownloaded = true)
                for (chosenBy in listOf(ChosenBy.SEARCH_NOW, ChosenBy.SERVER)) {
                    decide(release, state = state.copy(chosenBy = chosenBy)).reasons shouldContainExactly
                        listOf(RefusalReason.ALREADY_DOWNLOADED)
                }
                decide(release, state = byHand).isAccepted shouldBe true
            }

            test("the same release was imported") {
                decide(movieRelease().copy(isImported = true)).reasons shouldContainExactly listOf(RefusalReason.ALREADY_IMPORTED)
            }
        }

        context("without a person") {
            val others = listOf(ChosenBy.SEARCH_NOW, ChosenBy.SERVER)

            test("the library has to be connected and set up, and the space known") {
                for (chosenBy in others) {
                    val present = state.copy(chosenBy = chosenBy)
                    decide(state = present).isAccepted shouldBe true
                    decide(state = present.copy(library = LibraryState.DISCONNECTED)).reasons shouldContain
                        RefusalReason.LIBRARY_DISCONNECTED
                    decide(state = present.copy(library = LibraryState.NOT_SET_UP)).isAccepted shouldBe false
                    decide(state = present.copy(freeLibraryBytes = null)).reasons shouldContainExactly
                        listOf(RefusalReason.SPACE_UNKNOWN)
                    decide(state = present.copy(freeDownloadBytes = null)).reasons shouldContainExactly
                        listOf(RefusalReason.SPACE_UNKNOWN)
                }
                decide(state = byHand.copy(freeLibraryBytes = null, freeDownloadBytes = null)).isAccepted shouldBe true
            }

            test("a file that is gone isn't loaded again by itself") {
                val wanted = wantedMovie.copy(items = listOf(movieItem.copy(isFileGone = true)))
                decide(wanted = wanted).isAccepted shouldBe false
                decide(wanted = wanted, state = byHand).isAccepted shouldBe true
            }

            test("a title whose releases were all bad waits for a person") {
                val wanted = wantedMovie.copy(items = listOf(movieItem.copy(hasTooManyAttempts = true)))
                decide(wanted = wanted).isAccepted shouldBe false
                decide(wanted = wanted, state = byHand).isAccepted shouldBe true
            }

            test("a file that somebody wants to keep stays") {
                val kept = movieItem.copy(keepsFile = true, file = presentFile(quality = web720))
                decide(wanted = wantedMovie.copy(items = listOf(kept))).isAccepted shouldBe false
            }

            test("what happened to the file since then counts more than a search that a person has asked for") {
                val present = movieItem.copy(file = presentFile(quality = web720))
                val reasons = mapOf(
                    movieItem.copy(isFileGone = true) to RefusalReason.FILE_GONE,
                    present.copy(keepsFile = true) to RefusalReason.FILE_KEPT,
                    present.copy(hasUnboundFile = true) to RefusalReason.FILE_NOT_BOUND,
                )
                for ((item, reason) in reasons) {
                    val wanted = wantedMovie.copy(items = listOf(item))
                    for (chosenBy in others) {
                        decide(wanted = wanted, state = state.copy(chosenBy = chosenBy)).reasons shouldContainExactly listOf(reason)
                    }
                    // The person has to know that the file was chosen, everything else is said with the question about it.
                    val asked = if (reason == RefusalReason.FILE_KEPT) listOf(reason) else emptyList()
                    val decision = decide(wanted = wanted, state = byHand)
                    decision.reasons shouldBe asked
                    decision.isSuitable shouldBe true
                }
            }
        }

        context("safety") {
            test("blocked, paused and dangerous") {
                decide(movieRelease().copy(isBlocked = true)).reasons shouldContainExactly listOf(RefusalReason.BLOCKED)
                decide(movieRelease().copy(provider = ProviderRules(isPaused = true))).reasons shouldContainExactly
                    listOf(RefusalReason.PROVIDER_PAUSED)
                decide(movieRelease().copy(provider = ProviderRules(needsThanks = true))).run {
                    reasons shouldContainExactly listOf(RefusalReason.THANKS_NEEDED)
                    refusals.isUpToPerson() shouldBe true
                }
                val dangerous = decide(movieRelease().copy(hasDangerousFile = true), state = byHand)
                dangerous.reasons shouldContainExactly listOf(RefusalReason.DANGEROUS_FILE)
                dangerous.refusals
                    .single()
                    .reason!!
                    .canBeIgnored shouldBe false
            }

            test("fewer seeders than the provider needs, which Usenet doesn't have") {
                val release = movieRelease().copy(provider = ProviderRules(minimumSeeders = 5), seeders = 4)
                decide(release).refusals shouldContainExactly listOf(Refusal(RefusalReason.TOO_FEW_SEEDERS, "4", "5"))
                decide(release.copy(seeders = 5)).isAccepted shouldBe true
                decide(release.copy(seeders = null)).isAccepted shouldBe true
                decide(release.copy(protocol = DownloadProtocol.USENET, seeders = null)).isAccepted shouldBe true
            }

            test("no client for the protocol") {
                val torrents = state.copy(protocols = setOf(DownloadProtocol.TORRENT))
                decide(movieRelease().copy(protocol = DownloadProtocol.USENET), state = torrents).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.NO_CLIENT, expected = "USENET"))
                decide(state = torrents).isAccepted shouldBe true
            }

            test("not enough space on one of the disks") {
                val space = state.copy(freeDownloadBytes = 6 * GB, freeLibraryBytes = 6 * GB, reservedBytes = 1 * GB)
                decide(state = space).isAccepted shouldBe true
                decide(state = space.copy(freeLibraryBytes = 5 * GB)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.NOT_ENOUGH_SPACE, "5000000000", "4000000000"))
                decide(state = space.copy(freeDownloadBytes = 0)).refusals shouldContainExactly
                    listOf(Refusal(RefusalReason.NOT_ENOUGH_SPACE, "5000000000", "0"))
                // The packed files need space too.
                decide(movieRelease().copy(protocol = DownloadProtocol.USENET), state = space).reasons shouldContainExactly
                    listOf(RefusalReason.NOT_ENOUGH_SPACE)
            }
        }

        context("rules of the user") {
            test("not monitored") {
                val wanted = wantedMovie.copy(items = listOf(movieItem.copy(isMonitored = false)))
                decide(wanted = wanted).reasons shouldContainExactly listOf(RefusalReason.NOT_MONITORED)
                decide(wanted = wanted, state = byHand).isAccepted shouldBe true
            }

            test("managed by another program") {
                val wanted = wantedMovie.copy(isManagedElsewhere = true)
                for (chosenBy in ChosenBy.entries) {
                    val decision = decide(wanted = wanted, state = state.copy(chosenBy = chosenBy))
                    decision.reasons shouldContainExactly listOf(RefusalReason.MANAGED_ELSEWHERE)
                }
                RefusalReason.MANAGED_ELSEWHERE.canBeIgnored shouldBe true
            }
        }

        context("waiting") {
            val patient = profile.copy(waitMinutes = 60)
            val lower = movieRelease(movieName.copy(quality = web720))

            test("for a better release until the time is over") {
                val decision = decide(lower, profile = patient, state = state.copy(firstFoundAt = now - 20.minutes))
                decision.reasons shouldContainExactly listOf(RefusalReason.WAITING_FOR_BETTER)
                decision.waitsUntil shouldBe now + 40.minutes
                decide(lower, profile = patient).waitsUntil shouldBe now + 60.minutes
                decide(lower, profile = patient, state = state.copy(firstFoundAt = now - 60.minutes)).isAccepted shouldBe true
                decide(lower, profile = patient, state = byHand).isAccepted shouldBe true
            }

            test("one that meets the target doesn't wait") {
                decide(profile = patient).isAccepted shouldBe true
            }

            test("for the preferred protocol") {
                val usenet = profile.copy(preferredProtocol = DownloadProtocol.USENET, protocolWaitMinutes = 30)
                val decision = decide(profile = usenet)
                decision.reasons shouldContainExactly listOf(RefusalReason.WAITING_FOR_PROTOCOL)
                decision.waitsUntil shouldBe now + 30.minutes
                decide(movieRelease().copy(protocol = DownloadProtocol.USENET), profile = usenet).isAccepted shouldBe true
                val torrents = state.copy(protocols = setOf(DownloadProtocol.TORRENT))
                decide(profile = usenet, state = torrents).isAccepted shouldBe true
            }

            test("no end is given for one that is refused anyway") {
                val decision = decide(lower.copy(isBlocked = true), profile = patient)
                decision.reasons shouldContainExactlyInAnyOrder listOf(RefusalReason.BLOCKED, RefusalReason.WAITING_FOR_BETTER)
                decision.waitsUntil shouldBe null
            }
        }

        test("all reasons are named, not only the first one") {
            val release = movieRelease(movieName.copy(part = 2, languages = ReleaseLanguages(setOf("fra"))))
            val decision = decide(
                release.copy(identity = ReleaseIdentity(TitleMatch.OTHER_YEAR), seeders = 0, isBlocked = true, sizeBytes = 1),
                wanted = wantedMovie.copy(isManagedElsewhere = true),
            )
            decision.reasons shouldContainExactlyInAnyOrder listOf(
                RefusalReason.OTHER_YEAR,
                RefusalReason.MOVIE_IN_PARTS,
                RefusalReason.OTHER_LANGUAGE,
                RefusalReason.TOO_SMALL,
                RefusalReason.BLOCKED,
                RefusalReason.TOO_FEW_SEEDERS,
                RefusalReason.MANAGED_ELSEWHERE,
            )
            decision.reasons shouldNotContain RefusalReason.NAME_NOT_UNDERSTOOD
        }
    })

private fun PresentFile.copyFor(number: Int): PresentFile = episodeFile(number, quality = release!!.quality)
