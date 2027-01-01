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
package anystream.presentation.rename

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.commands.CommandAcceptance
import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.EpisodeOption
import anystream.models.api.EpisodeOptions
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.RenameFilter
import anystream.models.api.RenameItem
import anystream.models.api.RenameMode
import anystream.models.api.RenamePage
import anystream.models.api.RenameRequest
import anystream.models.api.RenameResponse
import anystream.models.api.RenameReview
import anystream.models.api.RenameRun
import anystream.models.api.RenameScope
import anystream.models.api.RenameSelection
import anystream.models.api.RenameTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun rememberRenameBrowser(
    client: AnyStreamClient,
    initial: RenameScope? = null,
    title: MetadataId? = null,
    kind: MediaKind? = null,
    unmatched: Boolean = false,
    onDismiss: () -> Unit,
): RenameBrowser {
    val scope = rememberCoroutineScope()
    val browser = remember(client, initial, title) { RenameBrowser(client, scope, onDismiss) }
    LaunchedEffect(browser) {
        if (initial != null) browser.start(initial, unmatched) else browser.libraries(title, kind)
    }
    return browser
}

/** Shared by the web dialog, the phone and the TV. All changes to a selection are revision checked on the server. */
class RenameBrowser internal constructor(
    private val client: AnyStreamClient,
    private val scope: CoroutineScope,
    val close: () -> Unit,
) {
    private val api = client.renames
    private var initial: RenameScope? = null
    private var title: MetadataId? = null
    var libraries by mutableStateOf<List<Library>?>(null)
        private set
    var page by mutableStateOf<RenamePage?>(null)
        private set
    var filter by mutableStateOf(RenameFilter())
        private set
    var review by mutableStateOf<RenameReview?>(null)
        private set
    var run by mutableStateOf<RenameRun?>(null)
        private set
    var history by mutableStateOf<List<RenameRun>?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var editing by mutableStateOf<RenameItem?>(null)
        private set
    var matching by mutableStateOf<RenameItem?>(null)
        private set
    var matches by mutableStateOf<List<ItemMatchCandidate>?>(null)
        private set
    var choice by mutableStateOf<ItemMatchCandidate?>(null)
        private set
    var episodes by mutableStateOf<EpisodeOptions?>(null)
        private set
    var selectedEpisodes by mutableStateOf<List<EpisodeOption>>(emptyList())
        private set
    var text by mutableStateOf("")
    var changingMode by mutableStateOf<RenameMode?>(null)
        private set
    var showRules by mutableStateOf(false)
    var search by mutableStateOf("")

    private fun load(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "Couldn't reach the server. Try again or check rename history."
            } finally {
                busy = false
            }
        }
    }

    internal fun libraries(
        id: MetadataId?,
        kind: MediaKind?,
    ) = load {
        title = id
        libraries = client.library.getLibraries().filter { it.mediaKind == kind }
    }

    fun chooseLibrary(library: Library) = start(RenameScope(library.id, titleId = title))

    fun start(
        request: RenameScope,
        unmatched: Boolean = false,
    ) = load {
        val response = api.start(request)
        if (response.page != null) {
            initial = request
            libraries = null
            filter = RenameFilter()
            page = response.page
            search = ""
            review = null
            run = null
            history = null
            changingMode = null
            if (unmatched) {
                val next = RenameFilter(RenameTab.UNMATCHED)
                accept(api.page(this@RenameBrowser.request(next)), next)
            }
        } else {
            message = response.problem
        }
    }

    internal fun initialScopeAvailable() = initial != null

    fun reload() {
        initial?.let { start(it, filter.tab == RenameTab.UNMATCHED) }
    }

    fun mode(mode: RenameMode) {
        if (page?.selectedCount != 0 && changingMode == null) changingMode = mode else initial?.let { start(it.copy(mode = mode)) }
    }

    private fun request(
        filter: RenameFilter,
        selection: RenameSelection? = null,
        keys: Set<String> = emptySet(),
        name: String? = null,
    ): RenameRequest {
        val current = checkNotNull(page)
        return RenameRequest(current.plan, current.revision, filter, selection, keys, name)
    }

    private fun accept(
        response: RenameResponse,
        next: RenameFilter = filter,
    ) {
        message = response.problem
        response.page?.let {
            page = it
            filter = next
            editing = null
            matching = null
        }
        response.review?.let { review = it }
        response.run?.let { run = it }
    }

    fun show(next: RenameFilter) = load { accept(api.page(this@RenameBrowser.request(next)), next) }

    fun select(
        action: RenameSelection,
        keys: Set<String> = emptySet(),
    ) = load {
        val next = if (filter.selectedOnly) filter.copy(offset = 0) else filter
        accept(api.page(request(next, action, keys)), next)
    }

    fun edit(item: RenameItem) {
        editing = item
        text = item.proposed.ifBlank { item.path.substringAfterLast('/') }
        message = null
    }

    fun save() =
        load {
            val item = checkNotNull(editing)
            accept(api.page(request(filter, RenameSelection.EDIT, setOf(item.key), text)))
        }

    fun review() = load { accept(api.review(request(filter))) }

    fun changes(offset: Int) = load { accept(api.changes(checkNotNull(review).token, offset)) }

    fun apply() =
        load {
            val result = api.apply(checkNotNull(review).token)
            if (result.run != null) review = null
            accept(result)
        }

    fun stop() = load { accept(api.stop(checkNotNull(run).token)) }

    suspend fun observe(id: String) {
        try {
            while (run?.token == id && run?.finished == false) {
                delay(750)
                val response = api.status(id)
                if (run?.token != id) return
                accept(response)
                if (response.problem != null) break
            }
            initial?.let { client.activityStore.invalidate(it.libraryId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "Couldn't check progress. Open rename history to try again."
        }
    }

    fun history() =
        load {
            val result = api.history()
            history = result.history
            run = null
            message = result.problem
        }

    fun openRun(value: RenameRun) {
        run = value
    }

    fun undo() =
        load {
            val result = api.undo(checkNotNull(run).token)
            if (result.review != null) run = null
            accept(result)
        }

    fun match(item: RenameItem) {
        matching = item
        text = item.suggestions
            .firstOrNull()
            ?.query
            .orEmpty()
        matches = null
        message = null
    }

    fun searchMatches() =
        load {
            matches = client.activity.matches(checkNotNull(matching?.fileId), text.trim())
        }

    fun choose(candidate: ItemMatchCandidate) =
        load {
            episodes = if (candidate.mediaKind == MediaKind.TV) {
                client.activity.episodeOptions(checkNotNull(matching?.fileId), candidate.remoteId)
            } else {
                null
            }
            selectedEpisodes = emptyList()
            choice = candidate
        }

    fun toggle(episode: EpisodeOption) {
        selectedEpisodes = if (episode in selectedEpisodes) selectedEpisodes - episode else selectedEpisodes + episode
    }

    fun confirmMatch() =
        load {
            val id = checkNotNull(matching?.fileId)
            val selected = checkNotNull(choice)
            val result = client.activity.matchItem(id, selected.remoteId, selectedEpisodes.map { it.remoteId })
            if (result is CommandAcceptance.Rejected) {
                message = "Couldn't match this file. Check Needs attention."
            } else {
                choice = null
                matching = null
                message = "Matching ${selected.title}. The file name is unchanged. Find changes again when matching finishes."
                initial?.let { client.activityStore.invalidate(it.libraryId) }
            }
        }

    fun back() {
        message = null
        when {
            busy -> close()
            changingMode != null -> changingMode = null
            editing != null -> editing = null
            choice != null -> choice = null
            matching != null -> matching = null
            review != null -> review = null
            run != null && history != null -> history()
            run != null -> close()
            history != null -> history = null
            else -> close()
        }
    }
}
