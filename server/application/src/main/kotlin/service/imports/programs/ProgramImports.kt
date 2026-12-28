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
package anystream.service.imports.programs

import anystream.acquisition.AcquisitionException
import anystream.acquisition.KnownSecrets
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.migration.RadarrProfile
import anystream.acquisition.migration.convert
import anystream.acquisition.migration.toImported
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.acquisition.wanted.toProfile
import anystream.db.DownloadClientDao
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.QualityProfileDao
import anystream.di.ServerScope
import anystream.models.DownloadProtocol
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ConnectProgramBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramImportCount
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewCount
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewPage
import anystream.models.api.ProgramProblem
import anystream.models.api.ProgramProblemsResponse
import anystream.models.api.ProgramProfile
import anystream.models.api.ProgramSelection
import anystream.models.api.ProgramSource
import anystream.models.api.ProgramSourcesResponse
import anystream.service.imports.ImportException
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** How many titles are stored in one transaction. */
internal const val STORED_AT_ONCE = 100

private const val PAGE_SIZE = 100

/** How long what was read from another program is good enough to be imported, or to do without the program. */
internal val RECENT = 24.hours

/**
 * Takes over the movies, profiles and sites of Radarr and Prowlarr. Their keys are only in memory, and nothing is ever changed there.
 * No file is touched and no download started.
 */
@SingleIn(ServerScope::class)
@Inject
class ProgramImports(
    http: HttpClient,
    private val scope: CoroutineScope,
    private val sources: ImportSourceDao,
    private val planner: ProgramImportPlanner,
    private val store: ProgramImportStore,
    private val libraryDao: LibraryDao,
    private val profiles: QualityProfileDao,
    private val clientDao: DownloadClientDao,
    private val clients: DownloadClients,
    private val providers: StoredReleaseProviders,
    private val changes: WantedChanges,
    private val knownSecrets: KnownSecrets,
    private val fileSystem: FileSystem,
    private val clock: Clock,
) {
    private class PreviewRun(
        val id: String,
        program: ImportProgram,
        val startedAt: Instant,
    ) {
        val status = MutableStateFlow(ProgramPreview(id, program, isRunning = true))
        var job: Job? = null

        @Volatile
        var plan: ImportPlan? = null
    }

    private class ImportRun(
        program: ImportProgram,
    ) {
        val status = MutableStateFlow(RunStatus(program))
        var job: Job? = null

        /** What is being stored gets finished. */
        @Volatile
        var isCancelled = false
    }

    private data class RunStatus(
        val program: ImportProgram,
        val isRunning: Boolean = true,
        val isCancelled: Boolean = false,
        val step: String? = null,
        val done: Int = 0,
        val total: Int? = null,
        val counts: Map<ImportRecordKind, Int> = emptyMap(),
        val skippedCount: Int = 0,
        val problem: String? = null,
    ) {
        fun add(stored: StoredImport) =
            copy(
                counts = (counts.keys + stored.counts.keys).associateWith { (counts[it] ?: 0) + (stored.counts[it] ?: 0) },
                skippedCount = skippedCount + stored.skippedCount,
            )

        fun toModel() =
            ProgramImportRun(
                program = program,
                isRunning = isRunning,
                isCancelled = isCancelled,
                step = step,
                done = done,
                total = total,
                counts = counts.map { (kind, count) -> ProgramImportCount(kind, count) },
                skippedCount = skippedCount,
                problem = problem,
            )
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val http = http.forPrograms()
    private val connections = ImportConnections()
    private val lock = Any()

    @Volatile
    private var preview: PreviewRun? = null

    @Volatile
    private var run: ImportRun? = null

    /** Whether movies change hands, or a program is being forgotten. */
    private var isChanging = false

    val isImporting: Boolean get() = run?.job?.isCompleted == false

    /** The present one, unless it's too old. */
    private val recentPreview: PreviewRun?
        get() = preview?.takeIf { it.job?.isCompleted != true || clock.now() - it.startedAt < RECENT }

    /**
     * No import starts until the [block] is done.
     *
     * @throws ImportException while something else is changed.
     */
    internal suspend fun <T> withoutImport(block: suspend () -> T): T {
        synchronized(lock) {
            if (isImporting) throw ImportException("Wait until the import is done, or cancel it.")
            if (isChanging) throw ImportException("Something else is still being changed. Try again in a moment.")
            isChanging = true
        }
        try {
            return block()
        } finally {
            synchronized(lock) { isChanging = false }
        }
    }

    suspend fun findSources(): ProgramSourcesResponse {
        // Before the programs, so that these are never older than an import that is shown as done.
        val present = run?.status?.value?.toModel()
        return ProgramSourcesResponse(
            sources = sources.findAll().map { source ->
                val records = sources.findRecords(source.id)
                val taken = records.filter { it.localId != null }.groupingBy { it.kind }.eachCount()
                ProgramSource(
                    id = source.id,
                    program = source.program,
                    name = source.name,
                    address = source.address,
                    version = source.version,
                    folders = source.folders,
                    importedAt = source.importedAt,
                    wasInterrupted = source.wasInterrupted && !isImporting,
                    handedOverAt = source.handedOverAt,
                    titleCount = taken[ImportRecordKind.MOVIE] ?: 0,
                    managedCount = sources.findManaged(source.id).size,
                    profileCount = taken[ImportRecordKind.PROFILE] ?: 0,
                    siteCount = taken[ImportRecordKind.SITE] ?: 0,
                    problemCount = records.count { it.problem != null },
                )
            },
            run = present,
        )
    }

    /** @throws ImportException */
    internal suspend fun connect(
        body: ConnectProgramBody,
        userId: UserId,
    ): ProgramConnectionInfo {
        val address = parseProgramAddress(body.address, body.program)
        val key = parseKey(body.key).also(knownSecrets::hide)
        val connection = ProgramConnection(http, body.program, address, key)
        val source = planner.findSource(body.program, address)
        val info = when (body.program) {
            ImportProgram.RADARR -> {
                describe(RadarrProgram(connection), source, address)
            }

            ImportProgram.PROWLARR -> {
                val status = ProwlarrProgram(connection).findStatus()
                ProgramConnectionInfo(
                    "",
                    body.program,
                    status.instanceName?.ifEmpty { null } ?: body.program.label,
                    status.version,
                    source?.id,
                )
            }
        }
        val id = connections.add(ImportConnection(userId, body.program, address, connection))
        scope.launch {
            delay(CONNECTION_TIMEOUT)
            connections.forget(id)
        }
        return info.withId(id)
    }

    fun disconnect(
        id: String,
        userId: UserId,
    ) = connections.remove(id, userId)

    private suspend fun describe(
        radarr: RadarrProgram,
        source: ImportSourceRow?,
        address: String,
    ): ProgramConnectionInfo {
        val status = radarr.findStatus()
        val movies = radarr.findMovies()
        if (source != null && source.address != address && planner.looksDifferent(source, movies)) throw ImportException(ONLY_ONE_RADARR)
        val used = movies.filter { it.monitored || it.hasFile }
        val libraries = TitleLibraries.load(libraryDao, fileSystem)
        val remoteClients = radarr.findClients().filter { it.enable }
        val seeding = findSeeding(remoteClients)
        return ProgramConnectionInfo(
            connectionId = "",
            program = ImportProgram.RADARR,
            name = status.instanceName?.ifEmpty { null } ?: ImportProgram.RADARR.label,
            version = status.version,
            sourceId = source?.id,
            folders = FolderSuggestions(libraries, fileSystem, store::findVideos).find(radarr.findFolders().map { it.path }, used),
            profiles = describe(radarr.findProfiles(), used, source, radarr.findWaitMinutes()),
            runningDownloads = radarr.countDownloads(),
            seedingCount = seeding.size,
            seedingBytes = seeding.sum(),
            warnings = findWarnings(remoteClients),
        )
    }

    private suspend fun describe(
        remote: List<RadarrProfile>,
        movies: List<RadarrMovie>,
        source: ImportSourceRow?,
        waitMinutes: Int,
    ): List<ProgramProfile> {
        val counts = movies.groupingBy { it.qualityProfileId }.eachCount()
        val present = profiles.findAll()
        val known = source
            ?.let { sources.findRecords(it.id) }
            .orEmpty()
            .filter { it.kind == ImportRecordKind.PROFILE }
            .associate { it.remoteKey to it.localId }
        return remote.filter { it.id in counts }.map { profile ->
            val converted = profile.convert(waitMinutes)
            val suggested = present.find { it.id.value == known["${profile.id}"] }
                ?: present.find { it.toProfile().toImported() == converted.profile }
            ProgramProfile(
                id = profile.id,
                name = profile.name,
                titleCount = counts.getValue(profile.id),
                qualities = converted.qualities,
                notImported = converted.notImported,
                suggestedId = suggested?.id,
            )
        }
    }

    /** The sizes of what Radarr has downloaded and our torrent client still shares. */
    private suspend fun findSeeding(remote: List<RadarrClient>): List<Long> {
        val categories = remote
            .filter { it.protocol.equals("torrent", ignoreCase = true) }
            .flatMapTo(mutableSetOf()) { it.categories }
        if (categories.isEmpty()) return emptyList()
        return try {
            val client = clients.findEnabled(DownloadProtocol.TORRENT) ?: return emptyList()
            client
                .ask { list(onlyOwn = false) }
                .filter { it.category in categories && !it.isOwn && it.state.isComplete }
                .map { it.sizeBytes }
        } catch (e: DownloadClientException) {
            logger.info("Couldn't count what is still shared: {}", e.problem)
            emptyList()
        }
    }

    private suspend fun findWarnings(remote: List<RadarrClient>): List<String> {
        val own = clientDao.findAll().map { it.category.lowercase() }
        return remote.mapNotNull { client ->
            val categories = client.categories
            when {
                categories.isEmpty() -> {
                    "Radarr has no category for its downloads in ${client.name}. Set one, so that it doesn't import those of AnyStream."
                }

                categories.any { it.lowercase() in own } -> {
                    "Radarr uses the category of AnyStream in ${client.name}. Set another one, so that they don't import the same downloads."
                }

                else -> {
                    null
                }
            }
        }
    }

    /**
     * Reads everything in the background, and compares it.
     *
     * @throws ImportException when a chosen profile is gone.
     */
    internal suspend fun startPreview(
        body: PreviewProgramBody,
        userId: UserId,
    ): PreviewStart {
        val connection = connections.find(body.connectionId, userId) ?: return PreviewStart.NOT_CONNECTED
        val presentIds = profiles.findAll().mapTo(mutableSetOf()) { it.id }
        if (body.profiles.values.any { it !in presentIds }) throw ImportException("One of the profiles was deleted. Choose another one.")
        val choices = ImportChoices(body.folders, body.profiles, body.isSame)
        synchronized(lock) {
            if (isImporting || preview?.job?.isCompleted == false) return PreviewStart.BUSY
            val new = PreviewRun(ObjectId.next(), connection.program, clock.now())
            val job = scope.launch(Dispatchers.IO) { readAll(new, connection, choices) }
            new.job = job
            preview = new
            job.invokeOnCompletion { cause ->
                if (cause is CancellationException && preview === new) preview = null
                val problem = SOMETHING_WRONG.takeIf { cause != null && cause !is CancellationException }
                new.status.update { it.with(isRunning = false, step = null, problem = it.problem ?: problem) }
            }
        }
        return PreviewStart.STARTED
    }

    private suspend fun readAll(
        run: PreviewRun,
        connection: ImportConnection,
        choices: ImportChoices,
    ) {
        val onProgress: ProgramProgress = { step, done, total -> run.status.update { it.with(step = step, done = done, total = total) } }
        val problem = explainFailure {
            val plan = when (connection.program) {
                ImportProgram.RADARR -> {
                    planner.plan(connection.address, RadarrProgram(connection.connection).readAll(onProgress), choices, onProgress)
                }

                ImportProgram.PROWLARR -> {
                    planner.plan(connection.address, ProwlarrProgram(connection.connection).readAll(onProgress))
                }
            }
            run.plan = plan
            run.status.update { it.with(plan) }
        }
        run.status.update { it.with(problem = problem) }
    }

    fun findPreview(): ProgramPreview? = recentPreview?.status?.value

    /** The titles of the present preview, by their names. Null when there is none. */
    fun findPreviewTitles(
        group: ProgramPreviewGroup?,
        query: String?,
        cursor: String?,
    ): ProgramPreviewPage? {
        val titles = recentPreview?.plan?.titles ?: return null
        val start = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val found = titles
            .asSequence()
            .map { it.item }
            .filter { group == null || it.group == group }
            .filter { query.isNullOrBlank() || it.title.contains(query.trim(), ignoreCase = true) }
            .drop(start)
            .take(PAGE_SIZE + 1)
            .toList()
        return ProgramPreviewPage(found.take(PAGE_SIZE), if (found.size > PAGE_SIZE) "${start + PAGE_SIZE}" else null)
    }

    /**
     * Stores what is selected in the present preview, in the background. It can only be used once.
     *
     * @return false when it's another preview or too old, or while something is running.
     */
    fun startImport(
        body: ImportProgramBody,
        userId: UserId,
    ): Boolean {
        synchronized(lock) {
            val present = recentPreview?.takeIf { it.id == body.previewId } ?: return false
            val plan = present.plan?.takeIf { !it.asksIfSame } ?: return false
            if (isImporting || isChanging || present.job?.isCompleted == false) return false
            val new = ImportRun(plan.program)
            val job = scope.launch(Dispatchers.IO) { importAll(new, plan, present.startedAt, body.selection, userId) }
            new.job = job
            run = new
            preview = null
            job.invokeOnCompletion { cause ->
                val problem = SOMETHING_WRONG.takeIf { cause != null && cause !is CancellationException }
                new.status.update {
                    it.copy(isRunning = false, isCancelled = new.isCancelled, step = null, problem = it.problem ?: problem)
                }
            }
        }
        return true
    }

    /** The preview ends at once, an import after what it's storing. */
    fun cancel() {
        preview?.job?.cancel()
        run?.isCancelled = true
    }

    private suspend fun importAll(
        run: ImportRun,
        plan: ImportPlan,
        readAt: Instant,
        selection: ProgramSelection,
        userId: UserId,
    ) {
        val problem = explainFailure {
            Import(run, plan, readAt, selection, userId).run()
        }
        run.status.update { it.copy(problem = problem) }
    }

    private inner class Import(
        private val run: ImportRun,
        private val plan: ImportPlan,
        private val readAt: Instant,
        private val selection: ProgramSelection,
        private val userId: UserId,
    ) {
        private val selected = plan.titles.filterTo(mutableSetOf()) { selection.isSelected(it.item, usesGroups = true) }

        suspend fun run() {
            show("Importing the settings")
            val needed = selected.filter { it.version == null }.mapNotNullTo(mutableSetOf()) { it.target?.profileId }
            val changed = selected.filter { it.version != null }.mapNotNull { it.target?.profileId }
            val (sourceId, basics) = store.saveBasics(plan, selection, needed + changed, readAt, clock.now())
            add(basics)
            refreshFiles()
            plan.sites.filter { selection.isSelected(it.item) }.forEach { site -> site.row?.let { providers.forget(it.id) } }

            val (missing, present) = plan.titles.partition { it.metadataId == null && it in selected }
            val stored = mutableMapOf<Int, MetadataId>()
            present.chunked(STORED_AT_ONCE).forEachIndexed { index, group ->
                if (run.isCancelled) return
                show("Importing the movies", index * STORED_AT_ONCE, plan.titles.size)
                stored += save(sourceId, group)
            }
            missing.forEachIndexed { index, movie ->
                if (run.isCancelled) return
                show("Adding ${movie.item.title}", present.size + index, plan.titles.size)
                stored += add(sourceId, movie)
            }
            if (!saveBlocked(sourceId, stored)) return
            store.finish(sourceId, readAt)
        }

        /**
         * Whether a file is good enough depends on the profile, also of movies that weren't changed themselves. The others follow once they
         * are stored, as a new file would be judged by nothing but its name before.
         */
        private suspend fun refreshFiles() {
            val changed = plan.profiles.filter { it.present != null && it.profile != null }.mapNotNull { it.localId }
            val ids = store.findTitles(changed) - selected.mapNotNullTo(mutableSetOf()) { it.metadataId }
            if (ids.isNotEmpty()) changes.refresh(ids)
        }

        private suspend fun save(
            sourceId: ImportSourceId,
            titles: List<PlannedTitle>,
            added: Map<Int, MetadataId> = emptyMap(),
        ): Map<Int, MetadataId> {
            val stored = store.saveTitles(sourceId, titles, selection, clock.now(), userId, added)
            add(stored.import)
            if (stored.titles.isNotEmpty()) changes.refresh(stored.titles.values)
            return stored.titles
        }

        private suspend fun add(
            sourceId: ImportSourceId,
            movie: PlannedTitle,
        ): Map<Int, MetadataId> =
            try {
                changes.add(RemoteId.parseOrThrow("wire:movie:${movie.tmdbId}"), userId) { id ->
                    save(sourceId, listOf(movie), mapOf(movie.tmdbId to id))
                }
            } catch (e: AcquisitionException) {
                val problem = when (e.problem) {
                    AcquisitionProblem.TITLE_NOT_FOUND -> "Nothing was found for its TMDB id ${movie.tmdbId}."
                    else -> "Its details couldn't be loaded. Import it again later."
                }
                store.saveProblem(sourceId, movie, problem, clock.now())
                run.status.update { it.copy(skippedCount = it.skippedCount + 1) }
                emptyMap()
            }

        /** Also for movies that were taken over before. */
        private suspend fun saveBlocked(
            sourceId: ImportSourceId,
            stored: Map<Int, MetadataId>,
        ): Boolean {
            val blocked = plan.blocked?.takeIf { selection.isSelected(it.item) } ?: return true
            val blockedFor = plan.titles
                .filter {
                    it.tmdbId in blocked.releases && it.target != null && ((it.isTaken && it.version != null) || it.tmdbId in stored)
                }.mapNotNull { movie ->
                    val id = stored[movie.tmdbId] ?: movie.metadataId ?: return@mapNotNull null
                    movie.tmdbId to (id to checkNotNull(movie.target))
                }
            blockedFor.chunked(STORED_AT_ONCE).forEachIndexed { index, group ->
                if (run.isCancelled) return false
                show("Importing the blocked releases", index * STORED_AT_ONCE, blockedFor.size)
                val titles = group.toMap()
                add(store.saveBlocked(sourceId, blocked.releases.filterKeys { it in titles }, titles, clock.now(), userId))
            }
            return true
        }

        private fun add(stored: StoredImport) = run.status.update { it.add(stored) }

        private fun show(
            step: String,
            done: Int = 0,
            total: Int? = null,
        ) = run.status.update { it.copy(step = step, done = done, total = total) }
    }

    /** Null when there is no such program. */
    suspend fun findProblems(id: ImportSourceId): ProgramProblemsResponse? {
        sources.find(id) ?: return null
        val problems = sources.findRecords(id).mapNotNull { row ->
            val problem = row.problem ?: return@mapNotNull null
            val title = when (row.kind) {
                ImportRecordKind.MOVIE -> row.read<MovieRecord>()?.title
                ImportRecordKind.FILE -> row.read<FileRecord>()?.title
                ImportRecordKind.PROFILE -> row.read<ProfileRecord>()?.name
                ImportRecordKind.SITE -> row.read<SiteRecord>()?.name
                ImportRecordKind.BLOCKED_RELEASE -> row.read<BlockedRecord>()?.title
            }
            ProgramProblem(row.kind, title ?: row.remoteKey, problem)
        }
        return ProgramProblemsResponse(problems.sortedWith(compareBy({ it.kind }, { it.title.lowercase() })))
    }

    /**
     * Forgets the program. What was taken over stays.
     *
     * @return false when there is no such program.
     */
    internal suspend fun delete(id: ImportSourceId): Boolean {
        if (sources.find(id) == null) return false
        withoutImport {
            if (!sources.delete(id)) throw ImportException("It still takes care of movies. Let AnyStream take care of them first.")
        }
        // It was compared with what is forgotten now.
        preview?.job?.cancel()
        preview = null
        return true
    }

    /** @return why it ended too early. */
    private suspend fun explainFailure(block: suspend () -> Unit): String? =
        try {
            block()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImportException) {
            logger.warn("The import ended early: {}", e.message)
            e.message
        } catch (e: Exception) {
            logger.error("The import failed", e)
            SOMETHING_WRONG
        }
}

private const val SOMETHING_WRONG = "Something went wrong. Check the server log for details."

internal enum class PreviewStart { STARTED, BUSY, NOT_CONNECTED }

internal val ImportSourceRow.wasInterrupted: Boolean
    get() = startedAt.let { started -> started != null && importedAt.let { it == null || it < started } }

private val RadarrClient.categories: List<String>
    get() = listOfNotNull(fields.text(FIELD_CATEGORY), fields.text(FIELD_IMPORTED_CATEGORY))

private fun ProgramConnectionInfo.withId(id: String) =
    ProgramConnectionInfo(
        connectionId = id,
        program = program,
        name = name,
        version = version,
        sourceId = sourceId,
        folders = folders,
        profiles = profiles,
        runningDownloads = runningDownloads,
        seedingCount = seedingCount,
        seedingBytes = seedingBytes,
        warnings = warnings,
    )

private fun ProgramPreview.with(
    isRunning: Boolean = this.isRunning,
    step: String? = this.step,
    done: Int = this.done,
    total: Int? = this.total,
    problem: String? = this.problem,
) = ProgramPreview(id, program, isRunning, step, done, total, problem, asksIfSame, titleCounts, ignoredCount, others, warnings)

private fun ProgramPreview.with(plan: ImportPlan) =
    ProgramPreview(
        id = id,
        program = program,
        isRunning = isRunning,
        step = step,
        done = done,
        total = total,
        asksIfSame = plan.asksIfSame,
        titleCounts = plan.titles
            .groupingBy { it.item.group }
            .eachCount()
            .map { (group, count) -> ProgramPreviewCount(group, count) }
            .sortedBy { it.group },
        ignoredCount = plan.ignoredCount,
        others = plan.others,
        warnings = plan.warnings,
    )
