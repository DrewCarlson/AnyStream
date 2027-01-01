/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.commands.CommandAcceptance
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.EpisodeOption
import anystream.models.api.EpisodeOptions
import anystream.models.api.ItemMatchCandidate
import anystream.models.seasonLabel
import anystream.presentation.account.count
import anystream.presentation.manage.MatchOption
import anystream.presentation.media.toDateString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val EPISODES_AT_ONCE = 60
private val NUMBER_FILTER = Regex("""(?:s(?:eason)?\s*0*(\d+))?[\s·]*(?:e(?:p(?:isode)?)?\s*0*(\d+))?""")

/** Lets the user choose which episodes a file has. */
data class EpisodePickerModel(
    val fileName: String = "",
    /** Null while [showSearch] asks for it, or nothing is loaded yet. */
    val showTitle: String? = null,
    /** Another show is searched for. */
    val showSearch: ShowSearch? = null,
    val seasons: List<SeasonChoice> = emptyList(),
    /** What the file is matched with now. */
    val current: List<EpisodeChoice> = emptyList(),
    /** What the name of the file can mean too. */
    val suggested: List<EpisodeChoice> = emptyList(),
    /** Those of the chosen season, or of all seasons while they are [filter]ed. */
    val episodes: List<EpisodeChoice> = emptyList(),
    val filter: String = "",
    val hasMore: Boolean = false,
    /** Whether several episodes can be chosen. */
    val isMultiple: Boolean = false,
    /** Like "S2 E5 · The Trial", null when nothing is chosen. */
    val chosenLabel: String? = null,
    /** Like "Keep this match". */
    val saveLabel: String = "Choose episode",
    /** Like "Use as an extra of Dark", null for other files. */
    val extraLabel: String? = null,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    /** That nothing was found. */
    val message: String? = null,
    /** What went wrong. */
    val error: String? = null,
    /** Also when the show of the file couldn't be loaded. */
    val canChangeShow: Boolean = false,
    /** Null when there is nothing to load again. */
    val onRetry: (() -> Unit)? = null,
    val onFilterChange: (String) -> Unit = {},
    val onShowMore: () -> Unit = {},
    val onMultipleChange: (Boolean) -> Unit = {},
    val onChangeShow: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onSaveAsExtra: () -> Unit = {},
    val onDismiss: () -> Unit = {},
) {
    val canSave: Boolean get() = chosenLabel != null && !isSaving && !isLoading

    /** Whether the show has any episodes to choose from. */
    val hasEpisodes: Boolean get() = seasons.isNotEmpty()

    data class ShowSearch(
        val query: String,
        /** Null until something was searched for. */
        val options: List<MatchOption>? = null,
        val isSearching: Boolean = false,
        val onQueryChange: (String) -> Unit = {},
        val onSearch: () -> Unit = {},
        /** Null when there is no show to go back to. */
        val onBack: (() -> Unit)? = null,
    )
}

data class SeasonChoice(
    val number: Int,
    val name: String,
    val isSelected: Boolean = false,
    val onSelect: () -> Unit = {},
)

data class EpisodeChoice(
    val id: String,
    /** Like "S2 E5". */
    val number: String,
    val title: String,
    /** Like "Jan 5, 2024", null when nobody knows it. */
    val airDate: String? = null,
    val overview: String? = null,
    val metadataId: MetadataId? = null,
    /** When there is no picture for the [metadataId]. */
    val pictureUrl: String? = null,
    /** Like "Also matched with Pilot.mkv", null when no other file is. */
    val otherFiles: String? = null,
    val isCurrent: Boolean = false,
    val isChosen: Boolean = false,
    val onChoose: () -> Unit = {},
)

/**
 * @param onDone with the name of what was chosen, like "S2 E5 · The Trial".
 * @param onDismiss when nothing was chosen.
 */
@Composable
fun produceEpisodePicker(
    client: AnyStreamClient,
    fileId: MediaLinkId,
    fileName: String,
    onDone: (chosen: String) -> Unit,
    onDismiss: () -> Unit,
): EpisodePickerModel {
    val scope = rememberCoroutineScope()
    val currentOnDone by rememberUpdatedState(onDone)
    var options by remember(fileId) { mutableStateOf<EpisodeOptions?>(null) }
    var showId by remember(fileId) { mutableStateOf<String?>(null) }
    var season by remember(fileId) { mutableStateOf<Int?>(null) }
    var filter by remember(fileId) { mutableStateOf("") }
    var shown by remember(fileId) { mutableIntStateOf(EPISODES_AT_ONCE) }
    var chosen by remember(fileId) { mutableStateOf(emptyList<String>()) }
    var isMultiple by remember(fileId) { mutableStateOf(false) }
    var query by remember(fileId) { mutableStateOf("") }
    var found by remember(fileId) { mutableStateOf<List<ItemMatchCandidate>?>(null) }
    var isSearchShown by remember(fileId) { mutableStateOf(false) }
    var isLoading by remember(fileId) { mutableStateOf(true) }
    var isSaving by remember(fileId) { mutableStateOf(false) }
    var error by remember(fileId) { mutableStateOf<String?>(null) }
    var hasLoadingFailed by remember(fileId) { mutableStateOf(false) }
    // Another one takes its place.
    var request by remember(fileId) { mutableStateOf<Job?>(null) }

    fun request(
        failure: suspend (Throwable) -> String,
        block: suspend () -> Unit,
    ) {
        request?.cancel()
        error = null
        hasLoadingFailed = false
        request = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = failure(e)
                isSaving = false
            }
            isLoading = false
        }
    }

    fun search() {
        if (isSaving || query.isBlank()) return
        isLoading = true
        request({ "Couldn't search for shows. Try again later." }) { found = client.activity.matches(fileId, query.trim()) }
    }

    fun load(id: String?) {
        if (isSaving) return
        isLoading = true
        showId = id
        request({
            when {
                it.isUnknownRequest && client.isMissing(fileId) -> {
                    "This file doesn't exist anymore."
                }

                it.isUnknownRequest && options == null -> {
                    "Update your server to choose episodes."
                }

                else -> {
                    hasLoadingFailed = true
                    "Couldn't load the episodes. Try again."
                }
            }
        }) {
            val loaded = client.activity.episodeOptions(fileId, id)
            options = loaded
            if (query.isBlank()) query = loaded.showName
            chosen = loaded.currentIds
            isMultiple = chosen.size > 1
            filter = ""
            shown = EPISODES_AT_ONCE
            season = loaded.findFirstSeason()
            isSearchShown = loaded.show == null
        }
    }

    fun save(
        remoteId: String,
        episodes: List<String>,
        name: String,
    ) {
        if (isSaving) return
        isSaving = true
        request({ "Couldn't change the match. Try again." }) {
            when (client.activity.matchItem(fileId, remoteId, episodes)) {
                is CommandAcceptance.Rejected -> {
                    error = "The file is being processed. Try again in a moment."
                    isSaving = false
                }

                // It can't be saved again until the picker is closed.
                else -> {
                    currentOnDone(name)
                }
            }
        }
    }

    fun choose(id: String) {
        if (isSaving) return
        chosen = when {
            !isMultiple -> listOf(id)
            id in chosen -> chosen - id
            else -> chosen + id
        }
    }

    LaunchedEffect(fileId) { load(null) }
    LaunchedEffect(isSearchShown) { if (isSearchShown && found == null) search() }

    val loaded = options
    val show = loaded?.show
    val all = remember(loaded) { loaded?.seasons.orEmpty().flatMap { it.episodes } }
    val byId = remember(all) { all.associateBy { it.remoteId } }
    val matching = remember(all, filter, season) {
        if (filter.isBlank()) all.filter { it.seasonNumber == season } else all.filter { it.matches(filter) }
    }
    val chosenEpisodes = chosen.mapNotNull(byId::get).sortedWith(compareBy({ it.seasonNumber }, { it.number }))
    // Without those that the show doesn't have anymore.
    val chosenIds = chosenEpisodes.map { it.remoteId }
    val chosenLabel = when (chosenEpisodes.size) {
        0 -> null
        1 -> chosenEpisodes.single().run { "$label · $title" }
        else -> "${count(chosenEpisodes.size.toLong(), "episode")}: ${chosenEpisodes.joinToString { it.label }}"
    }

    fun EpisodeOption.toChoice() =
        EpisodeChoice(
            id = remoteId,
            number = label,
            title = title,
            airDate = airDate?.toDateString(),
            overview = overview,
            metadataId = metadataId,
            pictureUrl = pictureUrl,
            otherFiles = when (fileNames.size) {
                0 -> null
                1 -> "Also matched with ${fileNames.single()}"
                else -> "Also matched with ${fileNames.size} other files"
            },
            isCurrent = remoteId in loaded?.currentIds.orEmpty(),
            isChosen = remoteId in chosen,
            onChoose = { choose(remoteId) },
        )

    val showSearch = if (!isSearchShown) {
        null
    } else {
        EpisodePickerModel.ShowSearch(
            query = query,
            options = found?.map { title ->
                MatchOption(
                    id = title.remoteId,
                    title = title.title,
                    detail = listOfNotNull(title.year?.toString(), title.overview?.ifBlank { null }).joinToString(" · "),
                    pictureUrl = title.posterUrl,
                    isCurrent = title.remoteId == show?.remoteId,
                    onChoose = { load(title.remoteId) },
                )
            },
            isSearching = isLoading,
            onQueryChange = { query = it },
            onSearch = ::search,
            onBack = if (show == null) {
                null
            } else {
                {
                    request?.cancel()
                    error = null
                    hasLoadingFailed = false
                    isLoading = false
                    isSearchShown = false
                }
            },
        )
    }
    return EpisodePickerModel(
        fileName = loaded?.fileName ?: fileName,
        showTitle = show?.run { title + year?.let { " ($it)" }.orEmpty() },
        showSearch = showSearch,
        seasons = loaded?.seasons.orEmpty().map {
            SeasonChoice(it.number, seasonLabel(it.number, it.name), it.number == season) {
                season = it.number
                filter = ""
                shown = EPISODES_AT_ONCE
            }
        },
        current = loaded?.currentIds.orEmpty().mapNotNull { byId[it]?.toChoice() },
        suggested = loaded?.suggestedIds.orEmpty().mapNotNull { byId[it]?.toChoice() },
        episodes = matching.take(shown).map { it.toChoice() },
        filter = filter,
        hasMore = matching.size > shown,
        isMultiple = isMultiple,
        chosenLabel = chosenLabel,
        saveLabel = when {
            chosenIds.isNotEmpty() && chosenIds.toSet() == loaded?.currentIds.orEmpty().toSet() -> "Keep this match"
            chosenIds.size > 1 -> "Choose ${count(chosenIds.size.toLong(), "episode")}"
            else -> "Choose episode"
        },
        extraLabel = show?.takeIf { loaded.isExtra }?.let { "Use as an extra of ${it.title}" },
        isLoading = isLoading,
        isSaving = isSaving,
        message = when {
            isLoading || isSaving || error != null -> null
            showSearch != null -> "No shows found. Check the spelling or try another name.".takeIf { found?.isEmpty() == true }
            loaded != null && all.isEmpty() -> "This show doesn't have any episodes yet."
            all.isNotEmpty() && matching.isEmpty() -> "No episodes found."
            else -> null
        },
        error = error,
        canChangeShow = !isSaving && (show != null || hasLoadingFailed),
        onRetry = if (hasLoadingFailed && !isLoading) ({ load(showId) }) else null,
        onFilterChange = {
            filter = it
            shown = EPISODES_AT_ONCE
        },
        onShowMore = { shown += EPISODES_AT_ONCE },
        onMultipleChange = { multiple ->
            isMultiple = multiple
            if (!multiple) chosen = chosen.takeLast(1)
        },
        onChangeShow = {
            error = null
            hasLoadingFailed = false
            isSearchShown = true
        },
        onSave = { if (show != null && chosenLabel != null) save(show.remoteId, chosenIds, chosenLabel) },
        onSaveAsExtra = { if (show != null) save(show.remoteId, emptyList(), show.title) },
        onDismiss = onDismiss,
    )
}

private suspend fun AnyStreamClient.isMissing(file: MediaLinkId): Boolean =
    try {
        activity.itemDetail(file)
        false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        e.isUnknownRequest
    }

/** Like "S2 E5". */
val EpisodeOption.label: String get() = "S$seasonNumber E$number"

/** Where the episode of the file most likely is. */
private fun EpisodeOptions.findFirstSeason(): Int? {
    val ids = currentIds + suggestedIds
    val episodes = seasons.flatMap { it.episodes }
    return ids.firstNotNullOfOrNull { id -> episodes.firstOrNull { it.remoteId == id }?.seasonNumber }
        ?: seasons.firstOrNull { it.number == seasonNumber }?.number
        ?: seasons.firstOrNull()?.number
}

/** Finds words of the title in any order, or numbers like "S2 E5" and "E5". */
private fun EpisodeOption.matches(filter: String): Boolean {
    val text = filter.trim().lowercase()
    val numbers = NUMBER_FILTER
        .matchEntire(text)
        ?.groupValues
        .orEmpty()
        .drop(1)
        .map { it.toIntOrNull() }
    if (numbers.any { it != null }) {
        val (seasonFilter, numberFilter) = numbers
        return (seasonFilter == null || seasonFilter == seasonNumber) && (numberFilter == null || numberFilter == number)
    }
    return text.toIntOrNull() == number || text.split(' ').filter(String::isNotEmpty).all { title.contains(it, ignoreCase = true) }
}
