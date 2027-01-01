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
package anystream.presentation.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.StatsAmount
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsOptions
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlays
import anystream.models.api.StatsQuery
import anystream.models.api.StatsUnit
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

data class StatsProps(
    val isServer: Boolean = false,
    /** From the address or the route. When it changes, it is opened. */
    val initial: StatsPlace = StatsPlace(),
    /** Browsers don't tell the name with the rest of the time zone. */
    val zoneId: String = TimeZoneContext.System.currentTimeZone().id,
    val lastLoaded: LastLoaded = LastLoaded(),
    /** On narrow screens, where a long history has too many months. */
    val groupsByQuarter: Boolean = false,
    /** @see StatsPlace.toParameters */
    val onPlaceChanged: (place: StatsPlace, replaces: Boolean) -> Unit = { _, _ -> },
    /** The page of a title outside of the statistics. */
    val onOpenTitle: (MetadataId) -> Unit = {},
    /** Albums and audiobooks have pages of their own in the apps. */
    val onOpenAlbum: (MetadataId) -> Unit = onOpenTitle,
    val onOpenAudiobook: (MetadataId) -> Unit = onOpenTitle,
)

/** From this many months on there are quarters on narrow screens. */
private const val MAX_NARROW_MONTHS = 36
private const val DAYS_OF_MONTH = 30
private const val DAYS_TO_COMPARE = 14
private const val KEPT_CONTENTS = 12

/** After it, what was loaded is asked again when it is opened. */
private val MAX_AGE = 5.minutes

private class Loaded(
    val content: StatsContent,
    /** Of the next page, null when there is none. */
    val cursor: String?,
) {
    private val since = TimeSource.Monotonic.markNow()
    val isOld: Boolean get() = since.elapsedNow() > MAX_AGE
}

/** Asked for again after [MAX_AGE], as a new entry can bring a device or a year. */
internal class KeptStatsOptions(
    private val time: TimeSource = TimeSource.Monotonic,
) {
    /** What was loaded last, also when it is old. */
    var value by mutableStateOf<StatsOptions?>(null)
        private set
    private var since: TimeMark? = null

    suspend fun get(load: suspend () -> StatsOptions): StatsOptions {
        val isFresh = since?.let { it.elapsedNow() < MAX_AGE } == true
        value?.takeIf { isFresh }?.let { return it }
        return load().also {
            value = it
            since = time.markNow()
        }
    }

    fun expire() {
        since = null
    }
}

/** Stays while another screen is open. */
private class StatsSession(
    var initial: StatsPlace,
) {
    var place by mutableStateOf(initial)

    /** What was open before, the last one is where back leads. */
    var former by mutableStateOf(emptyList<StatsPlace>())
    val options = KeptStatsOptions()
    var current by mutableStateOf<Loaded?>(null)
    var play by mutableStateOf<StatsPlay?>(null)
    var message by mutableStateOf<String?>(null)
    var isOutdated by mutableStateOf(false)
    var isNarrow by mutableStateOf(false)
    private val kept = mutableMapOf<StatsPlace, Loaded>()

    fun keep(loaded: Loaded) {
        kept.remove(loaded.content.place)
        kept[loaded.content.place] = loaded
        while (kept.size > KEPT_CONTENTS) kept.remove(kept.keys.first())
        if (loaded.content.place == place) current = loaded
    }

    fun keptFor(place: StatsPlace): Loaded? = kept[place]?.takeUnless { it.isOld }

    /** What is shown stays until something newer is loaded. */
    fun forget() {
        kept.clear()
        options.expire()
    }

    /** The address was changed from outside, for example by the back button of the browser. */
    fun open(other: StatsPlace) {
        if (other == initial) return
        initial = other
        if (other == place) return
        former = if (other in former) former.takeWhile { it != other } else emptyList()
        play = null
        place = other
    }
}

private val StatsPlace.hasParent: Boolean get() = titleId != null || reviewYear != null || filter.userId != null

/** Where back leads when the page was opened by its address. */
private fun StatsPlace.parent(): StatsPlace =
    when {
        titleId != null -> copy(titleId = null)
        reviewYear != null -> copy(reviewYear = null)
        else -> copy(filter = filter.copy(userId = null))
    }

private fun tabs(
    isServer: Boolean,
    hasPerson: Boolean,
): List<StatsTab> =
    StatsTab.entries.filter { tab ->
        when (tab) {
            StatsTab.OVERVIEW, StatsTab.TITLES, StatsTab.HISTORY -> true
            StatsTab.PLAYBACK -> isServer
            StatsTab.PEOPLE, StatsTab.LIBRARY -> isServer && !hasPerson
        }
    }

/** Without what can't be shown there. */
private fun StatsPlace.checked(isServer: Boolean): StatsPlace {
    val allowed = if (isServer) copy(reviewYear = null) else copy(filter = filter.copy(userId = null, libraryId = null))
    return if (tab in tabs(isServer, allowed.filter.userId != null)) allowed else allowed.copy(tab = StatsTab.OVERVIEW)
}

private val Throwable.isMissing: Boolean
    get() = this is NoTransformationFoundException || (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound

/** Everything that was played, by the user or by everyone on the server. */
@SingleIn(AppScope::class)
@Inject
class StatsPresenter(
    private val client: AnyStreamClient,
) : Presenter<StatsProps, StatsPageModel> {
    @Composable
    override fun model(props: StatsProps): StatsPageModel {
        val session = remember(props.isServer) {
            props.lastLoaded.content as? StatsSession
                ?: StatsSession(props.initial.checked(props.isServer)).also { props.lastLoaded.content = it }
        }
        val initial = props.initial.checked(props.isServer)
        SideEffect { session.open(initial) }
        val currentProps by rememberUpdatedState(props)
        val scope = rememberCoroutineScope()
        var loads by remember { mutableIntStateOf(0) }
        var isLoading by remember { mutableStateOf(false) }
        var hasFailed by remember { mutableStateOf(false) }
        val place = session.place
        val today = remember(place, loads) { today() }

        LaunchedEffect(session, place, loads, props.groupsByQuarter, session.isNarrow) {
            hasFailed = false
            val kept = session.keptFor(place)
            if (kept != null && session.options.value != null) {
                session.current = kept
                isLoading = false
                return@LaunchedEffect
            }
            isLoading = true
            try {
                load(session, place, today, props.copy(groupsByQuarter = props.groupsByQuarter || session.isNarrow))
                isLoading = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
                isLoading = false
            }
        }

        fun loadMore() {
            val loaded = session.current ?: return
            val paging = loaded.content.paging ?: return
            if (!paging.hasMore || paging.isLoading || loaded.content.place != session.place) return
            session.keep(Loaded(loaded.content.withPaging(paging.copy(isLoading = true, hasFailed = false)), loaded.cursor))
            scope.launch {
                try {
                    session.keep(loadPage(loaded, today, currentProps))
                } catch (e: CancellationException) {
                    // Returning to the screen could never load it otherwise.
                    session.keep(loaded)
                    throw e
                } catch (_: Throwable) {
                    session.keep(Loaded(loaded.content.withPaging(paging.copy(isLoading = false, hasFailed = true)), loaded.cursor))
                }
            }
        }

        fun remove(play: StatsPlay) {
            session.play = null
            scope.launch {
                try {
                    client.statistics.deletePlay(play.id)
                    val loaded = session.current
                    session.forget()
                    val shortened = loaded?.content?.without(play)
                    if (shortened != null) {
                        session.keep(Loaded(shortened, loaded.cursor))
                    } else {
                        loads += 1
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    session.message = StatsText.REMOVING_FAILED
                }
            }
        }

        fun open(
            other: StatsPlace,
            replaces: Boolean,
        ) {
            val next = other.checked(props.isServer)
            val last = session.place
            if (next == last) return
            session.play = null
            session.former = when {
                next == session.former.lastOrNull() -> session.former.dropLast(1)
                replaces -> session.former
                else -> session.former + last
            }
            session.place = next
            currentProps.onPlaceChanged(next, replaces)
        }

        fun goBack() {
            val last = session.former.lastOrNull()
            if (last == null) {
                if (session.place.hasParent) open(session.place.parent(), replaces = true)
                return
            }
            session.play = null
            session.former = session.former.dropLast(1)
            session.place = last
            currentProps.onPlaceChanged(last, true)
        }

        fun openUser(id: UserId?) {
            val now = session.place
            val list = session.former.indexOfLast { it.filter.userId == null }
            if (id == null && now.filter.userId != null && list >= 0 && session.former[list].tab == StatsTab.PEOPLE) {
                // Back to the list, with the time and filters that were chosen since.
                val people = session.former[list].copy(filter = now.filter.copy(userId = null))
                session.former = session.former.take(list)
                open(people, replaces = true)
                return
            }
            val other = now.copy(filter = now.filter.copy(userId = id), titleId = null)
            open(if (now.tab == StatsTab.PEOPLE) other.copy(tab = StatsTab.OVERVIEW) else other, replaces = id == null)
        }

        fun setRange(range: StatsRange) {
            val now = session.place
            val next = now.copy(filter = now.filter.copy(range = range))
            // Going up again from a month to its year must not leave the way back to the month behind.
            session.former = session.former.dropLastWhile { it != next && it.isPartOf(next) }
            open(next, replaces = true)
        }

        fun leaveTo(id: MetadataId) {
            when ((session.current?.content as? StatsContent.Title)?.title?.title?.kind) {
                StatsKind.MUSIC -> currentProps.onOpenAlbum(id)
                StatsKind.AUDIOBOOKS -> currentProps.onOpenAudiobook(id)
                StatsKind.SHOWS, StatsKind.MOVIES, null -> currentProps.onOpenTitle(id)
            }
        }

        fun setNarrow(isNarrow: Boolean) {
            if (session.isNarrow == isNarrow) return
            session.forget()
            session.isNarrow = isNarrow
        }

        fun retry() {
            session.forget()
            loads += 1
        }

        fun onAction(action: StatsAction) {
            val now = session.place
            val filter = now.filter

            fun change(changed: StatsFilter) = open(now.copy(filter = changed), replaces = true)
            when (action) {
                is StatsAction.SetRange -> {
                    setRange(action.range)
                }

                is StatsAction.OpenRange -> {
                    open(now.inRange(action.range), replaces = false)
                }

                is StatsAction.Step -> {
                    filter.range.moved(action.steps)?.let { change(filter.copy(range = it)) }
                }

                is StatsAction.SetMeasure -> {
                    change(filter.copy(measure = action.measure))
                }

                is StatsAction.SetCompares -> {
                    change(filter.copy(compares = action.compares))
                }

                is StatsAction.SetFilter -> {
                    change(action.filter)
                }

                is StatsAction.RemoveChip -> {
                    change(filter.without(action.kind))
                }

                StatsAction.ClearChips -> {
                    change(filter.withoutChips())
                }

                StatsAction.ResetFilters -> {
                    change(filter.reset())
                }

                is StatsAction.SelectTab -> {
                    open(now.copy(tab = action.tab, titleId = null, reviewYear = null), replaces = true)
                }

                is StatsAction.SetSort -> {
                    open(now.copy(sort = action.sort), replaces = true)
                }

                is StatsAction.OpenHistory -> {
                    open(StatsPlace(StatsTab.HISTORY, action.filter, now.sort), replaces = false)
                }

                is StatsAction.OpenTitles -> {
                    open(StatsPlace(StatsTab.TITLES, action.filter, now.sort), replaces = false)
                }

                is StatsAction.OpenUser -> {
                    openUser(action.user?.id)
                }

                is StatsAction.OpenTitle -> {
                    val shown = if (action.withAllPlays) filter.reset() else filter
                    open(now.copy(titleId = action.id, reviewYear = null, filter = shown), replaces = false)
                }

                is StatsAction.LeaveToTitle -> {
                    leaveTo(action.id)
                }

                is StatsAction.OpenReview -> {
                    open(now.copy(reviewYear = action.year, titleId = null), replaces = now.reviewYear != null)
                }

                is StatsAction.OpenPlay -> {
                    session.play = action.play
                }

                StatsAction.ClosePlay -> {
                    session.play = null
                }

                is StatsAction.RemovePlay -> {
                    remove(action.play)
                }

                StatsAction.LoadMore -> {
                    loadMore()
                }

                is StatsAction.SetNarrow -> {
                    setNarrow(action.isNarrow)
                }

                StatsAction.Retry -> {
                    retry()
                }

                StatsAction.MessageShown -> {
                    session.message = null
                }

                StatsAction.Back -> {
                    goBack()
                }
            }
        }

        val options = session.options.value
        val range = place.filter.range
        return StatsPageModel(
            isServer = props.isServer,
            person = place.filter.userId?.let { id -> options?.users?.firstOrNull { it.id == id } },
            place = place,
            options = options,
            tabs = tabs(props.isServer, place.filter.userId != null),
            chips = place.chips(options),
            content = session.current?.content,
            isLoading = isLoading,
            hasFailed = hasFailed,
            isServerOutdated = session.isOutdated,
            today = today,
            canCompare = options != null && options.canCompare(place, today),
            canStepBack = options?.first?.let { first -> range.moved(-1)?.days(today)?.run { endInclusive >= first } } == true,
            canStepForward = range.moved(1)?.days(today)?.run { start <= today } == true,
            reviewYear = options?.reviewYear(today).takeUnless { props.isServer },
            play = session.play,
            message = session.message,
            canGoBack = session.former.isNotEmpty() || place.hasParent,
            onAction = ::onAction,
        )
    }

    private fun today(): LocalDate =
        Clock.System
            .now()
            .toLocalDateTime(TimeZoneContext.System.currentTimeZone())
            .date

    private suspend fun load(
        session: StatsSession,
        place: StatsPlace,
        today: LocalDate,
        props: StatsProps,
    ) {
        val views = if (props.isServer) client.statistics.server else client.statistics
        val options = try {
            session.options.get { views.getOptions(props.zoneId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            session.isOutdated = e.isMissing
            throw e
        }
        session.isOutdated = false
        if (options.first != null) session.keep(loadContent(place, options, today, props))
    }

    private fun query(
        place: StatsPlace,
        options: StatsOptions?,
        today: LocalDate,
        props: StatsProps,
    ): StatsQuery {
        val filter = place.filter
        val days = filter.range.days(today)
        val first = days?.start ?: options?.first ?: today
        val last = days?.endInclusive ?: today
        val isLong = first.daysTo(last) > MAX_NARROW_MONTHS * DAYS_OF_MONTH
        val query = filter
            .copy(compares = filter.compares && options?.canCompare(place, today) == true)
            .toQuery(props.zoneId, today, StatsUnit.QUARTER.takeIf { props.groupsByQuarter && isLong })
        if (place.titleId == null) return query
        // It is only one title, whatever its genre is.
        return query.copy(
            kind = null,
            libraryId = null,
            genre = null,
            measure = if (query.measure == StatsMeasure.TITLES) StatsMeasure.PLAYS else query.measure,
            compares = false,
        )
    }

    private suspend fun loadContent(
        place: StatsPlace,
        options: StatsOptions?,
        today: LocalDate,
        props: StatsProps,
    ): Loaded {
        val query = query(place, options, today, props)
        val server = client.statistics.server
        val views = if (props.isServer) server else client.statistics
        val titleId = place.titleId
        if (place.reviewYear != null) {
            return Loaded(StatsContent.Review(place, client.statistics.getReview(place.reviewYear, props.zoneId)), cursor = null)
        }
        if (titleId != null) {
            return coroutineScope {
                val title = async { views.getTitle(titleId, query) }
                val plays = views.getPlays(query, titleId)
                Loaded(StatsContent.Title(place, title.await(), plays.toHistory()), plays.nextCursor)
            }
        }
        return when (place.tab) {
            StatsTab.OVERVIEW -> {
                Loaded(StatsContent.Overview(place, views.getOverview(query)), cursor = null)
            }

            StatsTab.PEOPLE -> {
                Loaded(StatsContent.People(place, server.getPeople(query)), cursor = null)
            }

            StatsTab.TITLES -> {
                val titles = views.getTitles(query, place.sort)
                val content =
                    StatsContent.Titles(place, titles.titles, titles.count, titles.genres, StatsPaging(titles.nextCursor != null))
                Loaded(content, titles.nextCursor)
            }

            StatsTab.PLAYBACK -> {
                Loaded(StatsContent.Playback(place, server.getPlayback(query)), cursor = null)
            }

            StatsTab.LIBRARY -> {
                val libraries = server.getLibraries(query)
                val content = StatsContent.Library(
                    place = place,
                    libraries = libraries.libraries,
                    others = libraries.others,
                    neverWatched = libraries.neverWatched.titles,
                    neverWatchedCount = libraries.neverWatched.count,
                    neverWatchedBytes = libraries.neverWatched.sizeBytes,
                    paging = StatsPaging(libraries.neverWatched.nextCursor != null),
                )
                Loaded(content, libraries.neverWatched.nextCursor)
            }

            StatsTab.HISTORY -> {
                val plays = views.getPlays(query)
                Loaded(StatsContent.History(place, plays.toHistory()), plays.nextCursor)
            }
        }
    }

    private suspend fun loadPage(
        loaded: Loaded,
        today: LocalDate,
        props: StatsProps,
    ): Loaded {
        val content = loaded.content
        val query = query(content.place, null, today, props)
        val server = client.statistics.server
        val views = if (props.isServer) server else client.statistics
        return when (content) {
            is StatsContent.Titles -> {
                val page = views.getTitles(query, content.place.sort, loaded.cursor)
                val titles = (content.titles + page.titles).distinctBy { it.id }
                Loaded(content.copy(titles = titles, paging = StatsPaging(page.nextCursor != null)), page.nextCursor)
            }

            is StatsContent.Library -> {
                val page = server.getLibraries(query, loaded.cursor).neverWatched
                val titles = (content.neverWatched + page.titles).distinctBy { it.title.id }
                Loaded(content.copy(neverWatched = titles, paging = StatsPaging(page.nextCursor != null)), page.nextCursor)
            }

            is StatsContent.History -> {
                val page = views.getPlays(query, cursor = loaded.cursor)
                Loaded(content.copy(history = content.history + page), page.nextCursor)
            }

            is StatsContent.Title -> {
                val page = views.getPlays(query, content.place.titleId, loaded.cursor)
                Loaded(content.copy(history = content.history + page), page.nextCursor)
            }

            is StatsContent.Overview, is StatsContent.People, is StatsContent.Playback, is StatsContent.Review -> {
                loaded
            }
        }
    }
}

/** A single day is best seen with its timeline. */
private fun StatsPlace.inRange(range: StatsRange): StatsPlace =
    copy(
        filter = filter.copy(range = range),
        tab = if (range is StatsRange.Day || reviewYear != null) StatsTab.OVERVIEW else tab,
        reviewYear = null,
    )

/** Whether the [other] place is the same page, with a time that is as long or a part of it. */
private fun StatsPlace.isPartOf(other: StatsPlace): Boolean =
    tab == other.tab &&
        titleId == other.titleId &&
        reviewYear == other.reviewYear &&
        filter.userId == other.filter.userId &&
        other.filter.range in filter.range.path()

/** On the page of a title without what makes no difference there. */
private fun StatsPlace.chips(options: StatsOptions?): List<StatsChip> {
    val chips = filter.chips(options)
    return if (titleId == null) chips else chips.filterNot { it.kind == StatsChipKind.GENRE || it.kind == StatsChipKind.LIBRARY }
}

/** What was imported counts with its whole length, which says nothing about a difference. */
private fun StatsOptions.canCompare(
    place: StatsPlace,
    today: LocalDate,
): Boolean {
    if (place.titleId != null) return false
    val filter = place.filter
    val start = first ?: return false
    val before = filter.range
        .before(today)
        ?.days(today)
        ?.start ?: return false
    if (start.daysTo(today) < DAYS_TO_COMPARE) return false
    val needsDetails = filter.device != null || filter.method != null || filter.reason != null || filter.isRemote != null
    if (needsDetails && detailsSince.let { it == null || it > before }) return false
    return before >= start && importedUntil.let { it == null || it < before }
}

/** In January it is about the year before. */
private fun StatsOptions.reviewYear(today: LocalDate): Int? {
    val start = first ?: return null
    if (start.daysTo(today) < DAYS_TO_COMPARE) return null
    val year = if (today.month.number == 1) today.year - 1 else today.year
    return year.takeIf { it in years } ?: today.year.takeIf { it in years }
}

private val StatsContent.paging: StatsPaging?
    get() = when (this) {
        is StatsContent.Titles -> paging
        is StatsContent.Library -> paging
        is StatsContent.History -> history.paging
        is StatsContent.Title -> history.paging
        is StatsContent.Overview, is StatsContent.People, is StatsContent.Playback, is StatsContent.Review -> null
    }

private fun StatsContent.withPaging(paging: StatsPaging): StatsContent =
    when (this) {
        is StatsContent.Titles -> copy(paging = paging)
        is StatsContent.Library -> copy(paging = paging)
        is StatsContent.History -> copy(history = history.copy(paging = paging))
        is StatsContent.Title -> copy(history = history.copy(paging = paging))
        is StatsContent.Overview, is StatsContent.People, is StatsContent.Playback, is StatsContent.Review -> this
    }

/** Null when only the server knows what is left. */
private fun StatsContent.without(play: StatsPlay): StatsContent? =
    when (this) {
        is StatsContent.History -> copy(history = history - play).takeIf { it.history.plays.isNotEmpty() }
        else -> null
    }

private fun StatsPlays.toHistory() = StatsHistory(plays, days, total, StatsPaging(nextCursor != null))

private operator fun StatsHistory.plus(page: StatsPlays) =
    StatsHistory(
        plays = (plays + page.plays).distinctBy { it.id },
        days = (days + page.days).distinctBy { it.date },
        total = page.total,
        paging = StatsPaging(page.nextCursor != null),
    )

private operator fun StatsHistory.minus(play: StatsPlay): StatsHistory {
    val date = play.startedAt.toLocalDateTime(TimeZoneContext.System.currentTimeZone()).date
    return copy(
        plays = plays.filterNot { it.id == play.id },
        days = days.map { if (it.date == date) it.copy(amount = it.amount - play) else it },
        total = total - play,
    )
}

private operator fun StatsAmount.minus(play: StatsPlay) =
    copy(time = (time - play.played).coerceAtLeast(Duration.ZERO), plays = (plays - play.tracks).coerceAtLeast(0))
