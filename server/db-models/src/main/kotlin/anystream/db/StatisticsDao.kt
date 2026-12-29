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

import anystream.db.statistics.History
import anystream.db.statistics.PlaySource
import anystream.db.statistics.PlayStore
import anystream.db.statistics.Plays
import anystream.db.statistics.StatisticsViews
import anystream.db.statistics.Tally
import anystream.db.statistics.TitleTally
import anystream.db.statistics.UNKNOWN
import anystream.db.statistics.bit
import anystream.db.statistics.dateOf
import anystream.db.tables.references.AUDIOBOOK_LISTEN
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.MUSIC_LISTEN
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.db.tables.references.USER
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.User
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsDay
import anystream.models.api.StatsEpisode
import anystream.models.api.StatsKind
import anystream.models.api.StatsLibraries
import anystream.models.api.StatsLibrary
import anystream.models.api.StatsLibraryName
import anystream.models.api.StatsMethod
import anystream.models.api.StatsNeverWatched
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsPlays
import anystream.models.api.StatsQuery
import anystream.models.api.StatsReason
import anystream.models.api.StatsReview
import anystream.models.api.StatsSeason
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTitleSort
import anystream.models.api.StatsTitles
import anystream.models.api.StatsUnwatchedTitle
import anystream.models.api.StatsUser
import anystream.models.toPublic
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.TimeSource

private const val TITLES_PER_PAGE = 48
private const val PLAYS_PER_PAGE = 50

/** Tracks of an album with a longer break aren't one play. */
private val MAX_ALBUM_BREAK = 1.hours

/** For [StatsTitleSort.UNFINISHED]. */
private val UNFINISHED_AFTER = 30.days
private val MIN_STARTED = 5.minutes

/** Newer titles aren't called never watched. */
private val NEW_TITLE = 30.days

/** Few enough for one statement. */
private const val MAX_IDS = 500

/** Whose history it is. */
sealed interface StatsOwner {
    /** With music and audiobooks, and only of titles that the user can see. */
    data class Own(
        val userId: UserId,
        val access: ContentAccess,
    ) : StatsOwner

    /** Movies and shows of all users. */
    data object Server : StatsOwner
}

/** Adds up what was played, over the whole history and with every filter. */
@SingleIn(ServerScope::class)
class StatisticsDao(
    private val db: DSLContext,
    private val storageDao: StorageDao,
    private val clock: Clock,
) {
    @Inject
    constructor(db: DSLContext, storageDao: StorageDao) : this(db, storageDao, Clock.System)

    private val store = PlayStore(db, TimeSource.Monotonic)

    suspend fun fetchOptions(
        owner: StatsOwner,
        zone: TimeZone,
    ): StatsOptions {
        val history = findHistory(owner, zone)
        val plays = history.plays
        val years = sortedSetOf<Int>(Comparator.reverseOrder())
        val devices = Tally(plays.devices.size)
        val libraries = HashSet<LibraryId>()
        val kinds = HashSet<StatsKind>()
        var importedUntil: Int? = null
        val everything = history.select(StatsQuery(zone.id))
        everything.forEach { row, day, millis ->
            years += dateOf(day).year
            kinds += plays.kindOf(row)
            if (plays.library[row] != UNKNOWN) libraries += plays.libraries[plays.library[row]]
            if (plays.device[row] != UNKNOWN) devices.add(plays.device[row], 0, millis)
            if (plays.isFrom(row, PlaySource.IMPORTED)) importedUntil = day
        }
        return StatsOptions(
            first = history.firstDay?.let(::dateOf),
            years = years.toList(),
            kinds = kinds.sorted(),
            devices = plays.devices.indices
                .filter { !devices.isEmpty(it) }
                .sortedByDescending(devices::timeOf)
                .map(plays.devices::get),
            libraries = findLibraries().filter { it.id in libraries && owner.canSee(it.id) },
            users = if (owner == StatsOwner.Server) findUsers().sortedBy { it.displayName.lowercase() } else emptyList(),
            importedUntil = importedUntil?.let(::dateOf),
            detailsSince = history.detailsSince?.let(::dateOf),
        )
    }

    suspend fun fetchOverview(
        owner: StatsOwner,
        query: StatsQuery,
    ): StatsOverview {
        val history = findHistory(owner, query.timeZone)
        val views = StatisticsViews(history, query)
        val overview = views.overview()
        val hasOneUser = owner is StatsOwner.Own || query.userId != null
        val plays = PlayReader(history.plays, owner)
        val highlights = if (hasOneUser) {
            val first = views.firstPlay()?.let { (row, millis) -> PlayGroup(listOf(row), millis.toLong()) }
            views.highlights().copy(first = first?.let { plays.withDetails(listOf(it)) }?.single())
        } else {
            null
        }
        val rows = if (views.period.days == 1) buildList { views.forEachPlay { row, _, millis -> add(row to millis) } } else emptyList()
        return overview.copy(
            top = overview.top.map { top -> top.copy(titles = withEpisodeCounts(top.titles, owner)) },
            highlights = highlights,
            plays = plays.withDetails(groupTracks(history.plays, rows)),
        )
    }

    /** @param cursor from the last answer, null for the first page. */
    suspend fun fetchTitles(
        owner: StatsOwner,
        query: StatsQuery,
        sort: StatsTitleSort,
        cursor: Int? = null,
    ): StatsTitles {
        val history = findHistory(owner, query.timeZone)
        val views = StatisticsViews(history, query)
        val titles = views.tallyTitles()
        val best = titles.best(query.measure)
        val sorted = when (sort) {
            StatsTitleSort.MOST -> best
            StatsTitleSort.LATEST -> latestFirst(history.plays, views)
            StatsTitleSort.AGAIN -> best.filter { titles.finishedTitles[it] >= 2 }.sortedByDescending { titles.finishedTitles[it] }
            StatsTitleSort.UNFINISHED -> findUnfinished(owner, query, history, latestFirst(history.plays, views))
        }
        val start = cursor ?: 0
        val page = sorted.drop(start).take(TITLES_PER_PAGE)
        return StatsTitles(
            titles = withEpisodeCounts(page.map(titles::row), owner),
            count = sorted.size,
            genres = StatisticsViews(history, query.copy(genre = null)).genresByAmount().map { it.name },
            nextCursor = (start + TITLES_PER_PAGE).takeIf { it < sorted.size }?.toString(),
        )
    }

    private fun latestFirst(
        plays: Plays,
        views: StatisticsViews,
    ): List<Int> {
        val titles = LinkedHashSet<Int>()
        views.forEachPlay { row, _, _ -> plays.titleOf(row).let { titles.remove(it).also { _ -> titles += it } } }
        return titles.toList().asReversed()
    }

    /** Those of [titles] that weren't gone on with. What was finished before the period or marked as watched counts too. */
    private suspend fun findUnfinished(
        owner: StatsOwner,
        query: StatsQuery,
        history: History,
        titles: List<Int>,
    ): List<Int> {
        val plays = history.plays
        val everything = TitleTally(plays)
        val lastPlayed = LongArray(plays.titles.size)
        history.select(StatsQuery(query.zone, userId = query.userId)).forEach { row, day, millis ->
            everything.add(row, day, millis)
            lastPlayed[plays.titleOf(row)] = plays.endOf(row)
        }
        val userId = (owner as? StatsOwner.Own)?.userId ?: query.userId
        val since = history.now - UNFINISHED_AFTER.inWholeMilliseconds
        val amounts = everything.amounts()
        val old = titles.filter { title ->
            val kind = plays.titles[title].kind
            plays.titles[title].exists && lastPlayed[title] < since && when (kind) {
                StatsKind.MOVIES -> amounts[title].time > MIN_STARTED && everything.finishedTitles[title] == 0
                StatsKind.SHOWS -> true
                else -> false
            }
        }
        val watched = findWatched(userId)
        val episodes = findEpisodes(old.filter { plays.titles[it].kind == StatsKind.SHOWS }.map { plays.titles[it].id }, owner)
            .groupBy { it.showId }
        return old.filter { title ->
            val id = plays.titles[title].id
            if (plays.titles[title].kind == StatsKind.MOVIES) return@filter id !in watched
            val finished = everything.finishedEpisodes[title].orEmpty()
            episodes[id].orEmpty().any { it.season != 0 && it.id !in watched && it.season to it.episode !in finished }
        }
    }

    /** Null when there is no such title for the user. */
    suspend fun fetchTitle(
        owner: StatsOwner,
        titleId: MetadataId,
        query: StatsQuery,
    ): StatsTitle? {
        val history = findHistory(owner, query.timeZone)
        val plays = history.plays
        val everything = TitleTally(plays)
        var firstDay: Int? = null
        history.select(StatsQuery(query.zone, userId = query.userId), titleId).forEach { row, day, millis ->
            if (firstDay == null) firstDay = day
            everything.add(row, day, millis)
        }
        if (firstDay == null) return findUnplayedTitle(owner, titleId)?.let { title -> StatsTitle(title, seasons = seasons(title, owner)) }
        val number = plays.titles.indexOfFirst { it.id == titleId }
        val row = withEpisodeCounts(listOf(everything.row(number)), owner).single()
        val views = StatisticsViews(history, query, titleId)
        val (unit, buckets) = views.buckets()
        return StatsTitle(
            title = row,
            genres = plays.titles[number].genres.map(plays.genres::get),
            firstPlayed = dateOf(firstDay),
            total = views.total(),
            unit = unit,
            buckets = buckets,
            seasons = seasons(row, owner, everything, plays, number),
            users = if (owner == StatsOwner.Server) {
                val users = findUsers().associateBy { it.id }
                views.users().mapNotNull { (id, amount) -> users[id]?.let { StatsUser(it, amount) } }
            } else {
                emptyList()
            },
        )
    }

    private suspend fun findUnplayedTitle(
        owner: StatsOwner,
        id: MetadataId,
    ): StatsTitleRow? {
        val types = buildList {
            addAll(listOf(MediaType.MOVIE, MediaType.TV_SHOW))
            if (owner is StatsOwner.Own) addAll(listOf(MediaType.MUSIC_ALBUM, MediaType.AUDIOBOOK))
        }
        val record = db
            .select(METADATA.TITLE, METADATA.MEDIA_TYPE, METADATA.FIRST_AVAILABLE_AT)
            .from(METADATA)
            .where(METADATA.ID.eq(id), METADATA.MEDIA_TYPE.`in`(types), owner.access.allowsTitle())
            .awaitFirstOrNull() ?: return null
        val kind = when (record.value2()) {
            MediaType.TV_SHOW -> StatsKind.SHOWS
            MediaType.MUSIC_ALBUM -> StatsKind.MUSIC
            MediaType.AUDIOBOOK -> StatsKind.AUDIOBOOKS
            else -> StatsKind.MOVIES
        }
        val year = record
            .value3()
            ?.toString()
            ?.take(4)
            ?.toIntOrNull()
        val title = StatsTitleRow(id, kind, record.value1().orEmpty(), year = year)
        return withEpisodeCounts(listOf(title), owner).single()
    }

    private suspend fun seasons(
        title: StatsTitleRow,
        owner: StatsOwner,
        finished: TitleTally? = null,
        plays: Plays? = null,
        number: Int = UNKNOWN,
    ): List<StatsSeason> {
        if (title.kind != StatsKind.SHOWS) return emptyList()
        val episodes = HashMap<Pair<Int, Int>, StatsEpisode>()
        findEpisodes(listOf(title.id), owner).forEach { episodes[it.season to it.episode] = StatsEpisode(it.episode, it.title, 0) }
        plays?.items?.forEachIndexed { index, item ->
            if (item.title != number || item.season == null || finished == null) return@forEachIndexed
            item.episodes.forEach { episode ->
                val known = episodes[item.season to episode] ?: StatsEpisode(episode, if (episode == item.episode) item.name else "", 0)
                episodes[item.season to episode] = known.copy(finished = known.finished + finished.finished[index])
            }
        }
        return episodes.entries
            .groupBy({ it.key.first }) { it.value }
            .toSortedMap()
            .map { (season, episodes) -> StatsSeason(season, episodes.sortedBy { it.episode }) }
    }

    /** @param cursor from the last answer, null for the first page. */
    suspend fun fetchPlays(
        owner: StatsOwner,
        query: StatsQuery,
        titleId: MetadataId? = null,
        cursor: String? = null,
    ): StatsPlays {
        val history = findHistory(owner, query.timeZone)
        val plays = history.plays
        val views = StatisticsViews(history, query, titleId)
        val end = cursor?.let(PlayCursor::parse)
        val rows = ArrayList<Pair<Int, Int>>()
        views.forEachPlay { row, _, millis -> if (end == null || end.isAfter(plays, row)) rows += row to millis }
        rows.reverse()

        val groups = groupTracks(plays, rows, PLAYS_PER_PAGE + 1)
        val page = groups.take(PLAYS_PER_PAGE)
        val days = page.mapTo(HashSet()) { history.dayOf(it.rows.first()) }
        val total = Tally(1)
        val byDay = days.sortedDescending()
        val dayTally = Tally(byDay.size)
        val dayNumbers = byDay.withIndex().associate { (index, day) -> day to index }
        views.forEachPlay { row, day, millis ->
            total.add(0, plays.titleOf(row), millis)
            dayNumbers[day]?.let { dayTally.add(it, plays.titleOf(row), millis) }
        }
        return StatsPlays(
            plays = PlayReader(history.plays, owner).withDetails(page),
            days = byDay.mapIndexed { index, day -> StatsDay(dateOf(day), dayTally[index]) },
            nextCursor = if (groups.size > PLAYS_PER_PAGE) PlayCursor.of(plays, page.last().rows.last()).toString() else null,
            total = total[0],
        )
    }

    /**
     * Removes an entry with a [StatsPlay.id] from the history of the user.
     *
     * @return false when there is no such entry.
     */
    suspend fun deletePlay(
        userId: UserId,
        id: String,
    ): Boolean {
        if (id.startsWith(IMPORTED_PREFIX)) {
            val parts = id.removePrefix(IMPORTED_PREFIX).split(':', limit = 3)
            if (parts.size != 3 || parts[1] != userId.value) return false
            return db.transactionCoroutine { it.dsl().hideImported(userId, MetadataId(parts[0]), serverId = parts[2]) }
        }
        val ids = id.drop(1).split('.').map { it.toIntOrNull() ?: return false }
        val statement = when (id.firstOrNull()) {
            'h' -> return db.transactionCoroutine { it.dsl().deleteHistory(userId, ids) }
            'm' -> db.deleteFrom(MUSIC_LISTEN).where(MUSIC_LISTEN.USER_ID.eq(userId), MUSIC_LISTEN.ID.`in`(ids))
            'a' -> db.deleteFrom(AUDIOBOOK_LISTEN).where(AUDIOBOOK_LISTEN.USER_ID.eq(userId), AUDIOBOOK_LISTEN.ID.`in`(ids))
            else -> return false
        }
        return statement.awaitFirstOrNull() != 0
    }

    suspend fun fetchReview(
        userId: UserId,
        access: ContentAccess,
        zone: TimeZone,
        year: Int,
    ): StatsReview {
        val query = StatsQuery(zone.id, LocalDate(year, 1, 1), LocalDate(year, 12, 31), compares = true)
        val review = StatisticsViews(findHistory(StatsOwner.Own(userId, access), zone), query).review(year)
        return review.copy(top = withEpisodeCounts(review.top, StatsOwner.Own(userId, access)))
    }

    // Only for the server

    suspend fun fetchPeople(query: StatsQuery): StatsPeople {
        val users = findUsers().filter { query.userId == null || it.id == query.userId }
        return StatisticsViews(findHistory(StatsOwner.Server, query.timeZone), query).people(users)
    }

    suspend fun fetchPlayback(query: StatsQuery): StatsPlayback =
        StatisticsViews(findHistory(StatsOwner.Server, query.timeZone), query).playback()

    /** @param cursor of the titles that were never watched. */
    suspend fun fetchLibraries(
        query: StatsQuery,
        cursor: Int? = null,
    ): StatsLibraries {
        val history = findHistory(StatsOwner.Server, query.timeZone)
        val views = StatisticsViews(history, query)
        val amounts = views.libraries()
        val sizes = storageDao.findTitlesWithoutHistory(query.libraryId)
        // Also what was only marked as watched.
        val watched = history.plays.titles.mapTo(HashSet()) { it.id } + sizes.filter { it.lastWatchedAt != null }.map { it.id }
        val titles = db
            .selectDistinct(DIRECTORY.LIBRARY_ID, coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID))
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(isPlayable(ContentAccess.All, query.libraryId))
            .fetchAsync()
            .await()
            .filter { it.value2() != null }
            .groupBy({ it.value1()!! }) { it.value2()!! }
        val libraries = findLibraries().filter { it.isVideo && (query.libraryId == null || it.id == query.libraryId) }.map { library ->
            StatsLibrary(
                library = library,
                titles = titles[library.id].orEmpty().size,
                titlesPlayed = titles[library.id].orEmpty().count(watched::contains),
                amount = history.plays.libraries
                    .indexOf(library.id)
                    .let { if (it == UNKNOWN) StatsAmount() else amounts[it] },
            )
        }
        val known = libraries.map { it.library.id }.toSet()
        val others = StatisticsViews(history, query).run {
            val tally = Tally(1)
            forEachPlay { row, _, millis ->
                val library = history.plays.library[row]
                if (library == UNKNOWN || history.plays.libraries[library] !in known) tally.add(0, history.plays.titleOf(row), millis)
            }
            tally[0]
        }

        val newSince = clock.now() - NEW_TITLE
        val neverWatched = sizes.filter { it.id !in watched && it.firstAddedAt < newSince }
        val rows = findTitleRows(neverWatched.map { it.id })
        val wanted = neverWatched.filter { rows[it.id] != null && (query.kind == null || rows[it.id]?.kind == query.kind) }
        val start = cursor ?: 0
        val page = wanted.drop(start).take(TITLES_PER_PAGE)
        val pageRows = withEpisodeCounts(page.map { rows.getValue(it.id) }, StatsOwner.Server)
        return StatsLibraries(
            libraries = libraries,
            others = others,
            neverWatched = StatsNeverWatched(
                count = wanted.size,
                sizeBytes = wanted.sumOf { it.sizeBytes },
                titles = page.mapIndexed { index, title -> StatsUnwatchedTitle(pageRows[index], title.sizeBytes, title.firstAddedAt) },
                nextCursor = (start + TITLES_PER_PAGE).takeIf { it < wanted.size }?.toString(),
            ),
        )
    }

    // What else is needed

    private val StatsQuery.timeZone: TimeZone get() = TimeZoneContext.System.get(zone)

    private val StatsOwner.access: ContentAccess get() = (this as? StatsOwner.Own)?.access ?: ContentAccess.All

    private fun StatsOwner.canSee(library: LibraryId): Boolean = access.allowsLibrary(library)

    private suspend fun findHistory(
        owner: StatsOwner,
        zone: TimeZone,
    ): History {
        val plays = store.find((owner as? StatsOwner.Own)?.userId)
        return History(plays, zone, clock.now(), findVisible(plays, owner.access))
    }

    private suspend fun findVisible(
        plays: Plays,
        access: ContentAccess,
    ): BooleanArray? {
        if (!access.isLimited) return null
        val visible = plays.titles.map { it.id }.chunked(MAX_IDS).flatMapTo(HashSet()) { ids ->
            db
                .select(METADATA.ID)
                .from(METADATA)
                .where(METADATA.ID.`in`(ids), access.allowsTitle())
                .awaitInto<MetadataId>()
        }
        return BooleanArray(plays.items.size) { plays.titles[plays.items[it].title].id in visible }
    }

    private suspend fun findUsers(): List<UserPublic> = db.selectFrom(USER).awaitInto<User>().map(User::toPublic)

    private suspend fun findLibraries(): List<StatsLibraryName> =
        db
            .select(LIBRARY.ID, LIBRARY.NAME, LIBRARY.MEDIA_KIND)
            .from(LIBRARY)
            .orderBy(LIBRARY.NAME, LIBRARY.ID)
            .fetchAsync()
            .await()
            .map { (id, name, kind) -> StatsLibraryName(id!!, name!!, kind!!) }

    private val StatsLibraryName.isVideo: Boolean get() = mediaKind == MediaKind.MOVIE || mediaKind == MediaKind.TV

    private suspend fun findTitleRows(ids: List<MetadataId>): Map<MetadataId, StatsTitleRow> =
        ids
            .chunked(MAX_IDS)
            .flatMap { chunk ->
                db
                    .select(METADATA.ID, METADATA.TITLE, METADATA.MEDIA_TYPE, METADATA.FIRST_AVAILABLE_AT)
                    .from(METADATA)
                    .where(METADATA.ID.`in`(chunk))
                    .fetchAsync()
                    .await()
            }.associate { (id, title, type, releasedAt) ->
                val kind = if (type == MediaType.TV_SHOW) StatsKind.SHOWS else StatsKind.MOVIES
                id!! to StatsTitleRow(id, kind, title.orEmpty(), year = releasedAt?.toString()?.take(4)?.toIntOrNull())
            }

    private suspend fun findWatched(userId: UserId?): Set<MetadataId> {
        val query = db.select(WATCHED_MEDIA.METADATA_ID).from(WATCHED_MEDIA)
        return (if (userId == null) query else query.where(WATCHED_MEDIA.USER_ID.eq(userId))).awaitInto<MetadataId>().toSet()
    }

    private class OwnedEpisode(
        val showId: MetadataId,
        val id: MetadataId,
        val season: Int,
        val episode: Int,
        val title: String,
    )

    /** Those with a file. */
    private suspend fun findEpisodes(
        showIds: List<MetadataId>,
        owner: StatsOwner,
    ): List<OwnedEpisode> =
        showIds.chunked(MAX_IDS).flatMap { ids ->
            db
                .select(METADATA.ROOT_ID, METADATA.ID, METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.TITLE)
                .from(METADATA)
                .where(
                    METADATA.ROOT_ID.`in`(ids),
                    METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                    METADATA.PARENT_INDEX.isNotNull,
                    METADATA.INDEX.isNotNull,
                    METADATA.ID.`in`(playableIds(owner.access)),
                ).fetchAsync()
                .await()
                .map { (show, id, season, episode, title) -> OwnedEpisode(show!!, id!!, season!!, episode!!, title.orEmpty()) }
        }

    private suspend fun withEpisodeCounts(
        titles: List<StatsTitleRow>,
        owner: StatsOwner,
    ): List<StatsTitleRow> {
        val shows = titles.filter { it.kind == StatsKind.SHOWS && it.exists }.map { it.id }
        if (shows.isEmpty()) return titles
        val counts = findEpisodes(shows, owner).filter { it.season != 0 }.groupingBy { it.showId }.eachCount()
        return titles.map { title -> if (title.id in shows) title.copy(episodeCount = counts[title.id] ?: 0) else title }
    }

    // Single entries

    /** What is shown as one entry. */
    private class PlayGroup(
        val rows: List<Int>,
        val millis: Long,
    )

    /** Tracks of an album in a row become one entry. The [rows] can be in both directions. */
    private fun groupTracks(
        plays: Plays,
        rows: List<Pair<Int, Int>>,
        limit: Int = Int.MAX_VALUE,
    ): List<PlayGroup> {
        val groups = ArrayList<PlayGroup>()
        var index = 0
        while (index < rows.size && groups.size < limit) {
            val group = mutableListOf(rows[index++])
            while (index < rows.size && plays.isSameAlbum(group.last().first, rows[index].first)) group += rows[index++]
            groups += PlayGroup(group.map { it.first }, group.sumOf { it.second.toLong() })
        }
        return groups
    }

    private fun Plays.isSameAlbum(
        first: Int,
        second: Int,
    ): Boolean {
        if (!isFrom(first, PlaySource.MUSIC) || !isFrom(second, PlaySource.MUSIC)) return false
        val (earlier, later) = minOf(first, second) to maxOf(first, second)
        return titleOf(first) == titleOf(second) && start[later] - endOf(earlier) < MAX_ALBUM_BREAK.inWholeMilliseconds
    }

    private class PlayDetails(
        val client: String?,
        val height: Int?,
    )

    private inner class PlayReader(
        private val plays: Plays,
        private val owner: StatsOwner,
    ) {
        suspend fun withDetails(groups: List<PlayGroup>): List<StatsPlay> {
            if (groups.isEmpty()) return emptyList()
            val rows = groups.map { it.rows.first() }
            val details = HashMap<Int, PlayDetails>()
            rows.filter { plays.isFrom(it, PlaySource.VIDEO) }.chunked(MAX_IDS).forEach { chunk ->
                db
                    .select(PLAYBACK_HISTORY.ID, PLAYBACK_HISTORY.CLIENT, PLAYBACK_HISTORY.HEIGHT)
                    .from(PLAYBACK_HISTORY)
                    .where(PLAYBACK_HISTORY.ID.`in`(chunk.map(plays.id::get)))
                    .fetchAsync()
                    .await()
                    .forEach { (id, client, height) -> details[id!!] = PlayDetails(client, height) }
            }
            val users = if (owner == StatsOwner.Server) findUsers().associateBy { it.id } else emptyMap()
            return groups.map { build(it, details, users) }
        }

        fun build(
            group: PlayGroup,
            details: Map<Int, PlayDetails> = emptyMap(),
            users: Map<UserId, UserPublic> = emptyMap(),
        ): StatsPlay {
            val row = group.rows.min()
            val item = plays.items[plays.item[row]]
            val title = plays.titles[item.title]
            val isEpisode = title.kind == StatsKind.SHOWS
            val detail = details[plays.id[row]].takeIf { plays.isFrom(row, PlaySource.VIDEO) }
            val mask = plays.reasons[row].toInt()
            return StatsPlay(
                id = group.toId(),
                kind = title.kind,
                title = if (isEpisode) item.name else title.name,
                subtitle = if (isEpisode) title.name else title.creator,
                season = item.season,
                episode = item.episode,
                lastEpisode = item.lastEpisode?.takeIf { it != item.episode },
                titleId = title.id,
                exists = title.exists,
                tracks = group.rows.size,
                startedAt = Instant.fromEpochMilliseconds(plays.start[row]),
                endedAt = Instant.fromEpochMilliseconds(group.rows.maxOf(plays::endOf)),
                played = group.millis.milliseconds,
                isComplete = plays.isComplete[row],
                isImported = plays.isFrom(row, PlaySource.IMPORTED),
                user = users[plays.users[plays.user[row]]],
                device = plays.devices.getOrNull(plays.device[row]),
                client = detail?.client,
                isRemote = plays.remote[row]
                    .toInt()
                    .takeIf { it != UNKNOWN }
                    ?.let { it == 1 },
                method = StatsMethod.entries.getOrNull(plays.method[row].toInt()),
                reasons = StatsReason.entries.filterTo(LinkedHashSet()) { mask and it.bit != 0 },
                height = detail?.height,
            )
        }

        private fun PlayGroup.toId(): String {
            val first = rows.first()
            val ids = rows.joinToString(".") { plays.id[it].toString() }
            return when (PlaySource.entries[plays.source[first].toInt()]) {
                PlaySource.VIDEO -> {
                    "h$ids"
                }

                PlaySource.MUSIC -> {
                    "m$ids"
                }

                PlaySource.AUDIOBOOK -> {
                    "a$ids"
                }

                PlaySource.IMPORTED -> {
                    val item = plays.items[plays.item[first]].id
                    // The server is the last, as it can contain anything.
                    "$IMPORTED_PREFIX${item.value}:${plays.users[plays.user[first]].value}:${plays.importedFrom[plays.id[first]]}"
                }
            }
        }
    }

    companion object {
        /** Whether [fetchPlays] understands it. */
        fun isPlayCursor(text: String): Boolean = PlayCursor.parse(text) != null
    }
}

private const val IMPORTED_PREFIX = "i:"

/** The last entry of a page, everything after it started earlier. */
private data class PlayCursor(
    val start: Long,
    val source: Int,
    val id: Int,
) {
    fun isAfter(
        plays: Plays,
        row: Int,
    ): Boolean = compareValuesBy(of(plays, row), this, PlayCursor::start, PlayCursor::source, PlayCursor::id) < 0

    override fun toString() = "$start.$source.$id"

    companion object {
        fun of(
            plays: Plays,
            row: Int,
        ) = PlayCursor(plays.start[row], plays.source[row].toInt(), plays.id[row])

        fun parse(text: String): PlayCursor? {
            val parts = text.split('.').map { it.toLongOrNull() ?: return null }
            if (parts.size != 3 || parts.drop(1).any { it !in 0..Int.MAX_VALUE }) return null
            return PlayCursor(parts[0], parts[1].toInt(), parts[2].toInt())
        }
    }
}
