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
package anystream.db.statistics

import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.StatsAgain
import anystream.models.api.StatsAmount
import anystream.models.api.StatsArtist
import anystream.models.api.StatsBefore
import anystream.models.api.StatsBinge
import anystream.models.api.StatsBucket
import anystream.models.api.StatsDay
import anystream.models.api.StatsDeviceAmount
import anystream.models.api.StatsGenre
import anystream.models.api.StatsHighlights
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsMethodAmount
import anystream.models.api.StatsMonth
import anystream.models.api.StatsNetworkAmount
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeak
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPerson
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsQuery
import anystream.models.api.StatsReason
import anystream.models.api.StatsReasonAmount
import anystream.models.api.StatsReview
import anystream.models.api.StatsStreak
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTop
import anystream.models.api.StatsUnit
import anystream.models.api.StatsYear
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private const val TOP_TITLES = 5
private const val TOP_GENRES = 8
private const val REVIEW_GENRES = 3
private const val SMALL_CHART_MONTHS = 24

/** Less episodes in a day are nothing special. */
private const val MIN_BINGE = 3

/** What was played most is first. Different titles are only counted for groups, single ones are sorted by time then. */
internal fun List<StatsAmount>.bestFirst(measure: StatsMeasure): List<Int> =
    indices.filter { this[it].plays > 0 }.sortedWith(
        compareByDescending<Int> {
            when (measure) {
                StatsMeasure.TIME -> this[it].time.inWholeMilliseconds
                StatsMeasure.PLAYS -> this[it].plays.toLong()
                StatsMeasure.TITLES -> this[it].titles.toLong()
            }
        }.thenByDescending { this[it].time }.thenByDescending { this[it].plays },
    )

internal fun Tally.amounts(): List<StatsAmount> = List(groups, ::get)

/** What happened with each title. */
internal class TitleTally(
    private val plays: Plays,
) {
    private val tally = Tally(plays.titles.size)
    private val lastDays = IntArray(plays.titles.size) { UNKNOWN }

    /** How often each item was finished. */
    val finished = IntArray(plays.items.size)

    fun add(
        row: Int,
        day: Int,
        millis: Int,
    ) {
        val title = plays.titleOf(row)
        tally.add(title, title, millis)
        lastDays[title] = maxOf(lastDays[title], day)
        val kind = plays.titles[title].kind
        if (plays.isComplete[row] && (kind == StatsKind.SHOWS || kind == StatsKind.MOVIES)) finished[plays.item[row]]++
    }

    fun amounts(): List<StatsAmount> = tally.amounts()

    fun lastDayOf(title: Int): Int = lastDays[title]

    /** Positions in [Plays.titles], also of a single kind. */
    fun best(
        measure: StatsMeasure,
        kind: StatsKind? = null,
    ): List<Int> = amounts().bestFirst(measure).filter { kind == null || plays.titles[it].kind == kind }

    /** How often each title was finished, of a show the episode with the most. */
    val finishedTitles: IntArray by lazy {
        val most = IntArray(plays.titles.size)
        plays.items.forEachIndexed { index, item -> if (finished[index] > most[item.title]) most[item.title] = finished[index] }
        most
    }

    /** Different finished episodes of each title without specials, as season and number. */
    val finishedEpisodes: Map<Int, Set<Pair<Int, Int>>> by lazy {
        val episodes = HashMap<Int, MutableSet<Pair<Int, Int>>>()
        plays.items.forEachIndexed { index, item ->
            val season = item.season ?: return@forEachIndexed
            if (finished[index] == 0 || season == 0) return@forEachIndexed
            item.episodes.forEach { episodes.getOrPut(item.title, ::HashSet) += season to it }
        }
        episodes
    }

    fun row(title: Int): StatsTitleRow {
        val played = plays.titles[title]
        return StatsTitleRow(
            id = played.id,
            kind = played.kind,
            title = played.name,
            subtitle = played.creator,
            year = played.year,
            exists = played.exists,
            amount = tally[title],
            lastPlayed = lastDays[title].takeIf { it != UNKNOWN }?.let(::dateOf),
            finished = finishedTitles[title],
            episodesFinished = if (played.kind == StatsKind.SHOWS) finishedEpisodes[title]?.size ?: 0 else null,
        )
    }
}

/** Adds up one view after the other from the [history]. Whatever needs more than the entries is added by the caller. */
internal class StatisticsViews(
    private val history: History,
    private val query: StatsQuery,
    /** For a single title. */
    titleId: MetadataId? = null,
) {
    private val plays = history.plays
    private val selection = history.select(query, titleId)
    val period: Period = history.periodOf(query.from, query.to)
        // Days without any history.
        ?: Period(
            query.from?.epochDay ?: query.to?.epochDay ?: history.today,
            query.to?.epochDay ?: maxOf(history.today, query.from?.epochDay ?: 0),
        )
    private val hasLimits = query.from != null || query.to != null
    private val unit = period.chooseUnit(query.unit)

    fun forEachPlay(action: (row: Int, day: Int, millis: Int) -> Unit) = selection.forEachIn(period, action)

    fun tallyTitles(): TitleTally = TitleTally(plays).also { tally -> selection.forEachIn(period, tally::add) }

    fun overview(): StatsOverview {
        val totals = Totals(period)
        val buckets = Buckets(period, unit)
        val before = if (query.compares && hasLimits) findBefore() else null
        val totalsBefore = before?.let(::Totals)
        val whole = Period(minOf(history.firstDay ?: period.from, period.from), maxOf(history.today, history.lastDay ?: 0, period.from))
        val months = PartsOfPeriod(whole.split(StatsUnit.MONTH))
        val monthTally = Tally(months.parts.size)
        val firstYear = dateOf(whole.from).year
        val yearTally = Tally(dateOf(whole.to).year - firstYear + 1)
        val years = IntArray(months.parts.size) { dateOf(months.parts[it].from).year - firstYear }
        val genres = Tally(plays.genres.size)
        val titles = TitleTally(plays)
        val hours = LongArray(WEEK_HOURS)
        val wantedHours = query.hours?.toCells()

        selection.forEach { row, day, millis ->
            val title = plays.titleOf(row)
            val month = months[day]
            if (month != UNKNOWN) {
                monthTally.add(month, title, millis)
                if (!hasLimits) yearTally.add(years[month], title, millis)
            }
            if (before != null && day in before) {
                totalsBefore?.add(row, day, millis)
                buckets.addBefore(period.matching(day), title, millis)
            }
            if (day !in period) return@forEach
            totals.add(row, day, millis)
            buckets.add(row, day, millis)
            titles.add(row, day, millis)
            for (genre in plays.titles[title].genres) genres.add(genre, title, millis)
            history.forEachHour(row) { hour, part -> if (wantedHours == null || wantedHours[hour]) hours[hour] += part }
        }

        val canCompare = before != null && totalsBefore != null && !totalsBefore.isEmpty && !totalsBefore.hasImported && !totals.hasImported
        val firstMonth = monthTally.amounts().indexOfFirst { it.plays > 0 }
        return StatsOverview(
            from = dateOf(period.from),
            to = dateOf(period.to),
            total = totals.total,
            activeDays = totals.activeDays,
            days = history.firstDayOf(query.userId, withImported = true)?.let { first ->
                (minOf(period.to, history.today) - maxOf(period.from, first) + 1).coerceAtLeast(0)
            } ?: 0,
            before = if (canCompare) totalsBefore.toBefore(before) else null,
            hasImported = totals.hasImported,
            unit = unit,
            buckets = buckets.build(canCompare),
            years = if (hasLimits || history.firstDay == null) {
                emptyList()
            } else {
                yearTally.amounts().mapIndexed { index, amount -> StatsYear(firstYear + index, amount) }
            },
            months = if (firstMonth == -1) emptyList() else monthTally.toMonths(months.parts),
            hours = hours.map { it.milliseconds },
            genres = genres.best(TOP_GENRES),
            top = StatsKind.entries.mapNotNull { kind ->
                val best = titles.best(query.measure, kind).take(TOP_TITLES)
                if (best.isEmpty()) null else StatsTop(kind, best.map(titles::row))
            },
            calendar = if (period.isYear) totals.calendar() else emptyList(),
        )
    }

    /** Null when not all of the time before was recorded, as less was played then only because nobody knows of it. */
    private fun findBefore(): Period? {
        if (period.from > history.today) return null
        val before = period.before(history.today)
        val since = history.firstDayOf(query.userId, withImported = false) ?: return null
        if (before.from < since) return null
        val needsDetails = query.run { device != null || method != null || reason != null || isRemote != null }
        return before.takeIf { !needsDetails || it.from >= (history.detailsSince ?: return null) }
    }

    private fun Tally.best(count: Int): List<StatsGenre> =
        amounts().bestFirst(query.measure).take(count).map { StatsGenre(plays.genres[it], this[it]) }

    private fun Tally.toMonths(months: List<Period>): List<StatsMonth> =
        months.mapIndexed { index, month -> dateOf(month.from).let { StatsMonth(it.year, it.month.ordinal + 1, this[index]) } }

    /** Of a single user, as nobody has a streak together with others. Without the [firstPlay]. */
    fun highlights(): StatsHighlights {
        val totals = Totals(period)
        val titles = TitleTally(plays)
        selection.forEachIn(period) { row, day, millis ->
            totals.add(row, day, millis)
            titles.add(row, day, millis)
        }
        return StatsHighlights(
            streak = totals.streak(),
            longestDay = totals.longestDay(),
            binge = binge(titles),
            again = again(titles),
        )
    }

    /** Its row and time. */
    fun firstPlay(): Pair<Int, Int>? {
        selection.forEachIn(period) { row, _, millis -> return row to millis }
        return null
    }

    private fun again(titles: TitleTally): StatsAgain? {
        val best = titles.finished.indices.maxByOrNull { titles.finished[it] } ?: return null
        if (titles.finished[best] < 2) return null
        val item = plays.items[best]
        return StatsAgain(titles.row(item.title), item.season, item.episode, titles.finished[best])
    }

    private fun binge(titles: TitleTally): StatsBinge? {
        val episodes = HashMap<Pair<Int, Int>, MutableSet<Pair<Int?, Int>>>()
        selection.forEachIn(period) { row, day, _ ->
            val item = plays.items[plays.item[row]]
            if (plays.titles[item.title].kind == StatsKind.SHOWS && !history.isUndated(row)) {
                val known = episodes.getOrPut(day to item.title, ::HashSet)
                item.episodes.forEach { known += item.season to it }
            }
        }
        val (key, best) = episodes.maxByOrNull { (_, episodes) -> episodes.size } ?: return null
        return if (best.size < MIN_BINGE) null else StatsBinge(titles.row(key.second), best.size, dateOf(key.first))
    }

    // Parts of several views

    private inner class Totals(
        private val period: Period,
    ) {
        private val tally = Tally(1)
        private val byDay = Tally(period.days)

        /** Without what was imported for whole seasons at once. */
        private val dated = Tally(period.days)
        var hasImported = false
            private set

        fun add(
            row: Int,
            day: Int,
            millis: Int,
        ) {
            val title = plays.titleOf(row)
            tally.add(0, title, millis)
            byDay.add(day - period.from, title, millis)
            if (!history.isUndated(row)) dated.add(day - period.from, title, millis)
            hasImported = hasImported || plays.isFrom(row, PlaySource.IMPORTED)
        }

        val isEmpty: Boolean get() = tally.isEmpty(0)
        val total: StatsAmount get() = tally[0]
        val activeDays: Int get() = (0..<period.days).count { !byDay.isEmpty(it) }

        fun calendar(): List<StatsDay> = (0..<period.days).filter { !byDay.isEmpty(it) }.map { byDay.day(it) }

        private fun Tally.day(index: Int) = StatsDay(dateOf(period.from + index), this[index])

        fun longestDay(): StatsDay? = (0..<period.days).maxByOrNull(dated::timeOf)?.takeIf { dated.timeOf(it) > 0 }?.let { dated.day(it) }

        fun streak(): StatsStreak? {
            var best = 0..<0
            var start = 0
            for (index in 0..<period.days) {
                if (dated.isEmpty(index)) {
                    start = index + 1
                } else if (index - start > best.last - best.first) {
                    best = start..index
                }
            }
            val days = best.last - best.first + 1
            return if (days < 2) null else StatsStreak(days, dateOf(period.from + best.first), dateOf(period.from + best.last))
        }

        fun toBefore(period: Period) = StatsBefore(dateOf(period.from), dateOf(period.to), total, activeDays, period.days)
    }

    private inner class Buckets(
        period: Period,
        unit: StatsUnit,
    ) {
        private val parts = PartsOfPeriod(period.split(unit))
        private val kinds = StatsKind.entries.size
        private val byKind = Tally(parts.parts.size * kinds)
        private val total = Tally(parts.parts.size)
        private val before = Tally(parts.parts.size)

        fun add(
            row: Int,
            day: Int,
            millis: Int,
        ) {
            val part = parts[day]
            val title = plays.titleOf(row)
            total.add(part, title, millis)
            byKind.add(part * kinds + plays.titles[title].kind.ordinal, title, millis)
        }

        fun addBefore(
            day: Int,
            title: Int,
            millis: Int,
        ) = before.add(parts[day], title, millis)

        fun build(withBefore: Boolean = false): List<StatsBucket> =
            parts.parts.mapIndexed { index, part ->
                StatsBucket(
                    from = dateOf(part.from),
                    to = dateOf(part.to),
                    amounts = StatsKind.entries
                        .filter { !byKind.isEmpty(index * kinds + it.ordinal) }
                        .associateWith { byKind[index * kinds + it.ordinal] },
                    total = total[index],
                    before = if (withBefore) before[index] else null,
                )
            }
    }

    // Other views

    fun total(): StatsAmount {
        val tally = Tally(1)
        selection.forEachIn(period) { row, _, millis -> tally.add(0, plays.titleOf(row), millis) }
        return tally[0]
    }

    fun buckets(): Pair<StatsUnit, List<StatsBucket>> {
        val buckets = Buckets(period, unit)
        selection.forEachIn(period, buckets::add)
        return unit to buckets.build()
    }

    fun genresByAmount(): List<StatsGenre> {
        val genres = Tally(plays.genres.size)
        selection.forEachIn(period) { row, _, millis ->
            val title = plays.titleOf(row)
            for (genre in plays.titles[title].genres) genres.add(genre, title, millis)
        }
        return genres.best(plays.genres.size)
    }

    /** Everyone who played something in the period. */
    fun users(): List<Pair<UserId, StatsAmount>> {
        val tally = Tally(plays.users.size)
        selection.forEachIn(period) { row, _, millis -> tally.add(plays.user[row], plays.titleOf(row), millis) }
        return tally.amounts().bestFirst(query.measure).map { plays.users[it] to tally[it] }
    }

    fun people(users: List<UserPublic>): StatsPeople {
        val devices = plays.devices.size + 1
        val byDevice = LongArray(plays.users.size * devices)
        val months = PartsOfPeriod(
            Period(history.today, history.today)
                .expand(StatsUnit.MONTH)
                .let { month -> generateSequence(month) { Period(it.from - 1, it.from - 1).expand(StatsUnit.MONTH) } }
                .take(SMALL_CHART_MONTHS)
                .toList()
                .reversed(),
        )
        val byMonth = LongArray(plays.users.size * SMALL_CHART_MONTHS)
        selection.forEach { row, day, millis ->
            val user = plays.user[row]
            months[day].let { if (it != UNKNOWN) byMonth[user * SMALL_CHART_MONTHS + it] += millis.toLong() }
            if (day in period) byDevice[user * devices + plays.device[row] + 1] += millis.toLong()
        }
        val lastPlayed = LongArray(plays.users.size)
        for (row in 0..<plays.size) lastPlayed[plays.user[row]] = plays.start[row]

        val amounts = users().toMap()
        val people = users.map { user ->
            val number = plays.users.indexOf(user.id)
            if (number == UNKNOWN) return@map StatsPerson(user, StatsAmount(), months = List(SMALL_CHART_MONTHS) { 0.milliseconds })
            val device = plays.devices.indices.maxByOrNull { byDevice[number * devices + it + 1] }
            StatsPerson(
                user = user,
                amount = amounts[user.id] ?: StatsAmount(),
                lastPlayedAt = Instant.fromEpochMilliseconds(lastPlayed[number]),
                device = device?.takeIf { byDevice[number * devices + it + 1] > 0 }?.let(plays.devices::get),
                months = List(SMALL_CHART_MONTHS) { byMonth[number * SMALL_CHART_MONTHS + it].milliseconds },
            )
        }
        val order = amounts.keys.withIndex().associate { (index, id) -> id to index }
        return StatsPeople(
            people = people.sortedWith(
                compareBy<StatsPerson> { order[it.user.id] ?: Int.MAX_VALUE }
                    .thenByDescending { it.lastPlayedAt ?: Instant.DISTANT_PAST }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.user.displayName },
            ),
            total = total(),
        )
    }

    fun playback(): StatsPlayback {
        val total = Tally(1)
        // The first of each is the one that isn't known.
        val methods = Tally(StatsMethod.entries.size + 1)
        val networks = Tally(3)
        val devices = Tally(plays.devices.size + 1)
        val reasons = Tally(StatsReason.entries.size)
        selection.forEachIn(period) { row, _, millis ->
            val title = plays.titleOf(row)
            total.add(0, title, millis)
            methods.add(plays.method[row] + 1, title, millis)
            networks.add(plays.remote[row] + 1, title, millis)
            devices.add(plays.device[row] + 1, title, millis)
            val mask = plays.reasons[row].toInt()
            if (mask != 0) StatsReason.entries.forEach { if (mask and it.bit != 0) reasons.add(it.ordinal, title, millis) }
        }
        val peaks = Peaks()
        return StatsPlayback(
            total = total[0],
            methods = methods.known().map { StatsMethodAmount(StatsMethod.entries.getOrNull(it - 1), methods[it]) },
            networks = networks.known().map { StatsNetworkAmount(if (it == 0) null else it == 2, networks[it]) },
            devices = devices.known().map { StatsDeviceAmount(plays.devices.getOrNull(it - 1), devices[it]) },
            reasons = reasons.amounts().bestFirst(query.measure).map { StatsReasonAmount(StatsReason.entries[it], reasons[it]) },
            peak = peaks.most,
            peakDate = peaks.mostAt?.let { dateOf(history.clock.dayOf(it).coerceIn(period.from, period.to)) },
            unit = unit,
            peaks = peaks.build(),
        )
    }

    /** Those that were played the most are first, and what isn't known is last. */
    private fun Tally.known(): List<Int> = amounts().bestFirst(query.measure).sortedBy { it == 0 }

    /** How many streams ran at the same time. One that starts when another ends doesn't count together with it. */
    private inner class Peaks {
        private val parts = PartsOfPeriod(period.split(unit))
        private val streams = IntArray(parts.parts.size)
        var most = 0
            private set
        var mostAt: Long? = null
            private set

        init {
            val rows = IntArray(selection.size)
            var size = 0
            selection.forEach { row, day, _ ->
                // Imported entries only have an estimated time.
                if (day <= period.to && !plays.isFrom(row, PlaySource.IMPORTED)) rows[size++] = row
            }
            val ends = LongArray(size) { plays.endOf(rows[it]) }.apply { sort() }
            var ended = 0
            var started = 0

            fun count(
                part: Int,
                time: Long,
            ) {
                while (ended < size && ends[ended] <= time) ended++
                val running = started - ended
                if (running > streams[part]) streams[part] = running
                if (running > most) {
                    most = running
                    mostAt = time
                }
            }
            parts.parts.forEachIndexed { index, part ->
                val start = history.clock.startOf(part.from)
                while (started < size && plays.start[rows[started]] < start) started++
                count(index, start)
                while (started < size && history.dayOf(rows[started]) <= part.to) {
                    val time = plays.start[rows[started]]
                    started++
                    count(index, time)
                }
            }
        }

        fun build(): List<StatsPeak> =
            parts.parts.mapIndexed { index, part -> StatsPeak(dateOf(part.from), dateOf(part.to), streams[index]) }
    }

    /** By their position in [Plays.libraries], the last one is for those that aren't known. */
    fun libraries(): List<StatsAmount> {
        val tally = Tally(plays.libraries.size + 1)
        selection.forEachIn(period) { row, _, millis ->
            tally.add(plays.library[row].let { if (it == UNKNOWN) plays.libraries.size else it }, plays.titleOf(row), millis)
        }
        return tally.amounts()
    }

    /** What makes the year special, the [overview] has the rest. */
    fun review(year: Int): StatsReview {
        val overview = overview()
        val totals = Totals(period)
        val titles = TitleTally(plays)
        val artists = HashMap<String, Pair<Long, Int>>()
        val firstDays = IntArray(plays.titles.size) { UNKNOWN }
        selection.forEach { row, day, millis ->
            val title = plays.titleOf(row)
            if (firstDays[title] == UNKNOWN) firstDays[title] = day
            if (day !in period) return@forEach
            totals.add(row, day, millis)
            titles.add(row, day, millis)
            val played = plays.titles[title]
            if (played.kind == StatsKind.MUSIC && played.creator != null) {
                artists.merge(played.creator, millis.toLong() to 1) { (time, tracks), (more) -> time + more to tracks + 1 }
            }
        }
        val best = titles.best(query.measure)
        val videos = best.filter { plays.titles[it].kind.let { kind -> kind == StatsKind.SHOWS || kind == StatsKind.MOVIES } }
        return StatsReview(
            year = year,
            to = dateOf(minOf(period.to, history.today).coerceAtLeast(period.from)),
            total = overview.total,
            before = overview.before,
            activeDays = overview.activeDays,
            top = videos.ifEmpty { best }.take(TOP_TITLES).map(titles::row),
            months = overview.months.filter { it.year == year }.let { known ->
                (1..12).map { month -> known.find { it.month == month } ?: StatsMonth(year, month, StatsAmount()) }
            },
            genres = overview.genres.take(REVIEW_GENRES),
            videoTitles = videos.size,
            newTitles = videos.count { firstDays[it] in period },
            streak = totals.streak(),
            longestDay = totals.longestDay(),
            binge = binge(titles),
            artist = artists.maxByOrNull { (_, played) -> played.first }?.let { (name, played) ->
                StatsArtist(name, played.first.milliseconds, played.second)
            },
            calendar = overview.calendar,
        )
    }
}
