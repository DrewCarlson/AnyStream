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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.commands.CommandAcceptance
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ProblemGroupMatchBody
import anystream.models.api.ProblemGroupView
import anystream.presentation.account.count
import anystream.presentation.manage.MatchOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val YEAR_AND_TAGS = Regex("""\s*[(\[{].*$""")

/** Lets the user choose the movie or show of files that need attention. */
data class TitleFinderModel(
    val heading: String,
    /** Which files get the title. */
    val description: String,
    /** What is searched for at first. */
    val query: String = "",
    /** Null until something was searched for. */
    val options: List<MatchOption>? = null,
    val isSearching: Boolean = false,
    val isChoosing: Boolean = false,
    /** What went wrong, or that nothing was found. */
    val message: String? = null,
    val onQueryChange: (String) -> Unit = {},
    val onSearch: () -> Unit = {},
    val onDismiss: () -> Unit = {},
) {
    val isBusy: Boolean get() = isSearching || isChoosing
    val canSearch: Boolean get() = !isChoosing && query.isNotBlank()
}

/** @param onChoose with the title and how many files get it. */
@Composable
internal fun titleFinder(
    client: AnyStreamClient,
    group: ProblemGroupView,
    onChoose: (title: String, files: Int) -> Unit,
    onDismiss: () -> Unit,
): TitleFinderModel {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(group.name.replace(YEAR_AND_TAGS, "").ifBlank { group.name }) }
    var found by remember { mutableStateOf<List<ItemMatchCandidate>?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    var isSearching by remember { mutableStateOf(false) }
    var isChoosing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun request(
        failure: String,
        block: suspend () -> Unit,
    ) {
        // Another one takes its place.
        request?.cancel()
        error = null
        request = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                error = failure
            }
            isSearching = false
            isChoosing = false
        }
    }

    fun search() {
        if (isChoosing || query.isBlank()) return
        isSearching = true
        request("Couldn't search for ${group.titleKind}s. Try again later.") { found = client.findTitles(group, query.trim()) }
    }

    fun choose(title: ItemMatchCandidate) {
        if (isChoosing) return
        isSearching = false
        isChoosing = true
        request("Couldn't change the match. Try again later.") {
            val files = client.chooseTitle(group, title.remoteId)
            if (files == null) error = "The file is being processed. Try again in a moment." else onChoose(title.title, files)
        }
    }

    LaunchedEffect(Unit) { search() }
    val nothingFound = "No matches found. Check the spelling or try another title."
    return TitleFinderModel(
        heading = "Choose ${group.titleKind}",
        description = "For ${count(group.files.toLong(), "file")} in ${group.name}",
        query = query,
        options = found?.map { title ->
            MatchOption(
                id = title.remoteId,
                title = title.title,
                detail = listOfNotNull(title.year?.toString(), title.overview?.ifBlank { null }).joinToString(" · "),
                pictureUrl = title.posterUrl,
                isCurrent = title.remoteId == group.title?.remoteId,
                onChoose = { choose(title) },
            )
        },
        isSearching = isSearching,
        isChoosing = isChoosing,
        message = error ?: nothingFound.takeIf { found?.isEmpty() == true && !isSearching && !isChoosing },
        onQueryChange = { query = it },
        onSearch = ::search,
        onDismiss = onDismiss,
    )
}

private suspend fun AnyStreamClient.findTitles(
    group: ProblemGroupView,
    query: String,
): List<ItemMatchCandidate> {
    val folder = group.directoryId
    val file = group.mediaLinkId
    return when {
        folder != null -> activity.problemGroupMatches(folder, query)
        file != null -> activity.matches(file, query)
        else -> emptyList()
    }
}

/** How many files get it, null when the server doesn't change the file now. */
private suspend fun AnyStreamClient.chooseTitle(
    group: ProblemGroupView,
    remoteId: String,
): Int? {
    val folder = group.directoryId
    if (folder != null) return activity.matchProblemGroup(folder, ProblemGroupMatchBody(remoteId)).files
    val answer = group.mediaLinkId?.let { activity.matchItem(it, remoteId) }
    return if (answer is CommandAcceptance.Rejected) null else 1
}
