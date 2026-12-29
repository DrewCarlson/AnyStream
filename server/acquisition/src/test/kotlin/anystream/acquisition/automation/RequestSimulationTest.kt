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
package anystream.acquisition.automation

import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionReason
import anystream.models.AutomationMode
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RequestState
import anystream.models.WantedFileState
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private const val EPISODES = 4
private val SHOWS = 0..3

/** Months in which users ask for shows, and administrators decide, change their mind and delete files. [ShowSimulation] checks each day. */
class RequestSimulationTest :
    FunSpec({
        val db by bindTestDatabase()

        for (seed in 1..2) {
            test("nothing is downloaded that nobody has asked for, whatever happens, with the seed $seed") {
                val random = Random(seed)
                ShowSimulation(db).setUp(AutomationMode.entries.random(random)).run {
                    val site = addSite()
                    val requests = base.requests
                    // The first one is also monitored.
                    for (show in SHOWS) {
                        val old = List(EPISODES) { START_OF_DAY - 300.days + (it * 7).days }
                        val new = List(EPISODES) { START_OF_DAY + (5 + show + it * 7).days }
                        val seasons = mapOf(1 to old, 2 to new)
                        if (show == 0) addShow("show0", "Busy Show 0", seasons) else addTitle("show$show", "Busy Show $show", seasons)
                        for ((season, dates) in seasons) {
                            dates.forEachIndexed { index, airsAt ->
                                for (quality in listOf("720p", "1080p")) {
                                    val at = airsAt + random.nextInt(1, 60).hours
                                    site.publishShow("Busy.Show.$show.S0${season}E0${index + 1}.$quality.WEB-DL.x264-GROUP", at)
                                }
                            }
                        }
                    }
                    findProblem = { download ->
                        AcquisitionReason.WRONG_QUALITY.takeIf { Random(download.releaseTitle.hashCode() + seed).nextInt(5) == 0 }
                    }
                    var user = 0

                    suspend fun findRequests() = SHOWS.flatMap { requests.dao.findByTitle("wire:show$it") }

                    suspend fun act() {
                        val show = SHOWS.random(random)
                        when (random.nextInt(12)) {
                            in 0..2 -> {
                                val isAutomatic = random.nextInt(3) == 0
                                val season = listOf(null, 1, 2).random(random)
                                val request = requests.ask("show$show", season, "user${user++}", MediaKind.TV, isAutomatic)
                                if (isAutomatic) requests.start(request.id!!)
                            }

                            in 3..5 -> {
                                val open = findRequests().filter { it.state == RequestState.OPEN }
                                open.randomOrNull(random)?.let { requests.approve(it.id!!) }
                            }

                            6 -> {
                                findRequests().filterNot { it.state.isFinal }.randomOrNull(random)?.let { requests.deny(it.id!!) }
                            }

                            7 -> {
                                val present = requests.dao
                                    .findActive()
                                    .mapNotNull { it.versionId }
                                    .distinct()
                                    .let { base.itemDao.findByVersions(it) }
                                    .filter { it.fileState != WantedFileState.NONE && it.fileState != WantedFileState.GONE }
                                present.randomOrNull(random)?.let { deleteFile(it.metadataId) }
                            }

                            8 -> {
                                restart()
                            }

                            9 -> {
                                base.automation.setMode(AutomationMode.entries.random(random), includesMissing = false)
                            }

                            10 -> {
                                if (random.nextBoolean()) base.automation.pause(now + 1.days, userId = null) else base.automation.resume()
                            }

                            else -> {
                                val hasProblem = site.problem == null
                                site.problem = ReleaseProviderProblem.UNREACHABLE.takeIf { hasProblem }
                            }
                        }
                    }

                    repeat(45) {
                        repeat(random.nextInt(3)) { act() }
                        live(1)
                    }

                    // Everything works again, and all that was asked for and not deleted comes.
                    site.problem = null
                    findProblem = { null }
                    base.automation.resume()
                    // Those that failed before are blocked.
                    repeat(EPISODES) { site.publishShow("Busy.Show.3.S01E0${it + 1}.1080p.WEB-DL.x264-LAST") }
                    val last = requests.askAndApprove("show3", season = 1, user = "last", kind = MediaKind.TV)
                    live(20)
                    val items = base.itemDao.findByVersions(listOf(requests.version(last).id)).filter { "-s1e" in it.metadataId.value }
                    withClue(items) { items.none { it.fileState == WantedFileState.NONE && it.suggestsBecause == null } shouldBe true }
                    // Those that nobody has asked for have nothing.
                    val asked = findRequests().mapNotNull { it.metadataId }.toSet() + MetadataId("show0")
                    asked shouldContainAll base.findDownloads().mapNotNull { it.metadataId }.toSet()
                }
            }
        }

        test("many requested movies come within the limits, and what was denied or deleted never does") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val site = addSite()
                onDownload = { if (now - it.createdAt >= 1.hours) importMovie(it) }
                val ids = List(40) { "movie$it" }
                ids.forEachIndexed { index, id ->
                    addTitle(id, "Wanted Movie $index", availableAt = START_OF_DAY - 400.days)
                    site.publish("Wanted.Movie.$index.2025.1080p.WEB-DL.x264-GROUP", index + 1, now + (index % 5).days)
                }
                val requests = ids.associateWith { requests.askAndApprove(it, user = "user${it.hashCode() % 3}") }
                val denied = ids.filterIndexed { index, _ -> index % 5 == 4 }
                advance(2.days)
                denied.forEach { this.requests.deny(requests.getValue(it).id!!) }
                advance(4.days)
                val downloads = findDownloads()
                downloads.map { it.metadataId.shouldNotBeNull().value }.sorted() shouldBe (ids - denied.toSet()).sorted()
                downloads.maxOf { download ->
                    downloads.count {
                        it.createdAt <= download.createdAt &&
                            download.createdAt < it.createdAt + 1.hours
                    }
                } shouldBe
                    5

                val deleted = ids.first()
                this.requests.follow()
                deleteMovie(deleted)
                advance(1.days)
                val again = this.requests.ask(deleted, user = "again", isAutomatic = true)
                this.requests.start(again.id!!)
                restart()
                advance(10.days)
                findDownloads().size shouldBe downloads.size
                this.requests.findAskedAboutDeleted() shouldBe listOf(again.id)
            }
        }
    })
