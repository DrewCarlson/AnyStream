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

import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsDay
import anystream.models.api.StatsLibrary
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsReview
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTitleSort
import anystream.models.api.StatsUnwatchedTitle
import anystream.presentation.core.ScreenModel
import kotlinx.datetime.LocalDate

enum class StatsTab(
    val label: String,
) {
    OVERVIEW("Overview"),

    /** Only for the server, like [PLAYBACK] and [LIBRARY]. */
    PEOPLE("People"),
    TITLES("Titles"),
    PLAYBACK("Playback"),
    LIBRARY("Library"),
    HISTORY("History"),
}

/** What was chosen by pressing a part of a chart. */
enum class StatsChipKind { GENRE, HOURS, METHOD, REASON, NETWORK, LIBRARY }

data class StatsChip(
    val kind: StatsChipKind,
    val label: String,
)

/** Everything that is chosen, so that it can be opened again. */
data class StatsPlace(
    val tab: StatsTab = StatsTab.OVERVIEW,
    val filter: StatsFilter = StatsFilter(),
    val sort: StatsTitleSort = StatsTitleSort.MOST,
    /** The page of a title, instead of the tabs. */
    val titleId: MetadataId? = null,
    /** The review of a year, instead of everything else. */
    val reviewYear: Int? = null,
) {
    /** For the address on web, with those of the [filter]. */
    fun toParameters(): Map<String, String> =
        listOfNotNull(
            tab.takeIf { it != StatsTab.OVERVIEW }?.let { "view" to it.name.lowercase() },
            sort.takeIf { it != StatsTitleSort.MOST }?.let { "sort" to it.name.lowercase() },
            titleId?.let { "title" to it.value },
            reviewYear?.let { "review" to "$it" },
        ).toMap() + filter.toParameters()

    companion object {
        /** Ignores what it can't read. */
        fun parse(parameters: Map<String, String>) =
            StatsPlace(
                tab = parameters["view"].toEntry(StatsTab.entries) ?: StatsTab.OVERVIEW,
                filter = StatsFilter.parse(parameters),
                sort = parameters["sort"].toEntry(StatsTitleSort.entries) ?: StatsTitleSort.MOST,
                titleId = parameters["title"]?.takeIf(String::isNotBlank)?.let(::MetadataId),
                reviewYear = parameters["review"]?.toIntOrNull(),
            )
    }
}

/** The end of a list that is loaded in pages. */
data class StatsPaging(
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val hasFailed: Boolean = false,
)

/** What was loaded for a [place], which can still be the one before. */
sealed interface StatsContent {
    val place: StatsPlace

    /** Of a single day it has its plays instead of most other things. */
    data class Overview(
        override val place: StatsPlace,
        val overview: StatsOverview,
    ) : StatsContent

    data class People(
        override val place: StatsPlace,
        val people: StatsPeople,
    ) : StatsContent

    data class Titles(
        override val place: StatsPlace,
        val titles: List<StatsTitleRow>,
        val count: Int,
        /** What can be chosen, those that were played the most are first. */
        val genres: List<String>,
        val paging: StatsPaging = StatsPaging(),
    ) : StatsContent

    data class Playback(
        override val place: StatsPlace,
        val playback: StatsPlayback,
    ) : StatsContent

    data class Library(
        override val place: StatsPlace,
        val libraries: List<StatsLibrary>,
        val others: StatsAmount,
        val neverWatched: List<StatsUnwatchedTitle>,
        val neverWatchedCount: Int,
        val neverWatchedBytes: Long,
        val paging: StatsPaging = StatsPaging(),
    ) : StatsContent

    data class History(
        override val place: StatsPlace,
        val history: StatsHistory,
    ) : StatsContent

    data class Title(
        override val place: StatsPlace,
        val title: StatsTitle,
        val history: StatsHistory,
    ) : StatsContent

    data class Review(
        override val place: StatsPlace,
        val review: StatsReview,
    ) : StatsContent
}

/** Single plays, the newest is first. */
data class StatsHistory(
    val plays: List<StatsPlay> = emptyList(),
    /** With what is on other pages. */
    val days: List<StatsDay> = emptyList(),
    /** Of all pages. */
    val total: StatsAmount = StatsAmount(),
    val paging: StatsPaging = StatsPaging(),
)

data class StatsPageModel(
    val isServer: Boolean = false,
    /** Whose statistics are shown, null for everyone or the own ones. */
    val person: UserPublic? = null,
    val place: StatsPlace = StatsPlace(),
    /** Null until they are loaded. */
    val options: StatsOptions? = null,
    val tabs: List<StatsTab> = emptyList(),
    val chips: List<StatsChip> = emptyList(),
    /** Null until the first load. Stays while something else is loaded, [StatsContent.place] tells what it is about. */
    val content: StatsContent? = null,
    val isLoading: Boolean = false,
    val hasFailed: Boolean = false,
    /** Whether the server is too old for them. */
    val isServerOutdated: Boolean = false,
    val today: LocalDate,
    /** Whether the time before has something that it can be compared with. */
    val canCompare: Boolean = false,
    /** Whether there are the steps before and after. */
    val canStepBack: Boolean = false,
    val canStepForward: Boolean = false,
    /** The year of the review that the overview leads to, null when there is none. */
    val reviewYear: Int? = null,
    /** What is shown in a dialog, or null. */
    val play: StatsPlay? = null,
    /** What went wrong with an entry, or null. */
    val message: String? = null,
    /** Whether [StatsAction.Back] leads to another part of the statistics. */
    val canGoBack: Boolean = false,
    val onAction: (StatsAction) -> Unit = {},
) : ScreenModel {
    val filter: StatsFilter get() = place.filter
    val tab: StatsTab get() = place.tab

    /** Nothing was ever played. */
    val isEmpty: Boolean get() = options != null && options.first == null

    /** For a [person] who never played anything there is nothing to reset. */
    val hasFilters: Boolean get() = person == null || filter != filter.reset()

    /** Whether the history is long enough to choose parts of it. */
    val hasLongHistory: Boolean get() = options?.first?.let { it.daysTo(today) >= SHORT_HISTORY } == true

    /** On the page of a title only times and plays make sense. */
    val measures: List<StatsMeasure>
        get() = if (place.titleId == null) StatsMeasure.entries else listOf(StatsMeasure.TIME, StatsMeasure.PLAYS)
}

/** In days. */
private const val SHORT_HISTORY = 14

/** What was pressed. */
sealed interface StatsAction {
    /** With a control, so going back doesn't lead there again. */
    data class SetRange(
        val range: StatsRange,
    ) : StatsAction

    /** In a chart, going back leads to where it was. */
    data class OpenRange(
        val range: StatsRange,
    ) : StatsAction

    /** To the year, month or day before or after. */
    data class Step(
        val steps: Int,
    ) : StatsAction

    data class SetMeasure(
        val measure: StatsMeasure,
    ) : StatsAction

    data class SetCompares(
        val compares: Boolean,
    ) : StatsAction

    /** Media, library, device or genre. */
    data class SetFilter(
        val filter: StatsFilter,
    ) : StatsAction

    data class RemoveChip(
        val kind: StatsChipKind,
    ) : StatsAction

    data object ClearChips : StatsAction

    /** Also shows all time. */
    data object ResetFilters : StatsAction

    data class SelectTab(
        val tab: StatsTab,
    ) : StatsAction

    data class SetSort(
        val sort: StatsTitleSort,
    ) : StatsAction

    /** The plays behind a part of a chart. */
    data class OpenHistory(
        val filter: StatsFilter,
    ) : StatsAction

    /** The titles behind a part of a chart. */
    data class OpenTitles(
        val filter: StatsFilter,
    ) : StatsAction

    /** Null for everyone. */
    data class OpenUser(
        val user: UserPublic?,
    ) : StatsAction

    data class OpenTitle(
        val id: MetadataId,
        /** Of all time and without any other filter. */
        val withAllPlays: Boolean = false,
    ) : StatsAction

    /** The page of the title itself, outside of the statistics. */
    data class LeaveToTitle(
        val id: MetadataId,
    ) : StatsAction

    data class OpenReview(
        val year: Int,
    ) : StatsAction

    data class OpenPlay(
        val play: StatsPlay,
    ) : StatsAction

    data object ClosePlay : StatsAction

    data class RemovePlay(
        val play: StatsPlay,
    ) : StatsAction

    data object LoadMore : StatsAction

    /** Where a long history has too many months for one column each. The apps only know it with the window. */
    data class SetNarrow(
        val isNarrow: Boolean,
    ) : StatsAction

    data object Retry : StatsAction

    data object MessageShown : StatsAction

    data object Back : StatsAction
}

/** What brings the plays of a title back that has none with the time and the filters. */
val StatsPageModel.titleReset: Pair<String, StatsAction>
    get() = if (filter.device == null && chips.isEmpty()) {
        StatsText.SHOW_ALL_TIME to StatsAction.SetRange(StatsRange.AllTime)
    } else {
        StatsText.RESET_FILTERS to StatsAction.ResetFilters
    }

/** What a library is called in a chip. */
internal fun StatsOptions?.libraryName(id: LibraryId): String =
    this
        ?.libraries
        ?.firstOrNull { it.id == id }
        ?.name ?: "Library"
