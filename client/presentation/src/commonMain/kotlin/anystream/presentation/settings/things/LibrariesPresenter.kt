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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.SettingsAnswer
import anystream.client.api.SettingsState
import anystream.client.util.activeScan
import anystream.client.util.message
import anystream.commands.CommandAcceptance
import anystream.commands.RejectionReason
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.FolderView
import anystream.models.api.LibraryNfoOptions
import anystream.models.api.NumberStyle
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingRejection
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.SAVE_FAILED
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private const val GONE = "This library no longer exists."
private const val OTHER_LIBRARY = "This folder belongs to another library."
private const val FOLDER = "folder"
private const val NFO = "nfo"
private const val SCAN = "scan"

/** Missing details of these libraries are only looked up online when somebody has allowed it. */
private val Library.lookUpSetting: String?
    get() = when (mediaKind) {
        MediaKind.MUSIC -> "music.look_up_details"
        MediaKind.AUDIOBOOK, MediaKind.BOOK -> "books.look_up_details"
        else -> null
    }

/** The server adds and removes folders in the background. */
private val FOLDER_CHANGE_TIME = 2.seconds

private val FOLDER_FIELDS = listOf(
    FormField(SettingField(FOLDER, SettingFieldType.FOLDER, "Folder"), isRequired = true, requiredText = "Choose a folder."),
)

private class LoadedLibraries(
    val libraries: List<Library>,
    /** Null for users who can't manage them. */
    val folders: Map<LibraryId, List<FolderView>>?,
)

/** The libraries and their folders. Without the permission to manage them there are only their names. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.LIBRARY)
@SingleIn(AppScope::class)
@Inject
class LibrariesPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val permissions by client.user.permissions.collectAsState(client.user.userPermissions())
        val canManage = Permission.check(Permission.ManageCollection, permissions.orEmpty())
        val state = rememberThings(props, GONE) {
            LoadedLibraries(
                libraries = client.library.getLibraries(),
                folders = if (canManage) {
                    client.activity
                        .listFolders()
                        .libraries
                        .associate { it.libraryId to it.folders }
                } else {
                    null
                },
            )
        }
        val snapshot by client.activityStatus.snapshot.collectAsState()
        ReloadAfterScans(state, snapshot)
        var changes by remember { mutableIntStateOf(0) }
        LaunchedEffect(changes) {
            if (changes == 0) return@LaunchedEffect
            delay(FOLDER_CHANGE_TIME)
            state.reload()
        }
        // It takes a moment until the server doesn't have them any more.
        val removed = remember { mutableStateListOf<DirectoryId>() }
        val writesNfo = remember { mutableStateMapOf<LibraryId, Boolean>() }
        val loaded = state.content?.let { content ->
            LoadedLibraries(content.libraries, content.folders?.mapValues { (_, folders) -> folders.filter { it.directoryId !in removed } })
        }
        val library = loaded?.libraries?.find { canManage && it.id.value == props.openId }
        state.CloseWhenMissing(props, isKnown = library != null, GONE)
        LaunchedEffect(library?.id, state.content) {
            if (library?.hasNfo == true) loadNfo(library.id, writesNfo)
        }
        val settings by client.settings.state.collectAsState(remember { client.settings.lastState() })
        return state.toModel(
            props = props,
            items = loaded?.libraries?.map { state.item(it, loaded, snapshot, canManage, props.numbers) },
            emptyTitle = "No libraries",
            emptyText = "There are no libraries that you can see.",
            add = null,
            open = library?.let {
                val form = produceForm(props, state, it) {
                    // It can be one that was removed before.
                    removed.clear()
                    changes += 1
                    if (loaded.folders?.get(it.id)?.isEmpty() == true) state.askToLookUp(it, settings)
                }
                val folders = loaded.folders?.get(it.id).orEmpty()
                val status = findStatus(it, folders, snapshot, props.numbers)
                state
                    .page(it, folders, status, writesNfo, form) { id ->
                        removed += id
                        changes += 1
                    }.withRenameAction(client, it.id, it.mediaKind)
            },
        )
    }

    private suspend fun loadNfo(
        id: LibraryId,
        writesNfo: MutableMap<LibraryId, Boolean>,
    ) {
        try {
            writesNfo[id] = client.library.getNfoOptions(id).writesFiles
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The switch isn't shown then.
        }
    }

    @Composable
    private fun ReloadAfterScans(
        state: ThingsState<LoadedLibraries>,
        snapshot: ActivitySnapshot?,
    ) {
        val scanned = snapshot
            ?.tasks
            .orEmpty()
            .filter { it.kind == ActivityKind.SCAN && it.state == ActivityState.RUNNING }
            .mapNotNullTo(mutableSetOf<LibraryId>()) { it.libraryId }
        val former = remember { mutableSetOf<LibraryId>() }
        LaunchedEffect(scanned) {
            if (!scanned.containsAll(former)) state.reload()
            former.clear()
            former += scanned
        }
    }

    @Composable
    private fun produceForm(
        props: ThingsProps,
        state: ThingsState<LoadedLibraries>,
        library: Library,
        onFinish: () -> Unit,
    ): SettingFormModel? {
        if (state.topic != FOLDER) return null
        return forms.thingForm(
            props = props,
            state = state,
            id = FOLDER,
            title = "Add folder",
            fields = FOLDER_FIELDS,
            values = mapOf(FOLDER to valueOf("")),
            help = "For ${library.name}",
            // The folders of the library are behind it.
            isWhole = false,
            mainText = "Use this folder",
        ) { changes ->
            state.saveForm(GONE, FOLDER) {
                addFolder(library.id, changes.single().value.orEmpty()).also { if (it == null) onFinish() }
            }
        }
    }

    /** With the first folder, as nobody finds the setting otherwise. */
    private fun ThingsState<LoadedLibraries>.askToLookUp(
        library: Library,
        settings: SettingsState,
    ) {
        val id = library.lookUpSetting ?: return
        // Both are missing for users who can't change it.
        if (settings.values[id]?.value != "false") return
        val field = settings.pages
            ?.sections
            .orEmpty()
            .flatMap { it.pages }
            .flatMap { it.groups }
            .firstNotNullOfOrNull { group -> group.fields.find { it.id == id } } ?: return
        ask("${field.title}?", field.help, "Turn on", isDangerous = false) {
            val answer = client.settings.save(listOf(SettingChange(id, "true")))
            if (answer is SettingsAnswer.Refused) {
                tell(
                    answer.rejection.problems
                        .firstOrNull()
                        ?.text ?: SAVE_FAILED,
                    isError = true,
                )
            }
        }
    }

    private suspend fun addFolder(
        id: LibraryId,
        path: String,
    ): SettingRejection? {
        val answer = client.library.addLibraryFolder(id, path)
        client.activityStore.invalidate(id)
        val reason = (answer as? CommandAcceptance.Rejected)?.reason ?: return null
        return refused(FOLDER, if (reason == RejectionReason.TargetNotFound) OTHER_LIBRARY else reason.message())
    }

    private fun ThingsState<LoadedLibraries>.item(
        library: Library,
        loaded: LoadedLibraries,
        snapshot: ActivitySnapshot?,
        canManage: Boolean,
        numbers: NumberStyle,
    ): ThingItem {
        val folders = loaded.folders?.get(library.id).orEmpty()
        val status = findStatus(library, folders, snapshot, numbers).takeIf { canManage }
        return ThingItem(
            id = library.id.value,
            title = library.name,
            text = status?.text,
            state = if (status?.isScanning == true) ThingState.BUSY else ThingState.NORMAL,
            icon = library.icon,
            actions = if (canManage) listOf(scan(library, status?.isScanning == true)) else emptyList(),
            canOpen = canManage,
            words = folders.map { it.path },
        )
    }

    private fun ThingsState<LoadedLibraries>.page(
        library: Library,
        folders: List<FolderView>,
        status: LibraryStatus,
        writesNfo: MutableMap<LibraryId, Boolean>,
        form: SettingFormModel?,
        onRemoved: (DirectoryId) -> Unit,
    ): ThingPage {
        val scan = scan(library, status.isScanning)
        val entries = folders.map { ThingRow.Entry(it.path, "folder", remove(library, it, onRemoved)) }
        val nfo = writesNfo[library.id]?.takeIf { library.hasNfo }?.let { writesFiles ->
            switchRow(
                id = NFO,
                title = "Write NFO files",
                help = "Saves metadata next to your media so other media apps can read it. Files from other apps are never changed.",
                isOn = writesFiles,
            ) {
                client.library.setNfoOptions(library.id, LibraryNfoOptions(it))
                writesNfo[library.id] = it
            }
        }
        return ThingPage(
            id = library.id.value,
            title = library.name,
            text = status.text,
            icon = library.icon,
            // Also on the web, as folders are added and removed at once.
            groups = listOf(
                ThingGroup("Folders", null, entries + topicRow(FOLDER, "Add folder", text = null)),
                ThingGroup(
                    title = null,
                    help = null,
                    rows = listOfNotNull(nfo, ThingRow.Run(scan, findProblem(SCAN)?.let(::failed))),
                ),
            ),
            form = form,
            question = question,
            actions = listOf(scan),
        )
    }

    private fun ThingsState<LoadedLibraries>.scan(
        library: Library,
        isScanning: Boolean,
    ) = ThingAction(SCAN, "Scan now", icon = "arrow-repeat", isBusy = isScanning || isBusy(SCAN)) {
        run(SCAN) {
            val answers = client.library.scanLibrary(library.id)
            val refusal = answers.filterIsInstance<CommandAcceptance.Rejected>().firstOrNull()
            when {
                answers.isEmpty() -> {
                    tell("Add a folder first.", isError = true)
                }

                refusal != null && answers.all { it is CommandAcceptance.Rejected } -> {
                    tell(refusal.reason.message(), isError = true)
                }

                refusal != null -> {
                    tell("Scan partially started. ${refusal.reason.message()}", isError = true)
                }

                else -> {
                    tell("Scan started")
                }
            }
        }
    }

    private fun ThingsState<LoadedLibraries>.remove(
        library: Library,
        folder: FolderView,
        onRemoved: (DirectoryId) -> Unit,
    ) = ThingAction("remove-${folder.directoryId.value}", "Remove", icon = "trash", isDangerous = true) {
        ask(
            "Remove ${folder.path}?",
            "Its titles disappear from the library. The files stay where they are.",
            "Remove",
        ) {
            val answer = client.library.removeDirectory(folder.directoryId)
            client.activityStore.invalidate(library.id)
            if (answer is CommandAcceptance.Rejected) tell(answer.reason.message(), isError = true) else onRemoved(folder.directoryId)
        }
    }
}

private class LibraryStatus(
    val text: String,
    val isScanning: Boolean,
)

/** Like "2,304 files" or "Scanning, 1,204 of 23,000 files". */
private fun findStatus(
    library: Library,
    folders: List<FolderView>,
    snapshot: ActivitySnapshot?,
    numbers: NumberStyle,
): LibraryStatus {
    val task = snapshot?.tasks.orEmpty().find {
        it.kind == ActivityKind.SCAN && it.libraryId == library.id && it.state == ActivityState.RUNNING
    }
    val scan = if (snapshot == null) folders.firstNotNullOfOrNull { it.activeScan } else null
    val (done, total) = when {
        task != null -> task.done to task.total
        scan != null -> scan.filesProcessed to scan.filesTotal.takeIf { scan.discoveryComplete }
        else -> return LibraryStatus(filesText(folders, numbers), isScanning = false)
    }
    val text = if (total == null || total == 0) {
        "Scanning"
    } else {
        "Scanning, ${numbers.format(done.toDouble())} of ${numbers.format(total.toDouble())} files"
    }
    return LibraryStatus(text, isScanning = true)
}

private fun filesText(
    folders: List<FolderView>,
    numbers: NumberStyle,
): String {
    val files = folders.sumOf { it.itemsCount }
    return when {
        folders.isEmpty() -> "No folders"
        files == 1 -> "1 file"
        else -> "${numbers.format(files.toDouble())} files"
    }
}

private val Library.hasNfo: Boolean get() = mediaKind == MediaKind.MOVIE || mediaKind == MediaKind.TV

private val Library.icon: String
    get() = when (mediaKind) {
        MediaKind.MOVIE -> "movie"
        MediaKind.TV -> "tv"
        MediaKind.MUSIC -> "music"
        MediaKind.AUDIOBOOK -> "audiobook"
        MediaKind.BOOK -> "book"
        else -> "collection"
    }
