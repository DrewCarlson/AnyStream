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
package anystream.service.imports.programs

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.tables.records.MediaLinkRecord
import anystream.models.ImportRecordKind
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.api.HandOverBody
import anystream.models.api.ProgramPreviewGroup
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.future.await
import org.jooq.Configuration
import org.jooq.TransactionContext
import org.jooq.TransactionListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.measureTime

private const val MOVIES = 10_000
private const val EVENTS = 100_000
private const val SHOWS = 400
private const val EPISODES_OF_SHOW = 100

/** 23,000 in all shows together. */
private const val WITH_FILE = 57
private const val FILES_AT_ONCE = 1_000

private fun usedMemory(): Long {
    System.gc()
    return Runtime.getRuntime().run { totalMemory() - freeMemory() }
}

private class TransactionTimes : TransactionListener {
    private val startedAt = ConcurrentHashMap<Configuration, TimeMark>()
    private val times = CopyOnWriteArrayList<Duration>()
    val count: Int get() = times.size
    val longest: Duration get() = times.maxOrNull() ?: Duration.ZERO

    override fun beginStart(ctx: TransactionContext) {
        startedAt[ctx.configuration()] = TimeSource.Monotonic.markNow()
    }

    override fun commitEnd(ctx: TransactionContext) {
        startedAt.remove(ctx.configuration())?.let { times += it.elapsedNow() }
    }
}

class LargeImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        test("a preview of many movies with a long history only keeps what it needs").config(timeout = 10.minutes) {
            ImportServer(db, fs).use { server ->
                with(server.prepare()) {
                    radarr.movies = (1..MOVIES).map { FakeMovie(it, "Movie $it", file = FakeFile(it, "/movies/Movie $it/Movie $it.mkv")) }
                    radarr.events =
                        (1..EVENTS).map { FakeEvent(IMPORTED, it % MOVIES + 1001, "Movie.$it.1080p.WEB-DL.x264-GROUP", "id$it", it) }
                    val before = usedMemory()
                    preview().run {
                        problem.shouldBeNull()
                        titleCounts.single().run {
                            group shouldBe ProgramPreviewGroup.NEW
                            count shouldBe MOVIES
                        }
                    }
                    (usedMemory() - before) shouldBeLessThan 100_000_000L
                }
            }
        }

        test("a large Sonarr is compared and stored in a short time and without much memory").config(timeout = 10.minutes) {
            ImportServer(db, fs).use { server ->
                with(server.prepare()) {
                    val episodes = (1..5).flatMap { season(it, EPISODES_OF_SHOW / 5) }
                    val shows = (1..SHOWS).map { id ->
                        val files = episodes.take(WITH_FILE).mapIndexed { index, episode ->
                            val path = "/tv/Show $id/Season ${episode.season}/${episode.number}.mkv"
                            FakeFile(id * EPISODES_OF_SHOW + index, path)
                        }
                        val withFiles = episodes.mapIndexed { index, episode -> episode.copy(fileId = files.getOrNull(index)?.id) }
                        FakeShow(id, "Show $id", withFiles, files)
                    }
                    (1..SHOWS).forEach { addShow(it, episodes) }
                    val links = shows.flatMap { show ->
                        show.episodes.take(WITH_FILE).zip(show.files) { episode, file ->
                            val id = addedEpisode(show.tvdbId, episode.season, episode.number)
                            createEpisodeLink(file.path.replaceFirst("/tv", "/media/shows"), addedShow(show.tvdbId), id)
                        }
                    }
                    links.chunked(FILES_AT_ONCE).forEach { group ->
                        db.batchInsert(group.map(::MediaLinkRecord)).executeAsync().await()
                    }
                    sonarr.shows = shows
                    val before = usedMemory()
                    // Slow computers get a lot of time. Without queries for many shows at once it would take far longer.
                    val time = measureTime {
                        previewShows().run {
                            problem.shouldBeNull()
                            titleCounts.single().run {
                                group shouldBe ProgramPreviewGroup.NEW
                                count shouldBe SHOWS
                            }
                        }
                    }
                    println("The preview took $time")
                    (usedMemory() - before) shouldBeLessThan 150_000_000L
                    (time < 2.minutes) shouldBe true
                    store().run {
                        problem.shouldBeNull()
                        countOf(ImportRecordKind.SHOW) shouldBe SHOWS
                        countOf(ImportRecordKind.FILE) shouldBe SHOWS * WITH_FILE
                    }
                    previewShows().titleCounts.single().group shouldBe ProgramPreviewGroup.UNCHANGED

                    val transactions = TransactionTimes()
                    db.configuration().set(transactions)
                    val source = sources.findAll().single().id
                    val handoverTime = measureTime {
                        handover.handOver(source, HandOverBody(isTurnedOff = true)) shouldBe true
                    }
                    println("The handover took $handoverTime, its longest transaction ${transactions.longest}")
                    (handoverTime < 2.minutes) shouldBe true
                    transactions.count shouldBeGreaterThan 0
                    // Others wait to write in the meantime.
                    (transactions.longest < 10.seconds) shouldBe true
                    sources.findManaged(source).shouldBeEmpty()
                    val missing = wanted
                        .findAllWanted()
                        .flatMap { it.versions }
                        .map { it.id }
                        .let { items.findByVersions(it) }
                        .filter { it.fileState == WantedFileState.NONE }
                    missing shouldHaveSize SHOWS * (EPISODES_OF_SHOW - WITH_FILE)
                    missing.map { it.suggestsBecause }.distinct() shouldBe listOf(SuggestReason.EXISTING)
                }
            }
        }
    })
