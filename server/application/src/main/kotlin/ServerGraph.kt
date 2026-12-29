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
package anystream

import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.acquisition.automation.AutomationState
import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.download.BuiltInDownloadClients
import anystream.acquisition.download.DownloadClientFactory
import anystream.acquisition.importing.Importer
import anystream.acquisition.provider.BuiltInReleaseProviders
import anystream.acquisition.provider.ReleaseFileLoader
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.search.NextRelease
import anystream.acquisition.search.ReleaseSearches
import anystream.acquisition.search.SearchPlanner
import anystream.acquisition.tracking.AcquisitionTracker
import anystream.acquisition.wanted.WantedItems
import anystream.config.AnyStreamConfig
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.db.TitleChanges
import anystream.db.UserDao
import anystream.db.converter.JooqConverterProvider
import anystream.db.createDataSource
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.di.TRANSCODE_PATH
import anystream.jobs.DownloadConversions
import anystream.jobs.LogoScheduler
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreparedVersionScheduler
import anystream.jobs.PreviewScheduler
import anystream.library.LibraryBootstrap
import anystream.library.LibraryCoordinator
import anystream.library.watcher.FileSystemWatcher
import anystream.library.workers.WorkerSupervisor
import anystream.metadata.core.RefreshCommandSink
import anystream.music.MusicCoverReader
import anystream.routes.RoutingControllers
import anystream.service.acquisition.DownloadSettings
import anystream.service.acquisition.DownloadSourceReader
import anystream.service.acquisition.LibraryImportChecks
import anystream.service.acquisition.OwnNetworkCheck
import anystream.service.acquisition.ProviderSettings
import anystream.service.acquisition.PublicReleaseFiles
import anystream.service.acquisition.VaultSecretStore
import anystream.service.backup.DatabaseBackups
import anystream.service.discovery.ServerAnnouncer
import anystream.service.dlna.SsdpServer
import anystream.service.logs.LogRedactor
import anystream.service.logs.ServerLogs
import anystream.service.plugins.Plugins
import anystream.service.requests.RequestFollower
import anystream.service.scrobble.CredentialsVault
import anystream.service.scrobble.Scrobbling
import anystream.service.stats.ServerTrafficMeter
import anystream.service.stream.KillableFFmpeg
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.ProcessRegistry
import anystream.service.stream.StreamService
import anystream.service.stream.downloads.DownloadRemuxer
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.markers.MarkerDetector
import anystream.service.stream.music.AudioConverter
import anystream.service.stream.music.LoudnessMeter
import anystream.service.stream.music.LyricsReader
import anystream.service.stream.prepared.PreparedVersionEncoder
import anystream.service.stream.preview.PreviewGenerator
import anystream.service.stream.readHardwareOptions
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.service.stream.viewing.ViewingTimeMonitor
import anystream.service.tasks.ServerTasks
import anystream.service.user.ApiKeys
import anystream.service.user.OidcProviderService
import anystream.service.webhook.WebhookEvents
import anystream.util.PublicHttp
import anystream.util.SqlSessionStorage
import com.github.kokorin.jaffree.ffprobe.FFprobe
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.fromHttpToGmtDate
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import org.jooq.DSLContext
import org.jooq.ExecuteListenerProvider
import org.jooq.ExecutorProvider
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.impl.DefaultConfiguration
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Path
import javax.sql.DataSource
import kotlin.time.Clock
import kotlin.time.Instant

private const val METADATA_HOST = "wire.anystream.dev"

/** Only used for the metadata service, other hosts can be the ones of users, with a clock that is wrong itself. */
private fun reportTimeTo(clockCheck: ClockCheck) =
    createClientPlugin("ClockCheck") {
        onResponse { response ->
            if (response.request.url.host != METADATA_HOST) return@onResponse
            val time = response.headers[HttpHeaders.Date]?.let { runCatching { it.fromHttpToGmtDate() }.getOrNull() }
            if (time != null) clockCheck.report(METADATA_HOST, Instant.fromEpochMilliseconds(time.timestamp))
        }
    }

@DependencyGraph(ServerScope::class)
interface ServerGraph {
    val config: AnyStreamConfig
    val scope: CoroutineScope
    val http: HttpClient
    val libraryBootstrap: LibraryBootstrap
    val libraryCoordinator: LibraryCoordinator
    val workerSupervisor: WorkerSupervisor
    val fileSystemWatcher: FileSystemWatcher
    val databaseBackups: DatabaseBackups
    val serverTasks: ServerTasks
    val serverLogs: ServerLogs
    val previewScheduler: PreviewScheduler
    val markerScheduler: MarkerScheduler
    val loudnessScheduler: LoudnessScheduler
    val logoScheduler: LogoScheduler
    val preparedVersionScheduler: PreparedVersionScheduler
    val downloadConversions: DownloadConversions
    val sessionStorage: SqlSessionStorage
    val apiKeys: ApiKeys
    val webhookEvents: WebhookEvents
    val viewingTimeMonitor: ViewingTimeMonitor
    val plugins: Plugins
    val scrobbling: Scrobbling
    val downloadSettings: DownloadSettings
    val providerSettings: ProviderSettings
    val releaseSearches: ReleaseSearches
    val nextRelease: NextRelease
    val wantedItems: WantedItems
    val automationState: AutomationState
    val searchPlanner: SearchPlanner
    val requestFollower: RequestFollower
    val mediaRequestDao: MediaRequestDao
    val importer: Importer
    val acquisitionTracker: AcquisitionTracker
    val libraryImportChecks: LibraryImportChecks
    val routingControllers: RoutingControllers
    val oidcProviderService: OidcProviderService
    val trafficMeter: ServerTrafficMeter
    val streamService: StreamService
    val encoderDetector: EncoderDetector
    val hardwareConversions: HardwareConversions
    val processRegistry: ProcessRegistry
    val metadataDao: MetadataDao
    val userDao: UserDao
    val serverAnnouncer: ServerAnnouncer
    val settingsDao: SettingsDao
    val ssdpServer: SsdpServer

    @SingleIn(ServerScope::class)
    @Provides
    fun provideSubtitleExtractor(
        config: AnyStreamConfig,
        ffmpeg: () -> KillableFFmpeg,
    ): SubtitleExtractor = SubtitleExtractor(cachePath = config.paths.data.resolve("subtitles"), ffmpeg = ffmpeg)

    @Named(DATA_PATH)
    val dataPath: Path

    @Provides
    fun provideClock(): Clock = Clock.System

    @Provides
    fun provideFileSystem(): FileSystem {
        return FileSystems.getDefault()
    }

    @Provides
    fun provideFfprobe(config: AnyStreamConfig): FFprobe {
        return FFprobe.atPath(config.paths.ffmpeg)
    }

    @Provides
    fun provideKillableFfmpeg(
        config: AnyStreamConfig,
        processRegistry: ProcessRegistry,
    ): KillableFFmpeg {
        return KillableFFmpeg(config.paths.ffmpeg.resolve("ffmpeg"), processRegistry::add)
    }

    @SingleIn(ServerScope::class)
    @Provides
    fun provideProcessRegistry(config: AnyStreamConfig): ProcessRegistry = ProcessRegistry(config.paths.data.resolve("processes"))

    @SingleIn(ServerScope::class)
    @Provides
    fun provideEncoderDetector(config: AnyStreamConfig): EncoderDetector =
        EncoderDetector(
            ffmpeg = config.paths.ffmpeg.resolve("ffmpeg"),
            isHardwareEnabled = config.transcoding.hardwareEncoding,
            usesEfficientCodecs = config.transcoding.efficientCodecs,
            cacheFile = config.paths.data.resolve("hardware.json"),
        )

    @SingleIn(ServerScope::class)
    @Provides
    fun provideHardwareConversions(
        encoderDetector: EncoderDetector,
        settings: SettingsDao,
    ): HardwareConversions = HardwareConversions(encoderDetector) { settings.readHardwareOptions() }

    @SingleIn(ServerScope::class)
    @Provides
    fun providePreviewGenerator(
        config: AnyStreamConfig,
        probe: MediaFileProbe,
        hardware: HardwareConversions,
    ): PreviewGenerator = PreviewGenerator(config.paths.ffmpeg.resolve("ffmpeg"), probe, hardware)

    @SingleIn(ServerScope::class)
    @Provides
    fun provideMarkerDetector(
        config: AnyStreamConfig,
        probe: MediaFileProbe,
    ): MarkerDetector = MarkerDetector(config.paths.ffmpeg.resolve("ffmpeg"), probe)

    @SingleIn(ServerScope::class)
    @Provides
    fun provideLoudnessMeter(config: AnyStreamConfig): LoudnessMeter = LoudnessMeter(config.paths.ffmpeg.resolve("ffmpeg"))

    @SingleIn(ServerScope::class)
    @Provides
    fun provideLyricsReader(config: AnyStreamConfig): LyricsReader = LyricsReader(config.paths.ffmpeg.resolve("ffmpeg"))

    @SingleIn(ServerScope::class)
    @Provides
    fun provideAudioConverter(
        config: AnyStreamConfig,
        processRegistry: ProcessRegistry,
    ): AudioConverter = AudioConverter(config.paths.ffmpeg.resolve("ffmpeg"), processRegistry)

    @SingleIn(ServerScope::class)
    @Provides
    fun provideMusicCoverReader(config: AnyStreamConfig): MusicCoverReader = MusicCoverReader(config.paths.ffmpeg.resolve("ffmpeg"))

    @SingleIn(ServerScope::class)
    @Provides
    fun provideServerAnnouncer(
        config: AnyStreamConfig,
        settings: SettingsDao,
    ): ServerAnnouncer = ServerAnnouncer(config, settings)

    @SingleIn(ServerScope::class)
    @Provides
    fun providePreparedVersionEncoder(
        config: AnyStreamConfig,
        probe: MediaFileProbe,
        hardware: HardwareConversions,
        processRegistry: ProcessRegistry,
    ): PreparedVersionEncoder = PreparedVersionEncoder(config.paths.ffmpeg.resolve("ffmpeg"), probe, hardware, processRegistry)

    @SingleIn(ServerScope::class)
    @Provides
    fun provideDownloadRemuxer(
        config: AnyStreamConfig,
        probe: MediaFileProbe,
        processRegistry: ProcessRegistry,
    ): DownloadRemuxer = DownloadRemuxer(config.paths.ffmpeg.resolve("ffmpeg"), probe, processRegistry)

    @Named(DATA_PATH)
    @Provides
    fun provideDataPath(config: AnyStreamConfig): Path {
        return config.paths.data
    }

    @Named(TRANSCODE_PATH)
    @Provides
    fun provideTranscodePath(config: AnyStreamConfig): Path {
        return config.paths.streams
    }

    @SingleIn(ServerScope::class)
    @Provides
    fun provideDataSource(config: AnyStreamConfig): DataSource = createDataSource(config.databaseUrl)

    @SingleIn(ServerScope::class)
    @Provides
    fun provideDb(
        dataSource: DataSource,
        titleChanges: TitleChanges,
    ): DSLContext {
        val dbConfig = DefaultConfiguration().apply {
            setDataSource(dataSource)
            setSQLDialect(SQLDialect.SQLITE)
            set(JooqConverterProvider())
            set(ExecutorProvider { Dispatchers.IO.asExecutor() })
            set(ExecuteListenerProvider { titleChanges })
        }
        return DSL.using(dbConfig)
    }

    @SingleIn(ServerScope::class)
    @Provides
    fun provideHttpClient(clockCheck: ClockCheck): HttpClient {
        return HttpClient {
            install(reportTimeTo(clockCheck))
            install(ContentNegotiation) {
                json()
            }
        }
    }

    @SingleIn(ServerScope::class)
    @Provides
    fun providePublicHttp(): PublicHttp = PublicHttp()

    @SingleIn(ServerScope::class)
    @Provides
    fun provideRefreshCommandSink(coordinator: LibraryCoordinator): RefreshCommandSink =
        RefreshCommandSink { command ->
            coordinator.submit(command, cause = anystream.models.RunCause.SCHEDULE)
        }

    @SingleIn(ServerScope::class)
    @Provides
    fun provideSecretStore(vault: CredentialsVault): SecretStore = VaultSecretStore(vault)

    @Provides
    fun provideKnownSecrets(redactor: LogRedactor): KnownSecrets = redactor

    @SingleIn(ServerScope::class)
    @Provides
    fun provideDownloadClientFactory(http: HttpClient): DownloadClientFactory = BuiltInDownloadClients(http.engine)

    @SingleIn(ServerScope::class)
    @Provides
    fun provideReleaseFileLoader(reader: DownloadSourceReader): ReleaseFileLoader = PublicReleaseFiles(reader)

    @SingleIn(ServerScope::class)
    @Provides
    fun provideReleaseProviderFactory(
        http: HttpClient,
        files: ReleaseFileLoader,
        clockCheck: ClockCheck,
    ): ReleaseProviderFactory = BuiltInReleaseProviders(http.engine, files, OwnNetworkCheck(), clockCheck)

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(
            @Provides config: AnyStreamConfig,
            @Provides scope: CoroutineScope,
        ): ServerGraph
    }
}
