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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.api.StorageFile
import anystream.models.api.StorageFilesBody
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import anystream.presentation.core.LastLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.time.Clock

private const val PAGE_SIZE = 50

/** Requests end after 15 seconds on Android and desktops, slow disks need that long for more. */
private const val REMOVED_AT_ONCE = 25

/** The titles that fit to [filter], with those that the user selected. */
@Stable
private class StorageTitleList(
    private val client: AnyStreamClient,
    val filter: StorageFilter,
) {
    val pager = CursorPager<StorageItem, Int> { offset -> fetch(offset ?: 0) }
    var isLoaded by mutableStateOf(false)
        private set
    var selectedTitles by mutableStateOf(emptySet<MetadataId>())
        private set
    var selectedFiles by mutableStateOf(emptySet<MediaLinkId>())
        private set

    /** Until the last [refresh] was successful. */
    var isOutdated = true
        private set

    private val versions: List<StorageVersionRow>
        get() = pager.state.value.items
            .filterIsInstance<StorageItem.Versions>()
            .flatMap { it.files }

    private val titleIds: Set<MetadataId>
        get() = pager.state.value.items
            .map { it.id }
            .toSet()

    private val fileIds: Set<MediaLinkId> get() = versions.map { it.file.id }.toSet()

    private suspend fun fetch(offset: Int): CursorPage<StorageItem, Int> {
        val total: Int
        val items: List<StorageItem>
        if (filter.view == StorageView.VERSIONS) {
            val page = client.storage.versions(filter.libraryId, offset, PAGE_SIZE)
            total = page.total
            items = page.titles.map { it.toItem() }
        } else {
            val isUnwatched = filter.view == StorageView.UNWATCHED
            val page = client.storage.titles(filter.libraryId, filter.unwatchedDays.takeIf { isUnwatched }, offset, PAGE_SIZE)
            val now = Clock.System.now()
            total = page.total
            items = page.titles.map { it.toItem(showsLastWatched = isUnwatched, now) }
        }
        val next = offset + items.size
        return CursorPage(items, next.takeIf { items.isNotEmpty() && it < total })
    }

    /** What is gone afterwards can't stay selected. */
    suspend fun refresh() {
        isOutdated = true
        pager.refresh()
        if (pager.state.value.failed) return
        isOutdated = false
        isLoaded = true
        selectedTitles = selectedTitles intersect titleIds
        selectedFiles = selectedFiles intersect fileIds
    }

    fun toggleTitle(title: MetadataId) {
        selectedTitles = if (title in selectedTitles) selectedTitles - title else selectedTitles + title
    }

    fun toggleFile(file: MediaLinkId) {
        selectedFiles = if (file in selectedFiles) selectedFiles - file else selectedFiles + file
    }

    fun selectAll() {
        if (filter.view == StorageView.VERSIONS) {
            selectedFiles = fileIds
        } else {
            selectedTitles = titleIds
        }
    }

    fun clearSelection() {
        selectedTitles = emptySet()
        selectedFiles = emptySet()
    }

    /** As they are shown. A file with several episodes belongs to all of them. */
    fun findFiles(ids: Set<MediaLinkId>): List<StorageFile> = versions.map { it.file }.filter { it.id in ids }.distinctBy { it.id }
}

@Stable
private class StorageContent(
    client: AnyStreamClient,
) {
    val overview = ServerContent(client.storage::overview)
    var list by mutableStateOf(StorageTitleList(client, StorageFilter()))
}

/** Stops at the first request that fails, what wasn't removed until then counts as failed. */
private suspend fun AnyStreamClient.removeFiles(
    files: List<StorageFile>,
    deleteFiles: Boolean,
): StorageRemovalResponse {
    var removed = 0
    var failed = 0
    for (part in files.chunked(REMOVED_AT_ONCE)) {
        try {
            val response = storage.remove(StorageRemovalBody(part, deleteFiles))
            removed += response.removedFiles
            failed += response.failedFiles
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (removed == 0) throw e
            return StorageRemovalResponse(removed, files.size - removed)
        }
    }
    return StorageRemovalResponse(removed, failed)
}

@Composable
internal fun storage(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
    actions: ServerActions,
): StorageModel {
    val scope = rememberCoroutineScope()
    val content = remember(lastLoaded) {
        lastLoaded.content as? StorageContent ?: StorageContent(client).also { lastLoaded.content = it }
    }
    val list = content.list
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val libraries by client.library.libraries.collectAsState()
    val settings = rememberLinkedSettings(client)
    var asked by remember { mutableStateOf<List<StorageFile>?>(null) }
    var refreshes by remember { mutableIntStateOf(0) }
    LaunchedEffect(content, refreshes) { content.overview.load() }
    LaunchedEffect(list, refreshes) { list.refresh() }

    /** Asks about exact files, a title can have others than when the list was loaded. */
    fun ask(titles: Set<MetadataId>) {
        actions.run("Couldn't load the files. Try again.") {
            val files = titles
                .chunked(StorageFilesBody.MAX_TITLES)
                .flatMap { client.storage.files(it, list.filter.libraryId) }
                .distinctBy { it.id }
            if (files.isEmpty()) {
                refreshes += 1
                "These files are already gone"
            } else {
                if (content.list === list) asked = files
                null
            }
        }
    }

    fun askAboutFiles(ids: Set<MediaLinkId>) {
        if (!actions.isRunning) asked = list.findFiles(ids).ifEmpty { null }
    }

    fun remove(
        files: List<StorageFile>,
        deleteFiles: Boolean,
    ) {
        asked = null
        actions.run(removalFailure(files.size, deleteFiles)) {
            try {
                client.removeFiles(files, deleteFiles).message(deleteFiles)
            } finally {
                refreshes += 1
            }
        }
    }

    return StorageModel(
        summary = content.overview.value?.toSummary { settings.link(it.settingId, "Change setting") },
        isForbidden = content.overview.isForbidden,
        hasFailed = content.overview.hasFailed,
        list = listModel(
            list = list,
            onLoadMore = { scope.launch { list.pager.loadMore() } },
            onRetry = { if (list.isOutdated) refreshes += 1 else scope.launch { list.pager.loadMore() } },
        ).copy(
            libraries = libraries.filter { it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV },
            onFilterChanged = { if (it != content.list.filter) content.list = StorageTitleList(client, it) },
            onRemoveSelected = {
                if (list.filter.view == StorageView.VERSIONS) askAboutFiles(list.selectedFiles) else ask(list.selectedTitles)
            },
            onRemoveTitle = { ask(if (it in list.selectedTitles) list.selectedTitles else setOf(it)) },
            onRemoveFile = { askAboutFiles(if (it in list.selectedFiles) list.selectedFiles else setOf(it)) },
        ),
        removal = asked?.let { files ->
            StorageRemoval(
                files = files,
                size = formatStorage(files.sumOf { it.sizeBytes }),
                canDeleteFiles = Permission.check(Permission.ConfigureSystem, permissions.orEmpty()),
                onRemove = { deleteFiles -> remove(files, deleteFiles) },
                onDismiss = { asked = null },
            )
        },
        isBusy = actions.isRunning,
        feedback = actions.feedback,
        onDeleteServerFiles = { kind ->
            actions.run("Couldn't delete the files. Try again.") {
                try {
                    when (kind) {
                        ServerFilesKind.PREPARED_VERSIONS -> client.preparedVersions.deleteAll(PreparedVersionState.READY)
                        ServerFilesKind.DOWNLOADS -> client.storage.deleteDownloads()
                        ServerFilesKind.PREVIEWS -> client.storage.deletePreviews()
                    }
                    "Deleting files"
                } finally {
                    scope.launch { content.overview.load() }
                }
            }
        },
        onRetry = { scope.launch { content.overview.load() } },
    )
}

@Composable
private fun listModel(
    list: StorageTitleList,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
): StorageListModel {
    // The state of the former list would stay for a moment without the key.
    val state = key(list) { list.pager.state.collectAsState() }.value
    return StorageListModel(
        filter = list.filter,
        // Titles move to another page when those before them are removed.
        items = if (list.isLoaded) state.items.distinctBy { it.id } else null,
        selectedTitles = list.selectedTitles,
        selectedFiles = list.selectedFiles,
        hasMore = state.hasMore,
        isLoading = state.loading,
        hasFailed = state.failed,
        onToggleTitle = { list.toggleTitle(it) },
        onToggleFile = { list.toggleFile(it) },
        onSelectAll = { list.selectAll() },
        onClearSelection = { list.clearSelection() },
        onLoadMore = { if (!list.pager.state.value.loading) onLoadMore() },
        onRetry = onRetry,
    )
}
