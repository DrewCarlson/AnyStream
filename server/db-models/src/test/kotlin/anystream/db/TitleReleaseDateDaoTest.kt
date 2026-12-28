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
package anystream.db

import anystream.db.tables.references.METADATA
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedFileState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class TitleReleaseDateDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val now = ACQUISITION_TIME

        suspend fun findRefresh(id: MetadataId): Instant? = MetadataDao(db).find(id)?.nextRefreshAt?.let(Instant::fromEpochMilliseconds)

        suspend fun setRefresh(
            id: MetadataId,
            at: Instant,
        ) = db
            .update(METADATA)
            .set(METADATA.NEXT_REFRESH_AT, at.toEpochMilliseconds())
            .set(METADATA.REMOTE_ID, "wire:movie:$id")
            .where(METADATA.ID.eq(id))
            .execute()

        test("only a monitored movie without a file is waited for") {
            val library = TestLibrary(db)
            val dao = TitleReleaseDateDao(db)
            val wanted = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            dao.isAwaited(movie) shouldBe false
            val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE))
            wanted.add(createWantedTitle(movie), version)
            WantedItemDao(db).save(listOf(createWantedItem(version)))
            dao.isAwaited(movie) shouldBe true
            WantedItemDao(db).save(listOf(createWantedItem(version).copy(fileState = WantedFileState.GONE)))
            dao.isAwaited(movie) shouldBe false
            WantedItemDao(db).save(listOf(createWantedItem(version)))
            wanted.setMonitored(listOf(version.id), false, now)
            dao.isAwaited(movie) shouldBe false
        }

        test("a refresh is only moved to an earlier time") {
            val library = TestLibrary(db)
            val dao = TitleReleaseDateDao(db)
            val movies = listOf("late", "early").map { library.addMovie(it, hasFile = false) }
            setRefresh(movies[0], now + 9.days)
            setRefresh(movies[1], now + 1.hours)
            dao.refreshBy(movies, now + 2.days)
            movies.map { findRefresh(it) } shouldBe listOf(now + 2.days, now + 1.hours)
        }

        test("dates are loaded within a day, those of awaited movies first and never all at once") {
            val library = TestLibrary(db)
            val dao = TitleReleaseDateDao(db)
            val movies = (1..4).map { library.addMovie("movie$it", hasFile = false) }
            movies.forEach { setRefresh(it, now + 20.days) }
            val awaited = movies[1]
            val version = createWantedVersion(awaited, library.libraryId(MediaKind.MOVIE))
            WantedTitleDao(db).add(createWantedTitle(awaited), version)
            WantedItemDao(db).save(listOf(createWantedItem(version)))
            db.replaceTitleSearch(TitleSearchInfoRow(movies[3], datesLoadedAt = now), emptyList())
            // It doesn't come from the provider.
            val unknown = library.addMovie("unknown", hasFile = false)

            dao.spreadFirstLoading(now) shouldBe 3
            findRefresh(awaited) shouldBe now + 8.hours
            listOf(movies[0], movies[2]).map { findRefresh(it) }.toSet() shouldBe setOf(now + 16.hours, now + 24.hours)
            findRefresh(movies[3]) shouldBe now + 20.days
            findRefresh(unknown) shouldBe null
            dao.spreadFirstLoading(now + 1.hours) shouldBe 0
        }
    })
