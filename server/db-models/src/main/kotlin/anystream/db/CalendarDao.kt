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

import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.ACQUISITION_ITEM
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_REQUEST
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.SHOW_FOLLOW
import anystream.db.tables.references.TITLE_RELEASE_DATE
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.api.CalendarDownload
import anystream.models.api.CalendarEntry
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarResponse
import anystream.models.api.CalendarScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record1
import org.jooq.SelectConditionStep
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.impl.DSL.`when`
import kotlin.time.Clock
import kotlin.time.Instant

private const val MAX_CALENDAR_ENTRIES = 1000

/** Each of them has an entry. The others only count for movies without any of these, the first one that is known. */
private val MAIN_RELEASES = setOf(ReleaseDateType.CINEMA, ReleaseDateType.DIGITAL, ReleaseDateType.DISC)
private val OTHER_RELEASES = listOf(ReleaseDateType.PREMIERE, ReleaseDateType.TV, ReleaseDateType.OTHER)

private val ENDED_REQUESTS = setOf(RequestState.DENIED, RequestState.WITHDRAWN, RequestState.ENDED)

private val LOADING_STATES = setOf(
    AcquisitionState.SENDING,
    AcquisitionState.CHECKING,
    AcquisitionState.DOWNLOADING,
    AcquisitionState.IMPORTING,
)

/** When movies and episodes come out, whether there is a file of them or not. Specials are left out. */
@SingleIn(ServerScope::class)
@Inject
class CalendarDao(
    private val db: DSLContext,
) {
    /**
     * What comes out from [from] until [to], both included. Titles that the server only knows aren't part of it: they have to be in a
     * library, monitored, or requested by [userId] themselves.
     *
     * @param kinds what is returned, also for the dates before and after.
     * @param canManage whether the user sees what is downloaded.
     */
    suspend fun find(
        userId: UserId,
        access: ContentAccess,
        from: LocalDate,
        to: LocalDate,
        scope: CalendarScope = CalendarScope.ALL,
        kinds: Set<CalendarKind> = CalendarKind.entries.toSet(),
        canManage: Boolean = false,
        now: Instant = Clock.System.now(),
    ): CalendarResponse {
        val (followsWatched) = db.fetchFollowState(userId)
        val sources = CalendarSources(db, userId, access, scope, followsWatched)
        val hasMovies = CalendarKind.MOVIE in kinds
        val shows = if (CalendarKind.EPISODE in kinds) sources.findShows().takeUnless { it.isEmpty } else null
        val found = buildList {
            if (shows != null) addAll(sources.findEpisodes(shows, from, to))
            if (hasMovies) {
                addAll(sources.findReleases(from, to))
                addAll(sources.findMoviesWithoutReleases(from, to))
            }
        }.sortedWith(ENTRY_ORDER)
        val entries = found.take(MAX_CALENDAR_ENTRIES)
        val downloads = if (canManage) {
            findDownloads(
                entries.filterNot { it.isAvailable }.map { it.metadataId },
                access,
                now,
            )
        } else {
            emptyMap()
        }
        return CalendarResponse(
            entries = entries.map { entry -> downloads[entry.metadataId]?.let { entry.copy(download = it) } ?: entry },
            nextDate = sources.findDates(hasMovies, shows, after = to).minOrNull(),
            previousDate = sources.findDates(hasMovies, shows, before = from).maxOrNull(),
            isComplete = found.size <= MAX_CALENDAR_ENTRIES,
        )
    }

    private suspend fun findDownloads(
        ids: Collection<MetadataId>,
        access: ContentAccess,
        now: Instant,
    ): Map<MetadataId, CalendarDownload> {
        val found = HashMap<MetadataId, CalendarDownload>()
        for (chunk in ids.distinct().chunked(WANTED_QUERY_IDS)) {
            db
                .select(WANTED_ITEM.METADATA_ID, WANTED_ITEM.AVAILABLE_AT)
                .from(WANTED_ITEM)
                .join(WANTED_VERSION)
                .on(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID))
                .where(
                    WANTED_ITEM.METADATA_ID.`in`(chunk),
                    // One that was deleted doesn't come back by itself.
                    WANTED_ITEM.FILE_STATE.ne(WantedFileState.GONE),
                    isWantedItem(),
                    access.libraryIds?.let(WANTED_VERSION.LIBRARY_ID::`in`) ?: noCondition(),
                ).fetchAsync()
                .await()
                .forEach { (id, availableAt) ->
                    val isOut = availableAt != null && availableAt <= now
                    if (isOut) found[id!!] = CalendarDownload.MISSING else found.putIfAbsent(id!!, CalendarDownload.MONITORED)
                }
            db
                .select(ACQUISITION_ITEM.METADATA_ID)
                .from(ACQUISITION_ITEM)
                .join(ACQUISITION)
                .on(ACQUISITION.ID.eq(ACQUISITION_ITEM.ACQUISITION_ID))
                .where(
                    ACQUISITION_ITEM.METADATA_ID.`in`(chunk),
                    ACQUISITION_ITEM.STATE.eq(AcquisitionItemState.WANTED),
                    ACQUISITION.STATE.`in`(LOADING_STATES),
                    access.allowsDownload(ACQUISITION.LIBRARY_ID, ACQUISITION.METADATA_ID),
                ).awaitInto<MetadataId>()
                .forEach { found[it] = CalendarDownload.DOWNLOADING }
        }
        return found
    }
}

private val ENTRY_ORDER = compareBy<CalendarEntry>(
    { it.date },
    { it.showTitle ?: it.title },
    { it.showId?.value },
    { it.season },
    { it.episode },
    { it.release },
    { it.metadataId.value },
)

/** The shows whose episodes are in the calendar. They're found once, as looking for them again with each episode takes long. */
private class CalendarShows(
    /** Those with all of their seasons. */
    val whole: Set<MetadataId>,
    /** Those that the user has chosen to follow or listed. */
    private val chosen: Set<MetadataId>,
    /** Seasons that the user has requested, null for the whole show. */
    val requested: Map<MetadataId, Set<Int?>>,
) {
    val isEmpty: Boolean get() = whole.isEmpty() && requested.isEmpty()

    fun isMine(
        showId: MetadataId?,
        season: Int?,
    ): Boolean = showId in chosen || requested[showId]?.let { null in it || season in it } == true

    fun hasEpisode(): Condition =
        requested.entries.fold(METADATA.ROOT_ID.`in`(whole)) { condition, (showId, seasons) ->
            when {
                showId in whole -> condition
                null in seasons -> condition.or(METADATA.ROOT_ID.eq(showId))
                else -> condition.or(METADATA.ROOT_ID.eq(showId).and(METADATA.PARENT_INDEX.`in`(seasons)))
            }
        }
}

/** Where the dates come from: episodes, the releases of movies, and movies whose releases aren't known. */
private class CalendarSources(
    private val db: DSLContext,
    private val userId: UserId,
    private val access: ContentAccess,
    private val scope: CalendarScope,
    private val followsWatched: Boolean,
) {
    private val isKnown = isInLibrary().or(isMonitored())
    private val isMine = isChosen().or(isRequested())
    private val isShownMovie = METADATA.MEDIA_TYPE
        .eq(MediaType.MOVIE)
        .and(access.allowsTitle())
        .and(isKnown.or(isRequested()))
        .and(if (scope == CalendarScope.MINE) isMine else noCondition())

    /** When only the year is known, a day in it was made up. */
    private val isShownRelease = isShownMovie
        .and(isMainRelease())
        .and(TITLE_RELEASE_DATE.TYPE.ne(ReleaseDateType.OTHER).or(monthAndDay(TITLE_RELEASE_DATE.DATE).ne("12-31")))
    private val isShownWithoutReleases = isShownMovie
        .and(
            notExists(selectOne().from(TITLE_RELEASE_DATE).where(TITLE_RELEASE_DATE.METADATA_ID.eq(METADATA.ID))),
        ).and(monthAndDay(METADATA.FIRST_AVAILABLE_AT).ne("01-01"))

    private fun isShownEpisode(shows: CalendarShows): Condition =
        METADATA.MEDIA_TYPE
            .eq(MediaType.TV_EPISODE)
            .and(METADATA.PARENT_INDEX.gt(0))
            .and(shows.hasEpisode())

    suspend fun findShows(): CalendarShows {
        val requested = db
            .select(MEDIA_REQUEST.METADATA_ID, MEDIA_REQUEST.SEASON)
            .from(MEDIA_REQUEST)
            .where(isOwnRequest(), MEDIA_REQUEST.METADATA_ID.isNotNull)
            .fetchAsync()
            .await()
            .groupBy({ it.value1()!! }, { it.value2() })
        val shows = db
            .select(METADATA.ID, field(isKnown), field(isChosen()))
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.eq(MediaType.TV_SHOW), access.allowsTitle(), isKnown.or(isRequested()))
            .fetchAsync()
            .await()
        val chosen = shows.filter { it.value3() == true }.map { it.value1()!! }.toSet()
        val known = shows.filter { it.value2() == true }.map { it.value1()!! }
        val ids = shows.map { it.value1()!! }.toSet()
        return CalendarShows(
            whole = known.filter { scope == CalendarScope.ALL || it in chosen }.toSet(),
            chosen = chosen,
            requested = requested.filterKeys { it in ids }.mapValues { (_, seasons) -> seasons.toSet() },
        )
    }

    suspend fun findEpisodes(
        shows: CalendarShows,
        from: LocalDate,
        to: LocalDate,
    ): List<CalendarEntry> {
        val show = METADATA.`as`("show")
        return db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                show.ID,
                show.TITLE,
                METADATA.PARENT_ID,
                METADATA.PARENT_INDEX,
                METADATA.INDEX,
                METADATA.FIRST_AVAILABLE_AT,
                lastOfSeason(),
                field(hasOwnFile(access)),
            ).from(METADATA)
            .join(show)
            .on(show.ID.eq(METADATA.ROOT_ID))
            .where(isShownEpisode(shows), isAvailableWithin(from, to))
            .orderBy(METADATA.FIRST_AVAILABLE_AT, show.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.ID)
            .limit(MAX_CALENDAR_ENTRIES + 1)
            .fetchAsync()
            .await()
            .map { record ->
                val number = record.value7()
                CalendarEntry(
                    metadataId = record.value1()!!,
                    kind = CalendarKind.EPISODE,
                    title = record.value2().orEmpty(),
                    showId = record.value3(),
                    showTitle = record.value4().orEmpty(),
                    seasonId = record.value5(),
                    season = record.value6(),
                    episode = number,
                    date = record.value8()!!.toUtcDate(),
                    isAvailable = record.value10() == true,
                    isSeasonStart = number == 1,
                    isSeasonEnd = number != null && number > 1 && number == record.value9(),
                    isMine = shows.isMine(record.value3(), record.value6()),
                )
            }
    }

    suspend fun findReleases(
        from: LocalDate,
        to: LocalDate,
    ): List<CalendarEntry> =
        db
            // It can be the same day in several countries.
            .selectDistinct(
                METADATA.ID,
                METADATA.TITLE,
                TITLE_RELEASE_DATE.DATE,
                TITLE_RELEASE_DATE.TYPE,
                field(hasOwnFile(access)),
                field(isMine),
            ).from(TITLE_RELEASE_DATE)
            .join(METADATA)
            .on(METADATA.ID.eq(TITLE_RELEASE_DATE.METADATA_ID))
            .where(isShownRelease, TITLE_RELEASE_DATE.DATE.between(from, to))
            .orderBy(TITLE_RELEASE_DATE.DATE, METADATA.TITLE, METADATA.ID)
            .limit(MAX_CALENDAR_ENTRIES + 1)
            .fetchAsync()
            .await()
            .map { (id, title, date, type, isAvailable, isMine) -> movie(id, title, date!!, type, isAvailable, isMine) }

    suspend fun findMoviesWithoutReleases(
        from: LocalDate,
        to: LocalDate,
    ): List<CalendarEntry> =
        db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                METADATA.FIRST_AVAILABLE_AT,
                field(hasOwnFile(access)),
                field(isMine),
            ).from(METADATA)
            .where(isShownWithoutReleases, isAvailableWithin(from, to))
            .orderBy(METADATA.FIRST_AVAILABLE_AT, METADATA.TITLE, METADATA.ID)
            .limit(MAX_CALENDAR_ENTRIES + 1)
            .fetchAsync()
            .await()
            .map { (id, title, time, isAvailable, isMine) -> movie(id, title, time!!.toUtcDate(), null, isAvailable, isMine) }

    private fun movie(
        id: MetadataId?,
        title: String?,
        date: LocalDate,
        release: ReleaseDateType?,
        isAvailable: Boolean?,
        isMine: Boolean?,
    ) = CalendarEntry(
        metadataId = id!!,
        kind = CalendarKind.MOVIE,
        title = title.orEmpty(),
        date = date,
        release = release,
        isAvailable = isAvailable == true,
        isMine = isMine == true,
    )

    /** The nearest one of each kind [after] or [before] a day. */
    suspend fun findDates(
        hasMovies: Boolean,
        shows: CalendarShows?,
        after: LocalDate? = null,
        before: LocalDate? = null,
    ): List<LocalDate> {
        val isNear = after?.let { METADATA.FIRST_AVAILABLE_AT.ge(it.plus(1, DateTimeUnit.DAY).atStartOfDayIn(TimeZone.UTC)) }
            ?: METADATA.FIRST_AVAILABLE_AT.lt(before!!.atStartOfDayIn(TimeZone.UTC))
        val isNearRelease = after?.let(TITLE_RELEASE_DATE.DATE::gt) ?: TITLE_RELEASE_DATE.DATE.lt(before)

        suspend fun <T : Any> SelectConditionStep<Record1<T?>>.findNearest(field: Field<T?>): T? =
            orderBy(if (after != null) field.asc() else field.desc()).limit(1).awaitFirstOrNull()?.value1()

        suspend fun findTime(isShown: Condition): LocalDate? =
            db
                .select(METADATA.FIRST_AVAILABLE_AT)
                .from(METADATA)
                .where(isShown, isNear)
                .findNearest(METADATA.FIRST_AVAILABLE_AT)
                ?.toUtcDate()
        val release = if (hasMovies) {
            db
                .select(TITLE_RELEASE_DATE.DATE)
                .from(TITLE_RELEASE_DATE)
                .join(METADATA)
                .on(METADATA.ID.eq(TITLE_RELEASE_DATE.METADATA_ID))
                .where(isShownRelease, isNearRelease)
                .findNearest(TITLE_RELEASE_DATE.DATE)
        } else {
            null
        }
        return listOfNotNull(
            release,
            if (hasMovies) findTime(isShownWithoutReleases) else null,
            shows?.let { findTime(isShownEpisode(it)) },
        )
    }

    private fun isAvailableWithin(
        from: LocalDate,
        to: LocalDate,
    ): Condition =
        METADATA.FIRST_AVAILABLE_AT
            .ge(from.atStartOfDayIn(TimeZone.UTC))
            .and(METADATA.FIRST_AVAILABLE_AT.lt(to.plus(1, DateTimeUnit.DAY).atStartOfDayIn(TimeZone.UTC)))

    /** A file that is missing still counts. */
    private fun isInLibrary(): Condition {
        val file = MEDIA_LINK.`as`("library_file")
        val directories = access.libraryIds?.let { select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.`in`(it)) }
        return exists(
            selectOne()
                .from(file)
                .where(
                    file.METADATA_ID.eq(METADATA.ID).or(file.ROOT_METADATA_ID.eq(METADATA.ID)),
                    file.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                    file.EXTRA_TYPE.isNull,
                    directories?.let(file.DIRECTORY_ID::`in`) ?: noCondition(),
                ),
        )
    }

    private fun isMonitored(): Condition =
        exists(
            selectOne()
                .from(WANTED_VERSION)
                .where(
                    WANTED_VERSION.METADATA_ID.eq(METADATA.ID),
                    WANTED_VERSION.IS_MONITORED.isTrue,
                    access.libraryIds?.let(WANTED_VERSION.LIBRARY_ID::`in`) ?: noCondition(),
                ),
        )

    /** Nobody learns what others have requested. */
    private fun isRequested(): Condition =
        exists(
            selectOne()
                .from(MEDIA_REQUEST)
                .where(
                    MEDIA_REQUEST.METADATA_ID.eq(METADATA.ID),
                    isOwnRequest(),
                ),
        )

    private fun isOwnRequest(): Condition = MEDIA_REQUEST.USER_ID.eq(userId).and(MEDIA_REQUEST.STATE.notIn(ENDED_REQUESTS))

    /** Followed, or on the watchlist. */
    private fun isChosen(): Condition {
        val isFollowed = exists(
            selectOne()
                .from(SHOW_FOLLOW)
                .where(SHOW_FOLLOW.USER_ID.eq(userId), SHOW_FOLLOW.SHOW_ID.eq(METADATA.ID), isFollowed(followsWatched)),
        )
        val isListed = exists(
            selectOne()
                .from(USER_LIST_ITEM)
                .where(USER_LIST_ITEM.LIST_ID.`in`(watchlistId(userId)), USER_LIST_ITEM.METADATA_ID.eq(METADATA.ID)),
        )
        return isFollowed.or(isListed)
    }

    /** Whether it's the first date of a release that has an entry. */
    private fun isMainRelease(): Condition {
        val other = TITLE_RELEASE_DATE.`as`("other_release")
        val isEarlier = other.TYPE.eq(TITLE_RELEASE_DATE.TYPE).and(other.DATE.lt(TITLE_RELEASE_DATE.DATE))
        return notExists(
            selectOne()
                .from(other)
                .where(
                    other.METADATA_ID.eq(TITLE_RELEASE_DATE.METADATA_ID),
                    isEarlier.or(rankOf(other.TYPE).lt(rankOf(TITLE_RELEASE_DATE.TYPE))),
                ),
        )
    }

    private fun rankOf(type: Field<ReleaseDateType?>): Field<Int?> =
        OTHER_RELEASES
            .withIndex()
            .drop(1)
            .fold(`when`(type.`in`(MAIN_RELEASES), 0).`when`(type.eq(OTHER_RELEASES.first()), 1)) { ranks, (index, other) ->
                ranks.`when`(type.eq(other), index + 1)
            }

    private fun monthAndDay(date: Field<*>): Field<String?> = field("substr({0}, 6, 5)", String::class.java, date)
}
