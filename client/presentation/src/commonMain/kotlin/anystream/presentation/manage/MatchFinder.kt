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
package anystream.presentation.manage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val LATER_MESSAGE = "The match was changed. Its details will be added as soon as they're available."

/** What can be looked up under another name. */
enum class MatchKind(
    val titleLabel: String,
    /** Null when the title is enough. */
    val creatorLabel: String?,
    internal val plural: String,
    internal val emptyMessage: String,
) {
    BOOK("Title", "Author", "books", "No matches found. Check the spelling or leave out the author."),
    ALBUM("Title", "Artist", "albums", "No matches found. Check the spelling or leave out the artist."),
    ARTIST("Name", null, "artists", "No matches found. Check the spelling."),
}

data class MatchOption(
    val id: String,
    val title: String,
    val detail: String,
    val pictureUrl: String? = null,
    val isCurrent: Boolean = false,
    val onChoose: () -> Unit = {},
)

/** Lets the user choose what a title is, when it wasn't found or something else was. */
data class MatchFinderModel(
    val kind: MatchKind,
    val title: String = "",
    val creator: String = "",
    /** Null until something was searched for. */
    val options: List<MatchOption>? = null,
    val isSearching: Boolean = false,
    /** Nothing else can be done until it is over, unlike a search, which can take a while for names that nobody asked for before. */
    val isChoosing: Boolean = false,
    /** What went wrong, that nothing was found, or that the details follow later. */
    val message: String? = null,
    val onTitleChange: (String) -> Unit = {},
    val onCreatorChange: (String) -> Unit = {},
    val onSearch: () -> Unit = {},
    val onFindAutomatically: () -> Unit = {},
    val onDismiss: () -> Unit = {},
) {
    val isBusy: Boolean get() = isSearching || isChoosing
    val canSearch: Boolean get() = !isChoosing && title.isNotBlank()
}

/** @param onDismiss also after one was chosen, unless its details follow later. */
@Composable
fun produceMatchFinder(
    client: AnyStreamClient,
    id: MetadataId,
    kind: MatchKind,
    title: String,
    creator: String,
    onChange: () -> Unit,
    onDismiss: () -> Unit,
): MatchFinderModel {
    val scope = rememberCoroutineScope()
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var titleText by remember(id) { mutableStateOf(title) }
    var creatorText by remember(id) { mutableStateOf(creator) }
    var found by remember(id) { mutableStateOf<List<FoundMatch>?>(null) }
    var isSearching by remember(id) { mutableStateOf(false) }
    var isChoosing by remember(id) { mutableStateOf(false) }
    // Another one takes its place.
    var request by remember(id) { mutableStateOf<Job?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    // Differs from what was found when the details follow later.
    var chosenId by remember(id) { mutableStateOf<String?>(null) }

    fun request(
        failure: String,
        isChoice: Boolean,
        block: suspend () -> Unit,
    ) {
        if (isChoosing) return
        request?.cancel()
        isSearching = !isChoice
        isChoosing = isChoice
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
        if (titleText.isBlank()) return
        request("Couldn't search for ${kind.plural}. Try again later.", isChoice = false) {
            found = client.findMatches(id, kind, titleText.trim(), creatorText.trim())
        }
    }

    fun choose(
        matchId: String?,
        choice: suspend () -> Boolean,
    ) = request("Couldn't change the match. Try again later.", isChoice = true) {
        val isComplete = choice()
        chosenId = matchId.orEmpty()
        currentOnChange()
        if (isComplete) currentOnDismiss() else error = LATER_MESSAGE
    }

    LaunchedEffect(id) { search() }
    return MatchFinderModel(
        kind = kind,
        title = titleText,
        creator = creatorText,
        options = found?.map { match ->
            val option = match.option
            option.copy(
                isCurrent = chosenId?.let { it == option.id } ?: option.isCurrent,
                onChoose = { choose(option.id, match.choose) },
            )
        },
        isSearching = isSearching,
        isChoosing = isChoosing,
        message = error ?: kind.emptyMessage.takeIf { found?.isEmpty() == true && !isSearching && !isChoosing },
        onTitleChange = { titleText = it },
        onCreatorChange = { creatorText = it },
        onSearch = ::search,
        onFindAutomatically = {
            choose(matchId = null) {
                when (kind) {
                    MatchKind.BOOK -> client.books.chooseMatch(id, null)
                    MatchKind.ALBUM, MatchKind.ARTIST -> client.music.chooseMatch(id, null)
                }
            }
        },
        onDismiss = { currentOnDismiss() },
    )
}

private class FoundMatch(
    val option: MatchOption,
    val choose: suspend () -> Boolean,
)

private suspend fun AnyStreamClient.findMatches(
    id: MetadataId,
    kind: MatchKind,
    title: String,
    creator: String,
): List<FoundMatch> {
    if (kind == MatchKind.BOOK) {
        val response = books.findMatches(id, title, creator)
        return response.matches.map { match ->
            val option = MatchOption(
                id = match.workId,
                title = match.title,
                detail = details(match.authors.joinToString(), match.year),
                pictureUrl = match.coverUrl,
                isCurrent = match.workId == response.currentWorkId,
            )
            FoundMatch(option) { books.chooseMatch(id, match) }
        }
    }
    val response = music.findMatches(id, title, creator)
    return response.matches.map { match ->
        val option = MatchOption(
            id = match.id,
            title = match.title,
            detail = details(match.artist ?: match.description, match.year),
            pictureUrl = match.pictureUrl,
            isCurrent = match.id == response.currentId,
        )
        FoundMatch(option) { music.chooseMatch(id, match.id) }
    }
}

private fun details(
    text: String?,
    year: Int?,
): String = listOfNotNull(text?.ifEmpty { null }, year?.toString()).joinToString(" · ")
