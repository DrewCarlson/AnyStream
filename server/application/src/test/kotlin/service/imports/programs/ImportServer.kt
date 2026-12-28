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
import anystream.acquisition.SecretStore
import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.DownloadFolders
import anystream.acquisition.provider.BuiltInReleaseProviders
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.db.DownloadClientDao
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseProviderDao
import anystream.db.TestLibrary
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.createWantedItem
import anystream.library.files.LibraryFiles
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AutomationPreview
import anystream.models.api.ConnectProgramBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramSelection
import anystream.service.acquisition.FakeDownloadClients
import anystream.util.ObjectId
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.jooq.DSLContext
import java.lang.reflect.Proxy
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

internal object PlainSecrets : SecretStore {
    override fun encrypt(text: String): String = text.reversed()

    override fun decrypt(text: String): String = text.reversed()
}

internal class MovableClock(
    var now: Instant = Clock.System.now(),
) : Clock {
    override fun now(): Instant = now

    fun advance(duration: Duration) {
        now += duration
    }
}

/** The movies that can be added, and what happens to wanted ones. */
internal class FakeChanges(
    private val db: DSLContext,
) : WantedChanges {
    /** The TMDB ids that the metadata provider knows. */
    val available = mutableSetOf<Int>()
    val refreshed = CopyOnWriteArrayList<MetadataId>()
    var onRefresh: suspend (Collection<MetadataId>) -> Unit = {}
    private val titles = WantedTitleDao(db)
    private val items = WantedItemDao(db)

    override suspend fun <T> add(
        id: RemoteId,
        userId: UserId?,
        store: suspend (MetadataId) -> T,
    ): T {
        val tmdbId = id.id.toInt()
        if (tmdbId !in available) throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        return store(addMetadata(db, tmdbId, "Movie $tmdbId"))
    }

    /** Only adds missing items, a file that is gone or new isn't recognized. */
    override suspend fun refresh(ids: Collection<MetadataId>) {
        refreshed += ids
        val present = items.findAll(ids).mapTo(mutableSetOf()) { it.versionId }
        items.save(
            titles
                .findAll(ids)
                .flatMap { it.versions }
                .filter { it.id !in present }
                .map(::createWantedItem),
        )
        onRefresh(ids)
    }

    override suspend fun preview(
        access: ContentAccess,
        versionIds: Collection<WantedVersionId>,
    ) = AutomationPreview(missingCount = versionIds.size, missingBytes = 5_000, freeBytes = 10_000)
}

internal suspend fun addMetadata(
    db: DSLContext,
    tmdbId: Int,
    title: String,
): MetadataId {
    val now = Clock.System.now()
    val id = MetadataId("movie-$tmdbId")
    MetadataDao(db).insertMetadata(
        Metadata(
            id = id,
            title = title,
            createdAt = now,
            updatedAt = now,
            mediaKind = MediaKind.MOVIE,
            mediaType = MediaType.MOVIE,
            tmdbId = tmdbId,
        ),
    )
    return id
}

/** The id of what [addMetadata] has added. */
internal fun addedMovie(tmdbId: Int) = MetadataId("movie-$tmdbId")

/** Everything that the import uses, with a database of its own. The programs are fakes. */
internal class ImportServer(
    val db: DSLContext,
    val fs: FileSystem,
) : AutoCloseable {
    val radarr = FakeRadarr()
    val prowlarr = FakeProwlarr()
    val clock = MovableClock()
    val changes = FakeChanges(db)
    val hidden = CopyOnWriteArrayList<String>()
    val disconnected = mutableSetOf<String>()
    val downloads = FakeDownloadClients()

    val libraries = LibraryDao(db)
    val metadata = MetadataDao(db)
    val wanted = WantedTitleDao(db)
    val items = WantedItemDao(db)
    val releases = MediaLinkReleaseDao(db)
    val profiles = QualityProfileDao(db)
    val sources = ImportSourceDao(db)
    val names = LibraryImportDao(db)
    val sites = ReleaseProviderDao(db)
    val clients = DownloadClientDao(db)

    /** Errors that end a job. Otherwise they would fail a test that runs later. */
    val uncaught = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> uncaught += e })
    private val elsewhere = CopyOnWriteArrayList<String>()
    private val http = HttpClient(
        MockEngine { request ->
            when {
                radarr.isFor(request) -> {
                    radarr.answer(this, request)
                }

                prowlarr.isFor(request) -> {
                    prowlarr.answer(this, request)
                }

                else -> {
                    elsewhere += "${request.url}"
                    error("Nothing else may be asked")
                }
            }
        },
    )
    private val factory = BuiltInReleaseProviders(
        engine = MockEngine { error("No site may be asked") },
        files = { DownloadSource.ofNzbFile(byteArrayOf()) },
        hosts = { false },
        clock = ClockCheck(clock),
    )

    val userId = UserId("admin")
    lateinit var movies: Directory
    lateinit var imports: ProgramImports
    lateinit var handover: ProgramHandover

    suspend fun prepare(): ImportServer {
        TestLibrary(db).addUser(userId.value)
        movies = libraries.insertDirectory(null, libraries.insertLibrary(MediaKind.MOVIE).id, "/media/movies")
        restart()
        return this
    }

    /** Forgets everything that is only in memory. */
    fun restart() {
        val store = ProgramImportStore(db)
        val folders = DownloadFolders(libraries, names, fs, scope)
        imports = ProgramImports(
            http = http,
            scope = scope,
            sources = sources,
            planner = ProgramImportPlanner(sources, store, libraries, names, metadata, wanted, items, profiles, sites, factory, fs, clock),
            store = store,
            libraryDao = libraries,
            profiles = profiles,
            clientDao = clients,
            clients = DownloadClients(clients, PlainSecrets, hidden::add, downloads, folders, fs),
            providers = StoredReleaseProviders(sites, factory, PlainSecrets, hidden::add, clock),
            changes = changes,
            knownSecrets = hidden::add,
            fileSystem = fs,
            clock = clock,
        )
        handover = ProgramHandover(http, imports, sources, items, store, libraries, filesOf(), fs, changes, clock)
    }

    /** Only knows whether folders are there. Everything else must not be used. */
    private fun filesOf(): LibraryFiles {
        val others = Proxy.newProxyInstance(LibraryFiles::class.java.classLoader, arrayOf(LibraryFiles::class.java)) { _, method, _ ->
            error("${method.name} touches files")
        } as LibraryFiles
        return object : LibraryFiles by others {
            override suspend fun isConnected(path: Path): Boolean = "$path" !in disconnected
        }
    }

    suspend fun connect(
        program: ImportProgram = ImportProgram.RADARR,
        address: String = if (program == ImportProgram.RADARR) RADARR else PROWLARR,
        key: String = if (program == ImportProgram.RADARR) RADARR_KEY else PROWLARR_KEY,
    ): ProgramConnectionInfo = imports.connect(ConnectProgramBody(program, address, key), userId)

    suspend fun preview(
        program: ImportProgram = ImportProgram.RADARR,
        folders: List<ImportFolder> = listOf(ImportFolder("/movies", "/media/movies")),
        profiles: Map<Int, QualityProfileId> = emptyMap(),
        isSame: Boolean? = null,
        connectionId: String? = null,
    ): ProgramPreview {
        val id = connectionId ?: connect(program).connectionId
        imports.startPreview(PreviewProgramBody(id, folders, profiles, isSame), userId) shouldBe PreviewStart.STARTED
        return awaitPreview()
    }

    suspend fun awaitPreview(): ProgramPreview {
        while (imports.findPreview()?.isRunning == true) delay(5.milliseconds)
        return imports.findPreview().shouldNotBeNull()
    }

    fun previewItems(): List<ProgramPreviewItem> = imports.findPreviewTitles(null, null, null).shouldNotBeNull().items

    fun previewItem(tmdbId: Int): ProgramPreviewItem = previewItems().single { it.key == "movie:$tmdbId" }

    fun groupOf(tmdbId: Int): ProgramPreviewGroup? = previewItem(tmdbId).group

    /** Stores the present preview. */
    suspend fun store(selection: ProgramSelection = ProgramSelection()): ProgramImportRun {
        imports.startImport(ImportProgramBody(imports.findPreview().shouldNotBeNull().id, selection), userId) shouldBe true
        return awaitRun()
    }

    suspend fun awaitRun(): ProgramImportRun {
        while (imports.isImporting) delay(5.milliseconds)
        return imports.findSources().run.shouldNotBeNull()
    }

    suspend fun importAll(selection: ProgramSelection = ProgramSelection()): ProgramImportRun {
        preview().problem.shouldBeNull()
        return store(selection).also { it.problem.shouldBeNull() }
    }

    suspend fun addMovie(
        tmdbId: Int,
        title: String = "Movie $tmdbId",
    ): MetadataId = addMetadata(db, tmdbId, title)

    suspend fun addFile(
        path: String,
        movie: MetadataId?,
        size: Long = 1_000,
        directory: Directory = movies,
    ): MediaLinkId {
        val now = Clock.System.now()
        val id = MediaLinkId(ObjectId.next())
        MediaLinkDao(db).insertLink(
            MediaLink(
                id = id,
                metadataId = movie,
                directoryId = directory.id,
                filePath = path,
                descriptor = Descriptor.VIDEO,
                mediaKind = MediaKind.MOVIE,
                type = MediaLinkType.LOCAL,
                sizeBytes = size,
                createdAt = now,
                updatedAt = now,
            ),
        )
        return id
    }

    suspend fun versionOf(tmdbId: Int): WantedVersionRow =
        wanted
            .find(addedMovie(tmdbId))
            .shouldNotBeNull()
            .versions
            .single()

    suspend fun fileStateOf(tmdbId: Int): WantedFileState = items.findAll(listOf(addedMovie(tmdbId))).single().fileState

    val libraryId: LibraryId get() = movies.libraryId

    override fun close() {
        radarr.shouldOnlyBeRead()
        prowlarr.shouldOnlyBeRead()
        elsewhere.toList() shouldBe emptyList()
        uncaught.toList() shouldBe emptyList()
        scope.cancel()
    }
}

/** All rows of the tables that an import could change, but not when it was. */
internal fun DSLContext.dump(): Map<String, List<String>> =
    listOf(
        "import_record",
        "wanted_title",
        "wanted_version",
        "media_link",
        "media_link_release",
        "quality_profile",
        "library_import",
        "release_provider",
        "blocked_release",
        "metadata",
    ).associateWith { table -> fetch("SELECT * FROM $table").map { "$it" }.sorted() }
