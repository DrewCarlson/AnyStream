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
import anystream.acquisition.migration.ArrProfile
import anystream.acquisition.migration.ArrValues
import anystream.acquisition.migration.SonarrShow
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
import anystream.models.ImportRecordRow
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ConnectProgramBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramFolder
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

/** How many shows are brought up to date together, after each was stored in a transaction of its own. */
private const val SHOWS_AT_ONCE = 20

/** A few files of these say enough about a folder. */
private const val CHECKED_SHOWS = 10
private const val FILES_PER_SHOW = 5

private const val PAGE_SIZE = 100

/** How long what was read from another program is good enough to be imported, or to do without the program. */
internal val RECENT = 24.hours

/**
 * Takes over the movies, shows, profiles and sites of Radarr, Sonarr and Prowlarr. Their keys are only in memory, and nothing is ever
 * changed there. No file is touched and no download started.
 */
@SingleIn(ServerScope::class)
@Inject
class ProgramImports(
    http: HttpClient,
    private val scope: CoroutineScope,
    private val sources: ImportSourceDao,
    private val planner: ProgramImportPlanner,
    private val store: ProgramImportStore,
    private val showStore: ShowImportStore,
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

    /** Whether titles change hands, or a program is being forgotten. */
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
                    titleCount = (taken[ImportRecordKind.MOVIE] ?: 0) + (taken[ImportRecordKind.SHOW] ?: 0),
                    episodeCount = records.countEpisodes(),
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

            ImportProgram.SONARR -> {
                describe(SonarrProgram(connection), source, address)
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
        requireSame(source, address, movies.findMovieIds(), ONLY_ONE_RADARR)
        val used = movies.filter { it.monitored || it.hasFile }
        val files = used.mapNotNull { movie -> movie.movieFile?.let { movie.id to KnownVideo(it.path, it.size) } }.toMap()
        val folders = FolderSuggestions(TitleLibraries.load(libraryDao, fileSystem, MediaKind.MOVIE), fileSystem, store::findVideos).find(
            folders = radarr.arr.findFolders().map { it.path },
            titles = used.map { RemoteTitle(it.id, it.path) },
        ) { inFolder -> inFolder.mapNotNull { files[it.id] } }
        return describe(radarr.arr, ImportProgram.RADARR, status, source, folders, used.map { it.qualityProfileId }, ArrValues.RADARR)
    }

    private suspend fun describe(
        sonarr: SonarrProgram,
        source: ImportSourceRow?,
        address: String,
    ): ProgramConnectionInfo {
        val status = sonarr.findStatus()
        val shows = sonarr.reader.findShows()
        requireSame(source, address, shows.findShowIds(), ONLY_ONE_SONARR)
        val used = shows.findUsed().toList()
        val folders = FolderSuggestions(TitleLibraries.load(libraryDao, fileSystem, MediaKind.TV), fileSystem, store::findVideos).find(
            folders = sonarr.arr.findFolders().map { it.path },
            titles = used.map { RemoteTitle(it.id, it.path, it.statistics?.episodeCount ?: 0) },
        ) { inFolder -> findSomeFiles(sonarr, inFolder, used) }
        return describe(sonarr.arr, ImportProgram.SONARR, status, source, folders, used.map { it.qualityProfileId }, ArrValues.SONARR)
    }

    /** Asks for each show, so only a few of them. */
    private suspend fun findSomeFiles(
        sonarr: SonarrProgram,
        inFolder: List<RemoteTitle>,
        shows: List<SonarrShow>,
    ): List<KnownVideo> {
        val withFiles = shows.findWithFiles().mapTo(mutableSetOf()) { it.id }
        return inFolder.filter { it.id in withFiles }.spread(CHECKED_SHOWS).flatMap { show ->
            sonarr.reader
                .findFiles(show.id)
                .spread(FILES_PER_SHOW)
                .map { KnownVideo(it.path, it.size) }
        }
    }

    private suspend fun requireSame(
        source: ImportSourceRow?,
        address: String,
        ids: Map<Int, Int>,
        problem: String,
    ) {
        if (source != null && source.address != address && planner.looksDifferent(source, ids)) throw ImportException(problem)
    }

    /** @param usedProfiles the one of each title. */
    private suspend fun describe(
        arr: ArrProgram,
        program: ImportProgram,
        status: ProgramStatus,
        source: ImportSourceRow?,
        folders: List<ProgramFolder>,
        usedProfiles: List<Int>,
        values: ArrValues,
    ): ProgramConnectionInfo {
        val remoteClients = arr.findClients().filter { it.enable }
        val seeding = findSeeding(remoteClients)
        return ProgramConnectionInfo(
            connectionId = "",
            program = program,
            name = status.instanceName?.ifEmpty { null } ?: program.label,
            version = status.version,
            sourceId = source?.id,
            folders = folders,
            profiles = describe(arr.findProfiles(), usedProfiles, source, arr.findWaitMinutes(), values),
            runningDownloads = arr.countDownloads(),
            seedingCount = seeding.size,
            seedingBytes = seeding.sum(),
            warnings = findWarnings(program, remoteClients),
        )
    }

    private suspend fun describe(
        remote: List<ArrProfile>,
        used: List<Int>,
        source: ImportSourceRow?,
        waitMinutes: Int,
        values: ArrValues,
    ): List<ProgramProfile> {
        val counts = used.groupingBy { it }.eachCount()
        val present = profiles.findAll()
        val known = source
            ?.let { sources.findRecords(it.id) }
            .orEmpty()
            .filter { it.kind == ImportRecordKind.PROFILE }
            .associate { it.remoteKey to it.localId }
        return remote.filter { it.id in counts }.map { profile ->
            val converted = profile.convert(waitMinutes, values)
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

    /** The sizes of what the program has downloaded and our torrent client still shares. */
    private suspend fun findSeeding(remote: List<ArrClient>): List<Long> {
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

    private suspend fun findWarnings(
        program: ImportProgram,
        remote: List<ArrClient>,
    ): List<String> {
        val name = program.label
        val own = clientDao.findAll().map { it.category.lowercase() }
        return remote.mapNotNull { client ->
            val categories = client.categories
            when {
                categories.isEmpty() -> {
                    "$name has no category for its downloads in ${client.name}. Set one, so that it doesn't import those of AnyStream."
                }

                categories.any { it.lowercase() in own } -> {
                    "$name uses the category of AnyStream in ${client.name}. Set another one, so that they don't import the same downloads."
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
     * @throws ImportException when a chosen profile is gone, or a chosen site can't be added.
     */
    internal suspend fun startPreview(
        body: PreviewProgramBody,
        userId: UserId,
    ): PreviewStart {
        val connection = connections.find(body.connectionId, userId) ?: return PreviewStart.NOT_CONNECTED
        val presentIds = profiles.findAll().mapTo(mutableSetOf()) { it.id }
        if (body.profiles.values.any { it !in presentIds }) throw ImportException("One of the profiles was deleted. Choose another one.")
        if (!body.sites.values.all(providers::canAdd)) throw ImportException("One of the sites can't be added. Choose another one.")
        val choices = ImportChoices(body.folders, body.profiles, body.isSame, body.sites)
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
                    planner.plan(connection.address, ProwlarrProgram(connection.connection).readAll(onProgress), choices)
                }

                ImportProgram.SONARR -> {
                    val known = planner.findKnownShows(connection.address)
                    val data = SonarrProgram(connection.connection).readAll({ it in known }, onProgress)
                    planner.plan(connection.address, data, choices, onProgress)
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
        val titles = recentPreview?.plan?.titleItems ?: return null
        val start = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val found = titles
            .asSequence()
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
            val needed = selected.mapNotNullTo(mutableSetOf()) { it.target?.profileId }
            val (sourceId, basics) = store.saveBasics(plan, selection, needed, readAt, clock.now())
            add(basics)
            refreshFiles()
            plan.sites.filter { selection.isSelected(it.item) }.forEach { site -> site.row?.let { providers.forget(it.id) } }

            val (missing, present) = plan.movies.partition { it.metadataId == null && it in selected }
            val stored = mutableMapOf<Int, MetadataId>()
            present.chunked(STORED_AT_ONCE).forEachIndexed { index, group ->
                if (run.isCancelled) return
                show("Importing the movies", index * STORED_AT_ONCE, plan.movies.size)
                stored += save(sourceId, group)
            }
            missing.forEachIndexed { index, movie ->
                if (run.isCancelled) return
                show("Adding ${movie.item.title}", present.size + index, plan.movies.size)
                stored += add(sourceId, movie)
            }
            if (!saveShows(sourceId, stored) || !saveBlocked(sourceId, stored)) return
            store.finish(sourceId, readAt)
        }

        /**
         * @param stored gets the shows that were stored, by their TheTVDB ids.
         * @return false when it was cancelled.
         */
        private suspend fun saveShows(
            sourceId: ImportSourceId,
            stored: MutableMap<Int, MetadataId>,
        ): Boolean {
            val (missing, present) = plan.shows.partition { it.metadataId == null && it in selected }
            present.chunked(SHOWS_AT_ONCE).forEachIndexed { index, group ->
                if (run.isCancelled) return false
                show("Importing the shows", index * SHOWS_AT_ONCE, plan.shows.size)
                val changed = group.mapNotNull { save(sourceId, it) }
                if (changed.isNotEmpty()) changes.refreshShows(changed.map { it.second })
                stored += changed
            }
            missing.forEachIndexed { index, new ->
                if (run.isCancelled) return false
                show("Adding ${new.item.title}", present.size + index, plan.shows.size)
                addShow(sourceId, new)?.let { stored[new.remoteId] = it }
            }
            return true
        }

        /** What isn't selected is only remembered, and nothing is written when it's known already. */
        private suspend fun save(
            sourceId: ImportSourceId,
            show: PlannedShow,
        ): Pair<Int, MetadataId>? {
            if (show !in selected) {
                if (show.isAlwaysRemembered) showStore.saveRecords(sourceId, show, clock.now())
                return null
            }
            val (counts, isStored) = showStore.save(sourceId, show, clock.now(), userId)
            add(counts)
            return if (isStored) show.metadataId?.let { show.remoteId to it } else null
        }

        private suspend fun addShow(
            sourceId: ImportSourceId,
            show: PlannedShow,
        ): MetadataId? =
            try {
                changes.add(RemoteId.parseOrThrow("wire:tv:${show.tmdbId}"), userId) { id ->
                    // Only now its episodes are known.
                    val planned = checkNotNull(plan.showPlanner).planAdded(show, id)
                    if (planned.target == null) {
                        skip(sourceId, show, planned.item.problem ?: CHANGED_HERE)
                        null
                    } else {
                        val (counts, isStored) = showStore.save(sourceId, planned, clock.now(), userId)
                        add(counts)
                        if (isStored) changes.refreshShows(listOf(id))
                        id.takeIf { isStored }
                    }
                }
            } catch (e: AcquisitionException) {
                skip(sourceId, show, e.describe("TMDB id ${show.tmdbId}"))
                null
            }

        private suspend fun skip(
            sourceId: ImportSourceId,
            show: PlannedShow,
            problem: String,
        ) {
            showStore.saveProblem(sourceId, show, problem, clock.now())
            run.status.update { it.copy(skippedCount = it.skippedCount + 1) }
        }

        private fun AcquisitionException.describe(id: String): String =
            when (problem) {
                AcquisitionProblem.TITLE_NOT_FOUND -> "Nothing was found for its $id."
                else -> "Its details couldn't be loaded. Import it again later."
            }

        /**
         * Whether a file is good enough depends on the profile, also of titles that weren't changed themselves. The others follow once they
         * are stored, as a new file would be judged by nothing but its name before.
         */
        private suspend fun refreshFiles() {
            val changed = plan.profiles.filter { it.present != null && it.profile != null }.mapNotNull { it.localId }
            val ids = store.findTitles(changed) - selected.mapNotNullTo(mutableSetOf()) { it.metadataId }
            if (ids.isNotEmpty()) changes.refresh(ids)
        }

        private suspend fun save(
            sourceId: ImportSourceId,
            movies: List<PlannedMovie>,
            added: Map<Int, MetadataId> = emptyMap(),
        ): Map<Int, MetadataId> {
            val stored = store.saveTitles(sourceId, movies, selection, clock.now(), userId, added)
            add(stored.import)
            if (stored.titles.isNotEmpty()) changes.refresh(stored.titles.values)
            return stored.titles
        }

        private suspend fun add(
            sourceId: ImportSourceId,
            movie: PlannedMovie,
        ): Map<Int, MetadataId> =
            try {
                changes.add(RemoteId.parseOrThrow("wire:movie:${movie.remoteId}"), userId) { id ->
                    save(sourceId, listOf(movie), mapOf(movie.remoteId to id))
                }
            } catch (e: AcquisitionException) {
                store.saveProblem(sourceId, movie, e.describe("TMDB id ${movie.remoteId}"), clock.now())
                run.status.update { it.copy(skippedCount = it.skippedCount + 1) }
                emptyMap()
            }

        /** Also for titles that were taken over before. */
        private suspend fun saveBlocked(
            sourceId: ImportSourceId,
            stored: Map<Int, MetadataId>,
        ): Boolean {
            val blocked = plan.blocked?.takeIf { selection.isSelected(it.item) } ?: return true
            val blockedFor = plan.titles
                .filter { it.remoteId in blocked.releases }
                .filter { (it.isTaken && it.version != null) || it.remoteId in stored }
                .mapNotNull { title ->
                    val libraryId = title.target?.libraryId
                    val id = stored[title.remoteId] ?: title.metadataId
                    if (id == null || libraryId == null) null else title.remoteId to (id to libraryId)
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
                ImportRecordKind.MOVIE, ImportRecordKind.SHOW -> row.readTitle()?.title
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
            if (!sources.delete(id)) throw ImportException("It still takes care of some titles. Let AnyStream take care of them first.")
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

/** Those of the shows that were taken over, monitored or with a file. */
private fun List<ImportRecordRow>.countEpisodes(): Int {
    val shows = filter { it.kind == ImportRecordKind.SHOW && it.localId != null }
    if (shows.isEmpty()) return 0
    val withFile = filter { it.kind == ImportRecordKind.FILE && it.localId != null }
        .flatMap { it.read<FileRecord>()?.episodes.orEmpty() }
    val monitored = shows.mapNotNull { it.read<ShowRecord>()?.values }.filter { it.isMonitored }.flatMap { it.episodes.monitored }
    return (withFile + monitored).toSet().size
}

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
) = ProgramPreview(
    id = id,
    program = program,
    isRunning = isRunning,
    step = step,
    done = done,
    total = total,
    problem = problem,
    asksIfSame = asksIfSame,
    titleCounts = titleCounts,
    ignoredCount = ignoredCount,
    others = others,
    warnings = warnings,
    unknownSourceCount = unknownSourceCount,
)

private fun ProgramPreview.with(plan: ImportPlan) =
    ProgramPreview(
        id = id,
        program = program,
        isRunning = isRunning,
        step = step,
        done = done,
        total = total,
        asksIfSame = plan.asksIfSame,
        titleCounts = plan.titleItems
            .groupBy { it.group }
            .map { (group, items) ->
                val preselected = items.count { it.isPreselected ?: (group?.isPreselected == true) }
                ProgramPreviewCount(group, items.size, preselected.takeIf { items.any { item -> item.isPreselected != null } })
            }.sortedBy { it.group },
        ignoredCount = plan.ignoredCount,
        others = plan.others,
        warnings = plan.warnings,
        unknownSourceCount = plan.shows.sumOf { it.unknownSourceCount },
    )
