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
package anystream.presentation.imports

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.client.util.PagingState
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.QualityProfileId
import anystream.models.api.ConnectProgramBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewCount
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramSelection
import anystream.models.api.QualityProfileInfo
import anystream.presentation.settings.pages.startToFinish
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val PROGRAM_POLL_INTERVAL = 1.seconds
private val SEARCH_DELAY = 300.milliseconds
private const val BUSY = "Another import or preview is running. Try again when it's done."

enum class ProgramImportStep(
    val label: String,
) {
    CONNECT("Connect"),
    FOLDERS("Folders"),
    QUALITY("Quality"),
    PREVIEW("Preview"),
    RESULT("Result"),
}

/**
 * Takes over what another program has, one step after the other.
 *
 * @param onStarted loads the state of the import, false when that has failed.
 */
@Stable
class ProgramImportSteps internal constructor(
    private val client: AnyStreamClient,
    private val scope: CoroutineScope,
    program: ImportProgram,
    address: String,
    private val onStarted: suspend () -> Boolean,
) {
    var step by mutableStateOf(ProgramImportStep.CONNECT)
        private set
    var program by mutableStateOf(program)
        private set
    var address by mutableStateOf(address)
        private set

    /** Forgotten here once the server has it. */
    var key by mutableStateOf("")
        private set
    var isBusy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var connection by mutableStateOf<ProgramConnectionInfo?>(null)
        private set

    /** Where the folders of the program are for this server, null for those that are left out. */
    var folders by mutableStateOf(emptyMap<String, String?>())
        private set

    /** What the profiles of the program become, null for a new one. */
    var profiles by mutableStateOf(emptyMap<Int, QualityProfileId?>())
        private set

    /** Those of the server. */
    var ownProfiles by mutableStateOf(emptyList<QualityProfileInfo>())
        private set
    var preview by mutableStateOf<ProgramPreview?>(null)
        private set
    var group by mutableStateOf<ProgramPreviewGroup?>(null)
        private set
    var query by mutableStateOf("")
        private set
    var titles by mutableStateOf(PagingState<ProgramPreviewItem>())
        private set

    /** Whether the state of the import is known. Until then, that of an earlier one can still be there. */
    var isFollowed by mutableStateOf(false)
        private set
    private var wholeGroups by mutableStateOf(emptyMap<ProgramPreviewGroup, Boolean>())

    /** Movies and shows that were chosen by hand. */
    private var singleTitles by mutableStateOf(emptyMap<String, SingleTitle>())

    /** Whether the [singleTitles] have the groups of the present preview. */
    private var areGroupsCurrent = true
    private var singleOthers by mutableStateOf(emptyMap<String, Boolean>())

    /** What the sites of the other program are, by their ids there. Only those that somebody has chosen. */
    private var sites by mutableStateOf(emptyMap<Int, String>())
    private val catalog = ImportSiteCatalog(client)

    /** Open while a site is looked for that the server doesn't know. */
    var siteSearch by mutableStateOf<ImportSiteSearch?>(null)
        private set

    /** The key of the one that was looked for last, where the focus goes on. */
    var lastSite by mutableStateOf<String?>(null)
        private set
    private var isSame: Boolean? = null
    private var pager = createPager()
    private var listing: Job? = null
    private var previewing: Job? = null

    /** Sites have neither folders nor quality. */
    val steps: List<ProgramImportStep>
        get() = if (program.hasTitles) {
            ProgramImportStep.entries
        } else {
            listOf(ProgramImportStep.CONNECT, ProgramImportStep.PREVIEW, ProgramImportStep.RESULT)
        }

    /** What its owner called it. */
    val name: String get() = connection?.name ?: program.label

    val canGoOn: Boolean
        get() = !isBusy && when (step) {
            ProgramImportStep.CONNECT -> connection != null || (address.isNotBlank() && key.isNotBlank())
            ProgramImportStep.FOLDERS -> folders.values.any { it != null } || folders.isEmpty()
            ProgramImportStep.QUALITY -> true
            ProgramImportStep.PREVIEW -> canChoose && (hasSelection || connection?.sourceId != null)
            ProgramImportStep.RESULT -> false
        }

    /** Only needed at first. Later, the server also has to know that nothing has changed, as it only switches over then. */
    private val hasSelection: Boolean get() = selectedTitles > 0 || preview?.others.orEmpty().any(::isSelected)

    val canGoBack: Boolean get() = !isBusy && step != ProgramImportStep.CONNECT && step != ProgramImportStep.RESULT

    /** Whether the preview is complete and its questions are answered. */
    val canChoose: Boolean get() = preview?.run { !isRunning && problem == null && !asksIfSame } == true

    val selectedTitles: Int
        get() {
            val counts = preview?.titleCounts.orEmpty()
            val whole = counts.sumOf { if (it.group.isSelectable) it.selectedCount else 0 }
            return whole + singleTitles.values.sumOf { title ->
                when {
                    title.isOn == isSelectedByGroup(title.group, title.isPreselected) -> 0
                    title.isOn -> 1
                    else -> -1
                }
            }
        }

    fun choose(program: ImportProgram) {
        if (isBusy || program == this.program) return
        disconnect()
        this.program = program
        error = null
    }

    fun enterAddress(address: String) {
        if (isBusy || address == this.address) return
        disconnect()
        this.address = address
    }

    fun enterKey(key: String) {
        this.key = key
    }

    /** @param serverPath null leaves the titles of the folder out. */
    fun chooseFolder(
        path: String,
        serverPath: String?,
    ) {
        folders = folders + (path to serverPath)
    }

    /** @param own null creates a new one. */
    fun chooseProfile(
        id: Int,
        own: QualityProfileId?,
    ) {
        profiles = profiles + (id to own)
    }

    fun goOn() {
        if (!canGoOn) return
        when (step) {
            ProgramImportStep.CONNECT -> if (connection == null) connect() else leaveConnect()
            ProgramImportStep.FOLDERS -> step = ProgramImportStep.QUALITY
            ProgramImportStep.QUALITY -> startPreview()
            ProgramImportStep.PREVIEW -> startImport()
            ProgramImportStep.RESULT -> Unit
        }
    }

    /** The key isn't needed again while the connection is there. */
    private fun leaveConnect() {
        if (program.hasTitles) step = ProgramImportStep.FOLDERS else startPreview()
    }

    fun goBack() {
        if (!canGoBack) return
        if (step == ProgramImportStep.PREVIEW) stopPreview()
        error = null
        step = steps[steps.indexOf(step) - 1]
    }

    /** Answers [ProgramPreview.asksIfSame]. */
    fun answerIfSame(isSame: Boolean) {
        this.isSame = isSame
        startPreview()
    }

    fun previewAgain() = startPreview()

    /** For one without [ProgramPreviewItem.siteChoices] to choose from. */
    fun searchSite(item: ProgramPreviewItem) {
        lastSite = item.key
        siteSearch = ImportSiteSearch(item, catalog, scope)
    }

    fun closeSiteSearch() {
        siteSearch = null
    }

    /**
     * The preview is made again, as only the server knows what that changes.
     *
     * @param id of the connection.
     */
    fun chooseSite(
        item: ProgramPreviewItem,
        id: String,
    ) {
        val siteId = item.siteId
        if (isBusy || siteId == null) return
        siteSearch = null
        lastSite = item.key
        val former = sites
        sites = sites + (siteId to id)
        request("Couldn't read ${program.label}. Try again.") {
            var hasStarted = false
            try {
                hasStarted = preparePreview()
            } finally {
                if (!hasStarted) sites = former
            }
        }
    }

    /** @param group null for all titles. */
    fun showGroup(group: ProgramPreviewGroup?) {
        this.group = group
        loadTitles()
    }

    fun search(query: String) {
        this.query = query
        loadTitles(waits = true)
    }

    fun loadMore() {
        if (titles.loading) return
        listing = scope.launch { load { pager.loadMore() } }
    }

    fun retryTitles() = loadTitles()

    /** Whether all of it is. */
    fun isGroupSelected(group: ProgramPreviewGroup?): Boolean {
        if (singleTitles.values.any { it.group == group && !it.isOn }) return false
        val counted = preview?.titleCounts?.find { it.group == group }
        return wholeGroups[group] ?: counted?.run { preselectedCount?.let { it == count } } ?: (group?.isPreselected == true)
    }

    private val ProgramPreviewCount.selectedCount: Int
        get() {
            preselectedCount?.takeIf { wholeGroups[group] == null }?.let { return it }
            return if (isSelectedByGroup(group, isPreselected = null)) count else 0
        }

    /** What the server takes when nobody has chosen the item itself. */
    private fun isSelectedByGroup(
        group: ProgramPreviewGroup?,
        isPreselected: Boolean?,
    ): Boolean = wholeGroups[group] ?: isPreselected ?: (group?.isPreselected == true)

    fun canSelect(item: ProgramPreviewItem): Boolean = item.isSelectable

    fun isSelected(item: ProgramPreviewItem): Boolean {
        val group = item.group
        if (group == null || !item.isSelectable) return false
        // A whole group is only chosen for the titles.
        if (item.isOther) return singleOthers[item.key] ?: item.isPreselected ?: group.isPreselected
        return singleTitles[item.key]?.isOn ?: isSelectedByGroup(group, item.isPreselected)
    }

    fun selectGroup(
        group: ProgramPreviewGroup,
        isSelected: Boolean,
    ) {
        wholeGroups = wholeGroups + (group to isSelected)
        singleTitles = singleTitles.filterValues { it.group != group }
    }

    fun select(
        item: ProgramPreviewItem,
        isSelected: Boolean,
    ) {
        val group = item.group ?: return
        if (item.isOther) {
            singleOthers = singleOthers + (item.key to isSelected)
        } else {
            singleTitles = singleTitles + (item.key to SingleTitle(group, isSelected, item.isPreselected))
        }
    }

    private val ProgramPreviewItem.isOther: Boolean get() = preview?.others.orEmpty().any { it.key == key }

    /** Also when the user leaves, as the server would keep the key for a while. */
    internal fun close() {
        listing?.cancel()
        if (step == ProgramImportStep.PREVIEW) stopPreview()
        if (step != ProgramImportStep.RESULT) disconnect()
    }

    private fun disconnect() {
        siteSearch = null
        val id = connection?.connectionId ?: return
        connection = null
        scope.startToFinish { ignoringFailures { client.programImports.disconnect(id) } }
    }

    private fun connect() =
        request("Couldn't connect to ${program.label}. Check the address and try again.") {
            val connected = client.programImports.connect(ConnectProgramBody(program, address.trim(), key.trim()))
            if (connected.profiles.isNotEmpty()) ownProfiles = client.acquisitions.getQualityProfiles()
            connection = connected
            key = ""
            isSame = null
            wholeGroups = emptyMap()
            singleTitles = emptyMap()
            areGroupsCurrent = true
            singleOthers = emptyMap()
            sites = emptyMap()
            folders = connected.folders.associate { folder ->
                // One without any of the files isn't more than a guess.
                folder.path to folder.suggestions
                    .firstOrNull { it.foundCount > 0 || it.checkedCount == 0 }
                    ?.serverPath
            }
            profiles = connected.profiles.associate { it.id to it.suggestedId }
            if (program.hasTitles) step = ProgramImportStep.FOLDERS else preparePreview()
        }

    private fun startPreview() = request("Couldn't read ${program.label}. Try again.") { preparePreview() }

    /** @return whether it has started, else there is an [error]. */
    private suspend fun preparePreview(): Boolean {
        val connected = connection ?: return false
        val body = PreviewProgramBody(
            connectionId = connected.connectionId,
            folders = folders.map { (path, serverPath) -> ImportFolder(path, serverPath) },
            profiles = profiles.mapNotNull { (id, own) -> own?.let { id to it } }.toMap(),
            isSame = isSame,
            sites = sites,
        )
        val hasStarted = try {
            client.programImports.startPreview(body)
        } catch (e: AnyStreamClientException) {
            if (e.response?.status != HttpStatusCode.NotFound) throw e
            connection = null
            step = ProgramImportStep.CONNECT
            error = "The connection has ended. Enter the key again."
            return false
        }
        if (!hasStarted) {
            error = BUSY
            return false
        }
        preview = null
        areGroupsCurrent = singleTitles.isEmpty()
        titles = PagingState()
        group = null
        query = ""
        step = ProgramImportStep.PREVIEW
        previewing?.cancel()
        previewing = scope.launch { watchPreview() }
        return true
    }

    private suspend fun watchPreview() {
        while (true) {
            // A short break of the connection doesn't end it.
            var isGone = false
            ignoringFailures {
                val current = client.programImports.getPreview()
                if (current == null) isGone = true else preview = current
            }
            if (isGone) return leavePreview()
            if (preview?.isRunning == false) break
            delay(PROGRAM_POLL_INTERVAL)
        }
        if (!canChoose) return
        loadTitles()
        // They stay as they were chosen, but another folder or profile can put them into other groups.
        if (singleTitles.isNotEmpty()) ignoringFailures { updateGroups() }
    }

    /** The server doesn't have it anymore, like after a restart. */
    private fun leavePreview() {
        preview = null
        step = steps[steps.indexOf(ProgramImportStep.PREVIEW) - 1]
        error = "The preview has ended. Try again."
    }

    private suspend fun updateGroups() {
        val chosen = singleTitles.keys
        val found = mutableMapOf<String, ProgramPreviewItem>()
        var cursor: String? = null
        do {
            val page = client.programImports.getPreviewTitles(cursor = cursor)
            page.items.filter { it.key in chosen }.forEach { found[it.key] = it }
            cursor = page.nextCursor
        } while (cursor != null && found.size < chosen.size)
        singleTitles = singleTitles
            .mapNotNull { (key, choice) ->
                if (key !in chosen) return@mapNotNull key to choice
                val item = found[key]
                item?.group?.takeIf { it.isSelectable }?.let { key to SingleTitle(it, choice.isOn, item.isPreselected) }
            }.toMap()
        areGroupsCurrent = true
    }

    private fun stopPreview() {
        previewing?.cancel()
        listing?.cancel()
        if (preview?.isRunning != false) scope.startToFinish { ignoringFailures { client.programImports.cancel() } }
        preview = null
    }

    private fun startImport() =
        request("Couldn't start the import. Try again.") {
            val id = preview?.id ?: return@request
            if (!client.programImports.startImport(ImportProgramBody(id, toSelection()))) {
                error = "This preview is out of date. Go back and create it again."
                return@request
            }
            step = ProgramImportStep.RESULT
            // Also when the page of the steps is closed meanwhile.
            scope.launch {
                while (!onStarted()) delay(PROGRAM_POLL_INTERVAL)
                isFollowed = true
            }
        }

    private fun toSelection(): ProgramSelection {
        // The server applies whole groups to everything, so the others have to be named where they differ.
        val others = preview?.others.orEmpty().filter { it.isSelectable && isSelected(it) != isSelectedByGroup(it.group, it.isPreselected) }
        val (on, off) = (
            others.map { it.key to isSelected(it) } +
                singleTitles
                    // In another group, a choice can differ from what the server takes there.
                    .filterValues { !areGroupsCurrent || it.isOn != isSelectedByGroup(it.group, it.isPreselected) }
                    .map { (key, choice) -> key to choice.isOn }
        ).partition { it.second }
        return ProgramSelection(
            selected = on.mapTo(mutableSetOf()) { it.first },
            deselected = off.mapTo(mutableSetOf()) { it.first },
            groups = wholeGroups.mapKeys { it.key.name },
        )
    }

    private fun createPager() =
        CursorPager<ProgramPreviewItem, String> { cursor ->
            client.programImports.getPreviewTitles(group, query.trim().ifEmpty { null }, cursor).run { CursorPage(items, nextCursor) }
        }

    private fun loadTitles(waits: Boolean = false) {
        listing?.cancel()
        listing = scope.launch {
            if (waits) delay(SEARCH_DELAY)
            pager = createPager()
            load { pager.refresh() }
        }
    }

    private suspend fun load(action: suspend () -> Unit) {
        titles = titles.copy(loading = true, failed = false)
        action()
        titles = pager.state.value
    }

    private fun request(
        failure: String,
        action: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.programExplanation(failure)
            } finally {
                isBusy = false
            }
        }
    }
}

private class SingleTitle(
    val group: ProgramPreviewGroup,
    val isOn: Boolean,
    /** Before that. */
    val isPreselected: Boolean?,
)

internal suspend fun ignoringFailures(action: suspend () -> Unit) {
    try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // Nothing depends on it.
    }
}
