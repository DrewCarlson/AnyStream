/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.RequestState
import anystream.models.TitleReleaseDateRow
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.api.CalendarDownload
import anystream.models.api.CalendarEntry
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.datetime.LocalDate
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.Query
import org.jooq.impl.DSL
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.days

class CalendarDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val calendar by bindForTest({ CalendarDao(db) })
        val first = LocalDate(2026, 1, 1)
        val last = LocalDate(2026, 1, 31)
        val now = ACQUISITION_TIME

        fun setDate(
            id: String,
            date: String,
        ) = db.execute("UPDATE metadata SET first_available_at = ? WHERE id = ?", "${date}T00:00:00Z", id)

        fun setReleases(
            id: String,
            vararg dates: Pair<ReleaseDateType, String>,
        ) = db.replaceReleaseDates(
            MetadataId(id),
            dates.mapIndexed { index, (type, date) -> TitleReleaseDateRow(MetadataId(id), type, "C$index", LocalDate.parse(date)) },
        )

        suspend fun find(
            user: UserId = UserId("nobody"),
            access: ContentAccess = ContentAccess.All,
            from: LocalDate = first,
            to: LocalDate = last,
            scope: CalendarScope = CalendarScope.ALL,
            kinds: Set<CalendarKind> = CalendarKind.entries.toSet(),
            canManage: Boolean = false,
        ) = calendar.find(user, access, from, to, scope, kinds, canManage, now)

        fun List<CalendarEntry>.ids() = map { it.metadataId.value }

        suspend fun request(
            user: UserId,
            title: String,
            change: (MediaRequestRow) -> MediaRequestRow = { it },
        ) = MediaRequestDao(
            db,
        ).create(change(createMediaRequest(user, "wire:$title").copy(metadataId = MetadataId(title))), dailyLimit = null)

        test("episodes with and without a file are listed by their day, without specials") {
            library.addShow("show", mapOf(0 to 1, 1 to 3), hasFile = { _, episode -> episode == 1 })
            library.addFile(listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2")), MetadataId("show"))
            listOf("show-s0e1", "show-s1e2", "show-s1e1").forEach { setDate(it, "2026-01-10") }
            setDate("show-s1e3", "2026-01-05")
            val entries = find().entries
            entries.ids() shouldBe listOf("show-s1e3", "show-s1e1", "show-s1e2")
            entries.map { it.isAvailable } shouldBe listOf(false, true, true)
            entries.map { it.isSeasonStart to it.isSeasonEnd } shouldBe listOf(false to true, true to false, false to false)
            entries.first() shouldBe CalendarEntry(
                metadataId = MetadataId("show-s1e3"),
                kind = CalendarKind.EPISODE,
                title = "show-s1e3",
                showId = MetadataId("show"),
                showTitle = "show",
                seasonId = MetadataId("show-s1"),
                season = 1,
                episode = 3,
                date = LocalDate(2026, 1, 5),
                isSeasonEnd = true,
            )
            find(kinds = setOf(CalendarKind.MOVIE)).entries.shouldBeEmpty()
        }

        test("both ends of the period belong to it, and the dates beside it are known") {
            library.addShow("show", mapOf(1 to 5))
            listOf("2025-12-31", "2026-01-01", "2026-01-31", "2026-02-01", "2026-02-03").forEachIndexed { index, date ->
                setDate("show-s1e${index + 1}", date)
            }
            // The time of a file that somebody has edited.
            db.execute("UPDATE metadata SET first_available_at = '2026-01-31T23:59:59.500Z' WHERE id = 'show-s1e3'")
            library.addMovie("movie")
            setReleases("movie", ReleaseDateType.CINEMA to "2025-11-01", ReleaseDateType.DIGITAL to "2026-02-02")
            val month = find()
            month.entries.ids() shouldBe listOf("show-s1e2", "show-s1e3")
            month.entries.last().date shouldBe last
            month.previousDate shouldBe LocalDate(2025, 12, 31)
            month.nextDate shouldBe LocalDate(2026, 2, 1)
            find(kinds = setOf(CalendarKind.MOVIE)).run { previousDate to nextDate } shouldBe
                (LocalDate(2025, 11, 1) to LocalDate(2026, 2, 2))
            find(from = LocalDate(2026, 2, 3), to = LocalDate(2026, 2, 3)).run {
                nextDate shouldBe null
                previousDate shouldBe LocalDate(2026, 2, 2)
            }
        }

        test("a movie has an entry for each of its releases, and others only without these") {
            listOf("all", "premiere", "other", "year").forEach { library.addMovie(it) }
            setReleases(
                "all",
                ReleaseDateType.PREMIERE to "2026-01-01",
                ReleaseDateType.CINEMA to "2026-01-03",
                ReleaseDateType.CINEMA to "2026-01-02",
                ReleaseDateType.DIGITAL to "2026-01-20",
                ReleaseDateType.DISC to "2026-01-20",
            )
            setReleases("premiere", ReleaseDateType.TV to "2026-01-04", ReleaseDateType.PREMIERE to "2026-01-05")
            setReleases("other", ReleaseDateType.OTHER to "2026-01-06")
            setReleases("year", ReleaseDateType.OTHER to "2025-12-31")
            find(
                from = LocalDate(2025, 12, 31),
                to = last,
            ).entries.map { Triple(it.metadataId.value, it.release, it.date.day) }.shouldContainExactly(
                Triple("all", ReleaseDateType.CINEMA, 2),
                Triple("premiere", ReleaseDateType.PREMIERE, 5),
                Triple("other", ReleaseDateType.OTHER, 6),
                Triple("all", ReleaseDateType.DIGITAL, 20),
                Triple("all", ReleaseDateType.DISC, 20),
            )
        }

        test("a day in several countries is one entry") {
            library.addMovie("movie")
            setReleases("movie", ReleaseDateType.DIGITAL to "2026-01-02", ReleaseDateType.DIGITAL to "2026-01-02")
            find().entries shouldHaveSize 1
        }

        test("a movie whose releases aren't loaded has its date, but not one that was made up from the year") {
            listOf("dated", "year", "loaded").forEach { library.addMovie(it) }
            setDate("dated", "2026-01-15")
            setDate("year", "2026-01-01")
            setDate("loaded", "2026-01-15")
            setReleases("loaded", ReleaseDateType.CINEMA to "2026-01-16")
            find().entries.map { it.metadataId.value to it.release } shouldBe listOf("dated" to null, "loaded" to ReleaseDateType.CINEMA)
        }

        test("titles that the server only looked up aren't shown to anybody") {
            library.addMovie("looked-up", hasFile = false)
            library.addMovie("missing")
            library.addShow("unknown", mapOf(1 to 1), hasFile = { _, _ -> false })
            db.execute("UPDATE media_link SET missing_since = 1")
            listOf("looked-up", "missing", "unknown-s1e1").forEach { setDate(it, "2026-01-10") }
            val response = find(canManage = true)
            response.entries.ids() shouldBe listOf("missing")
            response.entries.single().isAvailable shouldBe false
            find(from = LocalDate(2026, 2, 1), to = LocalDate(2026, 2, 2)).previousDate shouldBe LocalDate(2026, 1, 10)
            db.execute("DELETE FROM media_link")
            find(from = LocalDate(2026, 2, 1), to = LocalDate(2026, 2, 2)).previousDate shouldBe null
        }

        test("a monitored title is shown, one that was only added for somebody else's request isn't") {
            val versions = listOf("monitored", "added").map { id ->
                val movie = library.addMovie(id, hasFile = false)
                setDate(id, "2026-01-10")
                createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)).copy(isMonitored = id == "monitored").also {
                    WantedTitleDao(db).add(createWantedTitle(movie), it)
                }
            }
            find().entries.ids() shouldBe listOf("monitored")
            find(access = ContentAccess(setOf(versions.first().libraryId))).entries.ids() shouldBe listOf("monitored")
            find(access = ContentAccess(setOf(library.libraryId(MediaKind.TV)))).entries.shouldBeEmpty()
        }

        test("a requested title is only shown to its user, and only the season that was requested") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            library.addMovie("movie", hasFile = false)
            library.addShow("show", mapOf(1 to 1, 2 to 1), hasFile = { _, _ -> false })
            listOf("movie", "show-s1e1", "show-s2e1").forEach { setDate(it, "2026-01-10") }
            request(user, "movie")
            request(user, "show") { it.copy(mediaKind = MediaKind.TV, season = 2) }
            find(user).entries.run {
                ids() shouldBe listOf("movie", "show-s2e1")
                all { it.isMine } shouldBe true
            }
            find(user, scope = CalendarScope.MINE).entries.ids() shouldBe listOf("movie", "show-s2e1")
            find(other).entries.shouldBeEmpty()
            // The other season is there for everybody, but wasn't requested.
            library.addFile(MetadataId("show-s1e1"), MetadataId("show"))
            find(user).entries.map { it.metadataId.value to it.isMine } shouldBe
                listOf("movie" to true, "show-s1e1" to false, "show-s2e1" to true)
            find(user, scope = CalendarScope.MINE).entries.ids() shouldBe listOf("movie", "show-s2e1")
            db.execute("DELETE FROM media_link")
            db.execute("UPDATE media_request SET state = ?", RequestState.WITHDRAWN.name)
            find(user).entries.shouldBeEmpty()
        }

        test("somebody can only see their own titles") {
            val user = library.addUser("user")
            val shows = listOf("followed", "watched", "listed", "foreign").map { library.addShow(it, mapOf(1 to 1)) }
            listOf("movie", "listed-movie").forEach { library.addMovie(it) }
            shows.forEach { setDate("$it-s1e1", "2026-01-10") }
            listOf("movie", "listed-movie").forEach { setDate(it, "2026-01-10") }
            val follows = NewEpisodesDao(db)
            follows.setFollowing(user, shows[0], true, ContentAccess.All)
            follows.setFollowing(library.addUser("other"), shows[3], true, ContentAccess.All)
            WatchedMediaDao(db).markWatched(user, MetadataId("watched-s1e1"))
            listOf("listed", "listed-movie").forEach { WatchlistDao(db).add(user, MetadataId(it), ContentAccess.All) }

            find(user).entries shouldHaveSize 6
            val mine = listOf("followed-s1e1", "listed-s1e1", "listed-movie", "watched-s1e1")
            find(user, scope = CalendarScope.MINE).entries.ids() shouldBe mine
            find(user).entries.filter { it.isMine }.ids() shouldBe mine
            follows.setFollowsWatched(user, false)
            find(user, scope = CalendarScope.MINE).entries.ids() shouldBe mine - "watched-s1e1"
        }

        test("hidden titles are left out everywhere, also in the dates beside the period") {
            val user = library.addUser("user")
            library.addMovie("adults", minAge = 18)
            library.addShow("adult-show", mapOf(1 to 1), minAge = 18)
            library.addMovie("foreign", hasFile = false, minAge = 0)
            library.addFile(MetadataId("foreign"), directory = library.addDirectory(MediaKind.MOVIE))
            library.addMovie("visible", minAge = 0)
            listOf("adults", "adult-show-s1e1", "foreign", "visible").forEach { setDate(it, "2026-01-10") }
            listOf("adults", "foreign").forEach { request(user, it) }
            WatchlistDao(db).add(user, MetadataId("adults"), ContentAccess.All)
            val access = ContentAccess(setOf(library.libraryId(MediaKind.MOVIE), library.libraryId(MediaKind.TV)), maxAge = 12)
            find(user).entries shouldHaveSize 4
            CalendarScope.entries.forEach { scope ->
                find(user, access, scope = scope).entries.ids() shouldBe if (scope == CalendarScope.ALL) listOf("visible") else emptyList()
            }
            setDate("visible", "2024-01-10")
            find(user, access, from = LocalDate(2026, 2, 1), to = LocalDate(2026, 2, 2)).previousDate shouldBe LocalDate(2024, 1, 10)
        }

        test("a file in a library that the user can't see doesn't count") {
            library.addMovie("movie")
            setDate("movie", "2026-01-10")
            db.execute("UPDATE media_link SET missing_since = 1")
            library.addFile(MetadataId("movie"), directory = library.addDirectory(MediaKind.MOVIE))
            find().entries.single().isAvailable shouldBe true
            find(access = ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)))).entries.single().isAvailable shouldBe false
        }

        test("those who manage downloads see how far they are") {
            val show = library.addShow("show", mapOf(1 to 6), hasFile = { _, episode -> episode == 1 })
            (1..6).forEach { setDate("show-s1e$it", "2026-01-1$it") }
            val version = createWantedVersion(show, library.libraryId(MediaKind.TV))
            WantedTitleDao(db).add(createWantedTitle(show), version)
            val items = (1..5).map { createEpisodeItem(version, MetadataId("show-s1e$it")) }
            WantedItemDao(db).save(
                listOf(
                    items[0],
                    items[1].copy(availableAt = now + 1.days),
                    items[2],
                    items[3],
                    items[4].copy(fileState = WantedFileState.GONE),
                ),
            )
            val download = createAcquisition("download", show, version.libraryId, AcquisitionState.DOWNLOADING)
            AcquisitionDao(db).insert(download, listOf(MetadataId("show-s1e4")))
            find(canManage = true).entries.map { it.download } shouldBe
                listOf(null, CalendarDownload.MONITORED, CalendarDownload.MISSING, CalendarDownload.DOWNLOADING, null, null)
            find().entries.mapNotNull { it.download }.shouldBeEmpty()
        }

        test("too many entries are cut, which the answer tells") {
            library.addShow("show", mapOf(1 to 1001))
            db.execute("UPDATE metadata SET first_available_at = '2026-01-10T00:00:00Z' WHERE id LIKE 'show-s1e%' AND \"index\" <= 1000")
            find().run { entries.size to isComplete } shouldBe (1000 to true)
            setDate("show-s1e1001", "2026-01-11")
            find().run { entries.size to isComplete } shouldBe (1000 to false)
            find(from = LocalDate(2026, 1, 11)).run { entries.size to isComplete } shouldBe (1 to true)
        }

        test("no query reads all of the metadata or files") {
            val queries = CopyOnWriteArrayList<Query>()
            val listener = object : ExecuteListener {
                override fun executeStart(ctx: ExecuteContext) {
                    ctx.query()?.let(queries::add)
                }
            }
            val recorded = CalendarDao(DSL.using(db.configuration().derive(listener)))
            library.addMovie("movie", hasFile = false)
            WantedTitleDao(db).add(
                createWantedTitle(MetadataId("movie")),
                createWantedVersion(MetadataId("movie"), library.libraryId(MediaKind.MOVIE)),
            )
            library.addShow("show", mapOf(1 to 1))
            setDate("movie", "2026-01-10")
            val limited = ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)), maxAge = 12, allowsUnrated = true)
            for (access in listOf(ContentAccess.All, limited)) {
                for (scope in CalendarScope.entries) {
                    recorded.find(UserId("user"), access, first, last, scope, CalendarKind.entries.toSet(), canManage = true, now)
                }
            }
            queries.shouldNotBeEmpty()
            queries.forEach { query ->
                withClue(query.sql) {
                    db
                        .fetch("EXPLAIN QUERY PLAN " + db.renderInlined(query))
                        .getValues("detail", String::class.java)
                        // There are only a few dates for each movie.
                        .filter { it != "SCAN title_release_date" }
                        .forEach { it shouldNotContain "SCAN" }
                }
            }
        }
    })
