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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.models.MetadataId
import anystream.models.api.ProblemGroupResult
import anystream.presentation.account.count
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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

    /** All of its files move to the one that is chosen. */
    SHOW("Title", null, "shows", "No matches found. Check the spelling."),
    ;

    /** Whether its picture is a poster and not a square. */
    val hasPoster: Boolean get() = this == BOOK || this == SHOW

    /** Whether a choice can be taken back without choosing another one. */
    val canFindAutomatically: Boolean get() = this != SHOW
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

/**
 * @param onFeedback what happens after a choice, when that takes a while.
 * @param onDismiss also after one was chosen, unless its details follow later.
 * @param choiceScope outlives the dialog, as the server goes on with a choice when it is closed.
 */
@Composable
fun produceMatchFinder(
    client: AnyStreamClient,
    id: MetadataId,
    kind: MatchKind,
    title: String,
    creator: String,
    onChange: () -> Unit,
    onFeedback: (CommandFeedback) -> Unit,
    onDismiss: () -> Unit,
    choiceScope: CoroutineScope,
): MatchFinderModel {
    val scope = rememberCoroutineScope()
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnFeedback by rememberUpdatedState(onFeedback)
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
    var isClosed by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { isClosed = true } }

    fun fail(message: String) {
        error = message
        if (isClosed) currentOnFeedback(CommandFeedback(message.removeSuffix("."), level = FeedbackLevel.Error))
    }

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
        request = (if (isChoice) choiceScope else scope).launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                fail(failure)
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
        choice: suspend () -> MatchResult,
    ) = request("Couldn't change the match. Try again later.", isChoice = true) {
        val result = choice()
        if (result is MatchResult.Refused) {
            fail(result.message)
            return@request
        }
        chosenId = matchId.orEmpty()
        currentOnChange()
        if (result is MatchResult.Later) {
            error = LATER_MESSAGE
        } else {
            (result as? MatchResult.Done)?.feedback?.let(currentOnFeedback)
            currentOnDismiss()
        }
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
                    MatchKind.BOOK -> client.books.chooseMatch(id, null).toResult()
                    MatchKind.ALBUM, MatchKind.ARTIST -> client.music.chooseMatch(id, null).toResult()
                    MatchKind.SHOW -> error("A show needs a choice")
                }
            }
        },
        onDismiss = { currentOnDismiss() },
    )
}

private sealed interface MatchResult {
    /** @property feedback when the rest goes on in the background. */
    class Done(
        val feedback: CommandFeedback? = null,
    ) : MatchResult

    /** The details follow when they are available. */
    data object Later : MatchResult

    class Refused(
        val message: String,
    ) : MatchResult
}

private fun Boolean.toResult(): MatchResult = if (this) MatchResult.Done() else MatchResult.Later

private class FoundMatch(
    val option: MatchOption,
    val choose: suspend () -> MatchResult,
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
            FoundMatch(option) { books.chooseMatch(id, match).toResult() }
        }
    }
    if (kind == MatchKind.SHOW) {
        val response = library.findShowMatches(id, title)
        return response.matches.map { match ->
            val option = MatchOption(
                id = match.remoteId,
                title = match.title,
                detail = details(text = null, match.year),
                pictureUrl = match.posterUrl,
                isCurrent = match.remoteId == response.currentId,
            )
            FoundMatch(option) { library.chooseShowMatch(id, match.remoteId).toMatchResult(match.title) }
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
        FoundMatch(option) { music.chooseMatch(id, match.id).toResult() }
    }
}

private fun ProblemGroupResult.toMatchResult(title: String): MatchResult {
    if (files == 0) {
        return MatchResult.Refused(if (skipped > 0) "The files are still being processed. Try again later." else "This show has no files.")
    }
    return MatchResult.Done(
        CommandFeedback(
            title = "Matching ${count(files.toLong(), "file")} with $title",
            detail = if (skipped > 0) "${count(skipped.toLong(), "file")} skipped, still being processed" else null,
            level = if (skipped > 0) FeedbackLevel.Warning else FeedbackLevel.Info,
        ),
    )
}

private fun details(
    text: String?,
    year: Int?,
): String = listOfNotNull(text?.ifEmpty { null }, year?.toString()).joinToString(" · ")
