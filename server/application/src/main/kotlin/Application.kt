/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream

import anystream.config.AnyStreamConfig
import anystream.config.hasFfmpeg
import anystream.data.UserSession
import anystream.db.*
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.SessionId
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.routes.installWebClientRoutes
import anystream.service.stats.TrafficMeter
import anystream.service.stream.encoding.hardware.HardwareCheck
import anystream.settings.ServerSettings
import anystream.util.NeutralErrors
import anystream.util.SqlSessionStorage
import anystream.util.WebsocketAuthorization
import anystream.util.headerOrQuery
import anystream.util.ignoreFailure
import anystream.util.limitBodies
import anystream.util.readingApps
import anystream.util.users
import dev.zacsweers.metro.createGraphFactory
import io.ktor.http.*
import io.ktor.serialization.kotlinx.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.compression.*
import io.ktor.server.plugins.conditionalheaders.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.plugins.defaultheaders.*
import io.ktor.server.plugins.partialcontent.*
import io.ktor.server.sessions.*
import io.ktor.server.websocket.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.mamoe.yamlkt.Yaml
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.io.IOException
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import ch.qos.logback.classic.Level as LogbackLevel
import ch.qos.logback.classic.Logger as LogbackLogger

/** A little more than an uploaded picture can have, whose route also checks it. */
private const val MAX_BODY_BYTES = MAX_IMAGE_BYTES + 1024 * 1024L

/** Enough for files with hundreds of subtitles. */
private const val MAX_MESSAGE_BYTES = 256 * 1024L

private val configFileSuffixes = listOf("yml", "yaml")

private val yaml = Yaml {
    encodeDefaultValues = true
}

/** Tests the hardware for converting videos and ends, instead of starting the server. */
private const val CHECK_HARDWARE = "--check-hardware"

suspend fun main(args: Array<String>) {
    val config = readConfig(System.getenv("CONFIG_PATH"))
    if (CHECK_HARDWARE in args) exitProcess(if (checkHardware(config)) 0 else 1)

    embeddedServer(
        Netty,
        configure = { configureEngine(config.host, config.port) },
    ) {
        val serverGraph = createGraphFactory<ServerGraph.Factory>()
            .create(config, this)
        module(serverGraph)
        announce(serverGraph)
    }.startSuspend(wait = true)
}

private suspend fun checkHardware(config: AnyStreamConfig): Boolean {
    // The report has everything that is logged, too.
    (LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as LogbackLogger).level = LogbackLevel.WARN
    return HardwareCheck(config.paths.ffmpeg.resolve("ffmpeg"), ::println).run()
}

/** Creates the file at [path] with the defaults when it doesn't exist. */
internal fun readConfig(path: String?): AnyStreamConfig {
    if (path.isNullOrBlank()) return AnyStreamConfig()
    if (path.substringAfterLast('.') !in configFileSuffixes) {
        println("Ignoring the config file '$path'. CONFIG_PATH must end with .yml or .yaml.")
        return AnyStreamConfig()
    }
    val configFile = Path(path)
    if (!configFile.exists()) {
        println("No config file found. Creating one at '${configFile.absolutePathString()}'.")
        try {
            configFile.createParentDirectories().writeText(
                yaml.encodeToString(
                    AnyStreamConfig.serializer(),
                    AnyStreamConfig(),
                ),
            )
        } catch (e: Throwable) {
            println("Couldn't write the config file:")
            e.printStackTrace()
        }
    }
    return configFile
        .takeIf { it.exists() }
        ?.let { yaml.decodeFromString(AnyStreamConfig.serializer(), it.readText()) }
        ?: AnyStreamConfig()
}

/** Not part of [module], so tests announce nothing in the real network. */
private fun Application.announce(serverGraph: ServerGraph) {
    val announcing = launch {
        launch { serverGraph.serverAnnouncer.run() }
        launch(Dispatchers.IO) { serverGraph.ssdpServer.run() }
    }
    // Raised before requests have ended.
    monitor.subscribe(ApplicationStopPreparing) { announcing.cancel() }
    monitor.subscribe(ApplicationStopping) {
        runBlocking { withTimeoutOrNull(5.seconds) { announcing.cancelAndJoin() } }
    }
}

internal fun NettyApplicationEngine.Configuration.configureEngine(
    host: String,
    port: Int,
) {
    connector {
        this.host = host
        this.port = port
    }
    // A paused player stops reading its file, the default closes the connection after 10 seconds.
    responseWriteTimeoutSeconds = 30.minutes.inWholeSeconds.toInt()
    tcpKeepAlive = true
}

/** SQLite doesn't create missing folders. */
internal fun createFolders(config: AnyStreamConfig) {
    val database = Path(config.databaseUrl.removePrefix("jdbc:sqlite:"))
    listOf(config.paths.data, database.toAbsolutePath().parent).filterNot { it.isDirectory() }.forEach { folder ->
        try {
            folder.createDirectories()
        } catch (e: IOException) {
            throw IOException("Couldn't create the folder $folder: $e", e)
        }
    }
}

fun Application.module(serverGraph: ServerGraph) {
    val config = serverGraph.config
    val applicationScope = this as CoroutineScope

    // Remembers messages from the time it is created.
    serverGraph.serverLogs
    createFolders(config)
    serverGraph.databaseBackups.restorePrepared()
    check(serverGraph.databaseBackups.update { runMigrations(config.databaseUrl, log) }) {
        val copy = serverGraph.databaseBackups.findBeforeUpdate()
        "Couldn't update the database." + copy?.let { " $it is a backup from before the update." }.orEmpty()
    }
    logConfiguration(config)
    ignoreFailure { serverGraph.processRegistry.killOrphans() }
    // What a crash left behind.
    ignoreFailure { config.paths.streams.deleteRecursively() }
    runBlocking {
        serverGraph.renameExecutor.recover()
        try {
            serverGraph.downloadSettings.start()
        } catch (e: Exception) {
            log.error("Couldn't read the download clients", e)
        }
        try {
            serverGraph.providerSettings.start()
        } catch (e: Exception) {
            log.error("Couldn't read the sites for releases", e)
        }
        try {
            // A scan would take a file for deleted that was being replaced when the server stopped.
            serverGraph.importer.start()
        } catch (e: Exception) {
            log.error("Couldn't continue the imports of downloads", e)
        }
        serverGraph.libraryBootstrap.initializeLibraries(
            buildMap {
                put(MediaKind.TV, config.libraries.tv.directories)
                put(MediaKind.MOVIE, config.libraries.movies.directories)
                put(MediaKind.MUSIC, config.libraries.music.directories)
                put(MediaKind.AUDIOBOOK, config.libraries.audiobooks.directories)
                put(MediaKind.BOOK, config.libraries.books.directories)
            },
        )
        serverGraph.streamService.completeInterrupted()
        // Age limits must not hide what an older version didn't know the age of.
        serverGraph.metadataDao.updateMinimumAges()
        serverGraph.settingsDao.createSettings(ServerSettings.all)
        if (serverGraph.userDao.countUsers() == 0) {
            log.warn("Nobody has signed up yet. The first person who does becomes the administrator, so create your account now.")
        }
    }
    applicationScope.launch {
        val plugins = launch(Dispatchers.IO) { serverGraph.plugins.start() }
        // Files wouldn't get the titles of plugins that aren't there yet. One that hangs must not stop the server.
        withTimeoutOrNull(30.seconds) { plugins.join() }
        serverGraph.workerSupervisor.start()
        serverGraph.fileSystemWatcher.start()
        serverGraph.acquisitionTracker.start()
        serverGraph.nextRelease.start(applicationScope)
        serverGraph.wantedItems.start(applicationScope)
        serverGraph.automationState.start(applicationScope)
        serverGraph.searchPlanner.start(applicationScope)
        serverGraph.requestFollower.start(applicationScope)
        launch(Dispatchers.IO) { serverGraph.serverTasks.run() }
        launch(Dispatchers.IO) { serverGraph.webhookEvents.run() }
        launch(Dispatchers.IO) { serverGraph.libraryImportChecks.run() }
        launch(Dispatchers.IO) { serverGraph.scrobbling.run() }
        launch(Dispatchers.IO) { serverGraph.viewingTimeMonitor.run() }
    }
    // The first player would have to wait for the result otherwise.
    val encoderDetection = applicationScope.launch {
        serverGraph.encoderDetector.findEncoders()
        serverGraph.hardwareConversions.detectCapabilities()
    }
    val backgroundWork = applicationScope.launch(Dispatchers.IO) {
        launch { serverGraph.markerScheduler.run() }
        launch { serverGraph.previewScheduler.run() }
        launch { serverGraph.loudnessScheduler.run() }
        launch { serverGraph.logoScheduler.run() }
        launch { serverGraph.animeCastScheduler.run() }
        launch {
            // It would slow down the encoders while their speed is measured.
            encoderDetection.join()
            serverGraph.preparedVersionScheduler.run()
        }
        launch {
            encoderDetection.join()
            serverGraph.downloadConversions.run()
        }
    }
    // Raised before requests have ended. Ctrl+C also ends the ffmpeg of the current video, so the next one would start.
    monitor.subscribe(ApplicationStopPreparing) { backgroundWork.cancel() }
    monitor.subscribe(ApplicationStopping) {
        runBlocking {
            // ffmpeg would outlive the server.
            withTimeoutOrNull(5.seconds) { backgroundWork.cancelAndJoin() }
            ignoreFailure { serverGraph.workerSupervisor.stop() }
            ignoreFailure { serverGraph.releaseProviders.close() }
            withTimeoutOrNull(10.seconds) { ignoreFailure { serverGraph.fileSystemWatcher.stop() } }
            ignoreFailure { serverGraph.streamService.stopAll() }
            withTimeoutOrNull(5.seconds) { ignoreFailure { serverGraph.plugins.stop() } }
        }
    }

    install(TrafficMeter) {
        meter = serverGraph.trafficMeter
    }
    install(NeutralErrors)
    install(DefaultHeaders) {}
    install(ContentNegotiation) {
        json(json)
    }
    install(AutoHeadResponse)
    install(ConditionalHeaders)
    install(PartialContent)
    limitBodies(MAX_BODY_BYTES)
    install(Compression) {
        // The other limit only counts what was sent.
        maxDecodedContentLength = MAX_BODY_BYTES
        gzip {
            priority = 1.0
        }
        deflate {
            priority = 10.0
            minimumSize(1024)
        }
        // Pictures for seeking have no type of their own.
        excludeContentType(
            ContentType.Video.Any,
            ContentType.Audio.Any,
            ContentType.Application.OctetStream,
            ContentType.Application.Pdf,
            ContentType("application", "epub+zip"),
            ContentType("application", "x-mobipocket-ebook"),
            ContentType("application", "vnd.comicbook+zip"),
            ContentType.Image.JPEG,
            ContentType.Image.PNG,
            ContentType.Image.WEBP,
        )
    }

    install(CORS) {
        methods.addAll(HttpMethod.DefaultMethods)
        allowNonSimpleContentTypes = true
        allowHeaders { true }
        exposeHeader(UserSession.KEY)
        exposeHeader(HttpHeaders.ETag)
        anyHost()
    }

    install(CallLogging) {
        level = Level.TRACE
    }

    install(WebSockets) {
        pingPeriod = 60.seconds
        timeout = 15.seconds
        // Also before anybody is signed in.
        maxFrameSize = MAX_MESSAGE_BYTES
        contentConverter = KotlinxWebsocketSerializationConverter(json)
    }

    val sessionStorage = serverGraph.sessionStorage
    install(Authentication) {
        users(serverGraph.apiKeys, sessionStorage)
        readingApps(serverGraph.apiKeys, serverGraph.userDao)
        if (config.oidc.enable && config.oidc.provider != null) {
            oauth(config.oidc.provider.name) {
                client = serverGraph.http
                urlProvider = { serverGraph.oidcProviderService.urlProvider(this) }
                providerLookup = { serverGraph.oidcProviderService.providerLookup(this) }
                fallback = { cause -> serverGraph.oidcProviderService.onLoginFailed(this, cause) }
            }
        }
    }
    install(Sessions) {
        headerOrQuery(UserSession.KEY, sessionStorage, SqlSessionStorage.Serializer) {
            error("Sessions are only created by the session storage")
        }
    }
    install(WebsocketAuthorization) {
        extractUserSession { sessionStorage.find(SessionId(it)) }
        awaitSessionEnd { sessionStorage.awaitEnd(SessionId(it)) }
        markSeen { sessionStorage.markSeen(SessionId(it), device = null) }
    }
    install(PermissionAuthorization) {
        global(Permission.Global)
        extract { (it as UserSession).permissions }
    }

    installWebClientRoutes(serverGraph.config)

    serverGraph.routingControllers.init(this)
}

private fun Application.logConfiguration(config: AnyStreamConfig) {
    val libs = config.libraries
    val movieDirs = libs.movies.directories
    val tvDirs = libs.tv.directories
    val musicDirs = libs.music.directories
    val bookDirs = libs.books.directories

    if (config.oidc.enable && config.oidc.provider != null) {
        log.info("OIDC: enabled (provider=${config.oidc.provider.name})")
    } else {
        log.info("OIDC: disabled")
    }
    if (!config.paths.ffmpeg.hasFfmpeg()) {
        log.warn(
            "FFmpeg: ffmpeg or ffprobe is missing in ${config.paths.ffmpeg}, so videos can't be analyzed or transcoded. " +
                "Install FFmpeg or set FFMPEG_PATH to its folder.",
        )
    }
    log.info(
        "Libraries: movies=${movieDirs.size} dirs, tv=${tvDirs.size} dirs, music=${musicDirs.size} dirs, books=${bookDirs.size} dirs",
    )
    if (movieDirs.isNotEmpty()) log.info("  Movies: ${movieDirs.joinToString()}")
    if (tvDirs.isNotEmpty()) log.info("  TV: ${tvDirs.joinToString()}")
    if (musicDirs.isNotEmpty()) log.info("  Music: ${musicDirs.joinToString()}")
    if (bookDirs.isNotEmpty()) log.info("  Books: ${bookDirs.joinToString()}")
}
