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
package anystream.screens.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.components.Avatar
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.PosterImage
import anystream.components.activity.BiIcon
import anystream.models.MetadataId
import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsEpisode
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTitleSort
import anystream.models.api.StatsUser
import anystream.presentation.statistics.ChartTip
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsPaging
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.about
import anystream.presentation.statistics.columnChart
import anystream.presentation.statistics.counted
import anystream.presentation.statistics.facts
import anystream.presentation.statistics.finishedText
import anystream.presentation.statistics.label
import anystream.presentation.statistics.table
import anystream.presentation.statistics.text
import anystream.presentation.statistics.titleReset
import anystream.presentation.statistics.toBars
import anystream.presentation.statistics.valueText
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val SMALL_POSTER = 100
private const val POSTER = 300

/** The picture of a title, or the icon of its kind when it is gone. */
@Composable
internal fun StatsPoster(
    id: MetadataId,
    kind: StatsKind?,
    title: String,
    exists: Boolean,
    isLarge: Boolean = false,
) {
    Div({
        classes("as-stats-poster")
        if (kind == StatsKind.MUSIC || kind == StatsKind.AUDIOBOOKS) classes("is-square")
        if (isLarge) classes("is-large")
        attr("aria-hidden", "true")
    }) {
        PosterImage(if (exists) listOf(CardImage(id)) else emptyList(), title, if (isLarge) POSTER else SMALL_POSTER, kind.icon)
    }
}

/** The page of the title outside of the statistics. */
internal val StatsTitleRow.url: String
    get() = when (kind) {
        StatsKind.MUSIC -> "/album/${id.value}"
        StatsKind.AUDIOBOOKS -> "/audiobook/${id.value}"
        StatsKind.SHOWS, StatsKind.MOVIES, null -> "/media/${id.value}"
    }

/**
 * A title with its value.
 *
 * @param listId unique on the page.
 * @param size compared to the first one, null without a bar.
 */
@Composable
internal fun StatsTitleItem(
    title: StatsTitleRow,
    listId: String,
    value: String,
    size: Double?,
    onOpen: () -> Unit,
) {
    Button({
        classes("as-stats-item")
        type(ButtonType.Button)
        attr(KEY, "$listId-${title.id.value}")
        onClick { onOpen() }
    }) {
        StatsPoster(title.id, title.kind, title.title, title.exists)
        Span({ classes("as-stats-item-text") }) {
            B { Text(title.title) }
            if (size != null) {
                Span({ classes("as-stats-bar-track") }) {
                    I({
                        classes(title.kind.titleColor)
                        style { width((size * 100).percent) }
                    })
                }
            }
            Small { Text(value) }
        }
    }
}

private val StatsKind?.titleColor: String get() = (this ?: StatsKind.SHOWS).colorClass

@Composable
internal fun ShowMore(
    paging: StatsPaging,
    onAction: (StatsAction) -> Unit,
) {
    if (paging.hasFailed) {
        ErrorBar(StatsText.LOADING_FAILED) { onAction(StatsAction.LoadMore) }
    } else if (paging.hasMore) {
        Div({ classes("as-stats-more") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                attr("aria-disabled", "${paging.isLoading}")
                onClick { if (!paging.isLoading) onAction(StatsAction.LoadMore) }
            }) { Text(if (paging.isLoading) "Loading…" else StatsText.SHOW_MORE) }
        }
    }
}

@Composable
internal fun StatsTitlesPage(
    model: StatsPageModel,
    content: StatsContent.Titles,
) {
    val filter = model.filter
    val shown = content.place
    val isUnlimitedOrder = shown.sort == StatsTitleSort.MOST || shown.sort == StatsTitleSort.LATEST
    if (content.count == 0 && isUnlimitedOrder) {
        NothingFits(model)
        return
    }
    if (content.genres.isNotEmpty()) {
        Div({ classes("as-stats-genres") }) {
            Chips(StatsText.GENRES) {
                content.genres.forEach { genre ->
                    key(genre) {
                        ChoiceChip(genre, filter.genre == genre) {
                            model.onAction(StatsAction.SetFilter(filter.copy(genre = genre.takeUnless { it == filter.genre })))
                        }
                    }
                }
            }
        }
    }
    Div({ classes("as-stats-list-header") }) {
        P { Text(content.count.counted("title")) }
        StatsSwitch("Order", StatsTitleSort.entries.map { it to it.label }, model.place.sort) { model.onAction(StatsAction.SetSort(it)) }
    }
    if (content.count == 0) {
        EmptyState(
            icon = "bi-collection-play",
            title = "No titles",
            body = if (shown.sort == StatsTitleSort.AGAIN) {
                "Nothing was watched to the end more than once."
            } else {
                "Everything that was started was also finished."
            },
        )
        return
    }
    Ul({ classes("as-stats-titles") }) {
        content.titles.forEach { title ->
            key(title.id) {
                Li {
                    Button({
                        type(ButtonType.Button)
                        attr(KEY, "titles-${title.id.value}")
                        onClick { model.onAction(StatsAction.OpenTitle(title.id)) }
                    }) {
                        StatsPoster(title.id, title.kind, title.title, title.exists, isLarge = true)
                        B { Text(title.title) }
                        Small { Text(title.valueText(shown.sort, shown.filter.measure, model.today)) }
                    }
                }
            }
        }
    }
    ShowMore(content.paging, model.onAction)
}

/** The number of titles doesn't make sense for a single one. */
internal val StatsMeasure.ofTitle: StatsMeasure get() = if (this == StatsMeasure.TITLES) StatsMeasure.PLAYS else this

/**
 * Above the filters, as it is about all time.
 *
 * @param person whose plays are shown, null for everyone or the own ones.
 */
@Composable
internal fun StatsTitleHeader(
    title: StatsTitle,
    person: UserPublic? = null,
) {
    Div({ classes("as-stats-title") }) {
        StatsPoster(title.title.id, title.title.kind, title.title.title, title.title.exists, isLarge = true)
        Div {
            H2 { Text(title.title.title) }
            P { Text(title.title.about(title.genres)) }
            if (person != null) {
                P({ classes("as-stats-title-person") }) {
                    Avatar(person.displayName, 22, person.avatarColor)
                    Text(person.displayName)
                }
            }
            StatsFigures(title.facts())
            if (title.title.exists) {
                CardLink(title.title.url, { classes("as-btn-secondary") }) {
                    Text(StatsText.OPEN_TITLE)
                    BiIcon("bi-chevron-right")
                }
            }
        }
    }
}

@Composable
internal fun StatsTitlePage(
    model: StatsPageModel,
    content: StatsContent.Title,
    isNarrow: Boolean,
) {
    val title = content.title
    val filter = content.place.filter
    val wasPlayed = title.total != StatsAmount()
    Div({ classes("as-stats-cards") }) {
        if (wasPlayed) {
            val measure = filter.measure.ofTitle
            val chart = remember(title, measure, isNarrow) { title.columnChart(measure, isNarrow, model.today, filter.range) }
            // A single column says no more than the number.
            if (chart.columns.size > 1) {
                val heading = if (measure == StatsMeasure.TIME) "Time played" else measure.label
                StatsCard(
                    cardId = "time",
                    title = heading,
                    isWide = true,
                    detail = title.total.text(measure),
                    table = { chart.table(measure, title.unit) },
                ) {
                    StatsColumns(chart, "time", heading, model.today) { model.onAction(StatsAction.OpenRange(it)) }
                }
            }
        } else {
            Div({ classes("is-wide") }) {
                val (label, reset) = model.titleReset
                EmptyState(
                    icon = "bi-calendar-x",
                    title = "Not played in this time",
                    action = EmptyAction(label) { model.onAction(reset) },
                )
            }
        }
        if (title.seasons.isNotEmpty()) EpisodesCard(title)
        if (title.users.size > 1) WatchedByCard(title.users, content, model)
        if (content.history.plays.isNotEmpty()) {
            StatsCard(
                "history",
                "History",
                isWide = true,
                detail = content.history.total.plays
                    .counted("play"),
            ) {
                HistoryDays(content.history, model, isTitleShown = false)
            }
        }
    }
}

@Composable
private fun WatchedByCard(
    users: List<StatsUser>,
    content: StatsContent.Title,
    model: StatsPageModel,
) {
    val measure = content.place.filter.measure.ofTitle
    val rows = remember(users, measure) { users.toBars(measure, { it.user }, { it.user.displayName }, { it.amount }) }
    StatsCard("users", StatsText.WHO_WATCHED, isWide = true, table = { rows.table("User", measure) }) {
        StatsBars(
            rows = rows,
            listId = "users",
            leading = { Avatar(it.displayName, 22, it.avatarColor) },
        ) { model.onAction(StatsAction.OpenUser(it)) }
    }
}

private const val MOST_SHADES = 3

private fun episodeClass(finished: Int) = "is-watched-${finished.coerceAtMost(MOST_SHADES)}"

/** Every episode by how often it was watched. */
@Composable
private fun EpisodesCard(title: StatsTitle) {
    val tips = LocalChartTips.current
    val keys = rememberChartKeys(IN_A_ROW)
    StatsCard("episodes", StatsText.EPISODES, isWide = true) {
        Div({
            classes("as-stats-seasons")
            attr("role", "group")
            attr("aria-label", StatsText.EPISODES)
            keys.attach(this)
        }) {
            title.seasons.forEach { season ->
                key(season.season) {
                    val name = if (season.season == 0) "Specials" else "Season ${season.season}"
                    H4 { Text(name) }
                    Div {
                        season.episodes.forEach { episode -> key(episode.episode) { EpisodeBox(episode, season.season, name, tips) } }
                    }
                }
            }
        }
        Div({
            classes("as-stats-legend")
            attr("aria-hidden", "true")
        }) {
            listOf("Not watched", "Once", "Twice", "More often").forEachIndexed { finished, name ->
                Span {
                    I({ classes(episodeClass(finished)) })
                    Text(name)
                }
            }
        }
    }
}

@Composable
private fun EpisodeBox(
    episode: StatsEpisode,
    season: Int,
    seasonName: String,
    tips: ChartTips,
) {
    val name = "S$season E${episode.episode}" + if (episode.title.isEmpty()) "" else " · ${episode.title}"
    val watched = finishedText(episode.finished)
    Span({
        classes("as-stats-episode", episodeClass(episode.finished))
        attr("role", "img")
        val spoken = listOf("$seasonName, episode ${episode.episode}", episode.title, watched).filter(String::isNotEmpty).joinToString()
        chartTip(tips, ChartTip(watched, name, spoken = spoken))
    }) { Text("${episode.episode}") }
}
