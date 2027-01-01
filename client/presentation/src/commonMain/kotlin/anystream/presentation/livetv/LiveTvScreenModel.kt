/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.presentation.livetv

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClientException
import anystream.client.api.ChannelRefusedException
import anystream.client.api.LiveTvApiClient
import anystream.client.api.isMissingLiveTv
import anystream.models.MetadataId
import anystream.models.api.ChannelEditor
import anystream.models.api.TvAiring
import anystream.models.api.TvGuide
import anystream.models.api.TvPlayback
import anystream.models.api.TvPreference
import anystream.models.api.TvRow
import anystream.presentation.core.ScreenModel
import anystream.presentation.settings.things.currentZone
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

data class LiveTvScreenModel(
    val tv: Television,
) : ScreenModel

/** In milliseconds. The guide starts at a half hour. */
private const val HALF_HOUR = 1_800_000L

/** What one answer of the guide covers, from the time that is asked for. */
private val LOADED_TIME = 180.minutes
private val REFRESH_INTERVAL = 30.seconds

/** In half hours. The server has the last day and a week. */
private val OFFSETS = -46..330

/** What is in sight, in milliseconds since 1970. */
data class GuideWindow(
    val start: Long,
    val end: Long,
) {
    /** The half hours on the scale above the guide. */
    val marks: List<Long> get() = (start until end step HALF_HOUR).toList()
}

/**
 * A part of a row. [start] and [end] don't leave the window, the [program] can.
 *
 * @property text the title, or why there is no program.
 */
data class GuideCell(
    val start: Long,
    val end: Long,
    val text: String,
    val program: TvAiring? = null,
) {
    /** The same one after the guide was loaded again. */
    val key: String get() = program?.id ?: "$text $start"

    operator fun contains(time: Long): Boolean = time in start until end
}

data class GuideFilter(
    val type: Type,
    val label: String,
) {
    enum class Type { ALL, FAVORITES, RECENT, LIBRARY, TUNER, HIDDEN, GROUP }

    companion object {
        val ALL = GuideFilter(Type.ALL, "All channels")
    }
}

/** What an action in the details does. */
enum class TvActionType { WATCH, START_OVER, OPEN_TITLE, REMIND, FAVORITE, HIDE, MOVE }

class TvAction(
    val type: TvActionType,
    val label: String,
    val detail: String? = null,
    /** For what is either on or off. */
    val isOn: Boolean? = null,
    val onClick: () -> Unit,
)

/** What is known of a program, or of a channel. */
class TvDetails(
    val row: TvRow,
    /** What is on now when a channel was opened. */
    val program: TvAiring?,
    val isChannel: Boolean,
    val actions: List<TvAction>,
)

/** What to tell after an action. */
sealed interface TvNotice {
    data class Message(
        val text: String,
    ) : TvNotice

    /** Nothing can be watched on the channel before the [current] airing is over. */
    data class OffAir(
        val current: TvAiring,
        val next: TvAiring?,
    ) : TvNotice
}

class TvQuestion(
    val title: String,
    val confirm: String,
    val text: String? = null,
    val stay: String = "Cancel",
    val onConfirm: () -> Unit,
)

/** The zone of the device and all others. Browsers have their own way to tell them. */
class TimeZones(
    val current: String = currentZone().id,
    val all: () -> List<String> = { TimeZoneContext.System.availableZoneIds().sorted() },
)

/**
 * The guide and the editor of the channels. It lives as long as the user is signed in, so the place in the guide and a channel that
 * isn't saved yet are still there when they come back from another page.
 */
@Stable
class Television(
    internal val api: LiveTvApiClient,
    private val scope: CoroutineScope,
    private val onPlay: (TvPlayback) -> Unit,
    private val onOpenTitle: (MetadataId) -> Unit,
    private val onPreferenceChanged: () -> Unit = {},
) {
    private var guide by mutableStateOf<TvGuide?>(null)

    /** The part of the time that the [guide] has. */
    private var loaded by mutableStateOf(0L until 0L)
    private var requests = 0

    var hasFailed by mutableStateOf(false)
        private set

    /** Whether the server is too old. */
    var isUnsupported by mutableStateOf(false)
        private set
    private var isWorking by mutableStateOf(false)

    /** The request for a channel to play. It doesn't wait for anything else. */
    private var tuning by mutableStateOf<Job?>(null)

    /** Whether the [tuning] ends with the details that it was started from. */
    private var tunesFromDetails = false
    val isBusy: Boolean get() = isWorking || tuning != null
    var notice by mutableStateOf<TvNotice?>(null)
        internal set
    var question by mutableStateOf<TvQuestion?>(null)
        internal set

    /** In half hours from now. */
    var offset by mutableIntStateOf(0)
        private set
    private var chosenFilter by mutableStateOf(GuideFilter.ALL)
    private var selected by mutableStateOf<Pair<String, TvAiring?>?>(null)

    /** What is searched for, null while the field is closed. */
    var search by mutableStateOf<String?>(null)

    var timeZones = TimeZones()
    internal var editor by mutableStateOf<ChannelEditor?>(null)
    var draft by mutableStateOf<ChannelDraft?>(null)
        internal set
    internal val templates = TemplateSearch()

    val isEditing: Boolean get() = editor != null
    val isLoaded: Boolean get() = guide != null

    /** What is shown can be wrong by now, as the server doesn't answer. */
    val isOutdated: Boolean get() = isLoaded && hasFailed
    val canManage: Boolean get() = guide?.canManage == true
    val hasChannels: Boolean get() = !guide?.rows.isNullOrEmpty()

    /** By the clock of the server. */
    val now: Long get() = guide?.now ?: 0L
    private val start: Long get() = halfHour(now)

    private fun halfHour(now: Long) = (now / HALF_HOUR + offset) * HALF_HOUR

    fun window(length: Duration): GuideWindow = GuideWindow(start, start + length.inWholeMilliseconds)

    internal fun submit(
        failure: String,
        block: suspend () -> Unit,
    ) {
        if (isWorking) return
        isWorking = true
        notice = null
        scope.launch {
            try {
                tellingFailures(failure, block)
            } finally {
                isWorking = false
            }
        }
    }

    private suspend fun tellingFailures(
        failure: String,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (refused: ChannelRefusedException) {
            notice = TvNotice.Message(refused.message)
        } catch (_: Throwable) {
            // Browsers report a lost connection as an error.
            currentCoroutineContext().ensureActive()
            notice = TvNotice.Message(failure)
        }
    }

    fun dismissNotice() {
        notice = null
    }

    fun dismissQuestion() {
        question = null
    }

    /** Until it is cancelled, but only once with a server that is too old. */
    suspend fun keepCurrent() {
        while (true) {
            refresh()
            if (isUnsupported) return
            delay(REFRESH_INTERVAL)
        }
    }

    fun retry() {
        scope.launch { refresh() }
    }

    internal suspend fun refresh() {
        val request = ++requests
        try {
            // Only the server knows which half hour it is.
            val from = if (guide == null) halfHour(api.guide().now) else start
            val first = api.guide(from)
            val rows = first.rows.toMutableList()
            var page = first.nextPage
            while (page != null) {
                val more = api.guide(from, page)
                rows += more.rows
                page = more.nextPage
            }
            if (request != requests) return
            // A channel can move to the next page between two requests.
            guide = first.copy(rows = rows.distinctBy { it.channel.id })
            loaded = from until from + LOADED_TIME.inWholeMilliseconds
            hasFailed = false
            isUnsupported = false
            // Another half hour can have begun.
            if (from != start) refresh()
        } catch (failure: Throwable) {
            currentCoroutineContext().ensureActive()
            if (request != requests) return
            // A proxy can answer like that while the server starts again.
            if (failure.isMissingLiveTv && guide == null) isUnsupported = true else hasFailed = true
        }
    }

    // ── What is shown ───────────────────────────────────────────

    /** Only those that show something else than all channels. */
    val filters: List<GuideFilter>
        get() {
            val all = guide?.rows.orEmpty()
            val shown = all.filterNot { it.preference.hidden }
            val kinds = shown.mapTo(mutableSetOf()) { it.channel.isTuner }
            return buildList {
                add(GuideFilter.ALL)
                if (shown.any { it.preference.favorite }) add(GuideFilter(GuideFilter.Type.FAVORITES, "Favorites"))
                if (shown.any { it.preference.lastViewed != null }) add(GuideFilter(GuideFilter.Type.RECENT, "Recently watched"))
                if (kinds.size > 1) {
                    add(GuideFilter(GuideFilter.Type.LIBRARY, "From the library"))
                    add(GuideFilter(GuideFilter.Type.TUNER, "Broadcast"))
                }
                shown
                    .flatMap { it.channel.groups }
                    .distinct()
                    .sorted()
                    .mapTo(this) { GuideFilter(GuideFilter.Type.GROUP, it) }
                if (shown.size < all.size) add(GuideFilter(GuideFilter.Type.HIDDEN, "Hidden channels"))
            }
        }

    /** The chosen one can be gone, like the favorites when the last one isn't a favorite anymore. */
    val filter: GuideFilter get() = chosenFilter.takeIf { it in filters } ?: GuideFilter.ALL

    fun choose(filter: GuideFilter) {
        chosenFilter = filter
    }

    fun rows(window: GuideWindow): List<TvRow> {
        val filter = filter
        val (hidden, shown) = guide?.rows.orEmpty().partition { it.preference.hidden }
        val rows = when (filter.type) {
            GuideFilter.Type.ALL -> shown
            GuideFilter.Type.FAVORITES -> shown.filter { it.preference.favorite }
            GuideFilter.Type.RECENT -> shown.recent()
            GuideFilter.Type.LIBRARY -> shown.filterNot { it.channel.isTuner }
            GuideFilter.Type.TUNER -> shown.filter { it.channel.isTuner }
            GuideFilter.Type.HIDDEN -> hidden
            GuideFilter.Type.GROUP -> shown.filter { filter.label in it.channel.groups }
        }
        val query = search?.trim().orEmpty()
        if (query.isEmpty()) return rows
        return rows.filter { row ->
            row.channel.name.contains(query, ignoreCase = true) || row.channel.number.startsWith(query) ||
                row.programs.any { program ->
                    program.start < window.end && program.end > window.start &&
                        (program.title.contains(query, ignoreCase = true) || program.episode?.contains(query, ignoreCase = true) == true)
                }
        }
    }

    fun cells(
        row: TvRow,
        window: GuideWindow,
    ): List<GuideCell> =
        buildList {
            var cursor = window.start

            fun addGap(until: Long) {
                if (cursor >= until) return
                val unavailable = row.channel.unavailable
                if (unavailable != null) {
                    add(GuideCell(cursor, until, unavailable))
                    return
                }
                val loadedEnd = loaded.last + 1
                val edges = listOf(cursor, loaded.first, loadedEnd, until).filter { it in cursor..until }.distinct().sorted()
                for ((start, end) in edges.zipWithNext()) {
                    val text = when {
                        start >= loaded.first && end <= loadedEnd -> "No listings"
                        hasFailed -> "Couldn't load"
                        else -> "Loading\u2026"
                    }
                    add(GuideCell(start, end, text))
                }
            }
            row.programs.filter { it.start < window.end && it.end > window.start }.sortedBy { it.start }.forEach { program ->
                addGap(program.start)
                val start = maxOf(cursor, program.start)
                val end = minOf(window.end, program.end)
                if (start < end) {
                    add(GuideCell(start, end, program.title, program))
                    cursor = end
                }
            }
            addGap(window.end)
        }

    /** Where somebody goes on who was here before, else the first one of [rows]. */
    fun lastChannel(rows: List<TvRow>): String? = (rows.recent().firstOrNull() ?: rows.firstOrNull())?.channel?.id

    private fun List<TvRow>.recent() = filter { it.preference.lastViewed != null }.sortedByDescending { it.preference.lastViewed }

    // ── The time ────────────────────────────────────────────────

    val canGoEarlier: Boolean get() = offset > OFFSETS.first
    val canGoLater: Boolean get() = offset < OFFSETS.last

    /** One half hour stays in sight. */
    fun goEarlier(window: GuideWindow) = move(-window.step)

    fun goLater(window: GuideWindow) = move(window.step)

    private val GuideWindow.step: Int get() = ((end - start) / HALF_HOUR - 1).toInt().coerceAtLeast(1)

    private fun move(halfHours: Int) {
        offset = (offset + halfHours).coerceIn(OFFSETS)
        retry()
    }

    fun goToNow() = move(-offset)

    val today: LocalDate get() = now.toDate()
    val day: LocalDate get() = start.toDate()
    val days: List<LocalDate>
        get() {
            val last = (now + (OFFSETS.last - 1) * HALF_HOUR).toDate()
            val today = today
            return (0..today.daysUntil(last)).map { today.plus(it, DateTimeUnit.DAY) }
        }

    /** Opens the same time of another day. */
    fun goTo(day: LocalDate) = move(this.day.daysUntil(day) * 48)

    private fun Long.toDate() = Instant.fromEpochMilliseconds(this).toLocalDateTime(currentZone()).date

    // ── A program or channel ────────────────────────────────────

    /** @param program null for the channel itself. */
    fun select(
        row: TvRow,
        program: TvAiring?,
    ) {
        selected = row.channel.id to program
        notice = null
    }

    fun dismiss() {
        selected = null
        notice = null
        if (tunesFromDetails) {
            tuning?.cancel()
            tuning = null
        }
    }

    val details: TvDetails?
        get() {
            val (channelId, opened) = selected ?: return null
            val row = guide?.rows?.find { it.channel.id == channelId } ?: return null
            val program = when (opened) {
                null -> row.programs.find { now in it }
                else -> row.programs.find { it.id == opened.id } ?: opened
            }
            return TvDetails(row, program, isChannel = opened == null, actionsOf(row, program))
        }

    private fun actionsOf(
        row: TvRow,
        program: TvAiring?,
    ): List<TvAction> =
        buildList {
            val channel = row.channel
            val preference = row.preference
            val actions = program?.actions ?: channel.actions
            if ("watch" in actions && "watch" in channel.actions) {
                add(TvAction(TvActionType.WATCH, "Watch live") { tune(channel.id, isFromDetails = true) })
            }
            if (program != null) {
                if ("restart" in actions) {
                    add(
                        TvAction(TvActionType.START_OVER, "Start over") {
                            tune(channel.id, at = program.start, isFromDetails = true)
                        },
                    )
                }
                val titleId = program.metadataId
                if ("library" in actions && titleId != null) {
                    add(
                        TvAction(TvActionType.OPEN_TITLE, "Open details") {
                            dismiss()
                            onOpenTitle(titleId)
                        },
                    )
                }
                if ("remind" in actions) {
                    val isOn = program.id in preference.reminders
                    add(
                        TvAction(TvActionType.REMIND, "Remind me", "Appears while the app is open", isOn) {
                            change(channel.id) { it.copy(reminders = if (isOn) it.reminders - program.id else it.reminders + program.id) }
                        },
                    )
                }
            }
            val isFavorite = preference.favorite
            add(TvAction(TvActionType.FAVORITE, "Favorite", isOn = isFavorite) { change(channel.id) { it.copy(favorite = !isFavorite) } })
            val isHidden = preference.hidden
            add(
                TvAction(TvActionType.HIDE, if (isHidden) "Show this channel again" else "Hide this channel") {
                    change(channel.id) { it.copy(hidden = !isHidden) }
                },
            )
            val hasPosition = preference.position != null
            add(
                TvAction(TvActionType.MOVE, if (hasPosition) "Back to its usual place" else "Move to the top") {
                    val top = guide?.rows?.mapNotNull { it.preference.position }?.minOrNull() ?: 0
                    change(channel.id) { it.copy(position = if (hasPosition) null else top - 1) }
                },
            )
        }

    /**
     * Plays a channel from anywhere, also while something else is loaded.
     *
     * @param isWanted asked when the server has answered, as the user can have gone on meanwhile.
     * @param onFailed when the [notice] tells why nothing plays.
     */
    fun watch(
        channelId: String,
        isWanted: () -> Boolean = { true },
        onFailed: () -> Unit = {},
    ) = tune(channelId, isFromDetails = false, isWanted = isWanted, onFailed = onFailed)

    private fun tune(
        channelId: String,
        at: Long? = null,
        isFromDetails: Boolean,
        isWanted: () -> Boolean = { true },
        onFailed: () -> Unit = {},
    ) {
        tuning?.cancel()
        notice = null
        tunesFromDetails = isFromDetails
        val job = scope.launch {
            tellingFailures("Couldn't play this channel. Check your connection.") { play(channelId, at, isWanted, onFailed) }
        }
        tuning = job
        job.invokeOnCompletion { if (tuning == job) tuning = null }
    }

    private suspend fun play(
        channelId: String,
        at: Long?,
        isWanted: () -> Boolean,
        onFailed: () -> Unit,
    ) {
        val playback = try {
            api.tune(channelId, at)
        } catch (failure: Throwable) {
            currentCoroutineContext().ensureActive()
            if (!isWanted()) return
            onFailed()
            if (!failure.hasStatus(HttpStatusCode.NotFound)) throw failure
            notice = TvNotice.Message("This channel isn't available anymore.")
            return
        }
        if (!isWanted()) return
        if (playback.file != null) {
            selected = null
            onPlay(playback)
        } else {
            notice = if (playback.isPlayable) {
                TvNotice.Message("This channel can't be played on this device.")
            } else {
                TvNotice.OffAir(playback.airing, playback.next)
            }
            onFailed()
        }
    }

    private fun change(
        channelId: String,
        edit: (TvPreference) -> TvPreference,
    ) = submit("Couldn't save the change. Check your connection.") {
        suspend fun save() = api.preference(channelId, edit(guide?.rows?.find { it.channel.id == channelId }?.preference ?: TvPreference()))
        val saved = try {
            save()
        } catch (failure: AnyStreamClientException) {
            // Watching the channel changes what is stored, too.
            if (!failure.hasStatus(HttpStatusCode.Conflict)) throw failure
            refresh()
            save()
        }
        guide = guide?.let { current ->
            current.copy(rows = current.rows.map { if (it.channel.id == channelId) it.copy(preference = saved) else it })
        }
        onPreferenceChanged()
        // The server sorts the channels.
        refresh()
    }

    // ── The editor ──────────────────────────────────────────────

    fun openEditor() {
        selected = null
        submit("Couldn't load your channels. Check your connection.") { editor = api.editor() }
    }

    val hasUnsavedChanges: Boolean get() = draft?.hasChanges == true

    /** One step back, to the list of the channels and from there to the guide. */
    fun goBack() {
        val open = draft
        when {
            isWorking -> Unit

            open == null -> closeEditor()

            open.hasChanges -> question = TvQuestion("Discard your changes?", confirm = "Discard", stay = "Keep editing") {
                question = null
                closeDraft()
            }

            else -> closeDraft()
        }
    }

    internal fun closeDraft() {
        draft = null
        notice = null
    }

    /** Without a question. */
    fun closeEditor() {
        closeDraft()
        question = null
        editor = null
    }

    /** After the channels have changed. */
    internal suspend fun returnToGuide() {
        closeEditor()
        offset = 0
        refresh()
    }
}

internal fun Throwable.hasStatus(status: HttpStatusCode): Boolean = (this as? AnyStreamClientException)?.response?.status == status
