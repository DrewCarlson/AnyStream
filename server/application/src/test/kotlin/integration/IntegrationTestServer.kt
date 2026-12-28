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
package anystream.integration

import anystream.ServerGraph
import anystream.acquisition.download.DownloadClientFactory
import anystream.config.AnyStreamConfig
import anystream.config.getPath
import anystream.db.converter.JooqConverterProvider
import anystream.db.createDataSource
import anystream.db.runMigrations
import anystream.db.tables.references.JOB
import anystream.json
import anystream.library.jobs.JobState
import anystream.metadata.testing.WireFixtures
import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.Stage
import anystream.models.api.CreateUserBody
import anystream.models.api.MoviesResponse
import anystream.models.api.TvShowsResponse
import anystream.module
import anystream.util.ignoreFailure
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import dev.zacsweers.metro.createDynamicGraphFactory
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.runTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.impl.DefaultConfiguration
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.deleteRecursively
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Spins up the production [module] inside a Ktor test application with:
 *  - Jimfs in-memory filesystem (library + data + transcode paths live here),
 *  - file-backed in-memory SQLite (so Flyway and the app pool share the same DB),
 *  - a [MockEngine] [HttpClient] that serves [WireFixtures] for `wire.anystream.dev` and
 *    empty 200s for any other URL (covers ImageStore image downloads).
 *
 * [wireHandler] can answer requests to `wire.anystream.dev` instead of the fixtures.
 * [downloadClients] creates other download clients than the built in ones.
 * [measure] reads the streams of files that are imported.
 * [storage] keeps the files and the database for another server, which goes on with them like after a restart.
 * [prepare] fills the migrated database before the server starts.
 *
 * Usage:
 * ```
 * integrationTest {
 *     val response = client.get("/api/users/auth-types")
 *     // ...
 * }
 * ```
 */
fun integrationTest(
    libraryFileTree: String? = null,
    oidc: AnyStreamConfig.Oidc = AnyStreamConfig.Oidc(enable = false),
    httpHandler: ExternalHttpHandler = { null },
    wireHandler: ExternalHttpHandler = { null },
    baseUrl: String? = null,
    qbittorrent: AnyStreamConfig.QbittorrentCredentials? = null,
    downloadClients: DownloadClientFactory? = null,
    measure: MeasureFile? = null,
    storage: TestStorage? = null,
    timeout: Duration = 60.seconds,
    prepare: suspend (DSLContext) -> Unit = {},
    block: suspend IntegrationTestScope.() -> Unit,
) {
    WireFixtures.verifyFixturesAvailable()

    val usedStorage = storage ?: TestStorage()
    val fs = usedStorage.fs
    val dataPath = fs.getPath("/anystream").apply { createDirectories() }
    val transcodePath = fs.getPath("/transcode").apply { createDirectories() }

    val librariesConfig = libraryFileTree?.let { seedTree(fs, it) }
        ?: AnyStreamConfig.LibrariesConfig()

    val databaseUrl = usedStorage.databaseUrl

    getPath = { fs.getPath(it) }
    val testConfig = AnyStreamConfig(
        baseUrl = baseUrl,
        web = AnyStreamConfig.WebConfig(enable = false, path = null),
        paths = AnyStreamConfig.PathsConfig(
            data = dataPath,
            transcode = transcodePath,
            ffmpeg = dataPath.resolve("ffmpeg"),
        ),
        databaseUrl = databaseUrl,
        libraries = librariesConfig,
        oidc = oidc,
        qbittorrent = qbittorrent,
    )

    val dataSource = createDataSource(databaseUrl)
    val db = DSL.using(
        DefaultConfiguration().apply {
            setDataSource(dataSource)
            setSQLDialect(SQLDialect.SQLITE)
            set(JooqConverterProvider())
        },
    )

    try {
        check(runMigrations(databaseUrl))
        runBlocking { prepare(db) }
        runIntegrationTest(timeout) {
            lateinit var serverGraph: ServerGraph
            lateinit var server: Application
            // Background work must finish before the database file is deleted below.
            val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

            application {
                serverGraph = createDynamicGraphFactory<ServerGraph.Factory>(
                    TestIOBindings(fs, httpHandler, wireHandler, downloadClients, measure),
                ).create(testConfig, background)
                module(serverGraph)
                server = this
            }
            startApplication()
            val scope = IntegrationTestScope(this, fs, db, server, serverGraph)
            try {
                block(scope)
            } finally {
                serverGraph.workerSupervisor.stop()
                withTimeoutOrNull(10.seconds) { background.coroutineContext.job.cancelAndJoin() }
            }
        }
    } finally {
        (dataSource as AutoCloseable).close()
        if (storage == null) usedStorage.close()
        getPath = { FileSystems.getDefault().getPath(it) }
    }
}

/** The files and the database of a server. */
class TestStorage : AutoCloseable {
    val fs: FileSystem = Jimfs.newFileSystem(Configuration.unix())

    /** Backups are next to the database. */
    private val dbFolder = Files.createTempDirectory("anystream-it-")
    val databaseUrl = "jdbc:sqlite:${dbFolder.toAbsolutePath().resolve("anystream.db")}"

    override fun close() {
        ignoreFailure { fs.close() }
        ignoreFailure { dbFolder.deleteRecursively() }
    }
}

/** Like `testApplication`, which always stops after a minute. */
private fun runIntegrationTest(
    timeout: Duration,
    block: suspend ApplicationTestBuilder.() -> Unit,
) {
    runTest(timeout = timeout) {
        // In real time.
        withContext(Dispatchers.Default.limitedParallelism(1)) { runTestApplication(block = block) }
    }
}

// ── Tree parser ─────────────────────────────────────────────────────────────

private val TREE_DRAW_CHARS = Regex("[│├└─]")
private val FILE_EXT_REGEX = Regex("\\.[A-Za-z0-9]{1,5}$")
private val BRACKET_REGEX = Regex("\\[([^]]+)]")
private const val INDENT_WIDTH = 4

/**
 * Parse an ASCII box-drawing tree, create files/directories on [fs], and return a
 * [AnyStreamConfig.LibrariesConfig] with any library roots declared via `[bracket]` syntax.
 *
 * Both fully-expanded and compressed (multi-segment) entries are supported:
 *
 * ```
 * /media
 * ├── [Movies]/Memento (2000)/Memento (2000).mkv
 * └── [TV]/The Pitt (2025)/Season 1
 *     ├── The Pitt - S01E01 - Pilot.mkv
 *     └── The Pitt - S01E02 - Episode 2.mkv
 * ```
 *
 * A segment wrapped in `[brackets]` marks its resolved absolute path as a library root.
 * The media kind is determined by a case-insensitive prefix of the folder name:
 * `movie*` → MOVIE, `tv*` → TV, `music*` → MUSIC, `audiobook*` → AUDIOBOOK, `book*` → BOOK. The brackets are stripped from the
 * actual directory name so `[Movies]` creates a directory called `Movies`.
 */
private fun seedTree(
    fs: FileSystem,
    tree: String,
): AnyStreamConfig.LibrariesConfig {
    val parents = ArrayDeque<Pair<Int, String>>() // (depth, absolutePath)
    val roots = mutableMapOf<String, MutableList<String>>() // kind-prefix → paths

    tree
        .lineSequence()
        .filter { it.isNotBlank() }
        .forEach { rawLine ->
            val normalized = rawLine.replace(TREE_DRAW_CHARS, " ")
            val column = normalized.indexOfFirst { !it.isWhitespace() }
            if (column < 0) return@forEach
            val entry = normalized.substring(column).trim()
            val depth = column / INDENT_WIDTH

            while (parents.isNotEmpty() && parents.last().first >= depth) {
                parents.removeLast()
            }

            // Single-pass: walk segments, strip brackets, build path, detect library roots.
            val parentBase = parents.lastOrNull()?.second?.trimEnd('/') ?: ""
            var pathSoFar = parentBase
            for (segment in entry.split("/")) {
                val bracketMatch = BRACKET_REGEX.find(segment)
                val dirName = bracketMatch?.groupValues?.get(1) ?: segment
                pathSoFar = if (pathSoFar.isEmpty() && dirName.startsWith("/")) {
                    dirName
                } else {
                    "$pathSoFar/$dirName"
                }
                if (bracketMatch != null) {
                    val kind = dirName.lowercase()
                    val key = LIBRARY_KIND_PREFIXES.firstOrNull { kind.startsWith(it) }
                    if (key != null) {
                        roots.getOrPut(key) { mutableListOf() }.add(pathSoFar)
                    }
                }
            }

            // Create on the filesystem.
            val target = fs.getPath(pathSoFar)
            val isFile = FILE_EXT_REGEX.containsMatchIn(pathSoFar.substringAfterLast('/'))
            if (isFile) {
                target.parent?.let { Files.createDirectories(it) }
                if (!Files.exists(target)) target.createFile()
            } else {
                Files.createDirectories(target)
            }

            parents.addLast(depth to pathSoFar)
        }

    fun paths(prefix: String) =
        roots[prefix]
            ?.distinct()
            ?.map(fs::getPath)
            .orEmpty()

    return AnyStreamConfig.LibrariesConfig(
        movies = AnyStreamConfig.LibraryConfig(paths("movie")),
        tv = AnyStreamConfig.LibraryConfig(paths("tv")),
        music = AnyStreamConfig.LibraryConfig(paths("music")),
        audiobooks = AnyStreamConfig.LibraryConfig(paths("audiobook")),
        books = AnyStreamConfig.LibraryConfig(paths("book")),
    )
}

private val LIBRARY_KIND_PREFIXES = listOf("movie", "tv", "music", "audiobook", "book")

class IntegrationTestScope(
    val app: ApplicationTestBuilder,
    /** Has the libraries and the data of the server. */
    val fs: FileSystem,
    /** The database of the server. */
    val db: DSLContext,
    val server: Application,
    val graph: ServerGraph,
) {
    /** A pre-configured client that speaks JSON. */
    val client by lazy {
        app.createClient {
            install(ContentNegotiation) { json(json) }
            Logging {
                level = LogLevel.ALL
            }
        }
    }

    /** Apply a session token (returned by login/signup) as the header the server expects. */
    fun HttpRequestBuilder.withSession(sessionId: String) {
        headers { append(SESSION_HEADER, sessionId) }
    }

    companion object {
        const val SESSION_HEADER: String = "as-user-session"
    }
}

// ── Shared test helpers ─────────────────────────────────────────────────────

suspend fun IntegrationTestScope.signupAdmin(
    username: String = "admin",
    password: String = "supersecret",
): String {
    val response = client.post("/api/users") {
        contentType(ContentType.Application.Json)
        setBody(CreateUserBody(username, password, null))
    }
    check(response.status == HttpStatusCode.OK) {
        "Failed to create admin: ${response.status}"
    }
    return checkNotNull(response.headers[IntegrationTestScope.SESSION_HEADER]) {
        "Signup did not return a session header"
    }
}

suspend fun IntegrationTestScope.listLibraries(session: String): List<Library> {
    val response = client.get("/api/library") { withSession(session) }
    check(response.status == HttpStatusCode.OK) { "GET /api/library failed: ${response.status}" }
    return response.body()
}

/**
 * Poll until the library for [mediaKind] has imported content, then return it.
 * Works for both MOVIE and TV by checking the appropriate response type.
 */
suspend fun IntegrationTestScope.waitForLibrary(
    mediaKind: MediaKind,
    session: String,
    timeout: Duration = 25.seconds,
): Library {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    var lastErr: String? = null
    while (deadline.hasNotPassedNow()) {
        val libraries = listLibraries(session)
        val target = libraries.firstOrNull { it.mediaKind == mediaKind }
        if (target != null) {
            val detail = client.get("/api/library/${target.id.value}") { withSession(session) }
            if (detail.status == HttpStatusCode.OK) {
                val populated = when (mediaKind) {
                    MediaKind.MOVIE -> detail.body<MoviesResponse>().movies.isNotEmpty()
                    MediaKind.TV -> detail.body<TvShowsResponse>().tvShows.isNotEmpty()
                    else -> true
                }
                if (populated) return target
                lastErr = "Library ${mediaKind.name} has no content yet"
            } else {
                lastErr = "Library detail status=${detail.status}"
            }
        } else {
            lastErr = "No $mediaKind library found"
        }
        delay(200.milliseconds)
    }
    error("Timed out waiting for $mediaKind library to populate. Last: $lastErr")
}

/** Added titles are loaded again together with their pictures, which overwrites what a test has changed until then. */
suspend fun IntegrationTestScope.awaitRefreshedTitles() {
    awaitValue("the added titles") {
        val isOpen = JOB.STAGE.eq(Stage.REFRESH_METADATA.name).and(JOB.STATE.`in`(JobState.PENDING.name, JobState.RUNNING.name))
        true.takeIf { db.fetchCount(JOB, isOpen) == 0 }
    }
}

/** Polls [read] until it returns a value, for state the background pipeline fills in after a library first has content. */
suspend fun <T : Any> awaitValue(
    description: String,
    timeout: Duration = 25.seconds,
    read: suspend () -> T?,
): T {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    while (deadline.hasNotPassedNow()) {
        read()?.let { return it }
        delay(200.milliseconds)
    }
    error("Timed out waiting for $description")
}
