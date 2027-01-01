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

import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import anystream.models.api.StatsAmount
import anystream.models.api.StatsHours
import anystream.models.api.StatsKind
import anystream.models.api.StatsMethod
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlays
import anystream.models.api.StatsQuery
import anystream.models.api.StatsReason
import anystream.models.api.StatsTitleSort
import anystream.models.api.StatsUnit
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

private class SetClock(
    var time: Instant,
) : Clock {
    override fun now(): Instant = time
}

private fun Iterable<Duration>.total(): Duration = fold(Duration.ZERO, Duration::plus)

/** Only what can be added up. */
private fun StatsAmount.sums() = time to plays

private fun Iterable<StatsAmount>.sums() = map { it.time }.total() to sumOf { it.plays }

class StatisticsDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val history by bindForTest({ PlaybackHistoryDao(db) })
        val clock by bindForTest({ SetClock(Instant.parse("2026-12-20T18:00:00Z")) })
        val dao by bindForTest({ StatisticsDao(db, StorageDao(db), clock) })

        fun own(
            user: UserId,
            access: ContentAccess = ContentAccess.All,
        ) = StatsOwner.Own(user, access)

        suspend fun play(
            user: UserId,
            title: String,
            startedAt: String,
            watched: Duration = 60.minutes,
            endedAt: String? = null,
            isComplete: Boolean = false,
            details: PlaybackDetails = PlaybackDetails(),
        ): Int {
            val id = MetadataId(title)
            val file = MediaLinkDao(db).findByMetadataId(id, ContentAccess.All).first().id
            val time = Instant.parse(startedAt)
            val state = PlaybackState(PlaybackStateId("state"), file, id, user, 1.minutes, 100.minutes, time, time)
            return history.insert(state, time, watched, isComplete, endedAt?.let(Instant::parse), details).shouldNotBeNull()
        }

        suspend fun import(
            user: UserId,
            title: String,
            at: String,
            server: String = "other",
        ) = db.execute(
            "INSERT INTO imported_state (user_id, server_id, kind, metadata_id, changed_at) VALUES (?, ?, 'WATCHED', ?, ?)",
            user.value,
            server,
            title,
            at,
        )

        suspend fun listen(
            user: UserId,
            track: String,
            startedAt: String,
            length: Duration = 3.minutes,
        ) {
            val file = MediaLinkDao(db).findByMetadataId(MetadataId(track), ContentAccess.All).first().id
            MusicListenDao(
                db,
                MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db)),
            ).insert(user, file, Instant.parse(startedAt), length, "Phone").shouldNotBeNull()
        }

        suspend fun allPlays(
            owner: StatsOwner,
            query: StatsQuery,
            from: StatisticsDao = dao,
        ): List<StatsPlay> {
            val pages = mutableListOf<StatsPlays>()
            do pages += from.fetchPlays(owner, query, cursor = pages.lastOrNull()?.nextCursor) while (pages.last().nextCursor != null)
            return pages.flatMap { it.plays }
        }

        test("nothing was played yet") {
            val user = library.addUser("user")
            library.addMovie("movie")
            val query = StatsQuery("Europe/Berlin", compares = true)
            for (owner in listOf(own(user), StatsOwner.Server)) {
                dao.fetchOptions(owner, TimeZone.UTC).run { listOf(first, importedUntil, detailsSince) } shouldBe listOf(null, null, null)
                val overview = dao.fetchOverview(owner, query)
                overview.total shouldBe StatsAmount()
                overview.months.shouldBeEmpty()
                overview.hours shouldBe List(7 * 24) { Duration.ZERO }
                dao.fetchPlays(owner, query).plays.shouldBeEmpty()
                dao.fetchTitles(owner, query, StatsTitleSort.UNFINISHED).count shouldBe 0
                dao.fetchOverview(owner, query.copy(from = LocalDate(2026, 12, 1), to = LocalDate(2026, 12, 31))).buckets.size shouldBe 31
            }
            dao
                .fetchPeople(query)
                .people
                .single()
                .run { lastPlayedAt to amount } shouldBe (null to StatsAmount())
            dao.fetchPlayback(query).peak shouldBe 0
            dao.fetchReview(user, ContentAccess.All, TimeZone.UTC, 2026).run { months.size to top.size } shouldBe (12 to 0)
        }

        test("the parts add up to the whole in every drill down") {
            val generator = HistoryGenerator(db, clock.time, users = 4, years = 3)
            generator.fill(plays = 4_000, listens = 1_500)
            val user = UserId(generator.userId(1))
            val zone = "Europe/Berlin"
            for (owner in listOf(own(user), StatsOwner.Server)) {
                val ranges = listOf(
                    StatsQuery(zone),
                    StatsQuery(zone, LocalDate(2025, 1, 1), LocalDate(2025, 12, 31)),
                    StatsQuery(zone, LocalDate(2026, 3, 1), LocalDate(2026, 3, 31)),
                    StatsQuery(zone, LocalDate(2026, 9, 7), LocalDate(2026, 12, 9), genre = "Drama"),
                    StatsQuery(zone, LocalDate(2026, 1, 1), LocalDate(2026, 6, 30), hours = StatsHours(6, 20, 2)),
                )
                for (query in ranges) {
                    withClue("$owner $query") {
                        val overview = dao.fetchOverview(owner, query)
                        overview.total.plays shouldNotBe 0

                        overview.buckets.map { it.total }.sums() shouldBe overview.total.sums()
                        overview.buckets.flatMap { it.amounts.values }.sums() shouldBe overview.total.sums()
                        overview.hours.total() shouldBe overview.total.time
                        overview.buckets.zipWithNext().forEach { (one, next) ->
                            (next.from.toEpochDays() - one.to.toEpochDays()) shouldBe 1
                        }

                        // Pressing something shows the same values again.
                        val bucket = overview.buckets.maxBy { it.total.time }
                        val narrowed = query.copy(from = bucket.from, to = bucket.to)
                        dao.fetchOverview(owner, narrowed).total shouldBe bucket.total
                        dao.fetchPlays(owner, narrowed).total shouldBe bucket.total
                        for ((kind, amount) in bucket.amounts) dao.fetchPlays(owner, narrowed.copy(kind = kind)).total shouldBe amount
                        StatsKind.entries
                            .filter { owner is StatsOwner.Own || it == StatsKind.SHOWS || it == StatsKind.MOVIES }
                            .map { dao.fetchOverview(owner, query.copy(kind = it)).total }
                            .run { sums() to sumOf { it.titles } } shouldBe (overview.total.sums() to overview.total.titles)

                        // Another genre would replace the one that is chosen.
                        for (genre in overview.genres.filter { query.genre == null || it.name == query.genre }) {
                            dao.fetchTitles(owner, query.copy(genre = genre.name), StatsTitleSort.MOST).count shouldBe genre.amount.titles
                            dao.fetchPlays(owner, query.copy(genre = genre.name)).total shouldBe genre.amount
                        }

                        if (query.hours == null) {
                            val hour = overview.hours.indices.maxBy(overview.hours::get)
                            val cell = query.copy(hours = StatsHours(hour / 24 + 1, hour % 24))
                            dao.fetchPlays(owner, cell).total.time shouldBe overview.hours[hour]
                            dao.fetchOverview(owner, cell).hours.total() shouldBe overview.hours[hour]
                        }

                        val titles = generateSequence(dao.fetchTitles(owner, query, StatsTitleSort.MOST) to 0) { (page, offset) ->
                            page.nextCursor?.toInt()?.let { next ->
                                runBlocking { dao.fetchTitles(owner, query, StatsTitleSort.MOST, next) } to offset
                            }
                        }.flatMap { it.first.titles }.toList()
                        titles.size shouldBe overview.total.titles
                        titles.map { it.amount }.sums() shouldBe overview.total.sums()
                        val best = titles.first()
                        val title = dao.fetchTitle(owner, best.id, query).shouldNotBeNull()
                        title.total shouldBe best.amount
                        title.buckets.map { it.total }.sums() shouldBe best.amount.sums()
                        if (owner == StatsOwner.Server) title.users.map { it.amount }.sums() shouldBe best.amount.sums()

                        val plays = allPlays(owner, narrowed)
                        plays.map { it.id }.distinct().size shouldBe plays.size
                        plays.map { it.played }.total() shouldBe bucket.total.time
                        plays.sumOf { it.tracks } shouldBe bucket.total.plays
                        plays.map { it.startedAt } shouldBe plays.map { it.startedAt }.sortedDescending()
                    }
                }
                val whole = dao.fetchOverview(owner, StatsQuery(zone))
                whole.years.map { it.amount }.sums() shouldBe whole.total.sums()
                whole.months.map { it.amount }.sums() shouldBe whole.total.sums()
                for (year in whole.years) {
                    val days = LocalDate(year.year, 1, 1) to LocalDate(year.year, 12, 31)
                    val overview = dao.fetchOverview(owner, StatsQuery(zone, days.first, days.second))
                    overview.total shouldBe year.amount
                    overview.calendar.map { it.amount }.sums() shouldBe year.amount.sums()
                    overview.activeDays shouldBe overview.calendar.size
                    StatsUnit.entries.forEach { unit ->
                        dao
                            .fetchOverview(owner, StatsQuery(zone, days.first, days.second, unit = unit))
                            .buckets
                            .map { it.total }
                            .sums() shouldBe year.amount.sums()
                    }
                }
            }

            val query = StatsQuery(zone, LocalDate(2025, 2, 1), LocalDate(2026, 11, 30))
            val total = dao.fetchOverview(StatsOwner.Server, query).total
            val playback = dao.fetchPlayback(query)
            playback.total shouldBe total
            playback.methods.map { it.amount }.sums() shouldBe total.sums()
            playback.networks.map { it.amount }.sums() shouldBe total.sums()
            playback.devices.map { it.amount }.sums() shouldBe total.sums()
            for ((method, amount) in playback.methods) {
                if (method != null) dao.fetchPlays(StatsOwner.Server, query.copy(method = method)).total shouldBe amount
            }
            for ((reason, amount) in playback.reasons) {
                dao.fetchPlays(StatsOwner.Server, query.copy(reason = reason)).total shouldBe amount
            }
            for ((device, amount) in playback.devices) {
                if (device != null) dao.fetchPlays(StatsOwner.Server, query.copy(device = device)).total shouldBe amount
            }
            for ((isRemote, amount) in playback.networks) {
                if (isRemote != null) dao.fetchPlays(StatsOwner.Server, query.copy(isRemote = isRemote)).total shouldBe amount
            }
            val people = dao.fetchPeople(query)
            people.total shouldBe total
            people.people.map { it.amount }.sums() shouldBe total.sums()
            for (person in people.people) {
                dao.fetchOverview(StatsOwner.Server, query.copy(userId = person.user.id)).total shouldBe person.amount
            }
            val libraries = dao.fetchLibraries(query)
            (libraries.libraries.map { it.amount } + libraries.others).sums() shouldBe total.sums()
            for (library in libraries.libraries) {
                dao.fetchPlays(StatsOwner.Server, query.copy(libraryId = library.library.id)).total shouldBe library.amount
            }

            // The most at the same time, counted in another way.
            val plays = allPlays(StatsOwner.Server, query)
            val starts = plays.map { it.startedAt }
            playback.peak shouldBe starts.maxOf { time -> plays.count { it.startedAt <= time && it.endedAt > time } }
            playback.peaks.maxOf { it.streams } shouldBe playback.peak
        }

        test("days and hours are those of the user, also when clocks change") {
            val user = library.addUser("user")
            library.addMovie("movie")
            // 1:30 to 3:30, without the hour from 2:00.
            play(user, "movie", "2026-03-29T00:30:00Z")
            // 2:30 for the first and 2:30 for the second time.
            play(user, "movie", "2026-10-25T00:30:00Z", watched = 2.hours)
            // Midnight in Berlin, and the evening before in New York.
            play(user, "movie", "2026-06-30T22:00:00Z", watched = 30.minutes)

            suspend fun hours(
                zone: String,
                day: LocalDate,
            ) = dao
                .fetchOverview(own(user), StatsQuery(zone, day, day))
                .hours
                .mapIndexedNotNull { hour, time -> if (time > Duration.ZERO) Triple(hour / 24 + 1, hour % 24, time) else null }

            hours("Europe/Berlin", LocalDate(2026, 3, 29)) shouldBe listOf(Triple(7, 1, 30.minutes), Triple(7, 3, 30.minutes))
            hours("Europe/Berlin", LocalDate(2026, 10, 25)) shouldBe
                listOf(Triple(7, 2, 90.minutes), Triple(7, 3, 30.minutes))
            hours("Europe/Berlin", LocalDate(2026, 7, 1)) shouldBe listOf(Triple(3, 0, 30.minutes))
            hours("America/New_York", LocalDate(2026, 6, 30)) shouldBe listOf(Triple(2, 18, 30.minutes))
            // Half an hour more than UTC.
            hours("Asia/Kolkata", LocalDate(2026, 7, 1)) shouldBe listOf(Triple(3, 3, 30.minutes))

            // Changes at 2:00 by half an hour, at 15:00 UTC the day before.
            play(user, "movie", "2026-04-04T14:30:00Z")
            hours("Australia/Lord_Howe", LocalDate(2026, 4, 5)) shouldBe listOf(Triple(7, 1, 60.minutes))
            // 1:00 on 8 March in New York, one hour before the change.
            play(user, "movie", "2026-03-08T06:30:00Z")
            hours("America/New_York", LocalDate(2026, 3, 8)) shouldBe listOf(Triple(7, 1, 30.minutes), Triple(7, 3, 30.minutes))
        }

        test("an entry over midnight counts for the day on which it started, and its time is split over the hours") {
            val user = library.addUser("user")
            library.addMovie("movie")
            // Ten minutes were pauses, nobody knows when.
            play(user, "movie", "2026-12-31T23:30:00Z", watched = 80.minutes, endedAt = "2027-01-01T01:00:00Z")
            clock.time = Instant.parse("2027-01-05T12:00:00Z")
            val overview = dao.fetchOverview(own(user), StatsQuery("UTC"))
            overview.years.map { it.year to it.amount.plays } shouldBe listOf(2026 to 1, 2027 to 0)
            overview.hours[3 * 24 + 23] shouldBe (80.minutes * 30 / 90).inWholeMilliseconds.milliseconds
            overview.hours.total() shouldBe 80.minutes
            val friday = StatsQuery("UTC", hours = StatsHours(5, 0))
            dao.fetchPlays(own(user), friday).run { plays.single().played to total.plays } shouldBe (overview.hours[4 * 24] to 1)
            dao.fetchPlays(own(user), StatsQuery("UTC", hours = StatsHours(5, 1))).plays.shouldBeEmpty()
        }

        test("a time is compared with the one before") {
            val user = library.addUser("user")
            library.addMovie("movie")
            play(user, "movie", "2026-11-05T12:00:00Z", 30.minutes)
            play(user, "movie", "2026-11-28T12:00:00Z", 40.minutes)
            play(user, "movie", "2026-12-05T12:00:00Z", 50.minutes)
            play(user, "movie", "2025-12-31T12:00:00Z", 20.minutes)

            suspend fun compare(
                from: LocalDate?,
                to: LocalDate?,
            ) = dao.fetchOverview(own(user), StatsQuery("UTC", from, to, compares = true))

            // December isn't over, so only the same part of November counts.
            compare(LocalDate(2026, 12, 1), LocalDate(2026, 12, 31)).run {
                days shouldBe 20
                before?.total?.time shouldBe 30.minutes
                before?.to shouldBe LocalDate(2026, 11, 20)
                buckets[4].before?.time shouldBe 30.minutes
                buckets.mapNotNull { it.before }.sums() shouldBe before?.total?.sums()
            }
            compare(LocalDate(2026, 11, 1), LocalDate(2026, 11, 30)).before.shouldBeNull()
            compare(LocalDate(2026, 11, 26), LocalDate(2026, 12, 5)).run {
                before.shouldBeNull()
                total.time shouldBe 90.minutes
            }
            compare(LocalDate(2026, 12, 1), LocalDate(2026, 12, 10)).run {
                before?.from shouldBe LocalDate(2026, 11, 21)
                buckets[7].before?.time shouldBe 40.minutes
            }
            compare(LocalDate(2026, 1, 1), LocalDate(2026, 12, 31)).before.shouldBeNull()
            compare(null, null).before.shouldBeNull()
        }

        test("leap days and shorter months don't get lost") {
            val user = library.addUser("user")
            library.addMovie("movie")
            // Nothing is compared with a time in which the history only began.
            play(user, "movie", "2023-12-31T12:00:00Z")
            play(user, "movie", "2024-02-29T12:00:00Z", 30.minutes)
            play(user, "movie", "2024-12-31T12:00:00Z", 40.minutes)
            play(user, "movie", "2025-01-31T12:00:00Z", 50.minutes)
            play(user, "movie", "2025-02-28T12:00:00Z", 60.minutes)
            val year = dao.fetchOverview(
                own(user),
                StatsQuery("UTC", LocalDate(2025, 1, 1), LocalDate(2025, 12, 31), compares = true),
            )
            year.before?.total?.time shouldBe 70.minutes
            year.buckets.mapNotNull { it.before?.time }.total() shouldBe 70.minutes
            year.buckets[1].before?.time shouldBe 30.minutes
            val month = dao.fetchOverview(own(user), StatsQuery("UTC", LocalDate(2025, 2, 1), LocalDate(2025, 2, 28), compares = true))
            month.before?.total?.time shouldBe 50.minutes
            month.buckets
                .last()
                .before
                ?.time shouldBe 50.minutes
        }

        test("imported titles count once with their whole length") {
            val user = library.addUser("user")
            library.addMovie("movie")
            library.addMovie("other")
            library.addMovie("undated")
            import(user, "movie", "2026-05-02T00:30:00Z")
            import(user, "undated", "1970-01-01T00:00:00Z")
            val query = StatsQuery("UTC", compares = true)
            val play = dao.fetchPlays(own(user), query).plays.single()
            play.run { listOf(id, isImported, isComplete, played, startedAt) } shouldBe
                listOf("i:movie:user:other", true, true, 100.minutes, Instant.parse("2026-05-01T22:50:00Z"))
            dao.fetchOptions(own(user), TimeZone.UTC).importedUntil shouldBe LocalDate(2026, 5, 1)
            dao.fetchOverview(own(user), query).hasImported shouldBe true

            // Known here as well.
            play(user, "movie", "2026-05-01T22:40:00Z", 90.minutes)
            dao
                .fetchPlays(own(user), query)
                .plays
                .single()
                .isImported shouldBe false
            // The same on two servers, and again after a week.
            import(user, "other", "2026-06-01T20:00:00Z")
            import(user, "other", "2026-06-01T20:00:05Z", server = "second")
            import(user, "other", "2026-06-08T20:00:00Z", server = "third")
            dao.fetchOverview(own(user), query).total.plays shouldBe 3
            dao.fetchOverview(StatsOwner.Server, query).total.plays shouldBe 3

            // Nothing is compared with what isn't complete.
            play(user, "movie", "2026-07-01T20:00:00Z")
            val july = StatsQuery("UTC", LocalDate(2026, 7, 1), LocalDate(2026, 7, 31), compares = true)
            dao.fetchOverview(own(user), july).before.shouldBeNull()

            dao.deletePlay(user, "i:other:user:other") shouldBe true
            dao.deletePlay(user, "i:other:user:other") shouldBe false
            // The one a week later is another play.
            dao.fetchOverview(own(user), query).total.plays shouldBe 3
            import(user, "undated", "2026-06-08T20:00:00Z", server = "second")
            history.deleteAll(user)
            dao.fetchOverview(own(user), query).total.plays shouldBe 0
        }

        test("every imported entry can be told apart and removed on its own") {
            val (user, other) = library.addUser("user") to library.addUser("other")
            library.addMovie("movie")
            import(user, "movie", "2026-06-01T20:00:00Z")
            import(user, "movie", "2026-06-08T20:00:00Z", server = "second")
            import(other, "movie", "2026-06-01T20:00:00Z")
            val query = StatsQuery("UTC")
            val ids = dao.fetchPlays(StatsOwner.Server, query).plays.map { it.id }
            ids.distinct().size shouldBe 3
            val own = dao.fetchPlays(own(user), query).plays
            own.forEach { dao.deletePlay(other, it.id) shouldBe false }
            dao.deletePlay(user, own.first().id) shouldBe true
            dao.fetchPlays(own(user), query).plays.map { it.id } shouldBe listOf(own.last().id)
            dao.fetchPlays(own(other), query).total.plays shouldBe 1
        }

        test("removing an entry doesn't bring back the same one from another server") {
            val user = library.addUser("user")
            listOf("a", "b", "c").forEach { library.addMovie(it) }
            val query = StatsQuery("UTC")

            suspend fun ids() = dao.fetchPlays(own(user), query).plays.map { it.id }
            play(user, "a", "2026-06-01T18:30:00Z", 90.minutes)
            import(user, "a", "2026-06-01T20:00:00Z")
            dao.deletePlay(user, ids().single()) shouldBe true
            ids().shouldBeEmpty()

            val id = play(user, "b", "2026-06-01T18:30:00Z", 90.minutes)
            import(user, "b", "2026-06-01T20:00:00Z")
            history.delete(user, id) shouldBe true
            ids().shouldBeEmpty()

            import(user, "c", "2026-06-01T20:00:00Z")
            import(user, "c", "2026-06-01T20:00:05Z", server = "second")
            // Another time stays.
            import(user, "c", "2026-07-01T20:00:00Z", server = "third")
            ids().size shouldBe 2
            dao.deletePlay(user, ids().last()) shouldBe true
            dao
                .fetchPlays(own(user), query)
                .plays
                .single()
                .startedAt
                .toString()
                .take(7) shouldBe "2026-07"
        }

        test("nothing is compared with a time in which the history only began") {
            val user = library.addUser("user")
            library.addMovie("movie")
            play(user, "movie", "2025-12-05T12:00:00Z")
            play(user, "movie", "2026-05-05T12:00:00Z")
            val year = StatsQuery("UTC", LocalDate(2026, 1, 1), LocalDate(2026, 12, 31), compares = true)
            dao.fetchOverview(own(user), year).before.shouldBeNull()
            dao.fetchReview(user, ContentAccess.All, TimeZone.UTC, 2026).before.shouldBeNull()
            play(user, "movie", "2024-12-31T12:00:00Z")
            dao
                .fetchOverview(own(user), year)
                .before
                ?.total
                ?.plays shouldBe 1
            dao
                .fetchReview(user, ContentAccess.All, TimeZone.UTC, 2026)
                .before
                ?.total
                ?.plays shouldBe 1

            // Older entries don't say on what they were played.
            val details = PlaybackDetails(device = "TV", method = PlaybackMethod.DIRECT)
            play(user, "movie", "2025-06-05T12:00:00Z", details = details)
            play(user, "movie", "2026-06-05T12:00:00Z", details = details)
            dao.fetchOverview(own(user), year.copy(device = "TV")).before.shouldBeNull()
            play(user, "movie", "2024-12-31T15:00:00Z", details = details)
            dao
                .fetchOverview(own(user), year.copy(device = "TV"))
                .before
                ?.total
                ?.plays shouldBe 1
        }

        test("a time that is still to come has nothing in it") {
            val user = library.addUser("user")
            library.addMovie("movie")
            play(user, "movie", "2026-05-05T12:00:00Z")
            listOf(
                LocalDate(2027, 1, 1) to LocalDate(2027, 12, 31),
                LocalDate(2027, 2, 1) to LocalDate(2027, 2, 28),
                LocalDate(2027, 3, 5) to LocalDate(2027, 3, 9),
            ).forEach { (from, to) ->
                dao.fetchOverview(own(user), StatsQuery("UTC", from, to, compares = true)).run {
                    listOf(total.plays, days, before) shouldBe listOf(0, 0, null)
                }
            }
            dao.fetchReview(user, ContentAccess.All, TimeZone.UTC, 2028).run { total.plays to before } shouldBe (0 to null)
        }

        test("an average is that of the days since the first entry") {
            val (user, other) = library.addUser("user") to library.addUser("other")
            library.addMovie("movie")
            play(other, "movie", "2026-01-05T12:00:00Z")
            play(user, "movie", "2026-12-11T12:00:00Z")
            val year = StatsQuery("UTC", LocalDate(2026, 1, 1), LocalDate(2026, 12, 31))
            dao.fetchOverview(own(user), year).days shouldBe 10
            dao.fetchOverview(StatsOwner.Server, year.copy(userId = user)).days shouldBe 10
            dao.fetchOverview(StatsOwner.Server, year).days shouldBe 350
            dao.fetchOverview(own(user), year.copy(from = LocalDate(2026, 12, 15))).days shouldBe 6
        }

        test("a song or audiobook that goes on grows at once") {
            val user = library.addUser("user")
            library.addAudiobook("book")
            val books = AudiobookDao(db, TagsDao(db), MediaLinkDao(db))
            val start = Instant.parse("2026-12-20T17:00:00Z")
            val id = books.insertListen(user, MetadataId("book"), start, start + 5.minutes, 5.minutes).shouldNotBeNull()
            books.hasListen(id) shouldBe true
            val query = StatsQuery("UTC")
            dao.fetchOverview(own(user), query).total.time shouldBe 5.minutes
            books.updateListen(id, start + 25.minutes, 20.minutes) shouldBe true
            dao
                .fetchPlays(own(user), query)
                .plays
                .single()
                .run { played to endedAt } shouldBe (20.minutes to start + 25.minutes)
            dao.deletePlay(
                user,
                dao
                    .fetchPlays(own(user), query)
                    .plays
                    .single()
                    .id,
            ) shouldBe true
            books.hasListen(id) shouldBe false

            library.addAlbum("album", tracks = 1)
            listen(user, "album-1", "2026-12-20T17:40:00Z", 1.minutes)
            dao.fetchOverview(own(user), query).total.time shouldBe 1.minutes
            db.execute("UPDATE music_listen SET listened_ms = 180000")
            dao.fetchOverview(own(user), query).total.time shouldBe 3.minutes
        }

        test("a season that was marked at once makes neither a record nor a time of the day") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 40))
            db.execute("UPDATE metadata SET runtime = 'PT45M' WHERE media_type = 'TV_EPISODE'")
            (1..40).forEach { import(user, "show-s1e$it", "2026-05-02T12:00:00Z") }
            play(user, "show-s1e1", "2026-08-01T12:00:00Z", 45.minutes)
            play(user, "show-s1e2", "2026-08-02T12:00:00Z", 45.minutes)
            val overview = dao.fetchOverview(own(user), StatsQuery("UTC"))
            overview.total.run { plays to time } shouldBe (42 to 45.minutes * 42)
            overview.hours.total() shouldBe 90.minutes
            val highlights = overview.highlights.shouldNotBeNull()
            highlights.longestDay?.amount?.time shouldBe 45.minutes
            highlights.binge.shouldBeNull()
            highlights.streak?.run { days to from } shouldBe (2 to LocalDate(2026, 8, 1))
            dao.fetchPlayback(StatsQuery("UTC")).peak shouldBe 1
        }

        test("only titles that the user can see count") {
            val user = library.addUser("user")
            library.addMovie("movie", minAge = 6)
            library.addMovie("secret", minAge = 18)
            library.addMovie("gone", minAge = 6)
            for (title in listOf("movie", "secret", "gone")) play(user, title, "2026-05-02T12:00:00Z", isComplete = true)
            db.execute("DELETE FROM metadata WHERE id = 'gone'")
            val child = own(user, ContentAccess(maxAge = 12))
            val query = StatsQuery("UTC")
            dao.fetchOverview(child, query).run { total.plays to top.flatMap { it.titles }.map { it.title } } shouldBe
                (1 to listOf("movie"))
            dao.fetchPlays(child, query).plays.map { it.title } shouldBe listOf("movie")
            dao.fetchTitle(child, MetadataId("secret"), query).shouldBeNull()
            dao.fetchTitles(child, query, StatsTitleSort.MOST).count shouldBe 1
            dao.fetchReview(user, child.access, TimeZone.UTC, 2026).total.plays shouldBe 1

            // Without limits also what isn't there anymore.
            dao.fetchOverview(own(user), query).total.plays shouldBe 3
            dao.fetchTitle(own(user), MetadataId("gone"), query)?.title?.exists shouldBe false
            val other = own(user, ContentAccess(libraryIds = emptySet()))
            dao.fetchOverview(other, query).total.plays shouldBe 0
            dao.fetchOptions(other, TimeZone.UTC).run { libraries.size + devices.size + years.size } shouldBe 0
        }

        test("music and audiobooks are only for the user") {
            val user = library.addUser("user")
            library.addAlbum("album", artist = "artist", tracks = 3)
            library.addAudiobook("book")
            library.addMovie("movie")
            listen(user, "album-1", "2026-05-02T12:00:00Z")
            listen(user, "album-2", "2026-05-02T12:03:00Z")
            listen(user, "album-3", "2026-05-02T15:00:00Z")
            AudiobookDao(db, TagsDao(db), MediaLinkDao(db)).insertListen(
                user,
                MetadataId("book"),
                Instant.parse("2026-05-03T12:00:00Z"),
                Instant.parse("2026-05-03T12:40:00Z"),
                30.minutes,
            )
            val query = StatsQuery("UTC")
            val plays = dao.fetchPlays(own(user), query)
            plays.plays.map { Triple(it.kind, it.title, it.tracks) } shouldBe listOf(
                Triple(StatsKind.AUDIOBOOKS, "book", 1),
                Triple(StatsKind.MUSIC, "album", 1),
                Triple(StatsKind.MUSIC, "album", 2),
            )
            plays.plays.last().subtitle shouldBe "artist"
            plays.total shouldBe StatsAmount(39.minutes, plays = 4, titles = 2)
            plays.days.map { it.date to it.amount.plays } shouldBe listOf(LocalDate(2026, 5, 3) to 1, LocalDate(2026, 5, 2) to 3)
            dao.fetchReview(user, ContentAccess.All, TimeZone.UTC, 2026).artist?.run { name to tracks } shouldBe ("artist" to 3)
            dao.fetchOptions(own(user), TimeZone.UTC).kinds shouldBe listOf(StatsKind.MUSIC, StatsKind.AUDIOBOOKS)

            dao.fetchOptions(StatsOwner.Server, TimeZone.UTC).run { listOf(first, kinds, devices, libraries, years) } shouldBe
                listOf(null, emptyList<Any>(), emptyList<Any>(), emptyList<Any>(), emptyList<Any>())
            // Everyone can be chosen, also who never watched anything.
            dao.fetchOptions(StatsOwner.Server, TimeZone.UTC).users.map { it.id } shouldBe listOf(user)
            dao.fetchOverview(StatsOwner.Server, query).total.plays shouldBe 0
            dao
                .fetchPeople(query)
                .people
                .single()
                .lastPlayedAt
                .shouldBeNull()
            dao.fetchTitle(StatsOwner.Server, MetadataId("album"), query).shouldBeNull()
            dao.fetchLibraries(query).libraries.map { it.library.mediaKind } shouldBe listOf(MediaKind.MOVIE)

            dao.deletePlay(user, plays.plays.last().id) shouldBe true
            dao.deletePlay(user, plays.plays.first().id) shouldBe true
            dao.fetchPlays(own(user), query).total.plays shouldBe 1
        }

        test("users only remove their own entries, and get only their own history") {
            val (user, other) = library.addUser("user") to library.addUser("other")
            library.addMovie("movie")
            play(user, "movie", "2026-05-02T12:00:00Z")
            play(other, "movie", "2026-05-02T12:00:00Z")
            val id = dao
                .fetchPlays(own(user), StatsQuery("UTC"))
                .plays
                .single()
                .id
            dao.deletePlay(other, id) shouldBe false
            listOf("", "h", "x1", "h1;", "i:", "h1.x").forEach { dao.deletePlay(user, it) shouldBe false }
            dao.fetchPlays(own(user), StatsQuery("UTC")).total.plays shouldBe 1
            dao.deletePlay(user, id) shouldBe true
            dao.fetchPlays(own(user), StatsQuery("UTC")).total.plays shouldBe 0
            dao
                .fetchPlays(own(other), StatsQuery("UTC"))
                .plays
                .single()
                .user
                .shouldBeNull()

            db.execute("DELETE FROM user WHERE id = 'other'")
            dao.fetchOverview(StatsOwner.Server, StatsQuery("UTC")).total.plays shouldBe 0
        }

        test("what is playing right now goes on, and matching a file again moves its entries") {
            val user = library.addUser("user")
            library.addMovie("movie")
            library.addMovie("right")
            val id = play(user, "movie", "2026-12-20T17:00:00Z", 10.minutes)
            val query = StatsQuery("UTC")
            dao.fetchOverview(own(user), query).total.time shouldBe 10.minutes
            history.update(
                id,
                25.minutes,
                isComplete = true,
                Instant.parse("2026-12-20T17:30:00Z"),
                PlaybackDetails(method = PlaybackMethod.HLS_FULL, reasons = setOf(PlaybackReason.VIDEO_CODEC, PlaybackReason.VIDEO_LEVEL)),
            )
            val play = dao.fetchPlays(own(user), query).plays.single()
            play.run { Triple(played, isComplete, endedAt) } shouldBe Triple(25.minutes, true, Instant.parse("2026-12-20T17:30:00Z"))
            play.run { method to reasons } shouldBe (StatsMethod.TRANSCODE to setOf(StatsReason.VIDEO))

            val file = MediaLinkDao(db).findByMetadataId(MetadataId("movie"), ContentAccess.All).first().id
            MediaLinkDao(db).updateMetadataIds(MediaLinkMetadataUpdate(file, MetadataId("right")))
            dao
                .fetchPlays(own(user), query)
                .plays
                .single()
                .title shouldBe "right"
        }

        test("what is added or removed is there at once, like when everything is read again") {
            val generator = HistoryGenerator(db, clock.time, users = 3, years = 1)
            generator.fill(plays = 300, listens = 200)
            val user = UserId(generator.userId(0))
            val late = library.addUser("late")
            library.addMovie("added")
            library.addShow("added show", mapOf(1 to 2))
            library.addAlbum("added album", tracks = 2)
            import(user, "added", "2026-01-02T12:00:00Z")

            suspend fun compare() {
                val fresh = StatisticsDao(db, StorageDao(db), clock)
                for (owner in listOf(own(user), own(late), StatsOwner.Server)) {
                    dao.fetchOptions(owner, TimeZone.UTC) shouldBe fresh.fetchOptions(owner, TimeZone.UTC)
                    dao.fetchOverview(owner, StatsQuery("UTC")) shouldBe fresh.fetchOverview(owner, StatsQuery("UTC"))
                    allPlays(owner, StatsQuery("UTC")) shouldBe allPlays(owner, StatsQuery("UTC"), fresh)
                    dao.fetchPlays(owner, StatsQuery("UTC")) shouldBe fresh.fetchPlays(owner, StatsQuery("UTC"))
                }
            }
            dao.fetchPlays(own(user), StatsQuery("UTC")).nextCursor.shouldNotBeNull()
            compare()
            play(user, "added", "2026-12-20T17:00:00Z", details = PlaybackDetails(device = "New TV", method = PlaybackMethod.DIRECT))
            play(late, "added show-s1e2", "2026-12-20T17:00:00Z")
            compare()
            // Without a connection for some months.
            val offline = play(user, "added show-s1e1", "2026-05-20T17:00:00Z", details = PlaybackDetails(device = "New TV"))
            listen(user, "added album-2", "2026-07-20T17:00:00Z")
            compare()
            play(user, "movie-7", "2026-12-20T17:30:00Z")
            dao.deletePlay(user, "h$offline") shouldBe true
            compare()
            // Was imported that day.
            play(user, "added", "2026-01-02T10:00:00Z")
            compare()
        }

        test("titles that were seen again or not to their end") {
            val user = library.addUser("user")
            listOf("finished", "started", "short", "new", "marked").forEach { library.addMovie(it) }
            library.addShow("show", mapOf(0 to 1, 1 to 3))
            library.addShow("done", mapOf(1 to 1))
            repeat(2) { play(user, "finished", "2026-05-0${it + 1}T12:00:00Z", isComplete = true) }
            play(user, "started", "2026-05-01T12:00:00Z")
            play(user, "marked", "2026-05-01T12:00:00Z")
            play(user, "short", "2026-05-01T12:00:00Z", 2.minutes)
            play(user, "new", "2026-12-10T12:00:00Z")
            repeat(3) { play(user, "show-s1e1", "2026-06-0${it + 1}T12:00:00Z", isComplete = true) }
            play(user, "show-s1e2", "2026-06-04T12:00:00Z", isComplete = true)
            play(user, "done-s1e1", "2026-05-01T12:00:00Z", isComplete = true)
            db.execute("INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES ('user', 'marked', '2026-05-02T12:00:00Z')")

            suspend fun titles(sort: StatsTitleSort) = dao.fetchTitles(own(user), StatsQuery("UTC"), sort).titles
            titles(StatsTitleSort.AGAIN).map { it.title to it.finished } shouldBe listOf("show" to 3, "finished" to 2)
            titles(StatsTitleSort.UNFINISHED).map { it.title } shouldBe listOf("show", "started")
            titles(StatsTitleSort.LATEST).take(2).map { it.title } shouldBe listOf("new", "show")
            titles(StatsTitleSort.MOST).first().run { listOf(title, episodesFinished, episodeCount) } shouldBe listOf("show", 2, 3)

            val show = dao.fetchTitle(own(user), MetadataId("show"), StatsQuery("UTC")).shouldNotBeNull()
            show.seasons.map { it.season to it.episodes.map { episode -> episode.finished } } shouldBe
                listOf(0 to listOf(0), 1 to listOf(3, 1, 0))
            show.firstPlayed shouldBe LocalDate(2026, 6, 1)
            // Never played, for example from the list of the library.
            library.addShow("unplayed", mapOf(1 to 2))
            dao.fetchTitle(own(user), MetadataId("unplayed"), StatsQuery("UTC"))?.title?.run { amount.plays to episodeCount } shouldBe
                (0 to 2)
            val highlights = dao.fetchOverview(own(user), StatsQuery("UTC")).highlights.shouldNotBeNull()
            highlights.again?.run { Triple(title.title, episode, times) } shouldBe Triple("show", 1, 3)
            highlights.streak?.days shouldBe 4
        }

        test("streams that follow each other don't run at the same time") {
            val (user, other) = library.addUser("user") to library.addUser("other")
            library.addMovie("movie")
            play(user, "movie", "2026-05-01T23:00:00Z", 30.minutes, endedAt = "2026-05-02T01:00:00Z")
            play(other, "movie", "2026-05-02T01:00:00Z", 30.minutes)
            play(other, "movie", "2026-05-03T01:00:00Z", 30.minutes)
            play(user, "movie", "2026-05-03T01:29:00Z", 30.minutes)
            val playback = dao.fetchPlayback(StatsQuery("UTC", LocalDate(2026, 5, 2), LocalDate(2026, 5, 4)))
            // The first one is still running at the start of its day.
            playback.peaks.map { it.streams } shouldBe listOf(1, 2, 0)
            playback.run { peak to peakDate } shouldBe (2 to LocalDate(2026, 5, 3))
        }

        test("what nobody has watched is not new and wasn't marked as watched") {
            val user = library.addUser("user")
            listOf("watched", "marked", "imported", "new", "large", "small").forEach { library.addMovie(it) }
            db.execute("UPDATE media_link SET created_at = '2020-01-01T00:00:00Z', size_bytes = 1000")
            db.execute("UPDATE media_link SET created_at = '2026-12-19T00:00:00Z' WHERE metadata_id = 'new'")
            db.execute("UPDATE media_link SET size_bytes = 5000 WHERE metadata_id = 'large'")
            play(user, "watched", "2026-05-01T12:00:00Z")
            import(user, "imported", "2026-05-01T12:00:00Z")
            db.execute("INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES ('user', 'marked', '2026-05-02T12:00:00Z')")
            val libraries = dao.fetchLibraries(StatsQuery("UTC"))
            libraries.neverWatched.run { titles.map { it.title.title } to sizeBytes } shouldBe (listOf("large", "small") to 6000L)
            libraries.libraries.single().run { titles to titlesPlayed } shouldBe (6 to 3)
        }

        test("entries at the same time are each on one page") {
            val user = library.addUser("user")
            library.addMovie("movie")
            repeat(120) { play(user, "movie", "2026-05-01T12:00:00Z", (it + 1).minutes) }
            val plays = allPlays(own(user), StatsQuery("UTC"))
            plays.map { it.played.inWholeMinutes } shouldContainExactly (120L downTo 1L).toList()
            plays.map { it.id }.distinct().size shouldBe 120
        }

        test("years of history are fast") {
            val generator = HistoryGenerator(db, clock.time)
            generator.fill(plays = 50_000)
            val user = UserId(generator.userId(0))
            measureTime { dao.fetchOverview(own(user), StatsQuery("Europe/Berlin")) }.inWholeMilliseconds shouldBeLessThan 1_000
        }
    })

/** Prints how long each view takes with half a million entries, only when it is asked for. */
class StatisticsSpeedTest :
    FunSpec({
        val db by bindTestDatabase()

        test("half a million entries").config(enabled = System.getenv("STATISTICS_SPEED") != null) {
            val now = Instant.parse("2026-12-20T18:00:00Z")
            val generator = HistoryGenerator(db, now)
            val filled = measureTime { generator.fill(plays = 500_000, listens = 200_000) }
            println("SPEED filled in $filled")
            val dao = StatisticsDao(db, StorageDao(db), SetClock(now))
            val zone = "Europe/Berlin"
            val user = UserId(generator.userId(0))
            val all = StatsQuery(zone)
            val year = StatsQuery(zone, LocalDate(2026, 1, 1), LocalDate(2026, 12, 31), compares = true)
            val own = StatsOwner.Own(user, ContentAccess.All)
            val child = StatsOwner.Own(user, ContentAccess(maxAge = 12, allowsUnrated = true))
            val server = StatsOwner.Server
            val views = buildList<Pair<String, suspend () -> Any?>> {
                for ((name, owner) in listOf("own" to own, "own with limits" to child, "server" to server)) {
                    add("$name options" to { dao.fetchOptions(owner, TimeZoneContext.System.get(zone)) })
                    add("$name overview, all time" to { dao.fetchOverview(owner, all) })
                    add("$name overview, year" to { dao.fetchOverview(owner, year) })
                    add("$name overview, filters" to { dao.fetchOverview(owner, year.copy(genre = "Drama", hours = StatsHours(6, 20, 2))) })
                    add(
                        "$name overview, day" to {
                            dao.fetchOverview(owner, year.copy(from = LocalDate(2026, 5, 1), to = LocalDate(2026, 5, 1)))
                        },
                    )
                    StatsTitleSort.entries.forEach { sort -> add("$name titles, $sort" to { dao.fetchTitles(owner, all, sort) }) }
                    add("$name title" to { dao.fetchTitle(owner, MetadataId("show-1"), all) })
                    add("$name plays" to { dao.fetchPlays(owner, all) })
                }
                add("own review" to { dao.fetchReview(user, ContentAccess.All, TimeZoneContext.System.get(zone), 2025) })
                add("server overview, one user" to { dao.fetchOverview(server, all.copy(userId = user)) })
                add("server people" to { dao.fetchPeople(all) })
                add("server playback" to { dao.fetchPlayback(all) })
                add("server libraries" to { dao.fetchLibraries(all) })
                add(
                    "server overview, year, after a new entry" to {
                        db.execute(
                            """
                        INSERT INTO playback_history (user_id, media_link_id, metadata_id, title, started_at, watched_ms, is_complete)
                        VALUES ('user-0', 'file-movie-1', 'movie-1', 'Movie 1', '$now', 60000, FALSE)
                        """,
                        )
                        dao.fetchOverview(server, year)
                    },
                )
            }
            val fresh = StatisticsDao(db, StorageDao(db), SetClock(now))
            println("SPEED first own ${measureTimedValue { fresh.fetchOptions(own, TimeZone.UTC) }.duration}")
            println("SPEED first server ${measureTimedValue { fresh.fetchOptions(server, TimeZone.UTC) }.duration}")
            for ((name, view) in views) {
                val times = List(6) { measureTimedValue { view() }.duration }
                println(
                    "SPEED %-42s first %6d ms, then %5d ms".format(
                        name,
                        times[0].inWholeMilliseconds,
                        times.drop(1).sorted()[2].inWholeMilliseconds,
                    ),
                )
            }
        }
    })
