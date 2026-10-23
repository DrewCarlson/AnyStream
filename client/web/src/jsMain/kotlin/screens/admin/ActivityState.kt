package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.models.api.ItemSummaryView
import anystream.models.api.LibraryFoldersView
import anystream.models.api.Notification
import anystream.models.api.OperationSummaryView
import anystream.models.api.StageProgressView

/**
 * Shared cache for the redesigned Activity surface.
 *
 * Hydrated once via REST at mount; kept fresh by listening for the
 * [Notification.FolderActivity] live rollups and the
 * [Notification.OperationStarted] / [Notification.OperationCompleted]
 * boundaries.
 */
class ActivityState {
    /**
     * Library → folders. Read directly in composition; writes happen through
     * [replaceFolders] / [applyFolderActivity].
     */
    val foldersByLibrary = mutableStateListOf<LibraryFoldersView>()

    /** Newest-first operation list, history audit. */
    val operations = mutableStateListOf<OperationSummaryView>()

    /** Items list, sorted newest-first by lifecycle update. */
    val items = mutableStateListOf<ItemSummaryView>()

    val foldersTotal: Int get() = foldersByLibrary.sumOf { it.folders.size }

    val activeFolderCount: Int
        get() = foldersByLibrary.sumOf { lib -> lib.folders.count { it.activeOperation != null } }

    fun replaceFolders(rows: List<LibraryFoldersView>) {
        foldersByLibrary.clear()
        foldersByLibrary.addAll(rows)
    }

    fun replaceOperations(rows: List<OperationSummaryView>) {
        operations.clear()
        operations.addAll(rows.sortedByDescending { it.startedAt })
    }

    fun replaceItems(rows: List<ItemSummaryView>) {
        items.clear()
        items.addAll(rows.sortedByDescending { it.lifecycleUpdatedAt })
    }

    fun applyFolderActivity(notification: Notification.FolderActivity) {
        val libIdx = foldersByLibrary.indexOfFirst { it.libraryId == notification.libraryId }
        if (libIdx < 0) return
        val lib = foldersByLibrary[libIdx]
        val folderIdx = lib.folders.indexOfFirst { it.directoryId == notification.directoryId }
        if (folderIdx < 0) return
        val folder = lib.folders[folderIdx]
        // Propagate live counts onto the active operation so the folder
        // card's progress bar updates without a refetch. The notification
        // already carries dominantStage + per-stage progress + state-bucket
        // counts; stamp those onto the existing OperationSummaryView slot.
        val updatedActiveOp = folder.activeOperation
            ?.takeIf { notification.active }
            ?.copy(
                totalDescendants = notification.totalJobs,
                pendingCount = notification.pendingCount,
                runningCount = notification.runningCount,
                doneCount = notification.doneCount,
                failedCount = notification.failedCount,
                cancelledCount = notification.cancelledCount,
                dominantStage = notification.dominantStage,
                perStageProgress = notification.perStageProgress.mapValues { (_, p) ->
                    StageProgressView(total = p.total, done = p.done, running = p.running)
                },
            )
        val updated = folder.copy(
            itemsCount = notification.itemsCount,
            unmatchedCount = notification.unmatchedCount,
            brokenCount = notification.brokenCount,
            lastScanCompletedAt = notification.lastScanCompletedAt ?: folder.lastScanCompletedAt,
            activeOperation = if (notification.active) updatedActiveOp else null,
        )
        val newFolders = lib.folders.toMutableList().also { it[folderIdx] = updated }
        foldersByLibrary[libIdx] = lib.copy(folders = newFolders)
    }
}

@Composable
fun rememberActivityState(client: AnyStreamClient): ActivityState {
    val state = remember { ActivityState() }
    LaunchedEffect(Unit) {
        runCatching { client.activity.listFolders().libraries }.onSuccess { state.replaceFolders(it) }
        runCatching { client.activity.listOperations(limit = 200).operations }.onSuccess { state.replaceOperations(it) }
        runCatching { client.activity.listItems(limit = 500).items }.onSuccess { state.replaceItems(it) }
    }
    LaunchedEffect(Unit) {
        client.notifications.notifications.collect { notification ->
            when (notification) {
                is Notification.FolderActivity -> state.applyFolderActivity(notification)

                is Notification.OperationStarted, is Notification.OperationCompleted -> {
                    runCatching { client.activity.listOperations(limit = 200).operations }
                        .onSuccess { state.replaceOperations(it) }
                    runCatching { client.activity.listFolders().libraries }
                        .onSuccess { state.replaceFolders(it) }
                }

                is Notification.MediaChanged -> {
                    runCatching { client.activity.listItems(limit = 500).items }
                        .onSuccess { state.replaceItems(it) }
                }

                else -> Unit
            }
        }
    }
    return state
}
